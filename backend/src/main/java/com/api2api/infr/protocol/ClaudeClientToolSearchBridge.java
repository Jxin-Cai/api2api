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
        if (id.isBlank() || !arguments.isObject()) {
            throw new ProtocolConversionException("RESPONSES_CLAUDE_INVALID_CLIENT_TOOL_SEARCH_CALL");
        }
        return ((ObjectNode) item).objectNode().put("type", "function_call").put("name", NAME)
                .put("call_id", id).put("arguments", arguments.toString());
    }

    static boolean apply(ArrayNode tools, ArrayNode input, JsonNode source, JsonNode messages,
                         Map<String, JsonNode> functions) {
        JsonNode search = functions.get(NAME);
        if (search == null || search.path("defer_loading").asBoolean() || search.path("strict").asBoolean()
                || !search.at("/parameters/properties/query").isObject()) {
            return false;
        }
        if ("tool".equals(source.path("tool_choice").path("type").asText())) {
            return false; // Named choices still need the selected top-level function.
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
        if (hostedSearch == null && history.revealed().isEmpty()) {
            return false;
        }
        // Keep a previously used function callable even after context editing cleared the discovery.
        ClaudeDeferredToolBridge.activateReferencedTools(tools, source.path("messages"), source.path("tool_choice"));
        for (int i = tools.size() - 1; i >= 0; i--) {
            JsonNode tool = tools.get(i);
            boolean loadedBySearch = "function".equals(tool.path("type").asText())
                    && history.revealed().contains(tool.path("name").asText());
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

    private record SearchHistory(Map<String, JsonNode> calls, Map<String, ObjectNode> outputs, Set<String> revealed) {

        static SearchHistory from(JsonNode messages, Map<String, JsonNode> functions, ArrayNode tools) {
            Map<String, JsonNode> calls = new HashMap<>();
            Map<String, ObjectNode> outputs = new HashMap<>();
            Set<String> revealed = new HashSet<>();
            if (messages == null) {
                return new SearchHistory(calls, outputs, revealed);
            }
            for (JsonNode message : messages) {
                for (JsonNode block : message.path("content")) {
                    String type = block.path("type").asText();
                    if ("tool_use".equals(type) && NAME.equals(block.path("name").asText())
                            && !block.hasNonNull("toolset_name") && block.path("input").isObject()
                            && "direct".equals(block.path("caller").path("type").asText("direct"))) {
                        calls.put(block.path("id").asText(), block.get("input"));
                    } else if ("tool_result".equals(type) && calls.containsKey(block.path("tool_use_id").asText())) {
                        String id = block.path("tool_use_id").asText();
                        ObjectNode output = searchOutput(tools, id, block, functions);
                        if (output != null) {
                            outputs.put(id, output);
                            output.path("tools").forEach(tool -> revealed.add(tool.path("name").asText()));
                        }
                    }
                }
            }
            return new SearchHistory(calls, outputs, revealed);
        }

        void replay(ArrayNode input) {
            for (int i = 0; i < input.size(); i++) {
                JsonNode item = input.get(i);
                String id = item.path("call_id").asText();
                ObjectNode output = outputs.get(id);
                if (output == null) {
                    continue;
                }
                if ("function_call".equals(item.path("type").asText()) && NAME.equals(item.path("name").asText())) {
                    ObjectNode call = nativeItem(input, "tool_search_call", id);
                    call.set("arguments", calls.get(id));
                    input.set(i, call);
                } else if ("function_call_output".equals(item.path("type").asText())) {
                    input.set(i, output);
                }
            }
        }
    }

    private static ObjectNode searchOutput(ArrayNode tools, String id, JsonNode result, Map<String, JsonNode> functions) {
        JsonNode content = result.path("content");
        if (result.path("is_error").asBoolean() || !content.isArray() || result.hasNonNull("cache_control")) {
            return null;
        }
        ObjectNode output = nativeItem(tools, "tool_search_output", id);
        ArrayNode definitions = output.putArray("tools");
        Set<String> names = new HashSet<>();
        for (JsonNode part : content) {
            String name = ClaudeDeferredToolBridge.referenceName(part);
            JsonNode definition = functions.get(name);
            if (!"tool_reference".equals(part.path("type").asText()) || definition == null
                    || NAME.equals(name) || part.hasNonNull("cache_control")) {
                // A native search output can only carry definitions. Keep the whole function
                // call/result pair to preserve other content and unresolvable references.
                return null;
            }
            if (names.add(name)) {
                definitions.add(definition.deepCopy());
            }
        }
        return output;
    }

    private static ObjectNode nativeItem(ArrayNode nodes, String type, String id) {
        return nodes.objectNode().put("type", type).put("execution", "client").put("call_id", id)
                .put("status", "completed");
    }
}
