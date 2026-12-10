package com.api2api.infr.protocol;

import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves this request's tool inventory before publishing still-active additions in history. */
final class ClaudeToolChanges {
    private final ObjectNode source;
    private final Map<String, JsonNode> catalog = new HashMap<>();
    private final Map<String, JsonNode> updates = new LinkedHashMap<>();
    private final Map<String, JsonNode> additions = new HashMap<>();
    private final Set<String> servers = new HashSet<>();

    ClaudeToolChanges(ObjectNode source, JsonNode messages) {
        this.source = source;
        for (JsonNode tool : source.path("tools")) {
            catalog.put(key(tool), tool);
        }
        source.path("mcp_servers").forEach(server -> servers.add(server.path("name").asText()));
        if (source.path("system").isArray()) source.path("system").forEach(this::apply);
        if (messages != null) {
            for (JsonNode message : messages) {
                for (JsonNode block : message.path("content")) {
                    switch (block.path("type").asText()) {
                        case "compaction" -> block.path("tool_changes").forEach(this::apply);
                        case "mid_conv_system" -> block.path("content").forEach(this::apply);
                        default -> apply(block);
                    }
                }
            }
        }
    }

    private void apply(JsonNode block) {
        String type = block.path("type").asText();
        boolean add = "tool_addition".equals(type) || "tool_reference".equals(type);
        if (!add && !"tool_removal".equals(type)) {
            return;
        }
        JsonNode spec = "tool_reference".equals(block.path("type").asText()) ? block : block.path("tool");
        String name;
        switch (spec.path("type").asText(spec.has("definition") ? "tool_definition" : "")) {
            case "tool_reference" -> name = ClaudeDeferredToolBridge.referenceName(spec);
            case "tool_definition" -> {
                JsonNode definition = spec.path("definition");
                name = key(definition);
                boolean missingSchema = "custom".equals(definition.path("type").asText("custom"))
                        && !definition.path("input_schema").isObject();
                if (!add || !definition.isObject() || name.isBlank() || missingSchema) {
                    throw new ProtocolConversionException("CLAUDE_RESPONSES_INVALID_TOOL_DEFINITION");
                }
                catalog.put(name, definition);
            }
            case "mcp_toolset_reference", "mcp_tool_reference" -> {
                String server = spec.path("server_name").asText();
                if (server.isBlank() || !servers.contains(server)) {
                    throw new ProtocolConversionException("CLAUDE_RESPONSES_TOOL_CHANGE_UNKNOWN_MCP_SERVER");
                }
                name = serverKey(server);
                JsonNode original = catalog.computeIfAbsent(name, ignored -> source.objectNode()
                        .put("type", "mcp_toolset").put("mcp_server_name", server));
                if ("mcp_tool_reference".equals(spec.path("type").asText())) {
                    applyMcpMember(server, spec.path("name").asText(), original, add);
                    return;
                }
            }
            default -> throw new ProtocolConversionException("CLAUDE_RESPONSES_INVALID_TOOL_CHANGE_SPEC");
        }
        if (name.isBlank()) {
            throw new ProtocolConversionException("CLAUDE_RESPONSES_TOOL_CHANGE_NAME_REQUIRED");
        }
        JsonNode definition = catalog.get(name);
        if (add) {
            if (definition == null) return; // A stale named reference supplies no schema.
            if (!definition.equals(updates.get(name))) additions.put(name, block);
            updates.put(name, definition);
        } else {
            additions.remove(name);
            updates.put(name, null);
        }
    }

    private void applyMcpMember(String server, String member, JsonNode original, boolean add) {
        if (member.isBlank()) {
            throw new ProtocolConversionException("CLAUDE_RESPONSES_TOOL_CHANGE_MCP_NAME_REQUIRED");
        }
        String key = serverKey(server);
        JsonNode current = updates.getOrDefault(key, original);
        if (current == null && !add) return;
        ObjectNode config = current == null ? source.objectNode().put("type", "mcp_toolset")
                .put("mcp_server_name", server) : current.deepCopy();
        if (current == null) config.putObject("default_config").put("enabled", false);
        config.withObjectProperty("configs").withObjectProperty(member).put("enabled", add);
        updates.put(key, config);
    }

    boolean hasChanges() {
        return !updates.isEmpty();
    }

    private static String serverKey(String server) {
        return "mcp:" + server;
    }

    private static String key(JsonNode definition) {
        return "mcp_toolset".equals(definition.path("type").asText()) && definition.hasNonNull("mcp_server_name")
                ? serverKey(definition.path("mcp_server_name").asText()) : definition.path("name").asText();
    }

