package com.api2api.infr.protocol;

import com.api2api.application.gateway.GatewayStreamingConversionContext;
import com.api2api.application.gateway.GatewayStreamingConversionPort;
import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.protocol.model.ProtocolConversionException;
import com.api2api.domain.protocol.model.UnifiedTokenUsage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Unified streaming conversion adapter handling all gateway streaming protocol pairs:
 * <ul>
 *   <li>AWS_BEDROCK_CLAUDE_MESSAGES -> CLAUDE_MESSAGES</li>
 *   <li>OPENAI_RESPONSES -> CLAUDE_MESSAGES</li>
 *   <li>OPENAI_CHAT_COMPLETIONS -> CLAUDE_MESSAGES / OPENAI_RESPONSES</li>
 *   <li>CLAUDE_MESSAGES -> OPENAI_CHAT_COMPLETIONS</li>
 * </ul>
 */
@Component
public class UnifiedStreamingConversionAdapter implements GatewayStreamingConversionPort {

    private static final Logger log = LoggerFactory.getLogger(UnifiedStreamingConversionAdapter.class);
    private static final String RESPONSES_OPAQUE_STATE_PLACEHOLDER = ResponsesProtocolConstants.OPAQUE_STATE_PLACEHOLDER;
    private static final String RESPONSES_COMPACTION_PLACEHOLDER = ResponsesProtocolConstants.COMPACTION_PLACEHOLDER;
    private static final String RESPONSES_COMPACTION_VISIBLE_TEXT = ResponsesProtocolConstants.COMPACTION_VISIBLE_TEXT;

    private final ObjectMapper objectMapper;
    private final ChatCompletionsToResponsesStreamingConverter chatToResponsesConverter;
    private final ClaudeMessagesToResponsesStreamingConverter claudeToResponsesConverter;

    public UnifiedStreamingConversionAdapter(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper must not be null");
        this.chatToResponsesConverter = new ChatCompletionsToResponsesStreamingConverter(objectMapper);
        this.claudeToResponsesConverter = new ClaudeMessagesToResponsesStreamingConverter(objectMapper);
    }

    @Override
    public boolean supports(ProtocolType upstreamProtocol, ProtocolType clientProtocol) {
        return (upstreamProtocol == ProtocolType.AWS_BEDROCK_CLAUDE_MESSAGES
                && clientProtocol == ProtocolType.CLAUDE_MESSAGES)
                || (upstreamProtocol == ProtocolType.OPENAI_RESPONSES
                && clientProtocol == ProtocolType.CLAUDE_MESSAGES)
                || (upstreamProtocol == ProtocolType.OPENAI_CHAT_COMPLETIONS
                && (clientProtocol == ProtocolType.CLAUDE_MESSAGES || clientProtocol == ProtocolType.OPENAI_RESPONSES))
                || (upstreamProtocol == ProtocolType.CLAUDE_MESSAGES
                && (clientProtocol == ProtocolType.OPENAI_CHAT_COMPLETIONS
                || clientProtocol == ProtocolType.OPENAI_RESPONSES));
    }

    @Override
    public UnifiedTokenUsage transform(
            GatewayStreamingConversionContext context,
            InputStream upstreamBody,
            OutputStream clientBody
    ) throws IOException {
        Objects.requireNonNull(context, "Streaming conversion context must not be null");
        ProtocolType upstreamProtocol = context.upstreamProtocol();
        ProtocolType clientProtocol = context.clientProtocol();
        if (!supports(upstreamProtocol, clientProtocol)) {
            return UnifiedTokenUsage.unknown();
        }
        if (upstreamProtocol == ProtocolType.AWS_BEDROCK_CLAUDE_MESSAGES) {
            return transformBedrockInvokeModelToClaude(
                    context.clientModel().value(), upstreamBody, clientBody);
        }
        if (upstreamProtocol == ProtocolType.OPENAI_RESPONSES) {
            return transformResponsesToClaude(context.clientModel().value(), upstreamBody, clientBody);
        }
        if (upstreamProtocol == ProtocolType.OPENAI_CHAT_COMPLETIONS) {
            if (clientProtocol == ProtocolType.OPENAI_RESPONSES) {
                return chatToResponsesConverter.transform(
                        context.clientModel().value(), upstreamBody, clientBody);
            }
            return transformChatToClaude(context.clientModel().value(), upstreamBody, clientBody, clientProtocol);
        }
        if (upstreamProtocol == ProtocolType.CLAUDE_MESSAGES && clientProtocol == ProtocolType.OPENAI_CHAT_COMPLETIONS) {
            return transformClaudeToChat(context.clientModel().value(), upstreamBody, clientBody);
        }
        if (upstreamProtocol == ProtocolType.CLAUDE_MESSAGES && clientProtocol == ProtocolType.OPENAI_RESPONSES) {
            return claudeToResponsesConverter.transform(
                    context, upstreamBody, clientBody);
        }
        return UnifiedTokenUsage.unknown();
    }

    private ObjectNode claudeUsage(UnifiedTokenUsage usage) {
        ObjectNode usageNode = objectNode();
        usageNode.put("input_tokens", usage.inputTokens());
        usageNode.put("output_tokens", usage.outputTokens());
        if (usage.cacheReadInputTokens() > 0) {
            usageNode.put("cache_read_input_tokens", usage.cacheReadInputTokens());
        }
        if (usage.cacheCreationInputTokens() > 0) {
            usageNode.put("cache_creation_input_tokens", usage.cacheCreationInputTokens());
        }
        return usageNode;
    }

    private UnifiedTokenUsage transformResponsesToClaude(
            String clientModel,
            InputStream upstreamBody,
            OutputStream clientBody
    ) throws IOException {
        ResponsesStreamState state = new ResponsesStreamState(clientModel);
        writeClaudeMessageStart(clientBody, state);
        try (upstreamBody) {
            JsonSseReader frames = new JsonSseReader(upstreamBody, objectMapper);
            JsonNode event;
            while (!state.terminalEventSeen && (event = frames.next()) != null) {
                handleResponsesSseEvent(event, state, clientBody);
            }
        }
        if (!state.terminalEventSeen) {
            throw new EOFException("OpenAI Responses stream ended before a terminal response event");
        }
        finishResponsesToClaude(state, clientBody);
        clientBody.flush();
        return state.usage == null ? UnifiedTokenUsage.unknown() : state.usage;
    }

