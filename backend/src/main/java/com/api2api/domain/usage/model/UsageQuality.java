package com.api2api.domain.usage.model;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Times are milliseconds. Null means there were no eligible requests in this bucket. */
public record UsageQuality(Instant start, Instant end, int bucketSeconds, List<Point> points) {
    public enum Dimension { MODEL, CHANNEL }

    public record Point(Instant bucket, String series, long requests, long successes,
                        long ttftSamples, long tpotSamples,
                        Double avgDuration, Double p95Duration, Double avgTtft, Double p95Ttft,
                        Double avgTpot, Double p95Tpot) {}

    public static int bucketSeconds(UsageTimeRange range) {
        Duration span = Duration.between(range.startInclusive(), range.endExclusive());
        if (span.compareTo(Duration.ofDays(31)) > 0) throw new IllegalArgumentException("服务质量查询范围不能超过 31 天");
        if (span.compareTo(Duration.ofHours(1)) <= 0) return 60;
        if (span.compareTo(Duration.ofHours(6)) <= 0) return 300;
        if (span.compareTo(Duration.ofDays(2)) <= 0) return 3600;
        if (span.compareTo(Duration.ofDays(7)) <= 0) return 14400;
        return 86400;
    }
}
