package com.api2api.domain.usage.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.api2api.domain.channel.model.ModelName;
import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.channel.model.ProviderChannelId;
import com.api2api.domain.credential.model.ApiCredentialId;
import com.api2api.domain.gateway.model.GatewayRequestId;
import com.api2api.domain.user.model.UserAccountId;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class UsageRecordTest {

    private static final Instant STARTED_AT = Instant.parse("2026-07-08T10:00:00Z");
    private static final Instant ENDED_AT = Instant.parse("2026-07-08T10:00:01.250Z");
    private static final Instant CREATED_AT = Instant.parse("2026-07-08T10:00:02Z");

    @Test
    void rehydrateAcceptsDurationMatchingEndedAtMinusStartedAt() {
        UsageRecord record = usageRecord(UsageDuration.between(STARTED_AT, ENDED_AT), ENDED_AT);

        assertThat(record.duration().millis()).isEqualTo(1250L);
    }

    @Test
    void rehydrateRejectsDurationThatDoesNotMatchEndedAtMinusStartedAt() {
        assertThatThrownBy(() -> usageRecord(UsageDuration.of(1L), ENDED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Usage duration must equal endedAt minus startedAt");
    }

    @Test
    void rehydrateRejectsEndedAtBeforeStartedAt() {
        Instant endedBeforeStarted = STARTED_AT.minusMillis(1L);

        assertThatThrownBy(() -> usageRecord(UsageDuration.of(0L), endedBeforeStarted))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Ended time must not be before started time");
    }

    @Test
    void test_excludes_first_token_when_calculating_tpot() {
        UsageRecord record = streamingRecord(250L, UsageTokenBreakdown.known(1, 81, 0, 0));

        Double tpot = record.getTpotMillis();

        assertThat(tpot).isEqualTo(12.5);
    }

    @Test
    void test_omits_tpot_when_output_is_one_token() {
        UsageRecord record = streamingRecord(250L, UsageTokenBreakdown.known(1, 1, 0, 0));

        assertThat(record.getTpotMillis()).isNull();
    }

    @Test
    void test_omits_tpot_when_usage_is_unknown() {
        UsageRecord record = streamingRecord(250L, UsageTokenBreakdown.unknown());

        assertThat(record.getTpotMillis()).isNull();
    }

    @Test
    void test_omits_tpot_when_ttft_is_unavailable() {
        UsageRecord record = streamingRecord(null, UsageTokenBreakdown.known(1, 81, 0, 0));

        assertThat(record.getTpotMillis()).isNull();
    }

    private UsageRecord streamingRecord(Long firstToken, UsageTokenBreakdown usage) {
        return builder(UsageDuration.between(STARTED_AT, ENDED_AT), ENDED_AT)
                .firstTokenMillis(firstToken).tokenUsage(usage).streaming(true).build();
    }

    private UsageRecord usageRecord(UsageDuration duration, Instant endedAt) {
        return builder(duration, endedAt).build();
    }

    private UsageRecord.Rehydrator builder(UsageDuration duration, Instant endedAt) {
        return UsageRecord.rehydrate()
                .id(UsageRecordId.of(1L))
                .requestId(GatewayRequestId.of("request-1"))
                .userAccountId(UserAccountId.of(1L))
                .apiCredentialId(ApiCredentialId.of(1L))
                .requestedModel(ModelName.of("claude-sonnet"))
                .clientIp(null)
                .firstTokenMillis(null)
                .upstreamModel(ModelName.of("gpt-4.1"))
                .requestProtocol(ProtocolType.CLAUDE_MESSAGES)
                .upstreamProtocol(ProtocolType.OPENAI_RESPONSES)
                .providerChannelId(ProviderChannelId.of(1L))
                .status(UsageRecordStatus.SUCCESS)
                .tokenUsage(UsageTokenBreakdown.known(1L, 2L, 3L, 4L))
                .streaming(false)
                .startedAt(STARTED_AT)
                .endedAt(endedAt)
                .duration(duration)
                .errorDiagnostic(null)
                .createdAt(CREATED_AT);
    }
}