    private void handleResponsesSseEvent(JsonNode event, ResponsesStreamState state, OutputStream clientBody) throws IOException {
        String type = event.path("type").asText("");
        int outputIndex = event.path("output_index").asInt(0);
        int textIndex = state.contentIndexFor(outputIndex, event.path("content_index").asInt(0));
        switch (type) {
            case "response.output_text.delta" -> {
                state.responseOutputSeen = true;
                state.messageFinality.putIfAbsent(state.contentOwners.getOrDefault(outputIndex, outputIndex), true);
                ensureClaudeBlockStarted(textIndex, "text", null, null, state, clientBody);
                writeClaudeContentDelta(textIndex, "text_delta", "text", event.path("delta").asText(""), state, clientBody);
                state.textBuffers.computeIfAbsent(textIndex, ignored -> new StringBuilder()).append(event.path("delta").asText(""));
            }
            case "response.reasoning_summary_text.delta" -> writeResponsesSummaryText(
                    outputIndex, event.path("summary_index").asInt(0), event.path("delta").asText(""),
                    true, state, clientBody);
            case "response.reasoning_text.delta" -> {
                ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
                writeClaudeContentDelta(outputIndex, "thinking_delta", "thinking", event.path("delta").asText(""), state, clientBody);
                state.thinkingDeltaIndexes.add(outputIndex);
            }
            case "response.refusal.delta" -> {
                state.responseOutputSeen = true;
                state.messageFinality.putIfAbsent(state.contentOwners.getOrDefault(outputIndex, outputIndex), true);
                ensureClaudeBlockStarted(textIndex, "text", null, null, state, clientBody);
                writeClaudeContentDelta(textIndex, "text_delta", "text", event.path("delta").asText(""), state, clientBody);
                state.textBuffers.computeIfAbsent(textIndex, ignored -> new StringBuilder()).append(event.path("delta").asText(""));
                state.stopReason = "refusal";
            }
            case "response.output_item.added" -> {
                JsonNode item = event.path("item");
                String itemType = item.path("type").asText("");
                markResponsesOutputItem(item, outputIndex, state);
                if (ResponsesToolCallBridge.isToolCall(itemType)) {
                    rememberResponsesToolCall(outputIndex, item, state);
                    ensureClaudeBlockStarted(
                            outputIndex,
                            "tool_use",
                            ResponsesToolCallBridge.toClaudeToolUseId(item),
                            item.path("name").asText(""),
                            item.get("caller"),
                            state,
                            clientBody
                    );
                    state.toolCallSeen = true;
                } else if (isResponsesCompactionType(itemType)) {
                    state.addedCompactionItems.put(outputIndex, item.deepCopy());
                }
            }
            case "response.function_call_arguments.delta", "response.custom_tool_call_input.delta" ->
                    handleResponsesToolInputDelta(event, outputIndex, state, clientBody);
            case "response.function_call_arguments.done", "response.custom_tool_call_input.done" ->
                    handleResponsesToolInputDone(event, outputIndex, state, clientBody);
            case "response.output_text.done" -> {
                if (state.textBuffers.isEmpty() || state.textBuffers.containsKey(textIndex)) {
                    writeResponsesTextFallback(textIndex, event.path("text").asText(""), false, state, clientBody);
                }
            }
            case "response.refusal.done" -> writeResponsesTextFallback(
                    textIndex,
                    event.path("refusal").asText(event.path("text").asText("")),
                    true,
                    state,
                    clientBody
            );
            case "response.content_part.done" -> handleResponsesContentPartDone(
                    event.path("part"), textIndex, state, clientBody);
            case "response.output_text.annotation.added" -> {
                int annotationIndex = event.path("annotation_index").asInt(0);
                state.pendingAnnotations.computeIfAbsent(textIndex, ignored -> new TreeMap<>())
                        .put(annotationIndex, event.path("annotation").deepCopy());
            }
            case "response.reasoning_summary_text.done" -> writeResponsesSummaryText(
                    outputIndex, event.path("summary_index").asInt(0), event.path("text").asText(""),
                    false, state, clientBody);
            case "response.reasoning_text.done" ->
                    writeResponsesThinkingFallback(
                            outputIndex, event.path("text").asText(""), state, clientBody);
            case "response.reasoning_summary_part.added", "response.reasoning_summary_part.done" -> {
                JsonNode part = event.path("part");
                if ("summary_text".equals(part.path("type").asText(""))) {
                    writeResponsesSummaryText(
                            outputIndex, event.path("summary_index").asInt(0), part.path("text").asText(""),
                            false, state, clientBody);
                }
            }
            case "response.output_item.done" -> handleResponsesOutputItemDone(
                    event.path("item"), outputIndex, state, clientBody);
            case "response.completed", "response.done", "response.incomplete" ->
                    recordResponsesCompletion(event.path("response"), state, clientBody);
            case "response.failed", "response.cancelled", "response.canceled" ->
                    throw responsesStreamFailure(event);
            case "error", "response.error" -> throw new IOException("OpenAI Responses stream failed: "
                    + event.path("error").path("message").asText(event.path("message").asText("unknown error")));
            default -> {
            }
        }
    }

    private void rememberResponsesToolCall(int outputIndex, JsonNode item, ResponsesStreamState state) {
        state.toolNames.put(outputIndex, item.path("name").asText(""));
        if (item.hasNonNull("call_id") && !item.path("call_id").asText().isBlank()) {
            state.toolCallIds.put(outputIndex, item.path("call_id").asText());
        }
        if (item.hasNonNull("namespace")) {
            state.toolNamespaces.put(outputIndex, item.path("namespace").asText());
        }
    }

    private void markResponsesOutputItem(JsonNode item, int outputIndex, ResponsesStreamState state) {
        String itemType = item.path("type").asText("");
        if (itemType == null || itemType.isBlank()) {
            return;
        }
        state.responseOutputSeen = true;
        if ("message".equals(itemType)) {
            if (item.hasNonNull("phase")) {
                state.messageFinality.put(outputIndex, !"commentary".equals(item.path("phase").asText("")));
            } else {
                state.messageFinality.putIfAbsent(outputIndex, true);
            }
        }
    }

    private void handleResponsesToolInputDelta(
            JsonNode event,
            int outputIndex,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        boolean custom = "response.custom_tool_call_input.delta".equals(event.path("type").asText(""));
        String name = event.path("name").asText(state.toolNames.getOrDefault(outputIndex, ""));
        String callId = event.path("call_id").asText(state.toolCallIds.getOrDefault(outputIndex, ""));
        ObjectNode item = responsesToolItem(custom, callId, name);
        if (event.hasNonNull("namespace")) {
            item.set("namespace", event.get("namespace"));
        }
        rememberResponsesToolCall(outputIndex, item, state);
        String delta = event.path("delta").asText("");
        state.toolInputBuffers.computeIfAbsent(outputIndex, ignored -> new StringBuilder()).append(delta);
        state.toolCallSeen = true;
        if (name.isBlank() || callId.isBlank()) {
            return;
        }
        ensureClaudeBlockStarted(
                outputIndex,
                "tool_use",
                ResponsesToolCallBridge.toClaudeToolUseId(item),
                name,
                event.get("caller"),
                state,
                clientBody
        );
        if (!custom && !name.isBlank() && !"Read".equals(name) && !delta.isEmpty()
                && !state.toolNamespaces.containsKey(outputIndex)) {
            String pending = state.toolInputBuffers.get(outputIndex).toString()
                    .substring(state.emittedToolInputLengths.getOrDefault(outputIndex, 0));
            writeClaudeContentDelta(
                    outputIndex, "input_json_delta", "partial_json", pending, state, clientBody);
            state.toolInputDeltaIndexes.add(outputIndex);
            state.emittedToolInputLengths.put(outputIndex, state.toolInputBuffers.get(outputIndex).length());
        }
    }

    private void handleResponsesToolInputDone(
            JsonNode event,
            int outputIndex,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        boolean custom = event.path("type").asText("").contains("custom_tool_call");
        String name = event.path("name").asText(state.toolNames.getOrDefault(outputIndex, ""));
        String callId = event.path("call_id").asText(state.toolCallIds.getOrDefault(outputIndex, ""));
        ObjectNode item = responsesToolItem(custom, callId, name);
        if (event.hasNonNull("namespace")) {
            item.set("namespace", event.get("namespace"));
        }
        rememberResponsesToolCall(outputIndex, item, state);
        String rawInput = custom ? event.path("input").asText("") : event.path("arguments").asText("");
        if (name.isBlank() || callId.isBlank()) {
            if (!rawInput.isEmpty()) state.toolInputBuffers.put(outputIndex, new StringBuilder(rawInput));
            return; // item_id identifies the output item, not the callable tool invocation.
        }
        ensureClaudeBlockStarted(
                outputIndex,
                "tool_use",
                ResponsesToolCallBridge.toClaudeToolUseId(item),
                name,
                event.get("caller"),
                state,
                clientBody
        );
        emitCompletedResponsesToolInput(outputIndex, name, rawInput, custom, state, clientBody);
    }

    private void emitCompletedResponsesToolInput(
            int outputIndex,
            String name,
            String rawInput,
            boolean custom,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        if (state.toolInputCompletedIndexes.contains(outputIndex)) {
            return;
        }
        String buffered = state.toolInputBuffers.getOrDefault(outputIndex, new StringBuilder()).toString();
        String completeInput = rawInput == null || rawInput.isBlank() ? buffered : rawInput;
        try {
            String sanitized = ResponsesToolCallBridge.toClaudeToolInputJson(
                    objectMapper, name, completeInput, custom);
            if (custom || "Read".equals(name) || !state.toolInputDeltaIndexes.contains(outputIndex)) {
                writeClaudeContentDelta(
                        outputIndex, "input_json_delta", "partial_json", sanitized, state, clientBody);
            } else {
                String emitted = buffered.substring(0, state.emittedToolInputLengths.getOrDefault(outputIndex, 0));
                if (!completeInput.startsWith(emitted)) {
                    throw new IOException("OpenAI Responses completed tool input differs from emitted deltas");
                }
                String remaining = completeInput.substring(emitted.length());
                if (!remaining.isEmpty()) {
                    writeClaudeContentDelta(outputIndex, "input_json_delta", "partial_json", remaining, state, clientBody);
                }
            }
        } catch (ProtocolConversionException exception) {
            throw new IOException("OpenAI Responses tool input cannot be converted to Claude", exception);
        }
        state.toolInputCompletedIndexes.add(outputIndex);
    }

    private ObjectNode responsesToolItem(boolean custom, String callId, String name) {
        ObjectNode item = objectNode();
        item.put("type", custom ? "custom_tool_call" : "function_call");
        item.put("call_id", callId);
        item.put("name", name);
        return item;
    }

