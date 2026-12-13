package com.api2api.infr.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Parses JSON SSE frames independently of the transport's chunk and line boundaries. */
final class JsonSseReader {
    private final BufferedReader lines;
    private final ObjectMapper mapper;

    JsonSseReader(InputStream input, ObjectMapper mapper) {
        this.lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        this.mapper = mapper;
    }

    JsonNode next() throws IOException {
        return next(Set.of());
    }

    // Native relays only inspect terminal events. Ignore named deltas (including large
    // image chunks) without materializing a second JSON tree. Unnamed frames carry type in data.
    JsonNode next(Set<String> observedEvents) throws IOException {
        String event = "";
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = lines.readLine()) != null) {
            if (line.isEmpty()) {
                if (!data.isEmpty()) break;
                event = "";
            } else if (line.startsWith("event:")) {
                event = line.substring(6).strip();
            } else if (line.startsWith("data:")) {
                if (!observedEvents.isEmpty() && event.startsWith("response.") && !observedEvents.contains(event)) {
                    continue;
                }
                if (!data.isEmpty()) data.append('\n');
                data.append(line, line.startsWith("data: ") ? 6 : 5, line.length());
            }
        }
        if (data.isEmpty()) return null;
        String raw = data.toString().strip();
        if (raw.isEmpty() || "[DONE]".equals(raw)) return mapper.createObjectNode();
        JsonNode frame = mapper.readTree(raw);
        if (frame instanceof ObjectNode object && !event.isEmpty() && !frame.hasNonNull("type")) {
            object.put("type", event);
        }
        return frame;
    }
}
