import { Button, Card, Space, Tabs } from 'antd';
import { useState } from 'react';

import { UsageQualityChart, useUsageRecords, UsageRecordTable, UsageTokenSummary, type UsageScope } from '@entities/usage-record';
import { UsagePageSizeSelector, UsageRecordFilterBar, useUsageFilters } from '@features/filter-usage-records';
import { PageState } from '@shared/ui';

interface UsageRecordsPanelProps {
  scope: UsageScope;
}

export function UsageRecordsPanel({ scope }: UsageRecordsPanelProps) {
  const { filters, setFilter, setFilters, resetFilters, setPage } = useUsageFilters();
  const [tab, setTab] = useState('records');
  const query = useUsageRecords({ scope, filters, enabled: tab === 'records' });
  const data = query.data;

  const retry = (): void => { query.refetch().catch(() => undefined); };

  return (
    <Card>
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <UsageRecordFilterBar
          scope={scope}
          filters={filters}
          onFilterChange={setFilter}
          onFiltersChange={setFilters}
          onReset={resetFilters}
          disabled={query.isFetching}
        />
        <Tabs activeKey={tab} onChange={setTab} items={[
          { key: 'records', label: '请求明细' }, { key: 'quality', label: '服务质量' },
        ]} />
        {tab === 'quality' ? (
          <UsageQualityChart scope={scope} filters={filters} />
        ) : (
          <>
            <UsagePageSizeSelector value={filters.pageSize} onChange={(pageSize): void => setPage(1, pageSize)} />
            {query.isError && !query.isFetching ? (
              <PageState
                status="error"
                title="使用记录加载失败"
                description={query.error.message}
                onRetry={retry}
              />
            ) : (
              <>
                <UsageTokenSummary
                  scope={scope}
                  totalTokens={data?.summary?.totalTokens ?? data?.totalTokens ?? 0}
                  actualTokens={data?.summary?.actualTokens ?? data?.actualTokens ?? 0}
                  recordCount={data?.summary?.recordCount ?? data?.total ?? 0}
                  loading={query.isLoading}
                />
                <UsageRecordTable
                  scope={scope}
                  records={data?.records ?? []}
                  loading={query.isLoading || query.isFetching}
                  pagination={{ page: filters.page, pageSize: filters.pageSize, total: data?.total ?? 0 }}
                  onPageChange={setPage}
                />
              </>
            )}
            {query.isError && !query.isFetching ? (
              <Button onClick={resetFilters}>重置筛选</Button>
            ) : null}
          </>
        )}
      </Space>
    </Card>
  );
}