    private void handleResponsesContentPartDone(
            JsonNode part,
            int outputIndex,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        String partType = part.path("type").asText("");
        if ("output_text".equals(partType)) {
            writeResponsesTextFallback(outputIndex, part.path("text").asText(""), false, state, clientBody);
            if (part.path("annotations").isArray()) {
                for (int index = 0; index < part.path("annotations").size(); index++) {
                    state.pendingAnnotations.computeIfAbsent(outputIndex, ignored -> new TreeMap<>())
                            .put(index, part.path("annotations").get(index));
                }
            }
            writeResponsesCitations(outputIndex, state, clientBody);
        } else if ("refusal".equals(partType)) {
            writeResponsesTextFallback(
                    outputIndex,
                    part.path("refusal").asText(part.path("text").asText("")),
                    true,
                    state,
                    clientBody
            );
        }
    }

    private void writeResponsesTextFallback(
            int outputIndex,
            String text,
            boolean refusal,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        state.responseOutputSeen = true;
        state.messageFinality.putIfAbsent(state.contentOwners.getOrDefault(outputIndex, outputIndex), true);
        if (text == null || text.isEmpty()) {
            if (refusal) {
                state.stopReason = "refusal";
            }
            return;
        }
        StringBuilder emitted = state.textBuffers.computeIfAbsent(outputIndex, ignored -> new StringBuilder());
        if (!text.startsWith(emitted.toString())) {
            return; // Already delivered deltas cannot be replaced by a divergent snapshot.
        }
        String remaining = text.substring(emitted.length());
        if (remaining.isEmpty()) {
            if (refusal) state.stopReason = "refusal";
            return;
        }
        ensureClaudeBlockStarted(outputIndex, "text", null, null, state, clientBody);
        writeClaudeContentDelta(outputIndex, "text_delta", "text", remaining, state, clientBody);
        emitted.append(remaining);
        if (refusal) {
            state.stopReason = "refusal";
        }
    }

    private void writeResponsesCitations(int index, ResponsesStreamState state, OutputStream clientBody) throws IOException {
        Map<Integer, JsonNode> annotations = state.pendingAnnotations.get(index);
        if (annotations == null) return;
        String text = state.textBuffers.getOrDefault(index, new StringBuilder()).toString();
        Set<JsonNode> emitted = state.emittedAnnotations.computeIfAbsent(index, ignored -> new HashSet<>());
        for (JsonNode annotation : annotations.values()) {
            if (emitted.contains(annotation)) continue;
            ObjectNode citation = ResponsesCitationBridge.toClaude(objectMapper, annotation, text).orElse(null);
            if (citation == null) continue;
            ensureClaudeBlockStarted(index, "text", null, null, state, clientBody);
            ObjectNode event = objectNode().put("type", "content_block_delta").put("index", state.claudeIndexFor(index));
            event.set("delta", objectNode().put("type", "citations_delta").set("citation", citation));
            writeSse(clientBody, "content_block_delta", event);
            emitted.add(annotation);
        }
    }

    private void writeResponsesSummaryText(
            int outputIndex,
            int summaryIndex,
            String text,
            boolean delta,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        if (text.isEmpty()) {
            return;
        }
        String key = outputIndex + ":" + summaryIndex;
        StringBuilder emitted = state.summaryTextBuffers.computeIfAbsent(key, ignored -> new StringBuilder());
        String pending = text;
        if (!delta) {
            if (!text.startsWith(emitted.toString())) {
                log.warn("event=responses_summary_completion_mismatch outputIndex={} summaryIndex={}",
                        outputIndex, summaryIndex);
                return;
            }
            pending = text.substring(emitted.length());
        }
        if (pending.isEmpty()) {
            return;
        }
        ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
        writeClaudeContentDelta(outputIndex, "thinking_delta", "thinking", pending, state, clientBody);
        emitted.append(pending);
        state.thinkingDeltaIndexes.add(outputIndex);
    }

    private void writeResponsesThinkingFallback(
            int outputIndex,
            String thinking,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        if (thinking == null || thinking.isEmpty() || state.thinkingDeltaIndexes.contains(outputIndex)) {
            return;
        }
        ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
        writeClaudeContentDelta(
                outputIndex, "thinking_delta", "thinking", thinking, state, clientBody);
        state.thinkingDeltaIndexes.add(outputIndex);
    }

    private void handleResponsesOutputItemDone(
            JsonNode item,
            int outputIndex,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        String itemType = item.path("type").asText("");
        if (state.completedOutputIndexes.contains(outputIndex)) {
            return;
        }
        if (isResponsesCompactionType(itemType)) {
            state.addedCompactionItems.remove(outputIndex);
        }
        markResponsesOutputItem(item, outputIndex, state);
        state.completedOutputIndexes.add(outputIndex);
        try {
            if (ClaudeClientToolSearchBridge.isClientSearchCall(item)) {
                item = ClaudeClientToolSearchBridge.asFunctionCall(item);
                itemType = "function_call";
            }
            if (ResponsesToolCallBridge.isToolCall(itemType)) {
                rememberResponsesToolCall(outputIndex, item, state);
                ensureClaudeBlockStarted(
                        outputIndex,
                        "tool_use",
                        ResponsesToolCallBridge.toClaudeToolUseId(item),
                        item.path("name").asText(""),
                        item.get("caller"),
                        state,
                        clientBody
                );
                String rawInput = "custom_tool_call".equals(itemType)
                        ? item.path("input").asText("")
                        : item.path("arguments").asText("");
                emitCompletedResponsesToolInput(
                        outputIndex,
                        item.path("name").asText(""),
                        rawInput,
                        "custom_tool_call".equals(itemType),
                        state,
                        clientBody
                );
                state.toolCallSeen = true;
            } else if ("web_search_call".equals(itemType)) {
                for (ObjectNode block : ResponsesWebSearch.blocks(item)) {
                    int index = state.nextAuxiliaryClaudeIndex();
                    writeClaudeAuxiliaryBlockStart(index, block, clientBody);
                    writeClaudeAuxiliaryBlockStop(index, clientBody);
                }
            } else if ("message".equals(itemType)) {
                handleResponsesCompletionFallbackItem(item, outputIndex, state, clientBody);
            } else if ("reasoning".equals(itemType)) {
                JsonNode bridgedBlock = ClaudeThinkingStateBridge.decode(
                        objectMapper, item.path("encrypted_content").asText("")).orElse(null);
                if (bridgedBlock instanceof ObjectNode redacted && "redacted_thinking".equals(redacted.path("type").asText())) {
                    // The encrypted item is only available at completion. A redacted block is
                    // atomic in Messages, so wait for its data before emitting its start.
                    stopClaudeBlock(outputIndex, state, clientBody);
                    int index = state.nextAuxiliaryClaudeIndex();
                    writeClaudeAuxiliaryBlockStart(index, redacted, clientBody);
                    writeClaudeAuxiliaryBlockStop(index, clientBody);
                } else if (bridgedBlock != null && "thinking".equals(bridgedBlock.path("type").asText(""))) {
                    // Round trip: restore the native Claude signature tunneled
                    // through reasoning.encrypted_content.
                    ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
                    writeResponsesThinkingFallback(
                            outputIndex, bridgedBlock.path("thinking").asText(""), state, clientBody);
                    writeClaudeContentDelta(
                            outputIndex, "signature_delta", "signature",
                            bridgedBlock.path("signature").asText(""), state, clientBody);
                } else {
                    ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
                    JsonNode summary = item.path("summary");
                    for (int summaryIndex = 0; summaryIndex < summary.size(); summaryIndex++) {
                        writeResponsesSummaryText(outputIndex, summaryIndex,
                                summary.get(summaryIndex).path("text").asText(""), false, state, clientBody);
                    }
                    writeResponsesThinkingFallback(outputIndex, ResponsesReasoningBridge.summaryText(item), state, clientBody);
                    var signature = ResponsesReasoningBridge.encode(objectMapper, item);
                    if (signature.isPresent()) {
                        writeClaudeContentDelta(outputIndex, "signature_delta", "signature", signature.get(), state, clientBody);
                    }
                }
            } else if (isResponsesCompactionType(itemType)) {
                ObjectNode normalizedItem = (ObjectNode) item.deepCopy();
                normalizedItem.put("type", "compaction");
                writeOpaqueThinkingBlock(outputIndex, normalizedItem,
                        RESPONSES_COMPACTION_PLACEHOLDER,
                        "OpenAI Responses compaction item is missing state",
                        state, clientBody);
                stopClaudeBlock(outputIndex, state, clientBody);
                writeClaudeAuxiliaryText(compactionVisibleText(item), state, clientBody);
            } else if ("program".equals(itemType)) {
                writeOpaqueThinkingBlock(outputIndex, item,
                        RESPONSES_OPAQUE_STATE_PLACEHOLDER,
                        "OpenAI Responses program item is missing state",
                        state, clientBody);
                stopClaudeBlock(outputIndex, state, clientBody);
                writeClaudeProgramServerTool(item, state, clientBody);
                return;
            } else if ("program_output".equals(itemType)) {
                writeOpaqueThinkingBlock(outputIndex, item,
                        RESPONSES_OPAQUE_STATE_PLACEHOLDER,
                        "OpenAI Responses program output item is missing state",
                        state, clientBody);
                stopClaudeBlock(outputIndex, state, clientBody);
                writeClaudeProgramResult(item, state, clientBody);
                return;
            } else if (!"message".equals(itemType) && !itemType.isBlank()) {
                writeOpaqueThinkingBlock(outputIndex, item,
                        RESPONSES_OPAQUE_STATE_PLACEHOLDER,
                        "OpenAI Responses output item is missing state",
                        state, clientBody);
            }
        } catch (ProtocolConversionException exception) {
            throw new IOException("OpenAI Responses output item cannot be converted to Claude", exception);
        }
        stopClaudeBlock(outputIndex, state, clientBody);
    }

