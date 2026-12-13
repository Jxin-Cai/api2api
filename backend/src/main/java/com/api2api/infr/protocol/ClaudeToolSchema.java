package com.api2api.infr.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Claude only accepts an object at the root. Leave nested property constraints intact. */
final class ClaudeToolSchema {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private ClaudeToolSchema() {}

    static ObjectNode normalize(JsonNode parameters) {
        ObjectNode root = parameters instanceof ObjectNode object ? object.deepCopy() : JSON.objectNode();
        if (root.hasNonNull("type") && !"object".equals(root.path("type").asText())) root.removeAll();
        root.put("type", "object");
        if (!root.path("properties").isObject()) root.putObject("properties");
        flatten(root);
        return root;
    }

    private static void flatten(ObjectNode root) {
        Set<String> common = null;
        Set<String> mandatory = new LinkedHashSet<>();
        for (String keyword : List.of("oneOf", "anyOf", "allOf")) {
            JsonNode branches = root.remove(keyword);
            if (branches == null || !branches.isArray()) continue;
            for (JsonNode branch : branches) {
                Set<String> fields = Set.of();
                if (branch instanceof ObjectNode object && "object".equals(object.path("type").asText("object"))) {
                    flatten(object);
                    merge(root, object.path("properties"));
                    fields = required(object);
                }
                if ("allOf".equals(keyword)) mandatory.addAll(fields);
                else if (common == null) common = new LinkedHashSet<>(fields);
                else common.retainAll(fields);
            }
        }
        if (common == null && mandatory.isEmpty()) return;
        Set<String> required = new LinkedHashSet<>();
        if (common != null) required.addAll(common);
        required.addAll(mandatory);
        required.addAll(required(root));
        if (!required.isEmpty()) required.forEach(root.putArray("required")::add);
    }

    private static Set<String> required(JsonNode branch) {
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode field : branch.path("required")) if (field.isTextual()) names.add(field.textValue());
        return names;
    }

    private static void merge(ObjectNode root, JsonNode fields) {
        if (!fields.isObject()) return;
        ObjectNode properties = root.path("properties") instanceof ObjectNode object ? object : root.putObject("properties");
        fields.fields().forEachRemaining(entry -> {
            JsonNode existing = properties.get(entry.getKey());
            if (existing == null) properties.set(entry.getKey(), entry.getValue());
            else if (!existing.equals(entry.getValue())) {
                properties.putObject(entry.getKey()).putArray("anyOf").add(existing).add(entry.getValue());
            }
        });
    }
}
