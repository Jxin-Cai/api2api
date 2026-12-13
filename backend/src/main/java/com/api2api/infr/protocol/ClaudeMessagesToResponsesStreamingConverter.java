package com.api2api.infr.protocol;

import com.api2api.application.gateway.GatewayStreamingConversionContext;
import com.api2api.domain.protocol.model.ToolIdentity;
import com.api2api.domain.protocol.model.UnifiedTokenUsage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Converts Anthropic Messages SSE events into strict OpenAI Responses SSE events. */
final class ClaudeMessagesToResponsesStreamingConverter {

    private static final Logger log = LoggerFactory.getLogger(ClaudeMessagesToResponsesStreamingConverter.class);

    private final ObjectMapper objectMapper;
    private final ResponsesSseEmitter emitter;

    ClaudeMessagesToResponsesStreamingConverter(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper must not be null");
        this.emitter = new ResponsesSseEmitter(objectMapper);
    }

    UnifiedTokenUsage transform(
            GatewayStreamingConversionContext context,
            InputStream upstreamBody,
            OutputStream clientBody
    ) throws IOException {
        State state = new State(context);
        try (upstreamBody) {
            JsonSseReader frames = new JsonSseReader(upstreamBody, objectMapper);
            JsonNode event;
            while (!state.messageStopped && (event = frames.next()) != null) {
                handleEvent(event.path("type").asText(""), event, state, clientBody);
            }
        }
        finalizeStream(state, clientBody);
        clientBody.flush();
        return state.usageKnown
                ? UnifiedTokenUsage.known(
                        state.inputTokens,
                        state.outputTokens,
                        state.cacheCreationInputTokens,
                        state.cacheReadInputTokens)
                : UnifiedTokenUsage.unknown();
    }

    private void handleEvent(String type, JsonNode event, State state, OutputStream output) throws IOException {
        switch (type) {
            case "message_start" -> handleMessageStart(event.path("message"), state, output);
            case "content_block_start" -> openBlock(
                    event.path("index").asInt(0), event.path("content_block"), state, output);
            case "content_block_delta" -> emitBlockDelta(
                    event.path("index").asInt(0), event.path("delta"), state, output);
            case "content_block_stop" -> closeBlock(event.path("index").asInt(0), state, output);
            case "message_delta" -> handleMessageDelta(event, state);
            case "message_stop" -> state.messageStopped = true;
            case "error" -> throw new IOException("Claude Messages stream failed: "
                    + event.path("error").path("message").asText("unknown error"));
            case "ping" -> {
            }
            default -> {
            }
        }
    }

    private void handleMessageStart(JsonNode message, State state, OutputStream output) throws IOException {
        if (message.path("id").isTextual() && !message.path("id").asText().isBlank()) {
            state.responseId = toResponseId(message.path("id").asText());
        }
        mergeUsage(message.path("usage"), state);
        ensureCreated(state, output);
    }

    private void handleMessageDelta(JsonNode event, State state) {
        String stopReason = event.path("delta").path("stop_reason").asText("");
        if (!stopReason.isBlank()) {
            state.stopReason = stopReason;
        }
        mergeUsage(event.path("usage"), state);
    }

    private void mergeUsage(JsonNode usage, State state) {
        if (!usage.isObject()) return;
        state.usageKnown = true;
        var totals = ClaudeMessagesUsageExtractor.extractUsageNode(usage);
        state.inputTokens = Math.max(state.inputTokens, totals.inputTokens());
        state.outputTokens = Math.max(state.outputTokens, totals.outputTokens());
        state.cacheReadInputTokens = Math.max(state.cacheReadInputTokens, totals.cacheReadInputTokens());
        state.cacheWriteTotal = Math.max(state.cacheWriteTotal, usage.path("cache_creation_input_tokens").asLong());
        state.cache5m = Math.max(state.cache5m, usage.at("/cache_creation/ephemeral_5m_input_tokens").asLong());
        state.cache1h = Math.max(state.cache1h, usage.at("/cache_creation/ephemeral_1h_input_tokens").asLong());
        state.cacheCreationInputTokens = state.cacheWriteTotal > 0 ? state.cacheWriteTotal
                : Math.max(state.cache5m + state.cache1h, Math.max(state.cacheCreationInputTokens, totals.cacheCreationInputTokens()));
        state.thinkingTokens = Math.max(state.thinkingTokens, usage.at("/output_tokens_details/thinking_tokens").asLong());
    }

