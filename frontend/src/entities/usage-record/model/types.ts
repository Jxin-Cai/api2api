import type { UsageRecordPageResponse, UsageRecordResponse, UsageTokenSummaryResponse } from '@shared/api/contracts';
import type { UsagePageSize } from '@shared/types/table';

export type { UsagePageSize, UsageRecordPageResponse, UsageRecordResponse, UsageTokenSummaryResponse };

export type UsageScope = 'front' | 'admin';

export interface UsageRecordFilters {
  apiCredentialId?: string;
  model?: string;
  protocolType?: string;
  startTime?: string;
  endTime?: string;
  userId?: string;
  providerChannelId?: string;
  providerChannel?: string;
  page: number;
  pageSize: UsagePageSize;
}

export interface UsageFilterOption {
  label: string;
  value: string;
}

export type UsageQueryValue = string | number | undefined;
export type UsageQueryParams = Partial<Record<keyof UsageRecordFilters, UsageQueryValue>>;

export interface QueryMyUsageRecordsRequest {
  apiCredentialId?: string;
  model?: string;
  protocolType?: string;
  startTime?: string;
  endTime?: string;
  page: number;
  pageSize: UsagePageSize;
}

export interface QueryAdminUsageRecordsRequest extends QueryMyUsageRecordsRequest {
  userId?: string;
  providerChannelId?: string;
  providerChannel?: string;
}

export type QueryUsageRecordsRequest = QueryMyUsageRecordsRequest | QueryAdminUsageRecordsRequest;

export type QualityDimension = 'MODEL' | 'CHANNEL';
export interface QualityPoint {
  bucket: string;
  series: string;
  requests: number;
  successes: number;
  ttftSamples: number;
  tpotSamples: number;
  avgDuration: number | null;
  p95Duration: number | null;
  avgTtft: number | null;
  p95Ttft: number | null;
  avgTpot: number | null;
  p95Tpot: number | null;
}

export interface UsageQuality {
  start: string;
  end: string;
  bucketSeconds: number;
  points: QualityPoint[];
}
