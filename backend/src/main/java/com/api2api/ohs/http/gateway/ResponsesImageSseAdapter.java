package com.api2api.ohs.http.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import org.springframework.http.MediaType;

/** Consumes Images SSE while the shared passthrough service extracts its original usage. */
final class ResponsesImageSseAdapter extends BridgeSseOutputStream {
    private final ResponsesImageResponseWriter writer;
    private final ResponsesImagePayloadMapper.ImageRequest request;
    private final int index;
    private JsonNode completed;

    ResponsesImageSseAdapter(ObjectMapper mapper, ResponsesImageResponseWriter writer,
            ResponsesImagePayloadMapper.ImageRequest request, int index) {
        super(mapper);
        this.writer = writer;
        this.request = request;
        this.index = index;
    }

    @Override
    void accept(String type, ObjectNode event) throws IOException {
        if ("error".equals(type) || event.hasNonNull("error")) {
            JsonNode error = event.hasNonNull("error") ? event.get("error") : event;
            var body = mapper.createObjectNode().set("error", error);
            throw new ResponsesImageBridgeFailure(GatewayRawResponse.of(body.toString(), 502, MediaType.APPLICATION_JSON));
        }
        if (type.endsWith(".partial_image")) writer.partialImage(index, event);
        else if ("image_generation.completed".equals(type) || "image_edit.completed".equals(type)) {
            if (completed != null) throw ResponsesImageBridgeFailure.invalidUpstream("Duplicate Images completion event");
            completed = event;
        }
    }

    @Override
    void finish() throws IOException {
        super.finish();
        if (completed == null) throw ResponsesImageBridgeFailure.invalidUpstream("Images stream ended before completion");
        if (completed.path("b64_json").asText().isBlank()) throw ResponsesImageBridgeFailure.invalidUpstream("Images upstream returned no base64 image");
        for (String field : java.util.List.of("input_tokens", "output_tokens")) {
            JsonNode tokens = completed.path("usage").path(field);
            if (!tokens.isMissingNode() && (!tokens.isIntegralNumber() || !tokens.canConvertToLong() || tokens.asLong() < 0)) {
                throw ResponsesImageBridgeFailure.invalidUpstream("Invalid Images usage token count");
            }
        }
    }

    void publish() throws IOException {
        writer.finishImage(index, completed, request);
        writer.addUsage(completed.path("usage"), true);
    }

    JsonNode completed() { return completed; }
}
