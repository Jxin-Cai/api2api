package com.api2api.infr.protocol;

import com.api2api.application.gateway.GatewayPayloadModelMappingPort;
import com.api2api.domain.channel.model.ModelName;
import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Rewrites top-level model fields for gateway protocol payloads after route model mapping is selected.
 */
@Component
public class JsonGatewayPayloadModelMappingAdapter implements GatewayPayloadModelMappingPort {

    private final ObjectMapper objectMapper;

    public JsonGatewayPayloadModelMappingAdapter(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper must not be null");
    }

    @Override
    public String rewriteModel(ProtocolType protocol, String body, ModelName modelName) {
        Objects.requireNonNull(protocol, "Protocol type must not be null");
        Objects.requireNonNull(modelName, "Model name must not be null");
        if (body == null || body.isBlank()) {
            throw new ProtocolConversionException("MODEL_MAPPING_BODY_EMPTY");
        }
        // Bedrock InvokeModel selects the model exclusively through the URI path.
        if (protocol == ProtocolType.AWS_BEDROCK_CLAUDE_MESSAGES) {
            return body;
        }
        try {
            if (protocol == ProtocolType.OPENAI_RESPONSES) {
                return rewriteResponsesModel(body, modelName.value());
            }
            JsonNode root = objectMapper.readTree(body);
            if (!root.isObject()) {
                throw new ProtocolConversionException("MODEL_MAPPING_REQUIRES_JSON_OBJECT");
            }
            ObjectNode object = (ObjectNode) root;
            object.put("model", modelName.value());
            return objectMapper.writeValueAsString(object);
        } catch (IOException exception) {
            throw new ProtocolConversionException("MODEL_MAPPING_FAILED", exception);
        }
    }

    // Jackson's String parser reports UTF-16 offsets, so slicing preserves every unrelated token,
    // including decimal precision, escaped text, nested model fields and extension data.
    private String rewriteResponsesModel(String body, String model) throws IOException {
        String encoded = objectMapper.writeValueAsString(model);
        try (JsonParser parser = objectMapper.createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new ProtocolConversionException("MODEL_MAPPING_REQUIRES_JSON_OBJECT");
            }
            StringBuilder mapped = new StringBuilder(body.length());
            int copied = 0;
            boolean hasFields = false;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                hasFields = true;
                boolean replace = "model".equals(parser.currentName());
                parser.nextToken();
                int start = (int) parser.currentTokenLocation().getCharOffset();
                parser.skipChildren();
                if (replace) {
                    parser.finishToken();
                    mapped.append(body, copied, start).append(encoded);
                    copied = (int) parser.currentLocation().getCharOffset();
                }
            }
            if (copied == 0) {
                copied = (int) parser.currentTokenLocation().getCharOffset();
                mapped.append(body, 0, copied).append(hasFields ? "," : "").append("\"model\":").append(encoded);
            }
            return mapped.append(body, copied, body.length()).toString();
        }
    }
}
