package com.api2api.ohs.http.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.api2api.application.credential.ApiCredentialApplicationService;
import com.api2api.application.credential.ModelDailyLimitWindow;
import com.api2api.application.gateway.*;
import com.api2api.domain.channel.model.*;
import com.api2api.domain.channel.repository.ProviderChannelRepository;
import com.api2api.domain.credential.model.ApiCredential;
import com.api2api.domain.credential.model.ApiCredentialId;
import com.api2api.domain.credential.model.ApiCredentialName;
import com.api2api.domain.credential.model.ApiKeyPreview;
import com.api2api.domain.credential.model.BlockedModels;
import com.api2api.domain.credential.model.EncryptedApiKeyMaterial;
import com.api2api.domain.credential.model.ModelGroupId;
import com.api2api.domain.credential.model.TokenLimit;
import com.api2api.domain.credential.repository.ApiCredentialRepository;
import com.api2api.domain.credential.repository.ModelGroupRepository;
import com.api2api.domain.gateway.service.DefaultGatewayInvocationService;
import com.api2api.domain.protocol.model.*;
import com.api2api.domain.protocol.repository.ProtocolConversionDefinitionRepository;
import com.api2api.domain.routing.model.RouteCandidate;
import com.api2api.domain.routing.service.DefaultRoutingPolicyService;
import com.api2api.domain.usage.model.UsageRecord;
import com.api2api.domain.usage.repository.UsageRecordRepository;
import com.api2api.domain.user.model.UserAccountId;
import com.api2api.infr.protocol.DefaultProtocolConversionServiceAdapter;
import com.api2api.infr.protocol.JsonMultipartFormPayloadCodec;
import com.api2api.infr.protocol.OpenAIImagesUsageExtractor;
import com.api2api.infr.protocol.StreamingPassthroughUsageExtractor;
import com.api2api.infr.protocol.contract.ProtocolContractRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Real routing, conversion, authorization, reservation and settlement; only persistence/transport are stubbed. */
class ResponsesImageRoutingTest {
    private static final Instant NOW = Instant.parse("2026-09-10T12:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final ProviderGatewayCallPort upstream = mock(ProviderGatewayCallPort.class);
    private final UsageRecordRepository usage = mock(UsageRecordRepository.class);
    private final ProviderChannelRepository channels = mock(ProviderChannelRepository.class);
    private final ApiCredentialRepository credentials = mock(ApiCredentialRepository.class);
    private ResponsesImageBridge bridge;
    private final ModelGroupRepository groups = mock(ModelGroupRepository.class);
    private com.api2api.domain.credential.model.ModelGroup group;
    private final com.api2api.application.quota.TokenQuotaService quotas = mock(com.api2api.application.quota.TokenQuotaService.class);

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        GatewayApiKeyHashHelper hash = new GatewayApiKeyHashHelper();
        GatewayIdentifierHelper ids = new GatewayIdentifierHelper();
        when(credentials.findByKeyHash(any())).thenReturn(Optional.of(credential(true, TokenLimit.unlimited())));
        when(usage.sumActualTokensByApiCredential(any())).thenReturn(BigDecimal.ZERO);
        when(channels.findEnabledForRouting()).thenReturn(List.of(channel(1, 20), channel(2, 10)));
        ProtocolConversionDefinitionRepository definitions = mock(ProtocolConversionDefinitionRepository.class);
        when(definitions.findAll()).thenReturn(List.of(definition()));
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(quotas.lockCredential(any())).thenAnswer(call -> call.getArgument(0));
        group = com.api2api.domain.credential.model.ModelGroup.create(ModelGroupId.of(1L), UserAccountId.of(1L),
                com.api2api.domain.credential.model.ModelGroupName.of("image-test"), BlockedModels.empty(),
                com.api2api.domain.credential.model.ModelDailyLimits.empty(), NOW);
        when(groups.findById(ModelGroupId.of(1L))).thenReturn(Optional.of(group));
        GatewayInvocationApplicationService gateway = new GatewayInvocationApplicationService(credentials,
                quotas, new com.api2api.application.channel.ProviderModelAvailabilityService(channels, clock, groups), usage, channels, definitions,
                new DefaultRoutingPolicyService(),
                new DefaultProtocolConversionServiceAdapter(List.of(), List.of(new OpenAIImagesUsageExtractor()), json),
                new DefaultGatewayInvocationService(), upstream, mock(GatewayPayloadModelMappingPort.class),
                mock(GatewayStreamingConversionPort.class), transactions, clock);
        var codec = new JsonMultipartFormPayloadCodec(json);
        bridge = new ResponsesImageBridge(json, new ResponsesImagePayloadMapper(json, codec), gateway,
                new GatewayRequestMapper(hash, ids), ids,
                new GatewayInvocationResponseMapper(json, new GatewayProtocolErrorBodyBuilder(json)),
                new ProtocolContractRegistry(json), mock(ApiCredentialApplicationService.class),
                new StreamingPassthroughUsageExtractor(json), "gpt-image-2.5");
        when(upstream.forward(any(), anyString(), anyBoolean(), any())).thenReturn(ProviderGatewayResponse.of(
                ProtocolType.OPENAI_IMAGES, 200, Map.of(),
                "{\"data\":[{\"b64_json\":\"aW1hZ2U=\"}],\"usage\":{\"input_tokens\":10,\"output_tokens\":20}}", false));
    }

