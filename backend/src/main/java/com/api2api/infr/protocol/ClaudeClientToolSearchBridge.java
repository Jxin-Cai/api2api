package com.api2api.infr.protocol;

import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Binds the definitions returned by Claude Code's ToolSearch to the corresponding Responses call. */
final class ClaudeClientToolSearchBridge {
    private static final String NAME = "ToolSearch";

    private ClaudeClientToolSearchBridge() {}

    static boolean isClientSearchCall(JsonNode item) {
        return "tool_search_call".equals(item.path("type").asText())
                && "client".equals(item.path("execution").asText());
    }

    static ObjectNode asFunctionCall(JsonNode item) {
        String id = item.path("call_id").asText("");
        JsonNode arguments = item.path("arguments");
        if (id.isBlank() || !(arguments.isObject() || (arguments.isTextual() && !arguments.textValue().isBlank()))) {
            throw new ProtocolConversionException("RESPONSES_CLAUDE_INVALID_CLIENT_TOOL_SEARCH_CALL");
        }
        return ((ObjectNode) item).objectNode().put("type", "function_call").put("name", NAME)
                .put("call_id", id).put("arguments", arguments.isTextual() ? arguments.textValue() : arguments.toString());
    }

    static boolean apply(ArrayNode tools, ArrayNode input, JsonNode source, JsonNode messages,
                         Map<String, JsonNode> functions) {
        JsonNode search = functions.get(NAME);
        if (search == null || search.path("defer_loading").asBoolean() || search.path("strict").asBoolean()
                || !search.at("/parameters/properties/query").isObject()) {
            return false;
        }
        JsonNode choice = source.path("tool_choice");
        String forced = "tool".equals(choice.path("type").asText()) ? choice.path("name").asText() : "";
        JsonNode selected = functions.get(forced);
        if (NAME.equals(forced) || (selected != null && selected.path("defer_loading").asBoolean())) {
            return false;
        }
        for (JsonNode tool : source.path("tools")) {
            if (tool.path("type").asText().startsWith("tool_search_tool")) {
                return false; // The caller requested a separate server-side search.
            }
        }
        JsonNode hostedSearch = null;
        for (JsonNode tool : tools) {
            String type = tool.path("type").asText();
            if ("function".equals(type)) {
                continue;
            }
            if ("tool_search".equals(type)) {
                hostedSearch = tool;
            } else if (tool.path("defer_loading").asBoolean() || ClaudeToolsetBridge.hasDeferredMembers(tool)
                    || "programmatic_tool_calling".equals(type)) {
                return false; // These tools may still need server-side discovery.
            }
        }
        SearchHistory history = SearchHistory.from(messages, functions, tools);
        if (history == null) return false; // Keep the function and its outputs together on this route.
        // Keep a previously used function callable even after context editing cleared the discovery.
        ClaudeDeferredToolBridge.activateReferencedTools(tools, source.path("messages"), source.path("tool_choice"));
        for (int i = tools.size() - 1; i >= 0; i--) {
            JsonNode tool = tools.get(i);
            boolean loadedBySearch = "function".equals(tool.path("type").asText())
                    && history.revealedDeferred().contains(tool.path("name").asText());
            if (tool == hostedSearch || tool == search || tool.path("defer_loading").asBoolean() || loadedBySearch) {
                tools.remove(i);
            }
        }
        ObjectNode nativeSearch = tools.objectNode().put("type", "tool_search").put("execution", "client");
        nativeSearch.set("parameters", search.get("parameters"));
        if (search.has("description")) {
            nativeSearch.set("description", search.get("description"));
        }
        tools.insert(0, nativeSearch);
        history.replay(input);
        return true;
    }

    private record SearchResult(ObjectNode output, ArrayNode notes) {}

