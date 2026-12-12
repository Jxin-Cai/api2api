import assert from 'node:assert/strict';
import test from 'node:test';

import { chartPoints, summarize } from '../src/entities/usage-record/model/quality';
import type { QualityPoint } from '../src/entities/usage-record/model/types';
import { toUsageRecordResponse } from '../src/shared/api/contracts/usageRecord';

const sample: QualityPoint = {
  series: 'model', bucket: '2026-12-13T00:00:00Z', requests: 4, successes: 3, ttftSamples: 2, tpotSamples: 1,
  avgDuration: 150, p95Duration: 250, avgTtft: 50, p95Ttft: 80, avgTpot: 5, p95Tpot: 10,
};

test('test_preserves_temporal_metrics_when_normalizing_rows', () => {
  const row = toUsageRecordResponse({ id: 1, streaming: true, firstTokenMillis: 0, tpotMillis: 15.25 });
  assert.deepEqual([row.streaming, row.firstTokenMillis, row.tpotMillis], [true, 0, 15.25]);
});

test('test_counts_requests_when_buckets_have_unequal_traffic', () => {
  const [row] = summarize([sample, { ...sample, requests: 96, successes: 96 }]);
  assert.equal(row.successes / row.requests, 0.99);
});

test('test_breaks_curve_when_bucket_is_empty_or_unmeasured', () => {
  const data = [sample, { ...sample, bucket: '2026-12-13T02:00:00Z', p95Tpot: null }];
  const values = chartPoints(data, 3600, 'Tpot', 'p95').map((point) => point.value);
  assert.deepEqual(values, [10, null, null]);
});

test('test_reports_zero_availability_when_every_request_failed', () => {
  const [point] = chartPoints([{ ...sample, successes: 0 }], 3600, 'Availability', 'avg');
  assert.equal(point.value, 0);
});
