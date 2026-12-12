package com.api2api.ohs.http.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Observes client-facing SSE after conversion. Never buffers or rewrites the forwarded stream. */
final class StreamingMetricsOutputStream extends FilterOutputStream {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_LINE_BYTES = 64 * 1024;
    private static final Set<String> OUTPUT_DELTAS = Set.of(
            "response.output_text.delta", "response.reasoning_text.delta", "response.reasoning_summary_text.delta",
            "response.function_call_arguments.delta", "response.custom_tool_call_input.delta", "response.refusal.delta");
    private final Runnable onFirstToken;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private String event = "";
    private boolean oversized;
    private boolean observed;
    private boolean failed;

    StreamingMetricsOutputStream(OutputStream output, Runnable onFirstToken) {
        super(output);
        this.onFirstToken = onFirstToken;
    }

    @Override public void write(byte[] bytes, int off, int len) throws IOException {
        out.write(bytes, off, len);
        int start = off;
        int end = off + len;
        for (int i = off; i < end && !failed; i++) {
            if (bytes[i] == '\n') {
                append(bytes, start, i - start);
                endLine();
                start = i + 1;
            }
        }
        if (!failed && start < end) append(bytes, start, end - start);
    }

    private void append(byte[] bytes, int off, int len) {
        if (line.size() + len > MAX_LINE_BYTES) oversized = true;
        if (!oversized) line.write(bytes, off, len);
    }

    @Override public void write(int value) throws IOException {
        out.write(value);
        if (failed) return;
        if (value == '\n') endLine();
        else if (line.size() < MAX_LINE_BYTES) line.write(value);
        else oversized = true;
    }

    private void endLine() {
        if (!oversized) readLine(line.toString(StandardCharsets.UTF_8).stripTrailing());
        line.reset();
        oversized = false;
    }

    private void readLine(String text) {
        if (text.isEmpty()) {
            event = "";
        } else if (text.startsWith("event:")) {
            event = text.substring(6).trim();
            failed = isFailure(event);
        } else if (text.startsWith("data:")) {
            String data = text.substring(5).trim();
            if (!data.startsWith("{") || (observed && !data.contains("error") && !data.contains("response.failed"))) return;
            try {
                JsonNode node = JSON.readTree(data);
                String type = node.path("type").asText(event);
                failed = isFailure(type) || node.hasNonNull("error");
                if (!failed && !observed && hasOutput(type, node)) {
                    observed = true;
                    onFirstToken.run();
                }
            } catch (JsonProcessingException malformed) {
                // A malformed or non-JSON provider extension cannot supply a timing sample.
                return;
            }
        }
    }

    private static boolean isFailure(String type) {
        return "error".equals(type) || "response.failed".equals(type);
    }

    private static boolean hasOutput(String type, JsonNode node) {
        JsonNode delta = node.path("delta");
        if (OUTPUT_DELTAS.contains(type)) return present(delta);
        if ("content_block_delta".equals(type)) {
            return present(delta.path("text")) || present(delta.path("thinking")) || present(delta.path("partial_json"));
        }
        if ("content_block_start".equals(type)) {
            JsonNode block = node.path("content_block");
            return present(block.path("text")) || present(block.path("thinking"));
        }
        for (JsonNode choice : node.path("choices")) {
            JsonNode part = choice.path("delta");
            if (present(part.path("content")) || present(part.path("reasoning_content")) || present(part.path("reasoning"))
                    || present(part.path("refusal")) || present(part.path("function_call").path("arguments"))) return true;
            for (JsonNode call : part.path("tool_calls")) {
                if (present(call.path("function").path("arguments"))) return true;
            }
        }
        return false;
    }

    private static boolean present(JsonNode node) {
        return node.isTextual() && !node.textValue().isEmpty();
    }

    boolean failed() { return failed; }
}