    ObjectNode effectiveRequest() {
        if (updates.isEmpty()) return source;
        ObjectNode result = source.objectNode().setAll(source);
        ArrayNode tools = result.putArray("tools");
        for (JsonNode tool : source.path("tools")) {
            if (!updates.containsKey(key(tool))) tools.add(tool);
        }
        for (JsonNode active : updates.values()) {
            if (active != null) {
                ObjectNode definition = active.deepCopy();
                definition.remove("defer_loading");
                tools.add(definition);
            }
        }
        if (source.path("mcp_servers").isArray()) {
            ArrayNode remaining = result.putArray("mcp_servers");
            for (JsonNode server : source.path("mcp_servers")) {
                String key = serverKey(server.path("name").asText());
                if (!updates.containsKey(key) || updates.get(key) != null) remaining.add(server);
            }
        }
        return result;
    }

    void appendAddition(JsonNode block, Map<String, JsonNode> functions, ArrayNode input) {
        JsonNode spec = "tool_reference".equals(block.path("type").asText()) ? block : block.path("tool");
        String name = "tool_reference".equals(spec.path("type").asText())
                ? ClaudeDeferredToolBridge.referenceName(spec) : key(spec.path("definition"));
        JsonNode function = functions.get(name);
        if (function == null || additions.get(name) != block || "ToolSearch".equals(name)
                || name.equals(source.path("tool_choice").path("name").asText())
                || !GptModelVersion.isAtLeast(source.path("model").asText(), GptModelVersion.GPT_5_4)) {
            return;
        }
        JsonNode previous = input.path(input.size() - 1);
        if ("additional_tools".equals(previous.path("type").asText()) && previous.path("tools") instanceof ArrayNode group) {
            group.add(function);
        } else {
            ObjectNode item = input.addObject().put("type", "additional_tools").put("role", "developer");
            item.putArray("tools").add(function);
        }
    }

    void finishReplay(ArrayNode input, ArrayNode tools, Map<String, JsonNode> functions) {
        if (!hasChanges()) return;
        Set<String> replayed = new HashSet<>();
        for (Iterator<JsonNode> items = input.iterator(); items.hasNext();) {
            JsonNode item = items.next();
            String type = item.path("type").asText();
            if (!"additional_tools".equals(type) && !"tool_search_output".equals(type)) continue;
            if (!(item.path("tools") instanceof ArrayNode definitions)) continue;
            for (Iterator<JsonNode> it = definitions.iterator(); it.hasNext();) {
                JsonNode tool = it.next();
                String name = tool.path("name").asText();
                if (!"function".equals(tool.path("type").asText()) || !updates.containsKey(name)) continue;
                // An opaque replay can contain an earlier version of a now replaced or withdrawn tool.
                if (functions.get(name) != tool) {
                    it.remove();
                } else if ("additional_tools".equals(type)) {
                    replayed.add(name);
                }
            }
            if ("additional_tools".equals(type) && definitions.isEmpty()) items.remove();
        }
        if (replayed.isEmpty()) return;
        orderAdditionsAfterResults(input);
        // Compaction can erase earlier additions. Keep their root definition unless it survived in input.
        for (Iterator<JsonNode> it = tools.iterator(); it.hasNext();) {
            JsonNode tool = it.next();
            if ("function".equals(tool.path("type").asText()) && replayed.contains(tool.path("name").asText())) {
                it.remove();
            }
        }
    }

    private static void orderAdditionsAfterResults(ArrayNode input) {
        // Keep call/output pairs contiguous when a system announcement arrives during a tool call.
        Set<String> pendingCalls = new HashSet<>();
        List<JsonNode> waiting = new ArrayList<>();
        ArrayNode ordered = input.arrayNode();
        for (JsonNode item : input) {
            String type = item.path("type").asText();
            if (ResponsesToolCallBridge.isToolCall(type)) {
                pendingCalls.add(item.path("call_id").asText());
            } else if ("function_call_output".equals(type) || "custom_tool_call_output".equals(type)) {
                pendingCalls.remove(item.path("call_id").asText());
            } else if ("additional_tools".equals(type) && !pendingCalls.isEmpty()) {
                waiting.add(item);
                continue;
            }
            ordered.add(item);
            if (pendingCalls.isEmpty() && !waiting.isEmpty()) {
                ordered.addAll(waiting);
                waiting.clear();
            }
        }
        ordered.addAll(waiting);
        input.removeAll().addAll(ordered);
    }
}
