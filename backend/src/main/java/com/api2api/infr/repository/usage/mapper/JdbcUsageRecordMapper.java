package com.api2api.infr.repository.usage.mapper;

import com.api2api.domain.usage.model.UsageQuality;
import static com.api2api.infr.repository.common.JdbcTimestampSupport.instant;
import static com.api2api.infr.repository.common.JdbcTimestampSupport.timestamp;
import static com.api2api.infr.repository.common.UsageTokenSqlFragments.ACTUAL_TOKENS_SQL;

import com.api2api.infr.repository.common.UsageTokenSqlFragments;
import com.api2api.infr.repository.usage.po.ModelGroupModelUsagePO;
import com.api2api.infr.repository.usage.po.UsageRecordPO;
import com.api2api.infr.repository.usage.po.UsageRecordQueryPO;
import com.api2api.infr.repository.usage.po.UsageTokenSummaryPO;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class JdbcUsageRecordMapper implements UsageRecordMapper {

    private static final String COLUMNS = "id, request_id, user_account_id, api_credential_id, requested_model, upstream_model, request_protocol, upstream_protocol, provider_channel_id, status, input_tokens, output_tokens, cache_creation_input_tokens, cache_read_input_tokens, total_tokens, usage_known, streaming, started_at, ended_at, duration_millis, first_token_millis, client_ip, error_type, error_message, route_failures_json, created_at, updated_at, deleted";

    @NonNull
    private final NamedParameterJdbcTemplate jdbcTemplate;

    private final RowMapper<UsageRecordPO> rowMapper = (rs, rowNum) -> UsageRecordPO.builder()
            .id(rs.getLong("id"))
            .requestId(rs.getString("request_id"))
            .userAccountId(rs.getLong("user_account_id"))
            .apiCredentialId(rs.getLong("api_credential_id"))
            .requestedModel(rs.getString("requested_model"))
            .upstreamModel(rs.getString("upstream_model"))
            .requestProtocol(rs.getString("request_protocol"))
            .upstreamProtocol(rs.getString("upstream_protocol"))
            .providerChannelId(nullableLong(rs, "provider_channel_id"))
            .status(rs.getString("status"))
            .inputTokens(rs.getLong("input_tokens"))
            .outputTokens(rs.getLong("output_tokens"))
            .cacheCreationInputTokens(rs.getLong("cache_creation_input_tokens"))
            .cacheReadInputTokens(rs.getLong("cache_read_input_tokens"))
            .totalTokens(rs.getLong("total_tokens"))
            .usageKnown(rs.getBoolean("usage_known"))
            .streaming(rs.getBoolean("streaming"))
            .startedTime(instant(rs, "started_at"))
            .endedTime(instant(rs, "ended_at"))
            .durationMillis(rs.getLong("duration_millis"))
            .firstTokenMillis(nullableLong(rs, "first_token_millis"))
            .clientIp(rs.getString("client_ip"))
            .errorType(rs.getString("error_type"))
            .errorMessage(rs.getString("error_message"))
            .routeFailuresJson(rs.getString("route_failures_json"))
            .createdTime(instant(rs, "created_at"))
            .updatedTime(instant(rs, "updated_at"))
            .deleted(rs.getBoolean("deleted"))
            .build();

    private final RowMapper<UsageTokenSummaryPO> tokenSummaryRowMapper = (rs, rowNum) -> UsageTokenSummaryPO.builder()
            .inputTokens(rs.getLong("input_tokens"))
            .outputTokens(rs.getLong("output_tokens"))
            .cacheCreationInputTokens(rs.getLong("cache_creation_input_tokens"))
            .cacheReadInputTokens(rs.getLong("cache_read_input_tokens"))
            .totalTokens(rs.getLong("total_tokens"))
            .usageKnown(rs.getBoolean("usage_known"))
            .build();

    @Override
    public int insert(UsageRecordPO usageRecord) {
        return jdbcTemplate.update("""
                INSERT INTO usage_records (id, request_id, user_account_id, api_credential_id, requested_model, upstream_model, request_protocol, upstream_protocol, provider_channel_id, status, input_tokens, output_tokens, cache_creation_input_tokens, cache_read_input_tokens, total_tokens, usage_known, streaming, started_at, ended_at, duration_millis, first_token_millis, client_ip, error_type, error_message, route_failures_json, created_at, updated_at, deleted, model_group_id)
                VALUES (:id, :requestId, :userAccountId, :apiCredentialId, :requestedModel, :upstreamModel, :requestProtocol, :upstreamProtocol, :providerChannelId, :status, :inputTokens, :outputTokens, :cacheCreationInputTokens, :cacheReadInputTokens, :totalTokens, :usageKnown, :streaming, :startedTime, :endedTime, :durationMillis, :firstTokenMillis, :clientIp, :errorType, :errorMessage, :routeFailuresJson, :createdTime, :updatedTime, :deleted, (SELECT model_group_id FROM api_credentials WHERE id=:apiCredentialId))
                """, params(usageRecord));
    }

    @Override
    public int updateById(UsageRecordPO usageRecord) {
        return jdbcTemplate.update("""
                UPDATE usage_records
                SET request_id = :requestId,
                    user_account_id = :userAccountId,
                    api_credential_id = :apiCredentialId,
                    requested_model = :requestedModel,
                    upstream_model = :upstreamModel,
                    request_protocol = :requestProtocol,
                    upstream_protocol = :upstreamProtocol,
                    provider_channel_id = :providerChannelId,
                    status = :status,
                    input_tokens = :inputTokens,
                    output_tokens = :outputTokens,
                    cache_creation_input_tokens = :cacheCreationInputTokens,
                    cache_read_input_tokens = :cacheReadInputTokens,
                    total_tokens = :totalTokens,
                    usage_known = :usageKnown,
                    streaming = :streaming,
                    started_at = :startedTime,
                    ended_at = :endedTime,
                    duration_millis = :durationMillis,
                    first_token_millis = :firstTokenMillis,
                    client_ip = :clientIp,
                    error_type = :errorType,
                    error_message = :errorMessage,
                    route_failures_json = :routeFailuresJson,
                    updated_at = :updatedTime
                WHERE id = :id AND deleted = FALSE
                """, params(usageRecord));
    }

    @Override
    public int deleteById(Long id) {
        return jdbcTemplate.update(
                "DELETE FROM usage_records WHERE id = :id",
                Map.of("id", id));
    }

    @Override
    public UsageRecordPO selectById(Long id) {
        return DataAccessUtils.singleResult(jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM usage_records WHERE id = :id AND deleted = FALSE",
                Map.of("id", id), rowMapper));
    }

    @Override
    public UsageRecordPO selectByRequestId(String requestId) {
        return DataAccessUtils.singleResult(jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM usage_records WHERE request_id = :requestId AND deleted = FALSE",
                Map.of("requestId", requestId), rowMapper));
    }

    @Override
    public List<UsageRecordPO> selectByFilter(UsageRecordQueryPO query) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = whereClause(query, params);
        int pageSize = query.getPageSize() <= 0 ? 50 : query.getPageSize();
        long offset = Math.max(0, (long) (Math.max(1, query.getPageNumber()) - 1) * pageSize);
        params.addValue("pageSize", pageSize);
        params.addValue("offset", offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM usage_records " + where + " ORDER BY started_at DESC, id DESC LIMIT :pageSize OFFSET :offset",
                params,
                rowMapper
        );
    }

    @Override
    public long countByFilter(UsageRecordQueryPO query) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM usage_records " + whereClause(query, params), params, Long.class);
        return count == null ? 0 : count;
    }

    @Override
    public long sumTotalTokensByApiCredential(Long apiCredentialId) {
        Long total = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(total_tokens), 0)
                FROM usage_records
                WHERE api_credential_id = :apiCredentialId AND deleted = FALSE
                """, Map.of("apiCredentialId", apiCredentialId), Long.class);
        return total == null ? 0 : total;
    }

    @Override
    public BigDecimal sumActualTokensByApiCredential(Long apiCredentialId) {
        BigDecimal total = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(" + ACTUAL_TOKENS_SQL + "), 0) FROM usage_records "
                        + "WHERE api_credential_id = :apiCredentialId AND deleted = FALSE",
                Map.of("apiCredentialId", apiCredentialId),
                BigDecimal.class
        );
        return total == null ? BigDecimal.ZERO : total;
    }

    @Override
    public BigDecimal sumActualTokensByModelGroupAndModel(
            Long modelGroupId, String requestedModel, Instant startInclusive, Instant endExclusive) {
        BigDecimal total = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(" + UsageTokenSqlFragments.withPrefix("r.") + "), 0) "
                        + "FROM usage_records r JOIN api_credentials c ON c.id = r.api_credential_id "
                        + "WHERE c.model_group_id = :modelGroupId AND r.requested_model = :requestedModel "
                        + "AND r.started_at >= :startInclusive AND r.started_at < :endExclusive "
                        + "AND r.deleted = FALSE AND c.deleted = FALSE",
                new MapSqlParameterSource()
                        .addValue("modelGroupId", modelGroupId)
                        .addValue("requestedModel", requestedModel)
                        .addValue("startInclusive", timestamp(startInclusive))
                        .addValue("endExclusive", timestamp(endExclusive)),
                BigDecimal.class
        );
        return total == null ? BigDecimal.ZERO : total;
    }

    @Override
    public List<ModelGroupModelUsagePO> sumActualTokensByOwnerGroupedByModel(
            Long ownerUserId, Instant startInclusive, Instant endExclusive) {
        return jdbcTemplate.query(
                "SELECT c.model_group_id, r.requested_model, "
                        + "COALESCE(SUM(" + UsageTokenSqlFragments.withPrefix("r.") + "), 0) AS actual_tokens "
                        + "FROM usage_records r JOIN api_credentials c ON c.id = r.api_credential_id "
                        + "WHERE c.owner_user_id = :ownerUserId "
                        + "AND r.started_at >= :startInclusive AND r.started_at < :endExclusive "
                        + "AND r.deleted = FALSE AND c.deleted = FALSE "
                        + "GROUP BY c.model_group_id, r.requested_model",
                new MapSqlParameterSource()
                        .addValue("ownerUserId", ownerUserId)
                        .addValue("startInclusive", timestamp(startInclusive))
                        .addValue("endExclusive", timestamp(endExclusive)),
                (rs, rowNum) -> ModelGroupModelUsagePO.builder()
                        .modelGroupId(rs.getLong("model_group_id"))
                        .requestedModel(rs.getString("requested_model"))
                        .actualTokens(rs.getBigDecimal("actual_tokens"))
                        .build()
        );
    }

    @Override
    public UsageTokenSummaryPO sumTokensByFilter(UsageRecordQueryPO query) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        return DataAccessUtils.singleResult(jdbcTemplate.query("""
                SELECT COALESCE(SUM(input_tokens), 0) AS input_tokens,
                       COALESCE(SUM(output_tokens), 0) AS output_tokens,
                       COALESCE(SUM(cache_creation_input_tokens), 0) AS cache_creation_input_tokens,
                       COALESCE(SUM(cache_read_input_tokens), 0) AS cache_read_input_tokens,
                       COALESCE(SUM(total_tokens), 0) AS total_tokens,
                       COALESCE(BOOL_AND(usage_known), TRUE) AS usage_known
                FROM usage_records
                """ + whereClause(query, params), params, tokenSummaryRowMapper));
    }

    private String whereClause(UsageRecordQueryPO query, MapSqlParameterSource params) {
        List<String> conditions = new ArrayList<>();
        conditions.add("deleted = FALSE");
        if (query.getUserId() != null) {
            conditions.add("user_account_id = :userId");
            params.addValue("userId", query.getUserId());
        }
        if (query.getApiCredentialId() != null) {
            conditions.add("api_credential_id = :apiCredentialId");
            params.addValue("apiCredentialId", query.getApiCredentialId());
        }
        if (query.getProviderChannelId() != null) {
            conditions.add("provider_channel_id = :providerChannelId");
            params.addValue("providerChannelId", query.getProviderChannelId());
        }
        if (query.getModel() != null && !query.getModel().isBlank()) {
            conditions.add("requested_model = :model");
            params.addValue("model", query.getModel());
        }
        if (query.getProtocol() != null && !query.getProtocol().isBlank()) {
            conditions.add("request_protocol = :protocol");
            params.addValue("protocol", query.getProtocol());
        }
        if (query.getStartTime() != null) {
            conditions.add("started_at >= :startTime");
            params.addValue("startTime", timestamp(query.getStartTime()));
        }
        if (query.getEndTime() != null) {
            conditions.add("started_at < :endTime");
            params.addValue("endTime", timestamp(query.getEndTime()));
        }
        return "WHERE " + String.join(" AND ", conditions);
    }

    private MapSqlParameterSource params(UsageRecordPO po) {
        return new MapSqlParameterSource()
                .addValue("id", po.getId())
                .addValue("requestId", po.getRequestId())
                .addValue("userAccountId", po.getUserAccountId())
                .addValue("apiCredentialId", po.getApiCredentialId())
                .addValue("requestedModel", po.getRequestedModel())
                .addValue("upstreamModel", po.getUpstreamModel())
                .addValue("requestProtocol", po.getRequestProtocol())
                .addValue("upstreamProtocol", po.getUpstreamProtocol())
                .addValue("providerChannelId", po.getProviderChannelId())
                .addValue("status", po.getStatus())
                .addValue("inputTokens", po.getInputTokens())
                .addValue("outputTokens", po.getOutputTokens())
                .addValue("cacheCreationInputTokens", po.getCacheCreationInputTokens())
                .addValue("cacheReadInputTokens", po.getCacheReadInputTokens())
                .addValue("totalTokens", po.getTotalTokens())
                .addValue("usageKnown", po.isUsageKnown())
                .addValue("streaming", po.isStreaming())
                .addValue("startedTime", timestamp(po.getStartedTime()))
                .addValue("endedTime", timestamp(po.getEndedTime()))
                .addValue("durationMillis", po.getDurationMillis())
                .addValue("firstTokenMillis", po.getFirstTokenMillis())
                .addValue("clientIp", po.getClientIp())
                .addValue("errorType", po.getErrorType())
                .addValue("errorMessage", po.getErrorMessage())
                .addValue("routeFailuresJson", po.getRouteFailuresJson())
                .addValue("createdTime", timestamp(po.getCreatedTime()))
                .addValue("updatedTime", timestamp(po.getUpdatedTime()))
                .addValue("deleted", po.isDeleted());
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    @Override
    public List<UsageQuality.Point> quality(UsageRecordQueryPO query, UsageQuality.Dimension dimension, int seconds) {
        MapSqlParameterSource params = new MapSqlParameterSource("seconds", seconds);
        String where = whereClause(query, params);
        boolean channels = dimension == UsageQuality.Dimension.CHANNEL;
        String key = channels ? "provider_channel_id" : "requested_model";
        String label = channels ? "COALESCE(c.name, '渠道') || ' #' || b.series" : "b.series";
        // Rank the aggregated series, never the paginated rows. Failures count only toward availability.
        String sql = """
                WITH samples AS (
                    SELECT date_bin(:seconds * INTERVAL '1 second', started_at, TIMESTAMPTZ '2000-01-01 00:00+08') AS bucket,
                           %s AS series, status = 'SUCCESS' AS success,
                           CASE WHEN status = 'SUCCESS' THEN duration_millis END AS duration,
                           CASE WHEN status = 'SUCCESS' AND streaming AND first_token_millis BETWEEN 0 AND duration_millis
                                THEN first_token_millis END AS ttft, usage_known, output_tokens
                    FROM usage_records %s AND status IN ('SUCCESS', 'FAILED') AND %s IS NOT NULL
                ), metrics AS (
                    SELECT *, CASE WHEN usage_known AND output_tokens > 1
                                   THEN (duration - ttft) * 1.0 / (output_tokens - 1) END AS tpot
                    FROM samples
                ), buckets AS (
                    SELECT bucket, series, COUNT(*) AS requests, COUNT(*) FILTER (WHERE success) AS successes,
                           COUNT(ttft) AS ttft_samples, COUNT(tpot) AS tpot_samples,
                           CAST(AVG(duration) AS double precision) AS avg_duration, percentile_cont(0.95) WITHIN GROUP (ORDER BY duration) AS p95_duration,
                           CAST(AVG(ttft) AS double precision) AS avg_ttft, percentile_cont(0.95) WITHIN GROUP (ORDER BY ttft) AS p95_ttft,
                           CAST(AVG(tpot) AS double precision) AS avg_tpot, percentile_cont(0.95) WITHIN GROUP (ORDER BY tpot) AS p95_tpot
                    FROM metrics GROUP BY bucket, series
                ), top_series AS (
                    SELECT series FROM buckets GROUP BY series ORDER BY SUM(requests) DESC, series LIMIT 5
                )
                SELECT b.*, %s AS label FROM buckets b JOIN top_series USING (series) %s
                ORDER BY b.bucket, b.series
                """.formatted(key, where, key, label, channels ? "LEFT JOIN provider_channels c ON c.id = b.series" : "");
        return jdbcTemplate.query(sql, params, (rs, n) -> new UsageQuality.Point(
                instant(rs, "bucket"), rs.getString("label"), rs.getLong("requests"), rs.getLong("successes"),
                rs.getLong("ttft_samples"), rs.getLong("tpot_samples"),
                rs.getObject("avg_duration", Double.class), rs.getObject("p95_duration", Double.class),
                rs.getObject("avg_ttft", Double.class), rs.getObject("p95_ttft", Double.class),
                rs.getObject("avg_tpot", Double.class), rs.getObject("p95_tpot", Double.class)));
    }
}
