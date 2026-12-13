package com.api2api.infr.protocol;

import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.api2api.domain.protocol.model.ToolIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;

/** Downgrades Responses namespaces to Claude's flat tool inventory. */
final class ResponsesToolInventory {
    private ResponsesToolInventory() {}

    static Map<String, ToolIdentity> index(JsonNode source) {
        Map<String, ToolIdentity> identities = new HashMap<>();
        for (JsonNode tool : source.path("tools")) {
            if (isNamespace(tool)) {
                String namespace = tool.path("name").asText("").strip();
                if (namespace.isEmpty()) throw new ProtocolConversionException("RESPONSES_CLAUDE_NAMESPACE_NAME_REQUIRED");
                for (JsonNode child : children(tool)) register(identities, namespace, child);
            } else {
                register(identities, "", tool);
            }
        }
        identities.values().removeIf(tool -> tool.namespace().isEmpty() && !tool.custom());
        return Map.copyOf(identities);
    }

    private static void register(Map<String, ToolIdentity> identities, String namespace, JsonNode tool) {
        String name = tool.path("name").asText("").strip();
        if (name.isEmpty()) return;
        ToolIdentity identity = new ToolIdentity(namespace, name, "custom".equals(tool.path("type").asText()));
        ToolIdentity previous = identities.putIfAbsent(flat(namespace, name), identity);
        if (previous != null && !previous.equals(identity)) {
            throw new ProtocolConversionException("RESPONSES_CLAUDE_AMBIGUOUS_TOOL_NAME");
        }
    }

    static JsonNode flatten(JsonNode source) {
        if (source.path("tools").isEmpty()) return source;
        Map<String, ToolIdentity> identities = index(source);
        if (identities.values().stream().noneMatch(tool -> !tool.namespace().isEmpty())) return source;
        ObjectNode request = source.deepCopy();
        ArrayNode tools = request.putArray("tools");
        var seenNames = new HashSet<String>();
        for (JsonNode tool : source.path("tools")) {
            if (!isNamespace(tool)) {
                tools.add(tool);
                continue;
            }
            for (JsonNode child : children(tool)) {
                if (!(child instanceof ObjectNode object)) throw new ProtocolConversionException("RESPONSES_CLAUDE_INVALID_NAMESPACE_TOOL");
                String name = child.path("name").asText("").strip();
                if (name.isEmpty()) throw new ProtocolConversionException("RESPONSES_CLAUDE_TOOL_NAME_REQUIRED");
                String qualified = flat(tool.path("name").asText().strip(), name);
                if (seenNames.add(qualified)) tools.add(object.deepCopy().put("name", qualified));
            }
        }
        for (JsonNode item : request.path("input")) {
            if (ResponsesToolCallBridge.isToolCall(item.path("type").asText())) qualify(item, identities);
        }
        JsonNode choice = request.path("tool_choice");
        if (isNamespace(choice)) request.put("tool_choice", "auto");
        else qualify(choice, identities);
        return request;
    }

    private static void qualify(JsonNode item, Map<String, ToolIdentity> identities) {
        if (!(item instanceof ObjectNode object) || !item.hasNonNull("namespace")) return;
        String namespace = item.path("namespace").asText();
        String name = item.path("name").asText();
        String key = flat(namespace, name);
        ToolIdentity declared = identities.get(key);
        if (declared != null && namespace.equals(declared.namespace()) && name.equals(declared.name())) {
            object.put("name", key).remove("namespace");
        }
    }

    private static boolean isNamespace(JsonNode tool) {
        return "namespace".equals(tool.path("type").asText());
    }

    private static JsonNode children(JsonNode tool) {
        return tool.path("tools").isEmpty() ? tool.path("children") : tool.path("tools");
    }

    private static String flat(String namespace, String name) {
        if (namespace.isEmpty()) return name;
        String full = namespace + "__" + name;
        byte[] bytes = full.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 64) return full;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            int end = 54;
            while ((bytes[end] & 0xc0) == 0x80) end--;
            return new String(bytes, 0, end, StandardCharsets.UTF_8) + "__" + HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