    private void writeOpaqueThinkingBlock(
            int outputIndex,
            JsonNode item,
            String placeholder,
            String errorMessage,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        ensureClaudeBlockStarted(outputIndex, "thinking", null, null, state, clientBody);
        writeResponsesThinkingFallback(outputIndex, placeholder, state, clientBody);
        String signature = ResponsesReasoningBridge.encodeItem(objectMapper, item)
                .orElseThrow(() -> new IOException(errorMessage));
        writeClaudeContentDelta(
                outputIndex, "signature_delta", "signature", signature, state, clientBody);
    }

    private boolean isResponsesCompactionType(String type) {
        return ResponsesProtocolConstants.isCompactionType(type);
    }

    private void writeClaudeProgramServerTool(
            JsonNode item,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        int index = state.nextAuxiliaryClaudeIndex();
        String toolId = ResponsesProgrammaticToolBridge.toClaudeProgramToolId(
                item.path("call_id").asText(""));
        ObjectNode contentBlock = objectNode();
        contentBlock.put("type", "server_tool_use");
        contentBlock.put("id", toolId);
        contentBlock.put("name", "code_execution");
        contentBlock.set("input", objectNode());
        writeClaudeAuxiliaryBlockStart(index, contentBlock, clientBody);

        ObjectNode input = objectNode();
        input.put("code", item.path("code").asText(""));
        ObjectNode delta = objectNode();
        delta.put("type", "input_json_delta");
        delta.put("partial_json", objectMapper.writeValueAsString(input));
        ObjectNode event = objectNode();
        event.put("type", "content_block_delta");
        event.put("index", index);
        event.set("delta", delta);
        writeSse(clientBody, "content_block_delta", event);
        writeClaudeAuxiliaryBlockStop(index, clientBody);
    }

    private void writeClaudeProgramResult(
            JsonNode item,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        int index = state.nextAuxiliaryClaudeIndex();
        boolean completed = "completed".equals(item.path("status").asText(""));
        ObjectNode contentBlock = objectNode();
        contentBlock.put("type", "code_execution_tool_result");
        contentBlock.put(
                "tool_use_id",
                ResponsesProgrammaticToolBridge.toClaudeProgramToolId(
                        item.path("call_id").asText(""))
        );
        ObjectNode result = objectNode();
        result.put("type", "code_execution_result");
        result.put("stdout", item.path("result").asText(""));
        result.put("stderr", completed ? "" : "Program did not complete.");
        result.put("return_code", completed ? 0 : 1);
        result.set("content", objectMapper.createArrayNode());
        contentBlock.set("content", result);
        writeClaudeAuxiliaryBlockStart(index, contentBlock, clientBody);
        writeClaudeAuxiliaryBlockStop(index, clientBody);
    }

    private void writeClaudeAuxiliaryBlockStart(
            int index,
            ObjectNode contentBlock,
            OutputStream clientBody
    ) throws IOException {
        ObjectNode event = objectNode();
        event.put("type", "content_block_start");
        event.put("index", index);
        event.set("content_block", contentBlock);
        writeSse(clientBody, "content_block_start", event);
    }

    private void writeClaudeAuxiliaryText(
            String text,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        int index = state.nextAuxiliaryClaudeIndex();
        ObjectNode contentBlock = objectNode();
        contentBlock.put("type", "text");
        contentBlock.put("text", "");
        writeClaudeAuxiliaryBlockStart(index, contentBlock, clientBody);
        ObjectNode delta = objectNode();
        delta.put("type", "text_delta");
        delta.put("text", text);
        ObjectNode event = objectNode();
        event.put("type", "content_block_delta");
        event.put("index", index);
        event.set("delta", delta);
        writeSse(clientBody, "content_block_delta", event);
        writeClaudeAuxiliaryBlockStop(index, clientBody);
    }

    private String compactionVisibleText(JsonNode item) {
        JsonNode summary = item.path("summary");
        if (summary.isArray()) {
            for (JsonNode part : summary) {
                String text = part.path("text").asText("");
                if ("summary_text".equals(part.path("type").asText("")) && !text.isBlank()) {
                    return text;
                }
            }
        }
        return RESPONSES_COMPACTION_VISIBLE_TEXT;
    }

    private void writeClaudeAuxiliaryBlockStop(int index, OutputStream clientBody) throws IOException {
        ObjectNode event = objectNode();
        event.put("type", "content_block_stop");
        event.put("index", index);
        writeSse(clientBody, "content_block_stop", event);
    }

    private IOException responsesStreamFailure(JsonNode event) {
        JsonNode response = event.path("response");
        String message = response.path("error").path("message").asText("");
        if (message.isBlank()) {
            message = event.path("error").path("message").asText(event.path("message").asText("unknown error"));
        }
        return new IOException("OpenAI Responses stream failed: " + message);
    }

    private void writeClaudeMessageStart(OutputStream clientBody, ResponsesStreamState state) throws IOException {
        ObjectNode message = objectNode();
        message.put("id", state.messageId);
        message.put("type", "message");
        message.put("role", "assistant");
        message.put("model", state.clientModel);
        message.set("content", objectMapper.createArrayNode());
        message.putNull("stop_reason");
        message.putNull("stop_sequence");
        message.set("usage", objectNode().put("input_tokens", 0).put("output_tokens", 0));
        ObjectNode event = objectNode();
        event.put("type", "message_start");
        event.set("message", message);
        writeSse(clientBody, "message_start", event);
        state.messageStarted = true;
    }

    private void ensureClaudeBlockStarted(int index, String type, String id, String name,
                                          ResponsesStreamState state, OutputStream clientBody) throws IOException {
        ensureClaudeBlockStarted(index, type, id, name, null, state, clientBody);
    }

    private void ensureClaudeBlockStarted(
            int index,
            String type,
            String id,
            String name,
            JsonNode caller,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        int claudeIndex = state.claudeIndexFor(index);
        if (state.blockTypes.containsKey(claudeIndex)) {
            return;
        }
        ObjectNode block = objectNode();
        block.put("type", type);
        if ("text".equals(type)) {
            block.put("text", "");
        } else if ("thinking".equals(type)) {
            block.put("thinking", "");
        } else {
            block.put("id", id == null ? "" : id);
            block.put("name", name == null ? "" : name);
            String namespace = state.toolNamespaces.get(index);
            if (namespace != null) {
                block.put("toolset_name", namespace);
            }
            block.set("input", objectNode());
            try {
                ObjectNode claudeCaller = ResponsesProgrammaticToolBridge.toClaudeCaller(
                        objectMapper, caller);
                if (claudeCaller != null) {
                    block.set("caller", claudeCaller);
                }
            } catch (ProtocolConversionException exception) {
                throw new IOException("OpenAI Responses tool caller cannot be converted to Claude", exception);
            }
        }
        ObjectNode event = objectNode();
        event.put("type", "content_block_start");
        event.put("index", claudeIndex);
        event.set("content_block", block);
        writeSse(clientBody, "content_block_start", event);
        state.blockTypes.put(claudeIndex, type);
    }

    private void writeClaudeContentDelta(int index, String deltaType, String valueField, String value,
                                         ResponsesStreamState state, OutputStream clientBody) throws IOException {
        ObjectNode delta = objectNode();
        delta.put("type", deltaType);
        delta.put(valueField, value);
        ObjectNode event = objectNode();
        event.put("type", "content_block_delta");
        event.put("index", state.claudeIndexFor(index));
        event.set("delta", delta);
        writeSse(clientBody, "content_block_delta", event);
    }