    private void openBlock(
            int claudeIndex,
            JsonNode contentBlock,
            State state,
            OutputStream output
    ) throws IOException {
        ensureCreated(state, output);
        if (state.blocks.containsKey(claudeIndex)) {
            return;
        }
        String type = contentBlock.path("type").asText("");
        if ("server_tool_use".equals(type) && "web_search".equals(contentBlock.path("name").asText())) {
            BlockState search = new BlockState(-1, type);
            search.seed = contentBlock.path("input").toString();
            state.blocks.put(claudeIndex, search);
            state.searches.put(contentBlock.path("id").asText(), search);
            return;
        }
        if ("web_search_tool_result".equals(type)) {
            BlockState search = state.searches.remove(contentBlock.path("tool_use_id").asText());
            if (search != null) emitSearch(search, contentBlock.path("content"), state, output);
            BlockState result = new BlockState(-1, type);
            result.ignored = true;
            state.blocks.put(claudeIndex, result);
            return;
        }
        boolean supported = switch (type) {
            case "thinking", "redacted_thinking", "text", "tool_use", "mcp_tool_use" -> true;
            default -> false;
        };
        if (!supported) {
            // 忽略暂不支持的内容块，保持流式连接
            log.warn("Ignoring unsupported Claude streaming content block: {}", type);
            BlockState ignoredBlock = new BlockState(-1, type);
            ignoredBlock.ignored = true;
            state.blocks.put(claudeIndex, ignoredBlock);
            return;
        }
        BlockState block = new BlockState(state.nextOutputIndex++, type);
        state.blocks.put(claudeIndex, block);
        switch (type) {
            case "thinking" -> openReasoning(block, state, output);
            case "redacted_thinking" -> openRedactedThinking(block, contentBlock, state, output);
            case "text" -> openText(block, state, output);
            case "tool_use", "mcp_tool_use" -> {
                if ("mcp_tool_use".equals(type)) {
                    block.type = "tool_use";
                    block.namespace = contentBlock.path("server_name").asText("");
                    if (block.namespace.isBlank()) {
                        block.namespace = "mcp";
                    }
                }
                openTool(block, contentBlock, state, output);
            }
            default -> throw new IllegalStateException("Unreachable content block type: " + type);
        }
    }

    private void emitSearch(BlockState search, JsonNode results, State state, OutputStream output) throws IOException {
        String arguments = search.value.isEmpty() ? search.seed : search.value.toString();
        String query = arguments.isBlank() ? "" : objectMapper.readTree(arguments).path("query").asText("");
        BlockState block = new BlockState(state.nextOutputIndex++, "web_search_call");
        block.itemId = itemId("ws");
        ObjectNode item = ResponsesWebSearch.call(block.itemId, query, results);
        writeOutputItemEvent("response.output_item.added", block,
                objectMapper.createObjectNode().put("type", block.type).put("id", block.itemId).put("status", "in_progress"), state, output);
        writeEvent("response.web_search_call.in_progress", indexedEvent(block), state, output);
        writeEvent("response.web_search_call.searching", indexedEvent(block), state, output);
        if (results.isArray()) writeEvent("response.web_search_call.completed", indexedEvent(block), state, output);
        closeItem(block, item, state, output);
    }

    private void openReasoning(BlockState block, State state, OutputStream output) throws IOException {
        block.itemId = itemId("rs");
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", block.itemId);
        item.put("status", "in_progress");
        item.set("summary", objectMapper.createArrayNode());
        writeOutputItemEvent("response.output_item.added", block, item, state, output);

        ObjectNode part = objectMapper.createObjectNode();
        part.put("type", "summary_text");
        part.put("text", "");
        ObjectNode event = indexedEvent(block);
        event.put("summary_index", 0);
        event.set("part", part);
        writeEvent("response.reasoning_summary_part.added", event, state, output);
    }

    private void openRedactedThinking(
            BlockState block,
            JsonNode contentBlock,
            State state,
            OutputStream output
    ) throws IOException {
        block.itemId = itemId("rs");
        block.redactedData = contentBlock.path("data").asText("");
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", block.itemId);
        item.put("status", "in_progress");
        item.set("summary", objectMapper.createArrayNode());
        writeOutputItemEvent("response.output_item.added", block, item, state, output);
    }

