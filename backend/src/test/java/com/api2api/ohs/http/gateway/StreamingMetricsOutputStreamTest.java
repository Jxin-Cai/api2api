package com.api2api.ohs.http.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StreamingMetricsOutputStreamTest {
    private final ByteArrayOutputStream downstream = new ByteArrayOutputStream();
    private final AtomicInteger observations = new AtomicInteger();
    private final StreamingMetricsOutputStream stream = new StreamingMetricsOutputStream(downstream, observations::incrementAndGet);

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"response.output_text.delta\",\"delta\":\"你好\"}",
            "{\"type\":\"response.function_call_arguments.delta\",\"delta\":\"{}\"}",
            "{\"type\":\"content_block_delta\",\"delta\":{\"thinking\":\"开始\"}}",
            "{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"开始\"}}",
            "{\"choices\":[{\"delta\":{\"content\":\" Hello\"}}]}",
            "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"function\":{\"arguments\":\"{}\"}}]}}]}"
    })
    void test_marks_once_when_output_is_fragmented(String json) throws IOException {
        byte[] frame = ("data: " + json + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);

        for (byte value : frame) stream.write(value);
        stream.write(frame);

        assertThat(observations.get()).isOne();
    }

    @Test
    void test_ignores_metadata_when_no_token_is_generated() throws IOException {
        String frames = """
                : ping
                data: {"type":"response.created","response":{"text":{"format":"text"}}}
                data: {"choices":[{"delta":{"role":"assistant","content":""}}]}
                data: {"type":"message_start","message":{"content":[]}}
                data: {"type":"content_block_start","content_block":{"text":""}}
                data: {"type":"response.completed","response":{"usage":{"output_tokens":99}}}
                data: [DONE]
                """;

        stream.write(frames.getBytes(StandardCharsets.UTF_8));

        assertThat(observations.get()).isZero();
    }

    @Test
    void test_detects_failure_when_error_follows_output() throws IOException {
        String frames = """
                data: {"type":"response.output_text.delta","delta":"hi"}
                data: {"type":"response.failed"}
                """;

        stream.write(frames.getBytes(StandardCharsets.UTF_8));

        assertThat(stream.failed()).isTrue();
    }

    @Test
    void test_preserves_bytes_when_malformed_or_oversized() throws IOException {
        byte[] frames = ("data: {broken\n\ndata: " + "x".repeat(70000) + "\n\n").getBytes(StandardCharsets.UTF_8);

        stream.write(frames);

        assertThat(downstream.toByteArray()).isEqualTo(frames);
    }
}
