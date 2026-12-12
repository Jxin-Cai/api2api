import { useQuery, type UseQueryResult } from '@tanstack/react-query';

import { queryAdminUsageRecords, queryMyUsageRecords } from '../api/usageRecordApi';
import type {
  QueryAdminUsageRecordsRequest,
  QueryMyUsageRecordsRequest,
  UsageRecordPageResponse,
  UsageScope,
} from './types';

export const USAGE_RECORDS_QUERY_KEY = 'usageRecords';

export interface UseUsageRecordsParams {
  scope: UsageScope;
  enabled?: boolean;
  filters: QueryMyUsageRecordsRequest | QueryAdminUsageRecordsRequest;
}

export function useUsageRecords(
  params: UseUsageRecordsParams
): UseQueryResult<UsageRecordPageResponse> {
  return useQuery({
    enabled: params.enabled,
    queryKey: [USAGE_RECORDS_QUERY_KEY, params.scope, params.filters],
    refetchInterval: (query) => query.state.data?.records.some((row) => row.status === 'PENDING') ? 5000 : false,
    queryFn: async (): Promise<UsageRecordPageResponse> => {
      const response = params.scope === 'admin'
        ? await queryAdminUsageRecords(params.filters as QueryAdminUsageRecordsRequest)
        : await queryMyUsageRecords(params.filters as QueryMyUsageRecordsRequest);
      return response.data;
    },
  });
}