    private void stopClaudeBlock(int index, ResponsesStreamState state, OutputStream clientBody) throws IOException {
        Integer claudeIndex = state.claudeIndexes.get(index);
        if (claudeIndex == null) {
            return;
        }
        if (!state.blockTypes.containsKey(claudeIndex) || state.stoppedBlocks.containsKey(claudeIndex)) {
            return;
        }
        writeResponsesCitations(index, state, clientBody);
        ObjectNode event = objectNode();
        event.put("type", "content_block_stop");
        event.put("index", claudeIndex);
        writeSse(clientBody, "content_block_stop", event);
        state.stoppedBlocks.put(claudeIndex, true);
    }

    private void recordResponsesCompletion(
            JsonNode response,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        String status = response.path("status").asText("");
        if ("failed".equals(status) || "cancelled".equals(status) || "canceled".equals(status)) {
            String message = response.path("error").path("message").asText("unknown error");
            throw new IOException("OpenAI Responses stream failed: " + message);
        }
        JsonNode usage = response.path("usage");
        if (!usage.isMissingNode() && !usage.isNull()) {
            state.usage = OpenAIResponsesUsageExtractor.extractUsage(usage);
        }
        JsonNode output = response.path("output");
        // Some providers omit reasoning items in the terminal array and renumber messages.
        // Restrict recovery to already matched parts, unless no text streamed at all.
        state.terminalTextKeys = Set.copyOf(state.textBuffers.keySet());
        if (output.isArray()) {
            for (int outputIndex = 0; outputIndex < output.size(); outputIndex++) {
                JsonNode item = output.get(outputIndex);
                markResponsesOutputItem(item, outputIndex, state);
                if (!state.completedOutputIndexes.contains(outputIndex)) {
                    handleResponsesCompletionFallbackItem(item, outputIndex, state, clientBody);
                }
            }
        }
        for (Map.Entry<Integer, JsonNode> entry : new HashMap<>(state.addedCompactionItems).entrySet()) {
            if (!state.completedOutputIndexes.contains(entry.getKey())) {
                handleResponsesOutputItemDone(entry.getValue(), entry.getKey(), state, clientBody);
            }
        }
        state.stopReason = ResponsesStopReason.resolve(response, state.toolCallSeen, "refusal".equals(state.stopReason),
                state.responseOutputSeen && !state.messageFinality.containsValue(true));
        state.terminalEventSeen = true;
    }

    private void handleResponsesCompletionFallbackItem(
            JsonNode item,
            int outputIndex,
            ResponsesStreamState state,
            OutputStream clientBody
    ) throws IOException {
        if (!"message".equals(item.path("type").asText(""))) {
            handleResponsesOutputItemDone(item, outputIndex, state, clientBody);
            return;
        }
        JsonNode content = item.path("content");
        if (content.isArray()) {
            for (int contentIndex = 0; contentIndex < content.size(); contentIndex++) {
                int blockIndex = state.contentIndexFor(outputIndex, contentIndex);
                if (!state.terminalTextKeys.isEmpty() && !state.terminalTextKeys.contains(blockIndex)
                        && "output_text".equals(content.get(contentIndex).path("type").asText())) {
                    continue;
                }
                handleResponsesContentPartDone(content.get(contentIndex), blockIndex, state, clientBody);
                stopClaudeBlock(blockIndex, state, clientBody);
            }
        }
        state.completedOutputIndexes.add(outputIndex);
        stopClaudeBlock(outputIndex, state, clientBody);
    }

    private void finishResponsesToClaude(ResponsesStreamState state, OutputStream clientBody) throws IOException {
        for (Integer index : state.claudeIndexes.keySet()) {
            stopClaudeBlock(index, state, clientBody);
        }
        ObjectNode event = objectNode();
        event.put("type", "message_delta");
        ObjectNode delta = objectNode();
        delta.put("stop_reason", state.stopReason);
        delta.putNull("stop_sequence");
        event.set("delta", delta);
        if (state.usage != null && state.usage.usageKnown()) {
            event.set("usage", claudeUsage(state.usage));
        }
        writeSse(clientBody, "message_delta", event);
        writeSse(clientBody, "message_stop", objectNode().put("type", "message_stop"));
    }

    private void writeSse(OutputStream outputStream, String eventName, JsonNode data) throws IOException {
        outputStream.write(("event: " + eventName + "\n").getBytes(StandardCharsets.UTF_8));
        outputStream.write(("data: " + objectMapper.writeValueAsString(data) + "\n\n").getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    private ObjectNode objectNode() {
        return objectMapper.createObjectNode();
    }

    private static final class ResponsesStreamState {
        private final String clientModel;
        private final String messageId = ClaudeMessageIds.create();
        private boolean messageStarted;
        private boolean toolCallSeen;
        private boolean terminalEventSeen;
        private boolean responseOutputSeen;
        private final Map<Integer, Boolean> messageFinality = new HashMap<>();
        private String stopReason = "end_turn";
        private UnifiedTokenUsage usage;
        private int nextClaudeIndex;
        private int nextContentIndex = -1;
        private final Map<String, Integer> contentIndexes = new HashMap<>();
        private final Map<Integer, Integer> contentOwners = new HashMap<>();
        private final Map<Integer, String> blockTypes = new HashMap<>();
        private final Map<Integer, Boolean> stoppedBlocks = new HashMap<>();
        private final Map<Integer, Integer> claudeIndexes = new HashMap<>();
        private final Map<Integer, String> toolNames = new HashMap<>();
        private final Map<Integer, String> toolCallIds = new HashMap<>();
        private final Map<Integer, String> toolNamespaces = new HashMap<>();
        private final Map<Integer, StringBuilder> toolInputBuffers = new HashMap<>();
        private final Map<Integer, Integer> emittedToolInputLengths = new HashMap<>();
        private final Map<Integer, StringBuilder> textBuffers = new HashMap<>();
        private Set<Integer> terminalTextKeys = Set.of();
        private final Map<Integer, Map<Integer, JsonNode>> pendingAnnotations = new HashMap<>();
        private final Map<Integer, Set<JsonNode>> emittedAnnotations = new HashMap<>();
        private final Map<Integer, JsonNode> addedCompactionItems = new HashMap<>();
        private final Set<Integer> toolInputDeltaIndexes = new HashSet<>();
        private final Set<Integer> toolInputCompletedIndexes = new HashSet<>();
        private final Set<Integer> thinkingDeltaIndexes = new HashSet<>();
        private final Map<String, StringBuilder> summaryTextBuffers = new HashMap<>();
        private final Set<Integer> completedOutputIndexes = new HashSet<>();

        private ResponsesStreamState(String clientModel) {
            this.clientModel = clientModel;
        }

        private int contentIndexFor(int outputIndex, int contentIndex) {
            if (contentIndex == 0) {
                return outputIndex;
            }
            String key = outputIndex + ":" + contentIndex;
            return contentIndexes.computeIfAbsent(key, ignored -> {
                int assigned = nextContentIndex--;
                contentOwners.put(assigned, outputIndex);
                return assigned;
            });
        }

        private int claudeIndexFor(int responseOutputIndex) {
            Integer existing = claudeIndexes.get(responseOutputIndex);
            if (existing != null) {
                return existing;
            }
            int assigned = nextClaudeIndex++;
            claudeIndexes.put(responseOutputIndex, assigned);
            return assigned;
        }

        private int nextAuxiliaryClaudeIndex() {
            return nextClaudeIndex++;
        }
    }

    private static final class ChatToClaudeStreamState {
        private final String model;
        private boolean messageStartSent;
        private int blockIndex;
        private boolean textBlockOpen;
        private boolean reasoningBlockOpen;
        private final Map<Integer, String> toolCallIds = new HashMap<>();
        private final Map<Integer, String> toolCallNames = new HashMap<>();
        private final Map<Integer, Integer> blockToToolIndex = new HashMap<>();
        private final Map<Integer, StringBuilder> pendingToolArguments = new HashMap<>();
        private final Set<Integer> announcedToolCalls = new HashSet<>();
        private final Set<Integer> openToolBlocks = new HashSet<>();
        private final Set<Integer> toolBlocksWithArguments = new HashSet<>();
        private long inputTokens;
        private long outputTokens;
        private long cacheCreationInputTokens;
        private long cacheReadInputTokens;
        private String stopReason = "end_turn";

        private ChatToClaudeStreamState(String model) {
            this.model = model;
        }
    }

    private static final class ClaudeToChatStreamState {
        private final String model;
        private final String chatId;
        private final long created;
        private boolean roleSent;
        private int toolCallIndex;
        private final Map<Integer, Integer> blockToToolIndex = new HashMap<>();
        private long inputTokens;
        private long outputTokens;
        private long cacheCreationInputTokens;
        private long cacheReadInputTokens;

        private ClaudeToChatStreamState(String model) {
            this.model = model;
            this.chatId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            this.created = Instant.now().getEpochSecond();
        }
    }

    // ==================== Chat ↔ Claude streaming ====================

    private UnifiedTokenUsage transformChatToClaude(String model, InputStream upstreamBody,
                                                     OutputStream clientBody, ProtocolType clientProtocol) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(upstreamBody, StandardCharsets.UTF_8));
        ChatToClaudeStreamState state = new ChatToClaudeStreamState(model);

        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.startsWith("data: ")) continue;
            String data = line.substring(6).trim();
            if ("[DONE]".equals(data)) break;

