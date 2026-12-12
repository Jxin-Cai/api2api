import { apiClient, type ApiResponse, type QueryParams } from '@shared/api';
import { toUsageRecordResponse, type UsageRecordBackendPageResponse } from '@shared/api/contracts';
import type { UsagePageSize } from '@shared/types/table';

import type {
  QueryAdminUsageRecordsRequest,
  QualityDimension, UsageQuality, UsageScope,
  QueryMyUsageRecordsRequest,
  QueryUsageRecordsRequest,
  UsageRecordPageResponse,
} from '../model/types';

type BackendUsageQueryParams = QueryParams & {
  apiCredentialId?: string;
  requestedModel?: string;
  requestProtocol?: string;
  startInclusive?: string;
  endExclusive?: string;
  userAccountId?: string;
  providerChannelId?: string;
  page: number;
  size: UsagePageSize;
};

function cleanOptionalString(value: string | undefined): string | undefined {
  const trimmed = value?.trim();
  return trimmed ? trimmed : undefined;
}

function cleanPositiveInteger(value: string | undefined): string | undefined {
  const trimmed = cleanOptionalString(value);
  if (!trimmed || !/^\d+$/.test(trimmed)) {
    return undefined;
  }
  return Number(trimmed) > 0 ? trimmed : undefined;
}

function cleanIsoDate(value: string | undefined): string | undefined {
  const trimmed = cleanOptionalString(value);
  if (!trimmed) {
    return undefined;
  }
  const time = Date.parse(trimmed);
  return Number.isNaN(time) ? undefined : new Date(time).toISOString();
}

function toTokenAmount(value: number | undefined): number {
  const parsed = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(parsed) ? Math.max(0, parsed) : 0;
}

function toBackendParams(params: QueryUsageRecordsRequest): BackendUsageQueryParams {
  const startInclusive = cleanIsoDate(params.startTime);
  const endExclusive = cleanIsoDate(params.endTime);
  const hasValidTimeRange = !startInclusive || !endExclusive || Date.parse(startInclusive) < Date.parse(endExclusive);
  return {
    apiCredentialId: cleanPositiveInteger(params.apiCredentialId),
    requestedModel: cleanOptionalString(params.model),
    requestProtocol: cleanOptionalString(params.protocolType),
    startInclusive: hasValidTimeRange ? startInclusive : undefined,
    endExclusive: hasValidTimeRange ? endExclusive : undefined,
    userAccountId: 'userId' in params ? cleanPositiveInteger(params.userId) : undefined,
    providerChannelId: 'providerChannelId' in params ? cleanPositiveInteger(params.providerChannelId) : undefined,
    page: params.page,
    size: params.pageSize,
  };
}

function toFrontendPage(response: UsageRecordBackendPageResponse): UsageRecordPageResponse {
  const records = Array.isArray(response?.records) ? response.records : [];
  const page = Number.isFinite(response?.page) ? response.page : 1;
  const size = response?.size === 100 || response?.size === 200 ? response.size : 50;
  const totalElements = Number.isFinite(response?.totalElements) ? response.totalElements : records.length;
  const filteredTotalTokens = toTokenAmount(response?.filteredTotalTokens);
  const filteredActualTokens = toTokenAmount(response?.filteredActualTokens);
  return {
    records: records.map(toUsageRecordResponse),
    page,
    pageSize: size,
    total: totalElements,
    totalTokens: filteredTotalTokens,
    actualTokens: filteredActualTokens,
    summary: {
      totalTokens: filteredTotalTokens,
      actualTokens: filteredActualTokens,
      recordCount: totalElements,
    },
  };
}

async function queryUsageRecords(
  path: string,
  params: QueryUsageRecordsRequest
): Promise<ApiResponse<UsageRecordPageResponse>> {
  const response = await apiClient.get<UsageRecordBackendPageResponse>(path, toBackendParams(params));
  return {
    ...response,
    data: toFrontendPage(response.data),
  };
}

export async function queryMyUsageRecords(
  params: QueryMyUsageRecordsRequest
): Promise<ApiResponse<UsageRecordPageResponse>> {
  return queryUsageRecords('/api/usage-records', params);
}

export async function queryAdminUsageRecords(
  params: QueryAdminUsageRecordsRequest
): Promise<ApiResponse<UsageRecordPageResponse>> {
  return queryUsageRecords('/api/admin/usage-records', params);
}

export async function queryQuality(scope: UsageScope, filters: QueryUsageRecordsRequest, dimension: QualityDimension) {
  const path = scope === 'admin' ? '/api/admin/usage-records/quality' : '/api/usage-records/quality';
  const { page, size, ...params } = toBackendParams(filters);
  const response = await apiClient.get<UsageQuality>(path, { ...params, dimension });
  return response.data;
}