    @Test
    void test_keeps_channel_available_when_upstream_returns_user_concurrency_limit() throws Exception {
        // Arrange
        when(upstream.forward(any(), anyString(), anyBoolean(), any())).thenReturn(ProviderGatewayResponse.of(
                ProtocolType.OPENAI_IMAGES, 429, Map.of(),
                "{\"error\":{\"code\":\"gateway_concurrency_limit\",\"type\":\"rate_limit_error\"}}", false));
        // Act
        invoke(false, 429);
        // Assert
        verify(channels, org.mockito.Mockito.never()).markModelRateLimited(any(), any(), any(), any());
    }

    @Test
    void test_skips_channel_routing_when_group_budget_is_exhausted() {
        // Arrange
        var rule = new com.api2api.domain.quota.TokenQuotaRule(1, com.api2api.domain.quota.QuotaScope.MODEL_GROUP,
                1, "", com.api2api.domain.quota.QuotaPeriod.DAY, BigDecimal.ONE, true);
        org.mockito.Mockito.doThrow(new com.api2api.application.quota.TokenQuotaExceededException(rule, NOW.plusSeconds(60)))
                .when(quotas).assertAvailable(any(), any());
        // Act / Assert
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoke(false))
                .isInstanceOf(com.api2api.application.quota.TokenQuotaExceededException.class);
        org.mockito.Mockito.verifyNoInteractions(upstream);
    }

    @Test
    void test_uses_native_images_route_when_only_images_conversion_is_registered() throws Exception {
        // Arrange / Act
        invoke(false);
        // Assert
        ArgumentCaptor<RouteCandidate> route = ArgumentCaptor.forClass(RouteCandidate.class);
        verify(upstream).forward(route.capture(), anyString(), eq(false), any());
        assertThat(route.getValue().clientProtocol()).isEqualTo(ProtocolType.OPENAI_IMAGES);
        assertThat(route.getValue().upstreamProtocol()).isEqualTo(ProtocolType.OPENAI_IMAGES);
    }

    @Test
    void test_fails_over_to_second_image_channel_when_first_returns_503() throws Exception {
        // Arrange
        when(upstream.forward(any(), anyString(), anyBoolean(), any()))
                .thenReturn(ProviderGatewayResponse.of(ProtocolType.OPENAI_IMAGES, 503, Map.of(), "{\"error\":{\"message\":\"Busy\"}}", false))
                .thenReturn(ProviderGatewayResponse.of(ProtocolType.OPENAI_IMAGES, 200, Map.of(), "{\"data\":[{\"b64_json\":\"aW1hZ2U=\"}]}", false));
        // Act
        invoke(false);
        // Assert
        ArgumentCaptor<RouteCandidate> route = ArgumentCaptor.forClass(RouteCandidate.class);
        verify(upstream, times(2)).forward(route.capture(), anyString(), eq(false), any());
        assertThat(route.getAllValues()).extracting(candidate -> candidate.providerChannelId().value()).containsExactly(1L, 2L);
    }

    @Test
    void test_settles_original_image_usage_when_generation_completes() throws Exception {
        // Arrange / Act
        invoke(false);
        // Assert
        ArgumentCaptor<UsageRecord> record = ArgumentCaptor.forClass(UsageRecord.class);
        verify(usage).update(record.capture());
        assertThat(record.getValue().tokenUsage().totalTokens()).isEqualTo(30);
    }

    @Test
    void test_denies_image_model_before_transport_when_key_only_allows_main_model() {
        // Arrange
        when(credentials.findByKeyHash(any())).thenReturn(Optional.of(credential(false, TokenLimit.unlimited())));
        // Act / Assert
        assertThatThrownBy(() -> invoke(false)).isInstanceOf(IllegalStateException.class).hasMessageContaining("MODEL_NOT_ALLOWED");
        verifyNoInteractions(upstream);
    }

    @Test
    void test_denies_exhausted_quota_before_transport_when_bridged_image_starts() {
        // Arrange
        when(credentials.findByKeyHash(any())).thenReturn(Optional.of(credential(true, TokenLimit.of(100))));
        when(usage.sumActualTokensByApiCredential(any())).thenReturn(BigDecimal.valueOf(100));
        // Act / Assert
        assertThatThrownBy(() -> invoke(false)).isInstanceOf(IllegalStateException.class).hasMessageContaining("TOKEN_QUOTA_EXHAUSTED");
        verifyNoInteractions(upstream);
    }

    @Test
    void test_records_unbilled_failure_when_image_stream_is_truncated() throws Exception {
        // Arrange
        when(upstream.openStream(any(), anyString(), any())).thenReturn(ProviderStreamingResponse.of(
                ProtocolType.OPENAI_IMAGES, 200, Map.of(), new ByteArrayInputStream("data: {}\n\n".getBytes(StandardCharsets.UTF_8))));
        // Act
        ((StreamingResponseBody) invoke(true)).writeTo(new ByteArrayOutputStream());
        // Assert
        ArgumentCaptor<UsageRecord> record = ArgumentCaptor.forClass(UsageRecord.class);
        verify(usage).update(record.capture());
        assertThat(record.getValue().status()).isEqualTo(com.api2api.domain.usage.model.UsageRecordStatus.FAILED);
        assertThat(record.getValue().totalTokens()).isZero();
    }

    @Test
    void test_records_stream_usage_when_images_send_completion_data_without_event_header() throws Exception {
        // Arrange
        when(upstream.openStream(any(), anyString(), any())).thenReturn(ProviderStreamingResponse.of(
                ProtocolType.OPENAI_IMAGES, 200, Map.of(), new ByteArrayInputStream(("data: {\"type\":\"image_generation.completed\","
                + "\"b64_json\":\"aW1hZ2U=\",\"usage\":{\"input_tokens\":10,\"output_tokens\":20}}\n\n").getBytes(StandardCharsets.UTF_8))));
        // Act
        ((StreamingResponseBody) invoke(true)).writeTo(new ByteArrayOutputStream());
        // Assert
        ArgumentCaptor<UsageRecord> record = ArgumentCaptor.forClass(UsageRecord.class);
        verify(usage).update(record.capture());
        assertThat(record.getValue().tokenUsage().totalTokens()).isEqualTo(30);
    }

    @Test
    void test_skips_higher_priority_channel_when_group_excludes_it() throws Exception {
        // Arrange
        group.changeBlockedChannels(Set.of(ProviderChannelId.of(1L)), NOW);
        // Act
        invoke(false);
        // Assert
        ArgumentCaptor<RouteCandidate> route = ArgumentCaptor.forClass(RouteCandidate.class);
        verify(upstream).forward(route.capture(), anyString(), eq(false), any());
        assertThat(route.getValue().providerChannelId()).isEqualTo(ProviderChannelId.of(2L));
    }

    @Test
    void test_does_not_fail_over_to_blocked_channel_when_open_channel_fails() throws Exception {
        // Arrange
        group.changeBlockedChannels(Set.of(ProviderChannelId.of(2L)), NOW);
        when(upstream.forward(any(), anyString(), anyBoolean(), any()))
                .thenReturn(ProviderGatewayResponse.of(ProtocolType.OPENAI_IMAGES, 503, Map.of(), "{}", false));
        // Act
        invoke(false, 503);
        // Assert
        verify(upstream, times(1)).forward(any(), anyString(), anyBoolean(), any());
    }

    @Test
    void test_does_not_contact_provider_when_group_blocks_every_channel() throws Exception {
        // Arrange
        group.changeBlockedChannels(Set.of(ProviderChannelId.of(1L), ProviderChannelId.of(2L)), NOW);
        // Act
        invoke(false, 503);
        // Assert
        verifyNoInteractions(upstream);
        ArgumentCaptor<UsageRecord> record = ArgumentCaptor.forClass(UsageRecord.class);
        verify(usage).update(record.capture());
        assertThat(record.getValue().status()).isEqualTo(com.api2api.domain.usage.model.UsageRecordStatus.FAILED);
    }

    @Test
    void test_stream_uses_only_open_channel_when_higher_priority_channel_is_blocked() throws Exception {
        // Arrange
        group.changeBlockedChannels(Set.of(ProviderChannelId.of(1L)), NOW);
        when(upstream.openStream(any(), anyString(), any())).thenReturn(ProviderStreamingResponse.of(
                ProtocolType.OPENAI_IMAGES, 200, Map.of(), new ByteArrayInputStream("data: {}\n\n".getBytes(StandardCharsets.UTF_8))));
        // Act
        ((StreamingResponseBody) invoke(true)).writeTo(new ByteArrayOutputStream());
        // Assert
        ArgumentCaptor<RouteCandidate> route = ArgumentCaptor.forClass(RouteCandidate.class);
        verify(upstream).openStream(route.capture(), anyString(), any());
        assertThat(route.getValue().providerChannelId()).isEqualTo(ProviderChannelId.of(2L));
    }

    private Object invoke(boolean stream) throws Exception {
        return invoke(stream, 200);
    }

    private Object invoke(boolean stream, int expectedStatus) throws Exception {
        String request = "{\"model\":\"gpt-5.6-sol\",\"input\":\"Draw a blue cat\",\"stream\":" + stream
                + ",\"tools\":[{\"type\":\"image_generation\"}],\"tool_choice\":{\"type\":\"image_generation\"}}";
        Object result = bridge.tryHandle(request, "Bearer test-key", null, null,
                InboundRequestContext.empty(), new MockHttpServletResponse()).orElseThrow();
        if (result instanceof ResponseEntity<?> entity) assertThat(entity.getStatusCode().value()).isEqualTo(expectedStatus);
        return result;
    }

    private ApiCredential credential(boolean allowImages, TokenLimit limit) {
        Set<com.api2api.domain.credential.model.ModelName> models = allowImages
                ? Set.of()
                : Set.of(com.api2api.domain.credential.model.ModelName.of("gpt-image-2.5"));
        return ApiCredential.create(ApiCredentialId.of(1L), UserAccountId.of(1L), ApiCredentialName.of("test"),
                new GatewayApiKeyHashHelper().hashBearerToken("Bearer test-key"), ApiKeyPreview.of("test-key"),
                EncryptedApiKeyMaterial.unavailable(), ModelGroupId.of(1L), BlockedModels.of(models), limit, NOW);
    }

    private ProviderChannel channel(long id, int priority) {
        return ProviderChannel.rehydrate(ProviderChannelId.of(id), ProviderChannelName.of("Images " + id),
                ProviderHost.of("https://images.example.com"), ProviderKeyRef.of("TEST_PROVIDER_KEY"), ProviderModelsPath.DEFAULT,
                priority, Set.of(ChannelProtocolMapping.of(ProtocolType.OPENAI_IMAGES, ProtocolType.OPENAI_IMAGES)),
                List.of(ChannelModelSupport.create(ChannelModelSupportId.of(id), ModelName.of("gpt-image-2.5"), ModelName.of("gpt-image-2.5"),
                        ProtocolType.OPENAI_IMAGES, RoutePriority.of(1), false, ModelSupportSource.MANUAL, NOW)),
                ProviderChannelStatus.ENABLED, NOW, NOW);
    }

    private ProtocolConversionDefinition definition() {
        return ProtocolConversionDefinition.create(ProtocolConversionDefinitionId.of(1L), ProtocolType.OPENAI_IMAGES, ProtocolType.OPENAI_IMAGES,
                ConversionCapability.of(true, false, false, true, false, Set.of(ContentMappingType.TEXT)),
                mapping(MappingDirection.REQUEST), mapping(MappingDirection.RESPONSE), ConversionImplementationStatus.IMPLEMENTED, NOW);
    }

    private MappingDocument mapping(MappingDirection direction) {
        return MappingDocument.of(direction, "Passthrough", "Passthrough", List.of(FieldMapping.of("payload", "payload", "passthrough", MappingLossiness.NONE)));
    }
}