    private void openText(BlockState block, State state, OutputStream output) throws IOException {
        block.itemId = itemId("msg");
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "message");
        item.put("id", block.itemId);
        item.put("role", "assistant");
        item.put("status", "in_progress");
        item.set("content", objectMapper.createArrayNode());
        writeOutputItemEvent("response.output_item.added", block, item, state, output);

        ObjectNode event = indexedEvent(block);
        event.put("content_index", 0);
        event.set("part", outputTextPart(""));
        writeEvent("response.content_part.added", event, state, output);
    }

    private void openTool(
            BlockState block,
            JsonNode contentBlock,
            State state,
            OutputStream output
    ) throws IOException {
        block.callId = contentBlock.path("id").asText(itemId("call"));
        block.name = contentBlock.path("name").asText("");
        ToolIdentity identity = state.tools.get(block.name);
        if (identity != null && block.namespace.isBlank()) {
            block.name = identity.name();
            block.namespace = identity.namespace();
            block.custom = identity.custom();
        }
        block.itemId = itemId(block.custom ? "ctc" : "fc");
        ObjectNode item = toolItem(block, "in_progress", "");
        writeOutputItemEvent("response.output_item.added", block, item, state, output);
        JsonNode initialInput = contentBlock.get("input");
        if (initialInput != null && initialInput.isObject() && !initialInput.isEmpty()) {
            block.seed = initialInput.toString();
        }
    }

    private void emitBlockDelta(
            int claudeIndex,
            JsonNode delta,
            State state,
            OutputStream output
    ) throws IOException {
        BlockState block = state.blocks.get(claudeIndex);
        if (block == null) {
            throw new IOException("Claude content delta referenced an unopened block: " + claudeIndex);
        }
        if (block.ignored) {
            return;
        }
        switch (delta.path("type").asText("")) {
            case "thinking_delta" -> {
                String value = delta.path("thinking").asText("");
                block.value.append(value);
                ObjectNode event = indexedEvent(block);
                event.put("summary_index", 0);
                event.put("delta", value);
                writeEvent("response.reasoning_summary_text.delta", event, state, output);
            }
            case "text_delta" -> {
                String value = delta.path("text").asText("");
                block.value.append(value);
                ObjectNode event = indexedEvent(block);
                event.put("content_index", 0);
                event.put("delta", value);
                writeEvent("response.output_text.delta", event, state, output);
            }
            case "input_json_delta" -> emitToolArguments(
                    block, delta.path("partial_json").asText(""), state, output);
            // Responses has no signature event; the signature is tunneled through
            // reasoning.encrypted_content on the final output item instead.
            case "signature_delta" -> block.signature.append(delta.path("signature").asText(""));
            default -> {
            }
        }
    }

    private void emitToolArguments(
            BlockState block,
            String delta,
            State state,
            OutputStream output
    ) throws IOException {
        if (delta.isEmpty()) {
            return;
        }
        block.value.append(delta);
        if (block.custom || "server_tool_use".equals(block.type)) return;
        ObjectNode event = indexedEvent(block);
        event.put("delta", delta);
        event.put("call_id", block.callId);
        event.put("name", block.name);
        writeEvent("response.function_call_arguments.delta", event, state, output);
    }

    private void closeBlock(int claudeIndex, State state, OutputStream output) throws IOException {
        BlockState block = state.blocks.get(claudeIndex);
        if (block == null || block.closed || block.ignored) {
            return;
        }
        switch (block.type) {
            case "thinking" -> closeReasoning(block, state, output);
            case "redacted_thinking" -> closeRedactedThinking(block, state, output);
            case "text" -> closeText(block, state, output);
            case "tool_use" -> closeTool(block, state, output);
            case "server_tool_use" -> { /* Wait for matching search result. */ }
            default -> throw new IOException("Unsupported Claude streaming content block: " + block.type);
        }
        block.closed = true;
    }

    private void closeReasoning(BlockState block, State state, OutputStream output) throws IOException {
        String text = block.value.toString();
        ObjectNode done = indexedEvent(block);
        done.put("summary_index", 0);
        done.put("text", text);
        writeEvent("response.reasoning_summary_text.done", done, state, output);

        ObjectNode part = objectMapper.createObjectNode();
        part.put("type", "summary_text");
        part.put("text", text);
        ObjectNode partDone = indexedEvent(block);
        partDone.put("summary_index", 0);
        partDone.set("part", part);
        writeEvent("response.reasoning_summary_part.done", partDone, state, output);

        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", block.itemId);
        item.put("status", "completed");
        ArrayNode summary = objectMapper.createArrayNode();
        summary.add(part);
        item.set("summary", summary);
        String signature = block.signature.toString();
        if (!signature.isBlank()) {
            ObjectNode claudeBlock = objectMapper.createObjectNode();
            claudeBlock.put("type", "thinking");
            claudeBlock.put("thinking", text);
            claudeBlock.put("signature", signature);
            ClaudeThinkingStateBridge.encode(objectMapper, claudeBlock)
                    .ifPresent(bridged -> item.put("encrypted_content", bridged));
        }
        closeItem(block, item, state, output);
    }

    private void closeRedactedThinking(BlockState block, State state, OutputStream output) throws IOException {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", block.itemId);
        item.put("status", "completed");
        item.set("summary", objectMapper.createArrayNode());
        ObjectNode claudeBlock = objectMapper.createObjectNode();
        claudeBlock.put("type", "redacted_thinking");
        claudeBlock.put("data", block.redactedData);
        ClaudeThinkingStateBridge.encode(objectMapper, claudeBlock)
                .ifPresent(bridged -> item.put("encrypted_content", bridged));
        closeItem(block, item, state, output);
    }

    private void closeText(BlockState block, State state, OutputStream output) throws IOException {
        String text = block.value.toString();
        ObjectNode done = indexedEvent(block);
        done.put("content_index", 0);
        done.put("text", text);
        writeEvent("response.output_text.done", done, state, output);

        ObjectNode part = outputTextPart(text);
        ObjectNode partDone = indexedEvent(block);
        partDone.put("content_index", 0);
        partDone.set("part", part);
        writeEvent("response.content_part.done", partDone, state, output);

        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "message");
        item.put("id", block.itemId);
        item.put("role", "assistant");
        item.put("status", "completed");
        ArrayNode content = objectMapper.createArrayNode();
        content.add(part);
        item.set("content", content);
        closeItem(block, item, state, output);
    }

    private void closeTool(BlockState block, State state, OutputStream output) throws IOException {
        if (block.value.isEmpty() && !block.seed.isEmpty()) emitToolArguments(block, block.seed, state, output);
        String arguments = block.value.isEmpty() ? "{}" : block.value.toString();
        if (block.custom) {
            String input = ResponsesToolCallBridge.customArguments(objectMapper, arguments);
            writeEvent("response.custom_tool_call_input.delta", indexedEvent(block).put("delta", input), state, output);
            writeEvent("response.custom_tool_call_input.done", indexedEvent(block).put("input", input), state, output);
            closeItem(block, toolItem(block, "completed", input), state, output);
            return;
        }
        ObjectNode argsDone = indexedEvent(block);
        argsDone.put("arguments", arguments);
        argsDone.put("call_id", block.callId);
        argsDone.put("name", block.name);
        writeEvent("response.function_call_arguments.done", argsDone, state, output);
        closeItem(block, toolItem(block, "completed", arguments), state, output);
    }

    private void closeItem(
            BlockState block,
            ObjectNode item,
            State state,
            OutputStream output
    ) throws IOException {
        writeOutputItemEvent("response.output_item.done", block, item, state, output);
        state.completedOutput.put(block.outputIndex, item);
    }

    private void finalizeStream(State state, OutputStream output) throws IOException {
        ensureCreated(state, output);
        for (Map.Entry<Integer, BlockState> entry : new TreeMap<>(state.blocks).entrySet()) {
            closeBlock(entry.getKey(), state, output);
        }
        if (state.completedOutput.isEmpty()) {
            BlockState empty = new BlockState(state.nextOutputIndex++, "text");
            openText(empty, state, output);
            closeText(empty, state, output);
        }

        ObjectNode response = baseResponse(state);
        String status = switch (state.stopReason) {
            case "max_tokens", "model_context_window_exceeded" -> "incomplete";
            default -> "completed";
        };
        response.put("status", status);
        if ("incomplete".equals(status)) {
            String reason = "model_context_window_exceeded".equals(state.stopReason)
                    ? "model_context_window_exceeded" : "max_output_tokens";
            response.set("incomplete_details", objectMapper.createObjectNode().put("reason", reason));
        }
        ArrayNode outputItems = objectMapper.createArrayNode();
        state.completedOutput.values().forEach(outputItems::add);
        response.set("output", outputItems);
        response.put("output_text", collectOutputText(outputItems));
        if (state.usageKnown) {
            response.set("usage", responsesUsage(state));
        }
        String terminalEvent = "incomplete".equals(status) ? "response.incomplete" : "response.completed";
        writeEvent(terminalEvent,
                objectMapper.createObjectNode().set("response", response), state, output);
    }

    private void ensureCreated(State state, OutputStream output) throws IOException {
        if (state.createdSent) {
            return;
        }
        state.createdSent = true;
        ObjectNode response = baseResponse(state);
        response.put("status", "in_progress");
        response.set("output", objectMapper.createArrayNode());
        writeEvent("response.created", objectMapper.createObjectNode().set("response", response), state, output);
    }

    private ObjectNode baseResponse(State state) {
        return emitter.baseResponse(state.responseId, state.createdAt, state.model);
    }

    private ObjectNode responsesUsage(State state) {
        ObjectNode usage = emitter.responsesUsage(
                state.inputTokens, state.outputTokens,
                state.cacheCreationInputTokens, state.cacheReadInputTokens);
        ProtocolResponseUsageMapper.addReasoningTokens(usage, state.thinkingTokens);
        return usage;
    }

    private ObjectNode outputTextPart(String text) {
        ObjectNode part = objectMapper.createObjectNode();
        part.put("type", "output_text");
        part.put("text", text);
        part.set("annotations", objectMapper.createArrayNode());
        return part;
    }

    private ObjectNode toolItem(BlockState block, String status, String arguments) {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", block.custom ? "custom_tool_call" : "function_call");
        item.put("id", block.itemId);
        item.put("call_id", block.callId);
        item.put("name", block.name);
        if (!block.namespace.isBlank()) {
            item.put("namespace", block.namespace);
        }
        item.put(block.custom ? "input" : "arguments", arguments);
        item.put("status", status);
        return item;
    }

    private ObjectNode indexedEvent(BlockState block) {
        ObjectNode event = objectMapper.createObjectNode();
        event.put("output_index", block.outputIndex);
        event.put("item_id", block.itemId);
        return event;
    }

    private void writeOutputItemEvent(
            String type,
            BlockState block,
            ObjectNode item,
            State state,
            OutputStream output
    ) throws IOException {
        ObjectNode event = indexedEvent(block);
        event.set("item", item);
        writeEvent(type, event, state, output);
    }

    private void writeEvent(String type, ObjectNode event, State state, OutputStream output) throws IOException {
        emitter.writeEvent(type, event, state.sequenceHolder, output);
    }

    private String collectOutputText(ArrayNode output) {
        return emitter.collectOutputText(output);
    }

    private String toResponseId(String messageId) {
        if (messageId.startsWith("resp_")) {
            return messageId;
        }
        String suffix = messageId.startsWith("msg_")
                ? messageId.substring("msg_".length()) : messageId;
        return "resp_" + suffix;
    }

    private String itemId(String prefix) {
        return emitter.itemId(prefix);
    }

    private static final class State {
        private String responseId = "resp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        private final String model;
        private final long createdAt = Instant.now().getEpochSecond();
        private final int[] sequenceHolder = {0};
        private int nextOutputIndex;
        private boolean createdSent;
        private boolean messageStopped;
        private boolean usageKnown;
        private String stopReason = "end_turn";
        private long inputTokens;
        private long outputTokens;
        private long cacheCreationInputTokens;
        private long cacheWriteTotal;
        private long cache5m;
        private long cache1h;
        private long thinkingTokens;
        private long cacheReadInputTokens;
        private final Map<Integer, BlockState> blocks = new HashMap<>();
        private final Map<Integer, ObjectNode> completedOutput = new TreeMap<>();

        private final Map<String, ToolIdentity> tools;
        private final Map<String, BlockState> searches = new HashMap<>();

        private State(GatewayStreamingConversionContext context) {
            this.model = context.clientModel().value();
            this.tools = context.tools();
        }
    }

    private static final class BlockState {
        private final int outputIndex;
        private String type;
        private String itemId = "";
        private String callId = "";
        private String name = "";
        private String namespace = "";
        private String redactedData = "";
        private final StringBuilder value = new StringBuilder();
        private final StringBuilder signature = new StringBuilder();
        private boolean closed;
        private boolean ignored;
        private boolean custom;
        private String seed = "";

        private BlockState(int outputIndex, String type) {
            this.outputIndex = outputIndex;
            this.type = type;
        }
    }
}
