import type { QualityPoint } from './types';

export type Metric = 'Duration' | 'Ttft' | 'Tpot' | 'Availability';
export type Statistic = 'avg' | 'p95';

export function summarize(points: QualityPoint[]) {
  const rows = new Map<string, Pick<QualityPoint, 'series' | 'requests' | 'successes' | 'ttftSamples' | 'tpotSamples'>>();
  for (const point of points) {
    const row = rows.get(point.series) ?? { series: point.series, requests: 0, successes: 0, ttftSamples: 0, tpotSamples: 0 };
    row.requests += point.requests;
    row.successes += point.successes;
    row.ttftSamples += point.ttftSamples;
    row.tpotSamples += point.tpotSamples;
    rows.set(point.series, row);
  }
  return Array.from(rows.values()).sort((a, b) => b.requests - a.requests);
}

export function chartPoints(points: QualityPoint[], seconds: number, metric: Metric, stat: Statistic) {
  const previous = new Map<string, number>();
  const result: { time: number; series: string; value: number | null }[] = [];
  for (const point of points) {
    const time = Date.parse(point.bucket);
    const series = point.series;
    const last = previous.get(series);
    // Break the line across idle buckets instead of interpolating service quality without traffic.
    if (last != null && time - last > seconds * 1000) {
      result.push({ time: last + seconds * 1000, series, value: null });
    }
    previous.set(series, time);
    const value = metric === 'Availability' ? point.successes * 100 / point.requests : point[`${stat}${metric}`];
    result.push({ time, series, value });
  }
  return result;
}
