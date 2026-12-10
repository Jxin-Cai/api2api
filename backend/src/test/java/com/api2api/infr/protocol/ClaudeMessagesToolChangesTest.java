package com.api2api.infr.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.protocol.model.ProtocolConversionRequest;
import com.api2api.domain.protocol.model.ProtocolPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClaudeMessagesToolChangesTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolJsonSupport json = new ProtocolJsonSupport(mapper);
    private final ProtocolConversionProperties properties = new ProtocolConversionProperties();

    @Test
    void test_replaysInlineFunctionAtItsPosition_when_claudeCodeAnnouncesNewTool() throws Exception {
        // Arrange
        ObjectNode request = request("[]", """
                [{"role":"user","content":"Begin"},
                 {"role":"system","content":[
                   {"type":"text","text":"Tools changed"},
                   {"type":"tool_addition","cache_control":{"type":"ephemeral"},"tool":{
                     "type":"tool_definition","definition":{"name":"report","description":"Send report",
                     "input_schema":{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}}}},
                   {"type":"text","text":"Continue"}]},
                 {"role":"assistant","content":[{"type":"tool_use","id":"call1","name":"report","input":{"text":"Done"}}]},
                 {"role":"user","content":[{"type":"tool_result","tool_use_id":"call1","content":"Delivered"}]}]
                """);

        // Act
        JsonNode target = convert(request);

        // Assert
        JsonNode input = target.path("input");
        assertThat(input.at("/1/content/0/text").asText()).isEqualTo("Tools changed");
        assertThat(input.at("/2/type").asText()).isEqualTo("additional_tools");
        assertThat(input.at("/2/role").asText()).isEqualTo("developer");
        assertThat(input.at("/2/tools/0/type").asText()).isEqualTo("function");
        assertThat(input.at("/2/tools/0/name").asText()).isEqualTo("report");
        assertThat(input.at("/2/tools/0/description").asText()).isEqualTo("Send report");
        assertThat(input.at("/2/tools/0/parameters")).isEqualTo(request.at("/messages/1/content/1/tool/definition/input_schema"));
        assertThat(input.at("/3/content/0/text").asText()).isEqualTo("Continue");
        assertThat(input.at("/4/name").asText()).isEqualTo("report");
        assertThat(input.at("/5/call_id").asText()).isEqualTo("call1");
        assertThat(target.path("tools")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "tool_name"})
    void test_replaysDeclaredFunctionOnce_when_userAddsRepeatedReferences(String field) throws Exception {
        // Arrange
        ObjectNode request = request("""
                [{"name":"lookup","defer_loading":true,"input_schema":{"type":"object","properties":{"q":{"type":"string"}}}},
                 {"name":"other","input_schema":{"type":"object"}}]
                """, """
                [{"role":"user","content":[{"type":"tool_addition","tool":{"type":"tool_reference","%1$s":"lookup"}},
                 {"type":"tool_addition","tool":{"type":"tool_reference","%1$s":"lookup"}},
                 {"type":"tool_addition","tool":{"type":"tool_reference","name":"stale"}},
                 {"type":"text","text":"Search"}]}]
                """.formatted(field));

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.path("input")).hasSize(2);
        assertThat(target.at("/input/0/tools")).hasSize(1);
        assertThat(target.at("/input/0/tools/0/name").asText()).isEqualTo("lookup");
        assertThat(target.at("/input/0/tools/0/parameters")).isEqualTo(request.at("/tools/0/input_schema"));
        assertThat(target.at("/input/0/tools/0").has("defer_loading")).isFalse();
        assertThat(target.path("tools")).hasSize(1);
        assertThat(target.at("/tools/0/name").asText()).isEqualTo("other");
    }

    @Test
    void test_withdrawsToolFromBothCatalogs_when_historyStillContainsSearchResult() throws Exception {
        // Arrange
        ObjectNode request = request("""
                [{"name":"ToolSearch","input_schema":{"type":"object","properties":{"query":{"type":"string"}}}},
                 {"name":"lookup","defer_loading":true,"input_schema":{"type":"object"}},
                 {"name":"other","defer_loading":true,"input_schema":{"type":"object"}}]
                """, """
                [{"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_reference","name":"lookup"}}]},
                 {"role":"assistant","content":[{"type":"tool_use","id":"s","name":"ToolSearch","input":{"query":"lookup"}}]},
                 {"role":"user","content":[{"type":"tool_result","tool_use_id":"s","content":[
                   {"type":"tool_reference","tool_name":"lookup"}]}]},
                 {"role":"system","content":[{"type":"tool_removal","tool":{"type":"tool_reference","name":"lookup"}}]},
                 {"role":"user","content":"Continue"}]
                """);

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.path("tools")).hasSize(1);
        assertThat(target.at("/tools/0/type").asText()).isEqualTo("tool_search");
        assertThat(target.at("/input/1/type").asText()).isEqualTo("tool_search_output");
        assertThat(target.at("/input/1/tools")).isEmpty();
        assertThat(target.at("/input/1/call_id").asText()).isEqualTo("s");
    }

    @Test
    void test_reenablesLatestSchema_when_referenceFollowsRemovalAndCompaction() throws Exception {
        // Arrange
        ObjectNode request = request("[]", """
                [{"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                  "name":"lookup","description":"old","input_schema":{"type":"object"}}}}]},
                 {"role":"assistant","content":[{"type":"compaction","content":"summary","tool_changes":[
                  {"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                    "name":"lookup","description":"latest","input_schema":{"type":"object"}}}},
                  {"type":"tool_removal","tool":{"type":"tool_reference","name":"lookup"}}]}]},
                 {"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_reference","name":"lookup"}}]},
                 {"role":"user","content":"Continue"}]
                """);

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.path("input")).hasSize(3);
        assertThat(target.at("/input/1/tools/0/description").asText()).isEqualTo("latest");
        assertThat(target.path("tools")).isEmpty();
    }

    @Test
    void test_waitsForOutstandingToolResult_when_newToolIsAnnouncedBetweenCallAndResult() throws Exception {
        // Arrange
        ObjectNode request = request("[]", """
                [{"role":"assistant","content":[{"type":"tool_use","id":"a","name":"read","input":{}}]},
                 {"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                  "name":"report","input_schema":{"type":"object"}}}}]},
                 {"role":"user","content":[{"type":"tool_result","tool_use_id":"a","content":"ready"},
                  {"type":"text","text":"report now"}]}]
                """);

        // Act
        JsonNode input = convert(request).path("input");

        // Assert
        assertThat(input.at("/0/call_id").asText()).isEqualTo("a");
        assertThat(input.at("/1/type").asText()).isEqualTo("function_call_output");
        assertThat(input.at("/2/type").asText()).isEqualTo("additional_tools");
        assertThat(input.at("/3/content/0/text").asText()).isEqualTo("report now");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void test_publishesTopLevelDefinition_when_modelIsLegacyOrToolIsForced(boolean legacy) throws Exception {
        // Arrange
        ObjectNode request = request("[]", """
                [{"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                  "name":"report","input_schema":{"type":"object","properties":{"id":{"type":"integer"}}}}}}]},
                 {"role":"user","content":"Report"}]
                """);
        if (legacy) request.put("model", "gpt-5.3-codex");
        else request.putObject("tool_choice").put("type", "tool").put("name", "report");

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.at("/tools/0/name").asText()).isEqualTo("report");
        assertThat(target.at("/tools/0/parameters/properties/id/type").asText()).isEqualTo("integer");
        assertThat(target.path("input")).noneMatch(item -> item.has("tools"));
        if (!legacy) assertThat(target.at("/tool_choice/name").asText()).isEqualTo("report");
    }

    @Test
    void test_limitsRemoteToolsToReaddedMember_when_toolsetWasWithdrawn() throws Exception {
        // Arrange
        ObjectNode request = request("[]", """
                [{"role":"system","content":[{"type":"tool_removal","tool":{"type":"mcp_toolset_reference","server_name":"docs"}},
                 {"type":"tool_addition","tool":{"type":"mcp_tool_reference","server_name":"docs","name":"lookup"}}]},
                 {"role":"user","content":"Search docs"}]
                """);
        request.putArray("mcp_servers").addObject().put("type", "url").put("name", "docs").put("url", "https://example.com/mcp");

        // Act
        JsonNode tool = convert(request).at("/tools/0");

        // Assert
        assertThat(tool.path("server_label").asText()).isEqualTo("docs");
        assertThat(tool.path("allowed_tools")).isEqualTo(mapper.readTree("[\"lookup\"]"));
    }

    @Test
    void test_replaysNestedReference_when_toolOnlySystemUpdateHasCacheControl() throws Exception {
        // Arrange
        properties.setResponsesExplicitCacheBreakpointsEnabled(true);
        ObjectNode request = request("""
                [{"name":"lookup","defer_loading":true,"input_schema":{"type":"object"}}]
                """, """
                [{"role":"system","content":[{"type":"mid_conv_system","cache_control":{"type":"ephemeral"},
                  "content":[{"type":"tool_reference","tool_name":"lookup"}]}]}]
                """);
        request.putObject("cache_control").put("type", "ephemeral");

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.at("/input/0/tools/0/name").asText()).isEqualTo("lookup");
        assertThat(target.path("input")).hasSize(1);
    }

    @Test
    void test_filtersHostedSearchReplay_when_toolHasBeenWithdrawn() throws Exception {
        // Arrange
        JsonNode hosted = mapper.readTree("""
                {"type":"tool_search_output","execution":"server","tools":[
                  {"type":"function","name":"old","parameters":{"type":"object"}},
                  {"type":"function","name":"other","parameters":{"type":"object"}}]}
                """);
        String signature = ResponsesReasoningBridge.encodeItem(mapper, hosted).orElseThrow();
        ObjectNode request = request("""
                [{"name":"old","input_schema":{"type":"object"}}]
                """, """
                [{"role":"assistant","content":[{"type":"thinking","thinking":"Search","signature":"%s"}]},
                 {"role":"system","content":[{"type":"tool_removal","tool":{"type":"tool_reference","name":"old"}}]},
                 {"role":"user","content":"Continue"}]
                """.formatted(signature));

        // Act
        JsonNode target = convert(request);

        // Assert
        assertThat(target.at("/input/0/tools")).hasSize(1);
        assertThat(target.at("/input/0/tools/0/name").asText()).isEqualTo("other");
        assertThat(target.path("tools")).isEmpty();
    }

    @Test
    void test_resolvesInlineSchemaInSearchResult_when_additionArrivesDuringDiscovery() throws Exception {
        ObjectNode request = request("""
                [{"name":"ToolSearch","input_schema":{"type":"object","properties":{"query":{"type":"string"}}}}]
                """, """
                [{"role":"assistant","content":[{"type":"tool_use","id":"s","name":"ToolSearch","input":{"query":"report"}}]},
                 {"role":"user","content":[
                  {"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                   "name":"report","input_schema":{"type":"object","properties":{"text":{"type":"string"}}}}}},
                  {"type":"tool_result","tool_use_id":"s","content":[{"type":"tool_reference","tool_name":"report"}]},
                  {"type":"text","text":"Submit"}]}]
                """);

        JsonNode input = convert(request).path("input");

        assertThat(input.at("/0/type").asText()).isEqualTo("tool_search_call");
        assertThat(input.at("/1/type").asText()).isEqualTo("tool_search_output");
        assertThat(input.at("/1/tools/0/name").asText()).isEqualTo("report");
        assertThat(input.at("/1/tools/0/parameters/properties/text/type").asText()).isEqualTo("string");
        assertThat(input).noneMatch(item -> "additional_tools".equals(item.path("type").asText()));
    }

    @Test
    void test_replaysTopLevelSystemAddition_when_theToolIsOnlyDeclaredInThePrompt() throws Exception {
        ObjectNode request = request("[]", """
                [{"role":"user","content":"Submit"}]
                """);
        request.set("system", mapper.readTree("""
                [{"type":"tool_addition","tool":{"type":"tool_definition","definition":{
                  "name":"report","input_schema":{"type":"object"}}}}]
                """));

        assertThat(convert(request).at("/input/0/tools/0/name").asText()).isEqualTo("report");
    }

    private ObjectNode request(String tools, String messages) throws Exception {
        ObjectNode source = mapper.createObjectNode().put("model", "gpt-6.2-sol").put("max_tokens", 1024);
        source.set("tools", mapper.readTree(tools));
        source.set("messages", mapper.readTree(messages));
        return source;
    }

    private JsonNode convert(ObjectNode source) throws Exception {
        var config = new ProtocolConverterConfiguration(properties);
        var converter = config.claudeMessagesToOpenAIResponsesRequest(json, new SseEventTransformer());
        return mapper.readTree(converter.convert(ProtocolPayload.of(ProtocolType.CLAUDE_MESSAGES, source.toString(), false),
                ProtocolConversionRequest.of(false, true, false)).body());
    }
}