            JsonNode chunk;
            try {
                chunk = objectMapper.readTree(data);
            } catch (JsonProcessingException e) {
                log.warn("Skipping malformed Chat SSE chunk: {}", data.length() > 200 ? data.substring(0, 200) : data, e);
                continue;
            }

            handleChatChunkForClaude(chunk, state, clientBody);
        }

        // Close any open blocks
        if (state.textBlockOpen || state.reasoningBlockOpen) {
            writeSse(clientBody, "content_block_stop", objectNode().put("type", "content_block_stop").put("index", state.blockIndex));
            state.blockIndex++;
        }
        // 名字始终未到的工具调用按兜底名宣告，避免丢弃已缓冲的参数并保证块闭合
        for (Integer tcIndex : state.blockToToolIndex.keySet().stream().sorted().toList()) {
            if (!state.announcedToolCalls.contains(tcIndex)) {
                if (!state.toolCallNames.containsKey(tcIndex)) {
                    log.warn("Chat stream tool call {} ended without a function name, announcing with fallback name", tcIndex);
                    state.toolCallNames.put(tcIndex, "unknown_tool");
                }
                announceClaudeToolCall(state, tcIndex, clientBody);
            }
        }
        closeOpenClaudeToolBlocks(state, clientBody);

        // Emit message_delta with stop_reason and usage
        ObjectNode msgDelta = objectNode();
        msgDelta.put("type", "message_delta");
        ObjectNode deltaNode = objectNode();
        deltaNode.put("stop_reason", state.stopReason);
        msgDelta.set("delta", deltaNode);
        ObjectNode usageNode = objectNode();
        usageNode.put("input_tokens", state.inputTokens);
        usageNode.put("output_tokens", state.outputTokens);
        if (state.cacheCreationInputTokens > 0) {
            usageNode.put("cache_creation_input_tokens", state.cacheCreationInputTokens);
        }
        if (state.cacheReadInputTokens > 0) {
            usageNode.put("cache_read_input_tokens", state.cacheReadInputTokens);
        }
        msgDelta.set("usage", usageNode);
        writeSse(clientBody, "message_delta", msgDelta);

        // Emit message_stop
        writeSse(clientBody, "message_stop", objectNode().put("type", "message_stop"));

        return UnifiedTokenUsage.known(
                state.inputTokens,
                state.outputTokens,
                state.cacheCreationInputTokens,
                state.cacheReadInputTokens);
    }

    private void handleChatChunkForClaude(JsonNode chunk, ChatToClaudeStreamState state,
                                          OutputStream clientBody) throws IOException {
        JsonNode choice = chunk.path("choices").path(0);
        JsonNode delta = choice.path("delta");
        String finishReason = choice.has("finish_reason") && !choice.get("finish_reason").isNull()
                ? choice.get("finish_reason").asText() : null;

        if (!state.messageStartSent) {
            state.messageStartSent = true;
            String msgId = ClaudeMessageIds.preserveOrCreate(chunk.path("id").asText(""));
            ObjectNode msgStart = objectNode();
            msgStart.put("type", "message_start");
            ObjectNode message = objectNode();
            message.put("id", msgId);
            message.put("type", "message");
            message.put("role", "assistant");
            message.set("content", objectMapper.createArrayNode());
            message.put("model", state.model);
            message.put("stop_reason", (String) null);
            message.set("usage", objectNode().put("input_tokens", 0).put("output_tokens", 0));
            msgStart.set("message", message);
            writeSse(clientBody, "message_start", msgStart);
        }

        handleChatReasoningDelta(delta, state, clientBody);
        handleChatTextDelta(delta, state, clientBody);
        handleChatToolCallsDelta(delta, state, clientBody);
        handleChatUsageUpdate(chunk, state);
        mapChatFinishReason(finishReason, state);
    }

    private void handleChatReasoningDelta(JsonNode delta, ChatToClaudeStreamState state,
                                          OutputStream clientBody) throws IOException {
        String reasoningContent = delta.path("reasoning_content").asText(null);
        if (reasoningContent != null && !reasoningContent.isEmpty()) {
            closeOpenClaudeToolBlocks(state, clientBody);
            if (!state.reasoningBlockOpen) {
                if (state.textBlockOpen) {
                    writeSse(clientBody, "content_block_stop", objectNode()
                            .put("type", "content_block_stop").put("index", state.blockIndex));
                    state.textBlockOpen = false;
                    state.blockIndex++;
                }
                ObjectNode blockStart = objectNode();
                blockStart.put("type", "content_block_start");
                blockStart.put("index", state.blockIndex);
                ObjectNode contentBlock = objectNode();
                contentBlock.put("type", "thinking");
                contentBlock.put("thinking", "");
                blockStart.set("content_block", contentBlock);
                writeSse(clientBody, "content_block_start", blockStart);
                state.reasoningBlockOpen = true;
            }
            ObjectNode blockDelta = objectNode();
            blockDelta.put("type", "content_block_delta");
            blockDelta.put("index", state.blockIndex);
            ObjectNode thinkingDelta = objectNode();
            thinkingDelta.put("type", "thinking_delta");
            thinkingDelta.put("thinking", reasoningContent);
            blockDelta.set("delta", thinkingDelta);
            writeSse(clientBody, "content_block_delta", blockDelta);
        }
    }

    private void handleChatTextDelta(JsonNode delta, ChatToClaudeStreamState state,
                                     OutputStream clientBody) throws IOException {
        String content = delta.path("content").asText(null);
        if ((content == null || content.isEmpty()) && delta.path("refusal").isTextual()) {
            content = delta.path("refusal").asText("");
        }
        if (content != null && !content.isEmpty()) {
            closeOpenClaudeToolBlocks(state, clientBody);
            if (state.reasoningBlockOpen) {
                writeSse(clientBody, "content_block_stop", objectNode().put("type", "content_block_stop").put("index", state.blockIndex));
                state.reasoningBlockOpen = false;
                state.blockIndex++;
            }
            if (!state.textBlockOpen) {
                ObjectNode blockStart = objectNode();
                blockStart.put("type", "content_block_start");
                blockStart.put("index", state.blockIndex);
                ObjectNode contentBlock = objectNode();
                contentBlock.put("type", "text");
                contentBlock.put("text", "");
                blockStart.set("content_block", contentBlock);
                writeSse(clientBody, "content_block_start", blockStart);
                state.textBlockOpen = true;
            }
            ObjectNode blockDelta = objectNode();
            blockDelta.put("type", "content_block_delta");
            blockDelta.put("index", state.blockIndex);
            ObjectNode textDelta = objectNode();
            textDelta.put("type", "text_delta");
            textDelta.put("text", content);
            blockDelta.set("delta", textDelta);
            writeSse(clientBody, "content_block_delta", blockDelta);
        }
    }

    private void handleChatToolCallsDelta(JsonNode delta, ChatToClaudeStreamState state,
                                          OutputStream clientBody) throws IOException {
        JsonNode toolCalls = delta.get("tool_calls");
        if (toolCalls != null && toolCalls.isArray()) {
            for (JsonNode tc : toolCalls) {
                int tcIndex = tc.path("index").asInt(0);
                String tcId = tc.path("id").asText(null);
                String tcName = tc.path("function").path("name").asText(null);
                String tcArgs = tc.path("function").path("arguments").asText(null);

                if (!state.blockToToolIndex.containsKey(tcIndex)) {
                    if (state.textBlockOpen) {
                        writeSse(clientBody, "content_block_stop", objectNode()
                                .put("type", "content_block_stop").put("index", state.blockIndex));
                        state.textBlockOpen = false;
                        state.blockIndex++;
                    }
                    if (state.reasoningBlockOpen) {
                        writeSse(clientBody, "content_block_stop", objectNode()
                                .put("type", "content_block_stop").put("index", state.blockIndex));
                        state.reasoningBlockOpen = false;
                        state.blockIndex++;
                    }
                    state.blockToToolIndex.put(tcIndex, state.blockIndex++);
                }

                if (tcId != null && !tcId.isBlank()) {
                    state.toolCallIds.put(tcIndex, tcId);
                }
                if (tcName != null && !tcName.isBlank()) {
                    state.toolCallNames.put(tcIndex, tcName);
                }

                boolean announced = state.announcedToolCalls.contains(tcIndex);
                if (!announced && state.toolCallNames.containsKey(tcIndex)) {
                    announceClaudeToolCall(state, tcIndex, clientBody);
                    announced = true;
                }

                if (tcArgs != null && !tcArgs.isEmpty()) {
                    if (announced) {
                        writeClaudeToolArgumentsDelta(
                                state, state.blockToToolIndex.get(tcIndex), tcArgs, clientBody);
                    } else {
                        state.pendingToolArguments
                                .computeIfAbsent(tcIndex, ignored -> new StringBuilder())
                                .append(tcArgs);
                    }
                }
            }
        }
    }

    private void handleChatUsageUpdate(JsonNode chunk, ChatToClaudeStreamState state) {
        JsonNode usage = chunk.get("usage");
        if (usage != null && !usage.isNull()) {
            JsonNode details = usage.path("prompt_tokens_details");
            state.cacheReadInputTokens = details.path("cached_tokens").asLong(0);
            state.cacheCreationInputTokens = OpenAIChatCompletionsUsageExtractor.cacheWriteTokens(details);
            state.inputTokens = Math.max(0, usage.path("prompt_tokens").asLong(0)
                    - state.cacheReadInputTokens - state.cacheCreationInputTokens);
            state.outputTokens = usage.path("completion_tokens").asLong(0);
        }
    }

    private void mapChatFinishReason(String finishReason, ChatToClaudeStreamState state) {
        if (finishReason != null) {
            boolean hasToolCalls = !state.blockToToolIndex.isEmpty();
            state.stopReason = switch (finishReason) {
                case "length" -> "max_tokens";
                case "tool_calls", "function_call" -> "tool_use";
                case "content_filter" -> hasToolCalls ? "tool_use" : "refusal";
                case "stop" -> hasToolCalls ? "tool_use" : "end_turn";
                default -> hasToolCalls ? "tool_use" : "end_turn";
            };
        }
    }

    private void announceClaudeToolCall(
            ChatToClaudeStreamState state,
            int toolCallIndex,
            OutputStream clientBody
    ) throws IOException {
        int blockIndex = state.blockToToolIndex.get(toolCallIndex);
        String toolCallId = state.toolCallIds.computeIfAbsent(
                toolCallIndex,
                ignored -> "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        ObjectNode blockStart = objectNode();
        blockStart.put("type", "content_block_start");
        blockStart.put("index", blockIndex);
        ObjectNode contentBlock = objectNode();
        contentBlock.put("type", "tool_use");
        contentBlock.put("id", toolCallId);
        contentBlock.put("name", state.toolCallNames.get(toolCallIndex));
        blockStart.set("content_block", contentBlock);
        writeSse(clientBody, "content_block_start", blockStart);
        state.announcedToolCalls.add(toolCallIndex);
        state.openToolBlocks.add(blockIndex);

        StringBuilder pendingArguments = state.pendingToolArguments.remove(toolCallIndex);
        if (pendingArguments != null && !pendingArguments.isEmpty()) {
            writeClaudeToolArgumentsDelta(state, blockIndex, pendingArguments.toString(), clientBody);
        }
    }

    private void writeClaudeToolArgumentsDelta(
            ChatToClaudeStreamState state,
            int blockIndex,
            String arguments,
            OutputStream clientBody
    ) throws IOException {
        state.toolBlocksWithArguments.add(blockIndex);
        ObjectNode blockDelta = objectNode();
        blockDelta.put("type", "content_block_delta");
        blockDelta.put("index", blockIndex);
        ObjectNode inputDelta = objectNode();
        inputDelta.put("type", "input_json_delta");
        inputDelta.put("partial_json", arguments);
        blockDelta.set("delta", inputDelta);
        writeSse(clientBody, "content_block_delta", blockDelta);
    }

    private void closeOpenClaudeToolBlocks(ChatToClaudeStreamState state, OutputStream clientBody) throws IOException {
        for (Integer blockIndex : state.openToolBlocks.stream().sorted().toList()) {
            // 从未收到参数增量的 tool_use 块，闭合前补发空对象，保证客户端能解析出合法 input
            if (!state.toolBlocksWithArguments.contains(blockIndex)) {
                writeClaudeToolArgumentsDelta(state, blockIndex, "{}", clientBody);
            }
            writeSse(clientBody, "content_block_stop",
                    objectNode().put("type", "content_block_stop").put("index", blockIndex));
        }
        state.openToolBlocks.clear();
    }

    private UnifiedTokenUsage transformBedrockInvokeModelToClaude(
            String clientModel, InputStream upstreamBody, OutputStream clientBody) throws IOException {
        ObjectNode accumulatedUsage = objectNode();
        Map<Integer, StringBuilder> structuredOutputBuffers = new HashMap<>();
        boolean messageStopped = false;
        boolean terminalErrorReceived = false;
        BedrockEventStreamReader.BedrockEvent event;
        while ((event = BedrockEventStreamReader.readEvent(upstreamBody)) != null) {
            if ("exception".equals(event.messageType())) {
                String errorPayload = new String(event.payload(), StandardCharsets.UTF_8);
                throw new IOException("Bedrock InvokeModel stream exception ["
                        + event.exceptionType() + "]: " + errorPayload);
            }

            JsonNode payload = objectMapper.readTree(event.payload());
            String base64Bytes = payload.path("chunk").path("bytes")
                    .asText(payload.path("bytes").asText(""));
            if (base64Bytes.isEmpty()) {
                continue;
            }

            JsonNode claudeEvent = objectMapper.readTree(java.util.Base64.getDecoder().decode(base64Bytes));
            String eventType = claudeEvent.path("type").asText("");
            if (eventType.isBlank()) {
                throw new IOException("Bedrock InvokeModel stream chunk is missing the Claude event type");
            }
            if (claudeEvent instanceof ObjectNode claudeObject) {
                BedrockClaudeMessagesResponseSanitizer.removeProviderExtensions(claudeObject);
                if ("message_start".equals(eventType)
                        && claudeObject.path("message") instanceof ObjectNode message) {
                    message.put("model", clientModel);
                    mergeUsage(accumulatedUsage, message.path("usage"));
                }
            }
            mergeUsage(accumulatedUsage, claudeEvent.path("usage"));
            messageStopped = messageStopped || "message_stop".equals(eventType);
            terminalErrorReceived = terminalErrorReceived || "error".equals(eventType);
            if (handleBedrockStructuredOutputEvent(
                    eventType, claudeEvent, structuredOutputBuffers, clientBody)) {
                continue;
            }

            String sseEvent = "event: " + eventType + "\n"
                    + "data: " + objectMapper.writeValueAsString(claudeEvent) + "\n\n";
            clientBody.write(sseEvent.getBytes(StandardCharsets.UTF_8));
            clientBody.flush();
        }
        if (!messageStopped && !terminalErrorReceived) {
            throw new IOException("Bedrock InvokeModel stream ended before the Claude message_stop event");
        }
        return accumulatedUsage.isEmpty()
                ? UnifiedTokenUsage.unknown()
                : ClaudeMessagesUsageExtractor.extractUsageNode(accumulatedUsage);
    }

    private boolean handleBedrockStructuredOutputEvent(
            String eventType,
            JsonNode event,
            Map<Integer, StringBuilder> buffers,
            OutputStream clientBody
    ) throws IOException {
        int index = event.path("index").asInt(-1);
        if ("content_block_start".equals(eventType)
                && BedrockStructuredOutputCompatibility.TOOL_NAME.equals(
                event.at("/content_block/name").asText())) {
            buffers.put(index, new StringBuilder());
            return false;
        }
        StringBuilder buffer = buffers.get(index);
        if (buffer == null) {
            return false;
        }
        if ("content_block_delta".equals(eventType)
                && "input_json_delta".equals(event.at("/delta/type").asText())) {
            buffer.append(event.at("/delta/partial_json").asText());
            return true;
        }
        if (!"content_block_stop".equals(eventType)) {
            return false;
        }
        buffers.remove(index);
        if (buffer.isEmpty()) {
            return false;
        }
        JsonNode wrappedInput = objectMapper.readTree(buffer.toString());
        JsonNode unwrappedInput = BedrockStructuredOutputCompatibility.unwrapInput(wrappedInput);
        ObjectNode deltaEvent = objectNode();
        deltaEvent.put("type", "content_block_delta");
        deltaEvent.put("index", index);
        ObjectNode delta = objectNode();
        delta.put("type", "input_json_delta");
        delta.put("partial_json", objectMapper.writeValueAsString(unwrappedInput));
        deltaEvent.set("delta", delta);
        writeSse(clientBody, "content_block_delta", deltaEvent);
        return false;
    }

    private void mergeUsage(ObjectNode accumulatedUsage, JsonNode usage) {
        if (!usage.isObject()) {
            return;
        }
        usage.fields().forEachRemaining(entry ->
                accumulatedUsage.set(entry.getKey(), entry.getValue().deepCopy()));
    }

    private UnifiedTokenUsage transformClaudeToChat(String model, InputStream upstreamBody,
                                                     OutputStream clientBody) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(upstreamBody, StandardCharsets.UTF_8));
        ClaudeToChatStreamState state = new ClaudeToChatStreamState(model);

        String currentEvent = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("event: ")) {
                currentEvent = line.substring(7).trim();
                continue;
            }
            if (!line.startsWith("data: ")) continue;
            String data = line.substring(6).trim();
            if (data.isEmpty()) continue;

            JsonNode event;
            try {
                event = objectMapper.readTree(data);
            } catch (JsonProcessingException e) {
                log.warn("Skipping malformed Claude SSE event: {}", data.length() > 200 ? data.substring(0, 200) : data, e);
                continue;
            }

            String eventType = currentEvent != null ? currentEvent : event.path("type").asText("");
            currentEvent = null;

            handleClaudeEventForChat(eventType, event, state, clientBody);
        }

        return UnifiedTokenUsage.known(state.inputTokens, state.outputTokens,
                state.cacheCreationInputTokens, state.cacheReadInputTokens);
    }

    private void handleClaudeEventForChat(String eventType, JsonNode event,
                                          ClaudeToChatStreamState state, OutputStream clientBody) throws IOException {
        switch (eventType) {
            case "message_start" -> {
                if (!state.roleSent) {
                    state.roleSent = true;
                    writeChatChunk(clientBody, state.chatId, state.model, state.created,
                            objectNode().put("role", "assistant"), null);
                }
                JsonNode msgUsage = event.path("message").path("usage");
                state.inputTokens = msgUsage.path("input_tokens").asLong(0);
                state.cacheCreationInputTokens = msgUsage.path("cache_creation_input_tokens").asLong(0);
                state.cacheReadInputTokens = msgUsage.path("cache_read_input_tokens").asLong(0);
            }
            case "content_block_delta" -> {
                JsonNode blockDelta = event.path("delta");
                String deltaType = blockDelta.path("type").asText("");
                switch (deltaType) {
                    case "text_delta" -> {
                        ObjectNode d = objectNode();
                        d.put("content", blockDelta.path("text").asText(""));
                        writeChatChunk(clientBody, state.chatId, state.model, state.created, d, null);
                    }
                    case "thinking_delta" -> {
                        ObjectNode d = objectNode();
                        d.put("reasoning_content", blockDelta.path("thinking").asText(""));
                        writeChatChunk(clientBody, state.chatId, state.model, state.created, d, null);
                    }
                    case "input_json_delta" -> {
                        int blockIdx = event.path("index").asInt(0);
                        Integer tcIdx = state.blockToToolIndex.get(blockIdx);
                        if (tcIdx != null) {
                            ObjectNode d = objectNode();
                            ArrayNode tcs = objectMapper.createArrayNode();
                            ObjectNode tc = objectNode();
                            tc.put("index", tcIdx);
                            ObjectNode fn = objectNode();
                            fn.put("arguments", blockDelta.path("partial_json").asText(""));
                            tc.set("function", fn);
                            tcs.add(tc);
                            d.set("tool_calls", tcs);
                            writeChatChunk(clientBody, state.chatId, state.model, state.created, d, null);
                        }
                    }
                }
            }
            case "content_block_start" -> {
                JsonNode contentBlock = event.path("content_block");
                String blockType = contentBlock.path("type").asText("");
                int blockIdx = event.path("index").asInt(0);
                if ("tool_use".equals(blockType)) {
                    state.blockToToolIndex.put(blockIdx, state.toolCallIndex);
                    ObjectNode d = objectNode();
                    ArrayNode tcs = objectMapper.createArrayNode();
                    ObjectNode tc = objectNode();
                    tc.put("index", state.toolCallIndex);
                    tc.put("id", contentBlock.path("id").asText(""));
                    tc.put("type", "function");
                    ObjectNode fn = objectNode();
                    fn.put("name", contentBlock.path("name").asText(""));
                    fn.put("arguments", "");
                    tc.set("function", fn);
                    tcs.add(tc);
                    d.set("tool_calls", tcs);
                    writeChatChunk(clientBody, state.chatId, state.model, state.created, d, null);
                    state.toolCallIndex++;
                }
            }
            case "message_delta" -> {
                JsonNode msgDelta = event.path("delta");
                JsonNode srNode = msgDelta.get("stop_reason");
                String sr = srNode != null && srNode.isTextual() ? srNode.asText() : "";
                boolean hasToolCalls = !state.blockToToolIndex.isEmpty();
                // 未知或缺失的 stop_reason 一律降级为可用的 finish_reason，禁止断流
                String finishReason = switch (sr) {
                    case "end_turn", "stop_sequence", "pause_turn" -> "stop";
                    case "max_tokens", "model_context_window_exceeded" -> "length";
                    case "tool_use" -> "tool_calls";
                    case "refusal" -> "content_filter";
                    default -> {
                        if (sr.isBlank()) {
                            log.warn("Claude stream message_delta missing stop_reason, degrading to default finish_reason");
                        } else {
                            log.warn("Unknown Claude stop_reason in stream: {}, degrading to default finish_reason", sr);
                        }
                        yield hasToolCalls ? "tool_calls" : "stop";
                    }
                };
                JsonNode deltaUsage = event.path("usage");
                state.outputTokens = deltaUsage.path("output_tokens").asLong(state.outputTokens);
                state.inputTokens = deltaUsage.path("input_tokens").asLong(state.inputTokens);
                state.cacheCreationInputTokens = deltaUsage.path("cache_creation_input_tokens")
                        .asLong(state.cacheCreationInputTokens);
                state.cacheReadInputTokens = deltaUsage.path("cache_read_input_tokens")
                        .asLong(state.cacheReadInputTokens);
                writeChatChunk(clientBody, state.chatId, state.model, state.created, objectNode(), finishReason);

                // Write usage chunk
                long promptTokens = state.inputTokens + state.cacheCreationInputTokens + state.cacheReadInputTokens;
                ObjectNode usageChunk = objectNode();
                usageChunk.put("id", state.chatId);
                usageChunk.put("object", "chat.completion.chunk");
                usageChunk.put("created", state.created);
                usageChunk.put("model", state.model);
                ArrayNode choices = objectMapper.createArrayNode();
                usageChunk.set("choices", choices);
                ObjectNode usageNode = objectNode();
                usageNode.put("prompt_tokens", promptTokens);
                usageNode.put("completion_tokens", state.outputTokens);
                usageNode.put("total_tokens", promptTokens + state.outputTokens);
                ObjectNode promptDetails = objectNode();
                promptDetails.put("cached_tokens", state.cacheReadInputTokens);
                promptDetails.put("cache_write_tokens", state.cacheCreationInputTokens);
                usageNode.set("prompt_tokens_details", promptDetails);
                usageChunk.set("usage", usageNode);
                clientBody.write(("data: " + objectMapper.writeValueAsString(usageChunk) + "\n\n").getBytes(StandardCharsets.UTF_8));
                clientBody.flush();
            }
            case "message_stop" -> {
                clientBody.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                clientBody.flush();
            }
        }
    }

    private void writeChatChunk(OutputStream out, String id, String model, long created,
                                ObjectNode delta, String finishReason) throws IOException {
        ObjectNode chunk = objectNode();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", created);
        chunk.put("model", model);
        ArrayNode choices = objectMapper.createArrayNode();
        ObjectNode choice = objectNode();
        choice.put("index", 0);
        choice.set("delta", delta);
        if (finishReason != null) {
            choice.put("finish_reason", finishReason);
        } else {
            choice.putNull("finish_reason");
        }
        choices.add(choice);
        chunk.set("choices", choices);
        out.write(("data: " + objectMapper.writeValueAsString(chunk) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
