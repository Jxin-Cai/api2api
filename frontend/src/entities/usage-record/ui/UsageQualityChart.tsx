import { Line } from '@ant-design/charts';
import { useQuery } from '@tanstack/react-query';
import { Alert, Button, Empty, Flex, Segmented, Spin, Table, Typography } from 'antd';
import dayjs from 'dayjs';
import { useState } from 'react';

import { useThemeStore } from '@shared/config/stores/useThemeStore';
import { queryQuality } from '../api/usageRecordApi';
import type { QualityDimension, UsageRecordFilters, UsageScope } from '../model/types';

import { chartPoints, summarize, type Metric, type Statistic } from '../model/quality';

export function UsageQualityChart({ scope, filters }: { scope: UsageScope; filters: UsageRecordFilters }) {
  const [dimension, setDimension] = useState<QualityDimension>('MODEL');
  const [metric, setMetric] = useState<Metric>('Duration');
  const [stat, setStat] = useState<Statistic>('avg');
  const dark = useThemeStore((state) => state.mode === 'dark');
  const query = useQuery({
    queryKey: ['usageQuality', scope, filters, dimension],
    queryFn: () => queryQuality(scope, filters, dimension),
    retry: false,
  });
  const availability = metric === 'Availability';
  const unit = availability ? '%' : metric === 'Tpot' ? ' ms/token' : ' ms';
  const points = query.data?.points ?? [];
  const rows = summarize(points);
  const data = chartPoints(points, query.data?.bucketSeconds ?? 3600, metric, stat);
  const interval = (query.data?.bucketSeconds ?? 3600) / 60;
  const bucketLabel = interval >= 60 ? `${interval / 60} 小时` : `${interval} 分钟`;
  const format = (value: number | null) => value == null ? '—' : `${Number(value).toFixed(availability || metric === 'Tpot' ? 2 : 0)}${unit}`;
  return (
    <Flex vertical gap={16}>
      <Flex wrap gap={12} align="center">
        {scope === 'admin' && <Segmented<QualityDimension> value={dimension} onChange={setDimension} options={[
          { label: '按模型', value: 'MODEL' }, { label: '按渠道', value: 'CHANNEL' },
        ]} />}
        <Segmented<Metric> value={metric} onChange={setMetric} options={[
          { label: '总耗时', value: 'Duration' }, { label: '首字 TTFT', value: 'Ttft' },
          { label: 'TPOT', value: 'Tpot' }, { label: '可用性', value: 'Availability' },
        ]} />
        {!availability && <Segmented<Statistic> value={stat} onChange={setStat} options={[
          { label: '平均值', value: 'avg' }, { label: 'P95', value: 'p95' },
        ]} />}
        <Button loading={query.isFetching} onClick={() => void query.refetch()}>刷新</Button>
      </Flex>
      <Typography.Text type="secondary">
        {filters.startTime ? '所选时间范围' : '近 24 小时'} · 每 {bucketLabel} 统计一次 · 展示请求量前 5 的{dimension === 'MODEL' ? '模型' : '渠道'}，可用上方筛选查看指定对象（最多 31 天）
      </Typography.Text>
      {query.isError ? <Alert type="error" message={query.error.message} /> : query.isLoading ? <Spin /> : <>
        {data.some((item) => item.value != null) ? <Line
          key={`${metric}-${dimension}-${stat}-${dark}`}
          data={data}
          height={270}
          connectNulls={false}
          theme={dark ? 'classicDark' : 'classic'}
          xField="time" yField="value" colorField="series"
          scale={{ x: { type: 'time' }, y: availability ? { domain: [0, 100] } : { zero: true } }}
          axis={{ x: { labelFormatter: (time: number) => dayjs(time).format(interval >= 1440 ? 'MM-DD' : 'MM-DD HH:mm') },
            y: { labelFormatter: format } }}
          legend={{ color: { position: 'bottom' } }}
          point={{ sizeField: 3, shapeField: 'circle' }}
          tooltip={{ title: (item: {time: number}) => dayjs(item.time).format('MM-DD HH:mm'),
            items: [{ channel: 'y', valueFormatter: format }] }}
        /> : <Empty description={rows.length ? '该指标暂无有效样本' : '当前条件下暂无已完成请求'} />}
        {rows.length > 0 && <Table size="small" rowKey="series" dataSource={rows} pagination={false} scroll={{ x: 640 }} columns={[
          { title: dimension === 'MODEL' ? '请求模型' : '最终渠道', dataIndex: 'series' },
          { title: '已完成', dataIndex: 'requests', align: 'right' },
          { title: '失败', align: 'right', render: (_, row) => row.requests - row.successes },
          { title: '可用性', align: 'right', render: (_, row) => `${(100 * row.successes / row.requests).toFixed(2)}%` },
          { title: 'TTFT 样本', dataIndex: 'ttftSamples', align: 'right' },
          { title: 'TPOT 样本', dataIndex: 'tpotSamples', align: 'right' },
        ]} />}
        <Typography.Text type="secondary">
          可用性按成功请求占已完成请求的比例计算。耗时仅统计成功请求，TTFT 和 TPOT 仅统计有首字数据的流式请求。渠道按最后一次尝试归属。
        </Typography.Text>
      </>}
    </Flex>
  );
}
