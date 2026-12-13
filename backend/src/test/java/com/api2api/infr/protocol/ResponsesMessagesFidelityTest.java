package com.api2api.infr.protocol;

import static com.api2api.domain.channel.model.ProtocolType.CLAUDE_MESSAGES;
import static com.api2api.domain.channel.model.ProtocolType.OPENAI_RESPONSES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.api2api.application.gateway.GatewayStreamingConversionContext;
import com.api2api.domain.channel.model.ModelName;
import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.channel.model.ProviderChannelId;
import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.api2api.domain.protocol.model.ProtocolConversionRequest;
import com.api2api.domain.protocol.model.ProtocolConversionResult;
import com.api2api.domain.protocol.model.ProtocolConversionRouteContext;
import com.api2api.domain.protocol.model.ProtocolPayload;
import com.api2api.domain.protocol.model.ToolIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ResponsesMessagesFidelityTest {
    private static final String TOOLS = """
            [{"type":"namespace","name":"fs","tools":[{"type":"function","name":"read"}]},
             {"type":"custom","name":"patch"},{"type":"function","name":"plain__name"}]
            """;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolJsonSupport json = new ProtocolJsonSupport(mapper);
    private final ProtocolConverterConfiguration configuration = new ProtocolConverterConfiguration(new ProtocolConversionProperties());
    private final ProtocolConversionRequest requirement = ProtocolConversionRequest.of(false, true, false);

    @Test
    void test_qualifiesCallsAndChoice_when_namespaceDeclared() throws Exception {
        // Arrange
        String request = """
                {"model":"claude-sonnet-4-6","tools":%s,"input":[{"role":"user","content":"go"},
                  {"type":"function_call","name":"read","namespace":"fs","call_id":"fc_call_1","arguments":"{}"},
                  {"type":"function_call_output","call_id":"fc_call_1","output":"ok"}],
                 "tool_choice":{"type":"function","name":"read","namespace":"fs"}}
                """.formatted(TOOLS);
        // Act
        JsonNode mapped = mapper.readTree(request(request).body());
        // Assert
        assertThat(mapped.at("/tools/0/name").asText()).isEqualTo("fs__read");
        assertThat(mapped.at("/tool_choice/name").asText()).isEqualTo("fs__read");
        assertThat(mapped.at("/messages/1/content/0/name").asText()).isEqualTo("fs__read");
        assertThat(mapped.at("/messages/1/content/0/id").asText()).isEqualTo("call_1");
        assertThat(mapped.at("/messages/2/content/0/tool_use_id").asText()).isEqualTo("call_1");
    }

    @Test
    void test_restoresOnlyDeclaredToolNames_when_claudeReturnsTools() throws Exception {
        // Arrange
        var tools = toolContext();
        String response = """
                {"id":"msg_1","model":"claude","stop_reason":"tool_use","content":[
                  {"type":"tool_use","name":"fs__read","id":"toolu_1","input":{}},
                  {"type":"tool_use","name":"patch","id":"toolu_2","input":{"input":"  raw  "}},
                  {"type":"tool_use","name":"plain__name","id":"toolu_3","input":{}}]}
                """;
        // Act
        JsonNode output = claudeResponse(response, tools).path("output");
        // Assert
        assertThat(output.at("/0/namespace").asText()).isEqualTo("fs");
        assertThat(output.at("/0/name").asText()).isEqualTo("read");
        assertThat(output.at("/1/type").asText()).isEqualTo("custom_tool_call");
        assertThat(output.at("/1/input").asText()).isEqualTo("  raw  ");
        assertThat(output.get(1).has("arguments")).isFalse();
        assertThat(output.at("/2/name").asText()).isEqualTo("plain__name");
        assertThat(output.get(2).has("namespace")).isFalse();
    }

    @Test
    void test_rejectsAmbiguousName_when_plainToolShadowsNamespace() {
        // Arrange
        String tools = TOOLS.replace("plain__name", "fs__read");
        // Act / Assert
        assertThatThrownBy(() -> request("{\"input\":\"go\",\"tools\":" + tools + "}"))
                .isInstanceOf(ProtocolConversionException.class).hasMessage("RESPONSES_CLAUDE_AMBIGUOUS_TOOL_NAME");
    }

    @Test
    void test_limitsFlatNameAndRetainsIdentity_when_nameExceeds64Bytes() throws Exception {
        // Arrange
        String namespace = "long".repeat(20);
        String declaration = TOOLS.replace("\"fs\"", "\"" + namespace + "\"");
        // Act
        var result = request("{\"input\":\"go\",\"tools\":" + declaration + "}");
        // Assert
        String name = mapper.readTree(result.body()).at("/tools/0/name").asText();
        assertThat(name).hasSize(64).matches(".*__[0-9a-f]{8}");
        assertThat(result.tools().get(name)).isEqualTo(new ToolIdentity(namespace, "read", false));
    }

    @Test
    void test_mergesRequiredAndPreservesNestedConstraints_when_toolHasRootUnions() throws Exception {
        // Arrange
        String body = """
                {"input":"go","tools":[{"type":"function","name":"choose","parameters":{
                 "oneOf":[{"properties":{"a":{"type":"string"},"b":{"oneOf":[{},{}]}},"required":["a","b"]},
                          {"properties":{"a":{"type":"number"}},"required":["a"]}],
                 "allOf":[{"properties":{"c":{"type":"boolean"}},"required":["c"]}]}}]}
                """;
        // Act
        JsonNode schema = mapper.readTree(request(body).body()).at("/tools/0/input_schema");
        // Assert
        assertThat(schema.has("oneOf") || schema.has("allOf")).isFalse();
        assertThat(schema.at("/properties/a/anyOf").size()).isEqualTo(2);
        assertThat(schema.at("/properties/b/oneOf").size()).isEqualTo(2);
        assertThat(schema.path("required")).isEqualTo(mapper.readTree("[\"a\",\"c\"]"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void test_usesSeedOnlyAsFallback_when_streamingNamespacedTool(boolean sendDelta) throws Exception {
        // Arrange
        String wire = """
                event: content_block_start
                data: {"index":0,
                data: "content_block":{"type":"tool_use","id":"toolu_1","name":"fs__read","input":{"v":1}}}

                """;
        if (sendDelta) wire += """
                data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\\"v\\":2}"}}

                """;
        // Act
        var events = stream(CLAUDE_MESSAGES, wire + "event: message_stop\ndata: {}", toolContext());
        // Assert
        String expected = sendDelta ? "{\"v\":2}" : "{\"v\":1}";
        assertThat(events).filteredOn(e -> e.path("type").asText().equals("response.function_call_arguments.delta"))
                .extracting(e -> e.path("delta").asText()).containsExactly(expected);
        JsonNode call = terminal(events).at("/output/0");
        assertThat(call.path("namespace").asText()).isEqualTo("fs");
        assertThat(call.path("name").asText()).isEqualTo("read");
        assertThat(call.path("arguments").asText()).isEqualTo(expected);
    }

    @Test
    void test_emitsFreeformEvents_when_streamingCustomTool() throws Exception {
        // Arrange
        String wire = """
                data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"patch","input":{"input":" raw "}}}

                data: {"type":"message_stop"}
                """;
        // Act
        var events = stream(CLAUDE_MESSAGES, wire, toolContext());
        // Assert
        assertThat(events).extracting(e -> e.path("type").asText()).containsSubsequence(
                "response.custom_tool_call_input.delta", "response.custom_tool_call_input.done", "response.output_item.done")
                .doesNotContain("response.function_call_arguments.delta");
        assertThat(terminal(events).at("/output/0/input").asText()).isEqualTo(" raw ");
    }

    @Test
    void test_preservesWebSearchSources_when_streamRoundTrips() throws Exception {
        // Arrange
        String wire = """
                data: {"type":"response.completed","response":{"id":"resp_1","status":"completed","output":[{"type":"web_search_call","status":"completed","id":"ws_1","action":{"type":"search","query":"hello","sources":[{"url":"https://example.com","private":"secret"}]}}]}}
                """;
        // Act
        var messages = stream(OPENAI_RESPONSES, wire, Map.of());
        StringBuilder replay = new StringBuilder();
        messages.forEach(event -> replay.append("data: ").append(event).append("\n\n"));
        var events = stream(CLAUDE_MESSAGES, replay.toString(), Map.of());
        // Assert
        assertThat(replay.toString()).doesNotContain("secret");
        assertThat(events).extracting(e -> e.path("type").asText()).containsOnlyOnce("response.web_search_call.completed");
        JsonNode action = terminal(events).at("/output/0/action");
        assertThat(action.path("query").asText()).isEqualTo("hello");
        assertThat(action.at("/sources/0/url").asText()).isEqualTo("https://example.com");
    }

    @ParameterizedTest
    @CsvSource({"high,10240,11240", "xhigh,32768,33768", "low,0,8192"})
    void test_keepsRoomForThinking_when_responsesOmitsOutputLimit(String effort, int budget, int max) throws Exception {
        // Arrange
        String body = """
                {"model":"claude-sonnet-4-6","input":"go","reasoning":{"effort":"%s"}}
                """.formatted(effort);
        // Act
        JsonNode mapped = mapper.readTree(request(body).body());
        // Assert
        assertThat(mapped.at("/thinking/budget_tokens").asInt()).isEqualTo(budget);
        assertThat(mapped.path("max_tokens").asInt()).isEqualTo(max);
    }

    @ParameterizedTest
    @CsvSource({"anthropic/claude-sonnet-5.5,between_tools", "us.anthropic.claude-haiku-5-5,disabled"})
    void test_selectsModelSpecificMinimum_when_effortNone(String model, String mode) throws Exception {
        // Arrange
        String body = """
                {"model":"%s","input":"go","reasoning":{"effort":"none"}}
                """.formatted(model);
        // Act
        JsonNode mapped = mapper.readTree(request(body).body());
        // Assert
        assertThat(mapped.at("/thinking/type").asText()).isEqualTo(mode);
        assertThat(mapped.at("/output_config/effort").asText()).isEqualTo("low");
        assertThat(mapped.path("model").asText()).isEqualTo(model);
    }

    @Test
    void test_rejectsUnsupportedSampling_when_sonnet55() {
        // Arrange
        String body = """
                {"model":"claude-sonnet-5-5","input":"go","temperature":0.5}
                """;
        // Act / Assert
        assertThatThrownBy(() -> request(body)).hasMessage("RESPONSES_CLAUDE_SAMPLING_NOT_SUPPORTED");
    }

    @Test
    void test_matchesCacheAndBoundedReasoningUsage_when_jsonAndStreamReportSameUsage() throws Exception {
        // Arrange
        String usage = """
                {"input_tokens":10,"cache_read_input_tokens":5,"cache_creation":{"ephemeral_5m_input_tokens":3,"ephemeral_1h_input_tokens":2},"output_tokens":4,"output_tokens_details":{"thinking_tokens":9}}""";
        String body = "{\"id\":\"msg_1\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}],\"usage\":" + usage + "}";
        String wire = "data: {\"type\":\"message_start\",\"message\":" + body + "}\n\ndata: {\"type\":\"message_stop\"}";
        // Act
        JsonNode jsonUsage = claudeResponse(body, Map.of()).path("usage");
        JsonNode streamUsage = terminal(stream(CLAUDE_MESSAGES, wire, Map.of())).path("usage");
        // Assert
        for (JsonNode tokens : List.of(jsonUsage, streamUsage)) {
            assertThat(tokens.path("total_tokens").asLong()).isEqualTo(24);
            assertThat(tokens.at("/input_tokens_details/cached_tokens").asLong()).isEqualTo(5);
            assertThat(tokens.at("/input_tokens_details/cache_write_tokens").asLong()).isEqualTo(5);
            assertThat(tokens.at("/output_tokens_details/reasoning_tokens").asLong()).isEqualTo(4);
        }
    }

    @Test
    void test_retainsStopReason_when_functionArgumentsTruncated() throws Exception {
        // Arrange
        String body = """
                {"id":"resp_1","status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},
                "output":[{"type":"function_call","call_id":"call_1","name":"read","arguments":"{\\"key\\":"}]}
                """;
        // Act
        var mapped = configuration.openAIResponsesToClaudeMessagesResponse(json, new OpenAIResponsesUsageExtractor(), new SseEventTransformer())
                .convert(ProtocolPayload.of(OPENAI_RESPONSES, body, false), requirement);
        // Assert
        JsonNode message = mapper.readTree(mapped.body());
        assertThat(message.path("stop_reason").asText()).isEqualTo("max_tokens");
        assertThat(message.at("/content/0/input")).isEqualTo(mapper.createObjectNode());
    }

    @Test
    void test_acceptsOldAndNewEnvelopes_when_replayingSignedThinking() throws Exception {
        // Arrange
        JsonNode block = mapper.readTree("{\"type\":\"thinking\",\"thinking\":\"想法\",\"signature\":\"abc\"}");
        String old = "api2api-claude-thinking:v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(block));
        // Act
        String encoded = ClaudeThinkingStateBridge.encode(mapper, block).orElseThrow();
        // Assert
        assertThat(encoded).startsWith("anthropic-thinking-v1:");
        assertThat(ClaudeThinkingStateBridge.decode(mapper, old)).contains(block);
        assertThat(ClaudeThinkingStateBridge.decode(mapper, encoded)).contains(block);
    }

    private ProtocolConversionResult request(String body) {
        return configuration.openAIResponsesToClaudeMessagesRequest(json, new SseEventTransformer())
                .convert(ProtocolPayload.of(OPENAI_RESPONSES, body, false), requirement);
    }

    private Map<String, ToolIdentity> toolContext() {
        return request("{\"input\":\"go\",\"tools\":" + TOOLS + "}").tools();
    }

    private JsonNode claudeResponse(String body, Map<String, ToolIdentity> tools) throws Exception {
        var route = new ProtocolConversionRouteContext(1L, "claude", tools);
        var converter = configuration.claudeMessagesToOpenAIResponsesResponse(json, new ClaudeMessagesUsageExtractor(), new SseEventTransformer());
        return mapper.readTree(converter.convert(ProtocolPayload.of(CLAUDE_MESSAGES, body, false), requirement.forRoute(route)).body());
    }

    private List<JsonNode> stream(ProtocolType upstream, String wire, Map<String, ToolIdentity> tools) throws Exception {
        var context = new GatewayStreamingConversionContext(upstream, upstream == CLAUDE_MESSAGES ? OPENAI_RESPONSES : CLAUDE_MESSAGES,
                ModelName.of("client"), ProviderChannelId.of(1L), ModelName.of("upstream"), tools);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        new UnifiedStreamingConversionAdapter(mapper).transform(context, new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8)), output);
        List<JsonNode> events = new ArrayList<>();
        for (String line : output.toString(StandardCharsets.UTF_8).split("\n")) {
            if (line.startsWith("data: ")) events.add(mapper.readTree(line.substring(6)));
        }
        return events;
    }

    private JsonNode terminal(List<JsonNode> events) {
        return events.get(events.size() - 1).path("response");
    }
}