    private record SearchHistory(Map<String, JsonNode> calls, Map<String, SearchResult> results, Set<String> revealedDeferred) {
        static SearchHistory from(JsonNode messages, Map<String, JsonNode> functions, ArrayNode tools) {
            Map<String, JsonNode> calls = new HashMap<>();
            Map<String, SearchResult> results = new HashMap<>();
            Set<String> revealedDeferred = new HashSet<>();
            if (messages == null) return new SearchHistory(calls, results, revealedDeferred);
            for (JsonNode message : messages) {
                for (JsonNode block : message.path("content")) {
                    String type = block.path("type").asText();
                    if ("tool_use".equals(type) && NAME.equals(block.path("name").asText())
                            && !block.hasNonNull("toolset_name")) {
                        if (!block.path("input").isObject()
                                || !"direct".equals(block.path("caller").path("type").asText("direct"))) return null;
                        calls.put(block.path("id").asText(), block.get("input"));
                    } else if ("tool_result".equals(type)) {
                        String id = block.path("tool_use_id").asText();
                        if (!calls.containsKey(id)) continue;
                        SearchResult result = searchResult(tools, id, block, functions);
                        // A multimodal or cache-controlled result must remain a function_call_output.
                        if (result == null) return null;
                        results.put(id, result);
                        for (JsonNode tool : result.output().path("tools")) {
                            if (tool.path("defer_loading").asBoolean()) revealedDeferred.add(tool.path("name").asText());
                        }
                    }
                }
            }
            return new SearchHistory(calls, results, revealedDeferred);
        }

        void replay(ArrayNode input) {
            ArrayNode rewritten = input.arrayNode();
            ArrayNode notes = input.arrayNode();
            Set<JsonNode> loaded = new HashSet<>();
            for (JsonNode item : input) {
                String id = item.path("call_id").asText();
                String type = item.path("type").asText();
                if (!"function_call_output".equals(type) && !"custom_tool_call_output".equals(type)
                        && !"tool_search_output".equals(type)) {
                    flushNotes(rewritten, notes);
                }
                if ("function_call".equals(type) && NAME.equals(item.path("name").asText())
                        && !item.hasNonNull("namespace") && calls.containsKey(id)) {
                    ObjectNode call = nativeItem(input, "tool_search_call", id);
                    call.set("arguments", calls.get(id));
                    rewritten.add(call);
                } else if ("function_call_output".equals(type) && results.containsKey(id)) {
                    SearchResult result = results.get(id);
                    rewritten.add(result.output());
                    result.output().path("tools").forEach(loaded::add);
                    notes.addAll(result.notes());
                } else if ("additional_tools".equals(type) && !loaded.isEmpty() && item.path("tools").isArray()) {
                    // The same client turn can announce the schema and return it as a search hit.
                    ObjectNode addition = item.deepCopy();
                    ArrayNode remaining = addition.putArray("tools");
                    for (JsonNode tool : item.path("tools")) {
                        if (!loaded.contains(tool)) remaining.add(tool);
                    }
                    if (!remaining.isEmpty()) rewritten.add(addition);
                } else {
                    rewritten.add(item);
                }
            }
            flushNotes(rewritten, notes);
            input.removeAll().addAll(rewritten);
        }

        private static void flushNotes(ArrayNode input, ArrayNode notes) {
            if (notes.isEmpty()) return;
            input.addObject().put("type", "message").put("role", "user").putArray("content").addAll(notes);
            notes.removeAll();
        }
    }

    private static SearchResult searchResult(ArrayNode tools, String id, JsonNode result, Map<String, JsonNode> functions) {
        if (result.hasNonNull("cache_control")) return null;
        ObjectNode output = nativeItem(tools, "tool_search_output", id);
        ArrayNode definitions = output.putArray("tools");
        ArrayNode notes = tools.arrayNode();
        boolean failed = result.path("is_error").asBoolean();
        if (failed) addNote(notes, "[Tool execution failed]");
        Set<String> names = new HashSet<>();
        JsonNode content = result.path("content");
        if (content.isTextual()) addNote(notes, content.textValue());
        else if (content.isArray()) {
            for (JsonNode part : content) {
                if (part.hasNonNull("cache_control")) return null;
                switch (part.path("type").asText()) {
                    case "text" -> addNote(notes, part.path("text").asText());
                    case "tool_reference" -> {
                        String name = ClaudeDeferredToolBridge.referenceName(part);
                        JsonNode definition = functions.get(name);
                        if (!failed && definition != null && !NAME.equals(name) && names.add(name)) {
                            definitions.add(definition.deepCopy());
                        }
                    }
                    default -> { return null; }
                }
            }
        } else if (!content.isNull() && !content.isMissingNode()) return null;
        return new SearchResult(output, notes);
    }

    private static void addNote(ArrayNode notes, String text) {
        if (!text.isEmpty()) notes.addObject().put("type", "input_text").put("text", text);
    }

    private static ObjectNode nativeItem(ArrayNode nodes, String type, String id) {
        return nodes.objectNode().put("type", type).put("execution", "client").put("call_id", id)
                .put("status", "completed");
    }
}
