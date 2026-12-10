package com.api2api.infr.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.StringJoiner;

/** A completed Claude-hosted operation is history. Only its public result can travel between providers. */
final class ClaudeHostedToolHistory {
    private ClaudeHostedToolHistory() {}

    static String describe(JsonNode block) {
        String type = block.path("type").asText();
        boolean call = type.endsWith("_use");
        String id = block.path(call ? "id" : "tool_use_id").asText();
        if (ResponsesProgrammaticToolBridge.isSyntheticProgramToolId(id)) return "";

        StringJoiner lines = new StringJoiner("\n");
        lines.add("[" + type + (id.isEmpty() ? "" : " " + id) + "]");
        if (call) {
            appendFields(lines, block, List.of("server_name", "name"));
            appendFields(lines, block.path("input"), List.of("query", "url"));
        } else {
            if (block.path("is_error").asBoolean()) lines.add("[Tool execution failed]");
            appendResult(lines, block.path("content"));
        }
        return lines.toString();
    }

    private static void appendResult(StringJoiner lines, JsonNode result) {
        if (result.isArray()) {
            result.forEach(part -> appendResult(lines, part));
        } else if (result.isTextual()) {
            lines.add(result.textValue());
        } else if (result.isObject()) {
            appendFields(lines, result, List.of("title", "url", "text", "stdout", "stderr", "return_code", "error_code"));
            if ("tool_search_tool_search_result".equals(result.path("type").asText())) {
                for (JsonNode reference : result.path("tool_references")) {
                    if ("tool_reference".equals(reference.path("type").asText())) {
                        lines.add("tool_reference: " + ClaudeDeferredToolBridge.referenceName(reference));
                    }
                }
            }
            if ("document".equals(result.path("type").asText()) && "text".equals(result.at("/source/type").asText())) {
                appendResult(lines, result.at("/source/data"));
            }
            appendResult(lines, result.path("content"));
        }
    }

    private static void appendFields(StringJoiner lines, JsonNode source, List<String> fields) {
        for (String field : fields) {
            JsonNode value = source.path(field);
            if (value.isTextual() || value.isNumber()) lines.add(field + ": " + value.asText());
        }
    }
}
