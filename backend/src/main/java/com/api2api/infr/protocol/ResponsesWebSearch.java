package com.api2api.infr.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/** Shared JSON and SSE mapping. Only expose public URLs, never provider-private search state. */
final class ResponsesWebSearch {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private ResponsesWebSearch() {}

    static List<ObjectNode> blocks(JsonNode item) {
        if (!"completed".equals(item.path("status").asText())) return List.of();
        String id = "srvtoolu_" + item.path("id").asText("");
        JsonNode action = item.path("action");
        ObjectNode use = JSON.objectNode().put("type", "server_tool_use").put("id", id).put("name", "web_search");
        use.putObject("input").put("query", action.path("query").asText(""));
        ObjectNode result = JSON.objectNode().put("type", "web_search_tool_result").put("tool_use_id", id);
        ArrayNode pages = result.putArray("content");
        if (action.path("sources").isArray()) {
            for (JsonNode page : action.path("sources")) addPage(pages, page);
        } else if ("open_page".equals(action.path("type").asText())) {
            addPage(pages, action);
        }
        return List.of(use, result);
    }

    private static void addPage(ArrayNode pages, JsonNode page) {
        String url = page.path("url").textValue();
        if (url != null && !url.isBlank()) pages.addObject().put("type", "web_search_result").put("url", url).put("title", url);
    }

    static ObjectNode call(String id, String query, JsonNode results) {
        ObjectNode item = JSON.objectNode().put("type", "web_search_call").put("id", id);
        item.put("status", results.isArray() ? "completed" : "failed");
        ObjectNode action = item.putObject("action").put("type", "search").put("query", query);
        if (results.isArray() && !results.isEmpty()) {
            ArrayNode sources = action.putArray("sources");
            for (JsonNode result : results) {
                String url = result.path("url").textValue();
                if (url != null && !url.isBlank()) sources.addObject().put("type", "url").put("url", url);
            }
        }
        return item;
    }

    static JsonNode results(JsonNode blocks, String id) {
        for (JsonNode result : blocks) {
            if ("web_search_tool_result".equals(result.path("type").asText()) && !id.isBlank()
                    && id.equals(result.path("tool_use_id").asText())) return result.path("content");
        }
        return JSON.missingNode();
    }
}
