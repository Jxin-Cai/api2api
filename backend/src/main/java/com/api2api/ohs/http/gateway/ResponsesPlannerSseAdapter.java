package com.api2api.ohs.http.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.MediaType;

/** Relay ordinary output immediately. Only the bridge's own calls wait for a complete plan. */
final class ResponsesPlannerSseAdapter extends BridgeSseOutputStream {
    private final ResponsesImageRequest request;
    private final ResponsesImageResponseWriter writer;
    private final Set<Integer> imageIndexes = new HashSet<>();
    private final Set<String> imageIds = new HashSet<>();
    private final Set<Integer> relayed = new HashSet<>();
    private final Map<Integer, JsonNode> doneItems = new TreeMap<>();
    private final Runnable onFirstToken;
    private boolean observed;
    private boolean started;
    private ObjectNode terminal;

    ResponsesPlannerSseAdapter(ObjectMapper mapper, ResponsesImageRequest request, ResponsesImageResponseWriter writer,
            Runnable onFirstToken) {
        super(mapper);
        this.request = request;
        this.writer = writer;
        this.onFirstToken = onFirstToken;
    }

    @Override
    void accept(String type, ObjectNode event) throws IOException {
        if (terminal != null) return;
        JsonNode response = event.path("response");
        if (!started) {
            writer.startPlanner(response);
            started = true;
        }
        if (event.hasNonNull("error") || response.hasNonNull("error") || "failed".equals(response.path("status").asText())) {
            type = "response.failed";
        }
        switch (type) {
            case "response.created", "response.in_progress", "response.queued" -> { return; }
            case "response.failed", "response.error", "error" -> {
                JsonNode error = response.hasNonNull("error") ? response.get("error") : event.path("error");
                if (!error.isObject() && event.hasNonNull("message")) error = event;
                if (!error.isObject()) throw ResponsesImageBridgeFailure.invalidUpstream("Responses stream failed");
                ObjectNode body = mapper.createObjectNode().set("error", error);
                throw new ResponsesImageBridgeFailure(GatewayRawResponse.of(body.toString(), 502, MediaType.APPLICATION_JSON));
            }
            case "response.completed", "response.done", "response.incomplete" -> {
                if (!(response instanceof ObjectNode result)) {
                    throw ResponsesImageBridgeFailure.invalidUpstream("Missing terminal Responses payload");
                }
                terminal = result;
                if ("response.incomplete".equals(type)) terminal.put("status", "incomplete");
                return;
            }
            default -> relay(type, event);
        }
    }

    private void relay(String type, ObjectNode event) throws IOException {
        int index = event.path("output_index").asInt(-1);
        JsonNode item = event.path("item");
        String id = item.path("id").asText(event.path("item_id").asText());
        if ("response.output_item.done".equals(type) && index >= 0 && item.isObject()) {
            doneItems.put(index, item);
        }
        if (request.isImageCall(item) || type.startsWith("response.image_generation_call.")) {
            if (index >= 0) imageIndexes.add(index);
            if (!id.isBlank()) imageIds.add(id);
            return;
        }
        if (imageIndexes.contains(index) || imageIds.contains(id)) return;
        boolean hasOutput = StreamingMetricsOutputStream.hasOutput(type, event);
        if (!observed && hasOutput) {
            observed = true;
            onFirstToken.run();
        }
        if (index >= 0) relayed.add(index);
        else if (hasOutput) relayed.add(0);
        writer.event(type, event);
    }

    ObjectNode plan() throws IOException {
        finish();
        if (terminal == null) throw ResponsesImageBridgeFailure.invalidUpstream("Responses stream ended before completion");
        if (terminal.hasNonNull("output") && !terminal.path("output").isArray()) {
            throw ResponsesImageBridgeFailure.invalidUpstream("Invalid Responses output");
        }
        if (terminal.path("output").isEmpty()) {
            ArrayNode output = terminal.putArray("output");
            for (var entry : doneItems.entrySet()) {
                if (entry.getKey() != output.size()) {
                    throw ResponsesImageBridgeFailure.invalidUpstream("Missing Responses output item");
                }
                output.add(entry.getValue());
            }
        }
        return terminal;
    }

    boolean alreadyRelayed(int index) {
        return relayed.contains(index);
    }
}
