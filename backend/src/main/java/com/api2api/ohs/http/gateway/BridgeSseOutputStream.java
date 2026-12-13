package com.api2api.ohs.http.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Frames SSE from either a passthrough provider or a protocol converter, one event at a time. */
abstract class BridgeSseOutputStream extends OutputStream {
    private static final int MAX_EVENT_BYTES = 100 * 1024 * 1024;
    protected final ObjectMapper mapper;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final StringBuilder data = new StringBuilder();
    private String eventName = "";

    BridgeSseOutputStream(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void write(int value) throws IOException {
        if (value == '\n') consumeLine();
        else {
            if (line.size() >= MAX_EVENT_BYTES) throw ResponsesImageBridgeFailure.invalidUpstream("SSE event exceeds size limit");
            line.write(value);
        }
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        int start = offset;
        for (int i = offset; i < offset + length; i++) {
            if (bytes[i] == '\n') {
                append(bytes, start, i - start);
                consumeLine();
                start = i + 1;
            }
        }
        append(bytes, start, offset + length - start);
    }

    private void append(byte[] bytes, int offset, int length) {
        if ((long) line.size() + length > MAX_EVENT_BYTES) throw ResponsesImageBridgeFailure.invalidUpstream("SSE event exceeds size limit");
        line.write(bytes, offset, length);
    }

    private void consumeLine() throws IOException {
        String value = line.toString(StandardCharsets.UTF_8);
        line.reset();
        if (value.endsWith("\r")) value = value.substring(0, value.length() - 1);
        if (value.isEmpty()) dispatch();
        else if (value.startsWith("event:")) eventName = value.substring(6).strip();
        else if (value.startsWith("data:")) {
            if ((long) data.length() + value.length() > MAX_EVENT_BYTES) {
                throw ResponsesImageBridgeFailure.invalidUpstream("SSE event exceeds size limit");
            }
            if (!data.isEmpty()) data.append('\n');
            data.append(value.substring(5).stripLeading());
        }
    }

    private void dispatch() throws IOException {
        if (data.isEmpty()) { eventName = ""; return; }
        String payload = data.toString();
        data.setLength(0);
        String namedType = eventName;
        eventName = "";
        if ("[DONE]".equals(payload)) return;
        JsonNode event;
        try { event = mapper.readTree(payload); }
        catch (JsonProcessingException exception) { throw ResponsesImageBridgeFailure.invalidUpstream("Invalid SSE JSON"); }
        if (!(event instanceof ObjectNode object)) throw ResponsesImageBridgeFailure.invalidUpstream("Invalid SSE event");
        String type = event.path("type").asText(namedType);
        accept(type, object);
    }

    abstract void accept(String type, ObjectNode event) throws IOException;

    void finish() throws IOException {
        if (line.size() > 0) consumeLine();
        dispatch();
    }
}
