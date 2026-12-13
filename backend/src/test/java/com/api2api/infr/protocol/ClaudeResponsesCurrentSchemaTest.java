package com.api2api.infr.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.api2api.domain.protocol.model.ProtocolConversionRequest;
import com.api2api.domain.protocol.model.ProtocolPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClaudeResponsesCurrentSchemaTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void test_usesOutputText_when_claudeAssistantHistoryIsConverted(boolean blockContent, boolean streaming) throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra").put("stream", streaming);
        ObjectNode message = request.withArray("messages").addObject().put("role", "assistant");
        if (blockContent) {
            message.putArray("content").addObject().put("type", "text").put("text", "previous answer");
        } else {
            message.put("content", "previous answer");
        }

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.at("/input/1")).isEqualTo(mapper.readTree("""
                {"type":"message","role":"assistant","phase":"final_answer",
                 "content":[{"type":"output_text","text":"previous answer"}]}
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"user", "system", "developer"})
    void test_keepsInputText_when_historyIsNotAssistant(String role) throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putArray("messages").addObject().put("role", role).put("content", "first");
        request.withArray("messages").addObject().put("role", role)
                .putArray("content").addObject().put("type", "text").put("text", "second");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.path("input")).isEqualTo(mapper.readTree("""
                [{"type":"message","role":"%s","content":[{"type":"input_text","text":"first"}]},
                 {"type":"message","role":"%s","content":[{"type":"input_text","text":"second"}]}]
                """.formatted("system".equals(role) ? "developer" : role, "system".equals(role) ? "developer" : role)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void test_preservesRoleSpecificContent_when_historyContainsToolContinuation(boolean streaming) throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra").put("stream", streaming);
        request.set("messages", mapper.readTree("""
                [{"role":"assistant","content":[
                   {"type":"text","text":"Checking"},
                   {"type":"tool_use","id":"call_1","name":"lookup","input":{}},
                   {"type":"text","text":"Waiting"}]},
                 {"role":"user","content":[
                   {"type":"tool_result","tool_use_id":"call_1","content":[{"type":"text","text":"Found"}]},
                   {"type":"text","text":"Continue"}]}]
                """));

        // Act
        JsonNode result = convert(request, false);

        // Assert: assistant blocks flushed around calls remain output; tool results remain input.
        assertThat(result.path("input")).isEqualTo(mapper.readTree("""
                [{"type":"message","role":"assistant","phase":"commentary",
                  "content":[{"type":"output_text","text":"Checking"}]},
                 {"type":"function_call","call_id":"call_1","name":"lookup","arguments":"{}"},
                 {"type":"message","role":"assistant","phase":"commentary",
                  "content":[{"type":"output_text","text":"Waiting"}]},
                 {"type":"function_call_output","call_id":"call_1","output":[{"type":"input_text","text":"Found"}]},
                 {"type":"message","role":"user","content":[{"type":"input_text","text":"Continue"}]}]
                """));
    }

    @ParameterizedTest
    @CsvSource({"assistant,output_text", "user,input_text"})
    void test_usesRoleSpecificSearchText_when_searchResultAppearsInHistory(String role, String textType) throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.withArray("messages").addObject().put("role", role).putArray("content").add(mapper.readTree("""
                {"type":"search_result","source":"https://example.com/docs","title":"Guide",
                 "content":[{"type":"text","text":"Details"}]}
                """));

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.at("/input/1/content/0/type").asText()).isEqualTo(textType);
    }

    @Test
    void test_usesOutputText_when_assistantCompactionSummaryIsReplayed() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.withArray("messages").addObject().put("role", "assistant")
                .putArray("content").addObject().put("type", "compaction").put("content", "Work so far");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.path("input")).isEqualTo(mapper.readTree("""
                [{"type":"message","role":"assistant","phase":"commentary",
                  "content":[{"type":"output_text","text":"Work so far"}]}]
                """));
    }

    @Test
    void test_omitsInputOnlyCacheBreakpoint_when_assistantTextHasCacheControl() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.withArray("messages").addObject().put("role", "assistant").putArray("content")
                .addObject().put("type", "text").put("text", "previous answer")
                .putObject("cache_control").put("type", "ephemeral");

        // Act
        JsonNode result = convert(request, true);

        // Assert
        assertThat(result.at("/input/1/content/0").has("prompt_cache_breakpoint")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"1,128", "16,128", "127,128", "128,128", "129,129"})
    void test_preservesValidBudgetOrUsesMinimum_when_claudeSpecifiesPositiveLimit(int limit, int expected) throws Exception {
        ObjectNode request = request("gpt-6-astra").put("max_tokens", limit);
        assertThat(convert(request, false).path("max_output_tokens").asInt()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "12.5", "\"8\"", "18446744073709551616"})
    void test_rejectsInvalidBudget_when_limitIsNotRepresentable(String limit) throws Exception {
        ObjectNode request = request("gpt-6-astra");
        request.set("max_tokens", mapper.readTree(limit));
        assertThatThrownBy(() -> convert(request, false)).hasMessageContaining("CLAUDE_RESPONSES_INVALID_MAX_TOKENS");
    }

    @Test
    void test_requestsReasoning_when_betweenToolsThinkingIsSelected() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        request.putObject("thinking").put("type", "between_tools");
        assertThat(convert(request, false).path("reasoning"))
                .isEqualTo(mapper.readTree("{\"effort\":\"medium\",\"summary\":\"auto\"}"));
    }

    @Test
    void test_preservesLiteralBillingHeader_when_userQuotesOne() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        String header = "x-anthropic-billing-header: example";
        request.putArray("system").addObject().put("type", "text").put("text", header);
        request.putArray("messages").addObject().put("role", "user").put("content", header);
        JsonNode input = convert(request, false).path("input");
        assertThat(input).hasSize(1);
        assertThat(input.at("/0/content/0/text").asText()).isEqualTo(header);
    }

    @Test
    void test_keepsCallerTier_when_fastModeHeaderAndExplicitTierCoexist() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        assertThat(convert(request, false, "fast-mode-2026-02-01").path("service_tier").asText()).isEqualTo("priority");
        request.put("service_tier", "standard_only");
        assertThat(convert(request, false, "fast-mode-2026-02-01").path("service_tier").asText()).isEqualTo("default");
    }

    @Test
    void test_requestsWebSources_when_hostedWebSearchIsDeclared() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        request.putArray("tools").addObject().put("type", "web_search_20250305").put("name", "web_search");
        assertThat(convert(request, false).path("include")).isEqualTo(mapper.readTree("""
                ["reasoning.encrypted_content","web_search_call.action.sources"]"""));
    }

    @Test
    void test_usesPngDataUri_when_imageMediaTypeIsEmpty() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        request.putArray("messages").addObject().put("role", "user").putArray("content").addObject()
                .put("type", "image").putObject("source").put("type", "base64").put("data", "YWJj").put("media_type", "");
        assertThat(convert(request, false).at("/input/0/content/0/image_url").asText()).isEqualTo("data:image/png;base64,YWJj");
    }

    @Test
    void test_preservesVisibleHistory_when_providerBlocksIncludePrivateState() throws Exception {
        ObjectNode request = request("gpt-6-astra");
        request.set("messages", mapper.readTree("""
                [{"role":"assistant","content":[
                  {"type":"server_tool_use","name":"web_search","id":"srv","input":{"query":"weather"}},
                  {"type":"web_search_tool_result","tool_use_id":"srv","content":[{"type":"web_search_result",
                   "title":"Forecast","url":"https://example.com/weather","encrypted_content":"opaque-secret"}]},
                  {"type":"future_block","text":"Visible","signature":"opaque-secret"}]},
                 {"role":"user","content":[{"type":"future_metadata","data":"opaque-secret"},{"type":"text","text":"Continue"}]}]
                """));
        JsonNode input = convert(request, false).path("input");
        assertThat(input.toString()).contains("weather", "Forecast", "Visible", "Continue").doesNotContain("opaque-secret");
        assertThat(input).allMatch(item -> "message".equals(item.path("type").asText()));
    }

    @Test
    void test_omitsReasoning_when_nonReasoningModelReceivesDisabledThinking() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-4.1");
        request.putObject("thinking").put("type", "disabled");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.has("reasoning")).isFalse();
    }

    @Test
    void test_omitsSummary_when_reasoningIsDisabled() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject("thinking").put("type", "disabled");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.path("reasoning")).isEqualTo(mapper.readTree("{\"effort\":\"none\"}"));
    }

    @Test
    void test_preservesLegacySchema_when_outputConfigOnlyContainsEffort() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject("output_config").put("effort", "high");
        request.set("output_format", mapper.readTree("""
                {"type":"json_schema","schema":{"type":"object","properties":{"answer":{"type":"string"}}}}
                """));

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.at("/text/format")).isEqualTo(mapper.readTree("""
                {"type":"json_schema","name":"json_response","strict":false,
                 "schema":{"type":"object","properties":{"answer":{"type":"string"}}}}
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "json_object", "text"})
    void test_emitsOnlyType_when_outputFormatDoesNotAcceptSchema(String type) throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject("output_config").putObject("format").put("type", type)
                .put("name", "unused").putObject("schema").put("type", "object");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.at("/text/format")).isEqualTo(
                mapper.createObjectNode().put("type", "json".equals(type) ? "json_object" : type));
    }

    @ParameterizedTest
    @CsvSource({"gpt-5.5,false", "gpt-5.6,true", "gpt-6-astra,true"})
    void test_gatesExplicitCacheParameters_when_upstreamCacheSupportIsEnabled(String model, boolean supported) throws Exception {
        // Arrange
        ObjectNode request = request(model);
        request.putObject("cache_control").put("type", "ephemeral").put("ttl", "1h");

        // Act
        JsonNode result = convert(request, true);

        // Assert
        ObjectNode actual = mapper.createObjectNode();
        actual.set("options", result.path("prompt_cache_options"));
        actual.set("breakpoint", result.at("/input/0/content/0/prompt_cache_breakpoint"));
        ObjectNode expected = mapper.createObjectNode();
        if (supported) {
            expected.putObject("options").put("mode", "explicit").put("ttl", "30m");
            expected.putObject("breakpoint").put("mode", "explicit");
        } else {
            expected.set("options", com.fasterxml.jackson.databind.node.MissingNode.getInstance());
            expected.set("breakpoint", com.fasterxml.jackson.databind.node.MissingNode.getInstance());
        }
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void test_omitsExplicitCacheParameters_when_configurationUsesDefault() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject("cache_control").put("type", "ephemeral");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.toString()).doesNotContain("prompt_cache_options", "prompt_cache_breakpoint");
    }

    @ParameterizedTest
    @CsvSource({
            "thinking,future_mode,CLAUDE_RESPONSES_THINKING_TYPE_NOT_SUPPORTED",
            "tool_choice,future_mode,CLAUDE_RESPONSES_INVALID_TOOL_CHOICE",
            "compaction,summarize,CLAUDE_RESPONSES_EXPLICIT_COMPACTION_NOT_SUPPORTED"
    })
    void test_rejectsUnrepresentableMode_when_conversionWouldLoseSemantics(
            String field, String type, String error) {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject(field).put("type", type);

        // Act / Assert
        assertThatThrownBy(() -> convert(request, false))
                .isInstanceOf(ProtocolConversionException.class).hasMessageContaining(error);
    }

    @Test
    void test_rejectsUnknownEffort_when_invalidEffortIsProvided() {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.putObject("output_config").put("effort", "typo");

        // Act / Assert
        assertThatThrownBy(() -> convert(request, false))
                .hasMessageContaining("CLAUDE_RESPONSES_INVALID_REASONING_EFFORT");
    }

    @Test
    void test_rejectsTransientSystemMessage_when_lifetimeCannotBePreserved() {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.withArray("messages").addObject().put("role", "system")
                .put("content", "temporary").put("clear_at", "next_user_message");

        // Act / Assert
        assertThatThrownBy(() -> convert(request, false))
                .hasMessageContaining("CLAUDE_RESPONSES_MESSAGE_CLEAR_AT_NOT_SUPPORTED");
    }

    @Test
    void test_mapsPerMessageEffort_when_configurationFollowsNewUserInput() throws Exception {
        // Arrange
        ObjectNode request = request("gpt-6-astra");
        request.withArray("messages").addObject().put("role", "system")
                .put("content", "work").putObject("output_config").put("effort", "max");

        // Act
        JsonNode result = convert(request, false);

        // Assert
        assertThat(result.at("/reasoning/effort").asText()).isEqualTo("max");
    }

    private ObjectNode request(String model) {
        ObjectNode request = mapper.createObjectNode().put("model", model).put("max_tokens", 256);
        request.putArray("messages").addObject().put("role", "user").put("content", "hello");
        return request;
    }

    private JsonNode convert(ObjectNode request, boolean explicitCache, String... betaFeatures) throws Exception {
        ProtocolConversionProperties properties = new ProtocolConversionProperties();
        properties.setResponsesExplicitCacheBreakpointsEnabled(explicitCache);
        ProtocolMessageConverter converter = new ProtocolConverterConfiguration(properties)
                .claudeMessagesToOpenAIResponsesRequest(new ProtocolJsonSupport(mapper), new SseEventTransformer());
        return mapper.readTree(converter.convert(
                ProtocolPayload.of(ProtocolType.CLAUDE_MESSAGES, request.toString(), request.path("stream").asBoolean()),
                ProtocolConversionRequest.of(request.path("stream").asBoolean(), false, true)
                        .withAnthropicBetaFeatures(List.of(betaFeatures))).body());
    }
}
