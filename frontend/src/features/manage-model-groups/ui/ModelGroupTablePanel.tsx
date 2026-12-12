import { CopyOutlined, DeleteOutlined, EditOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, App, Button, Card, Empty, Space, Table, Tag, Tooltip, Typography, theme } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useMemo, useState, type ReactElement } from 'react';

import { useProviderChannels } from '@entities/provider-channel';
import { useTokenQuotas } from '@entities/token-quota';
import { useModelGroups, type ModelGroupResponse } from '@entities/model-group';
import { PageState } from '@shared/ui';

import { useModelGroupMutations } from '../model/useModelGroupMutations';
import { createModelGroupCopyName, type ModelGroupFormState } from '../model/modelGroupForm';
import { buildExclusionOptions } from '../model/exclusionOptions';
import { ModelGroupFormModal } from './ModelGroupFormModal';

export function ModelGroupTablePanel() {
  const { token } = theme.useToken();
  const { message, modal } = App.useApp();
  const { groups, query } = useModelGroups();
  const providers = useProviderChannels({ staleTime: 0, refetchOnWindowFocus: true });
  const providersReady = providers.isSuccess && !providers.isFetching;
  const exclusions = useMemo(() => buildExclusionOptions(providers.channels), [providers.channels]);
  const visibleGroups = useMemo(() => groups.map(group => exclusions.filterExclusions(group)), [groups, exclusions]);
  const { targets } = useTokenQuotas();
  const credentials = useMemo(() => targets.filter((target) => target.scope === 'API_KEY'), [targets]);
  const { deleteMutation } = useModelGroupMutations();
  const [formState, setFormState] = useState<ModelGroupFormState | null>(null);

  const bindingCounts = useMemo(() => credentials.reduce((counts, credential) => {
    counts.set(credential.modelGroupId, (counts.get(credential.modelGroupId) ?? 0) + 1);
    return counts;
  }, new Map<string, number>()), [credentials]);

  function openCreate(): void {
    setFormState({ mode: 'create' });
  }

  function openEdit(group: ModelGroupResponse): void {
    setFormState({ mode: 'edit', group });
  }

  function openCopy(group: ModelGroupResponse): void {
    setFormState({ mode: 'copy', group, name: createModelGroupCopyName(group.name, groups) });
  }

  function confirmDelete(group: ModelGroupResponse): void {
    const bindingCount = bindingCounts.get(group.id) ?? 0;
    if (bindingCount > 0) {
      message.warning(`请先将该分组下的 ${bindingCount} 个 Key 迁移到其他分组`);
      return;
    }
    modal.confirm({
      title: `删除分组“${group.name}”？`,
      content: '删除后无法恢复。',
      okText: '删除',
      cancelText: '取消',
      okButtonProps: { danger: true },
      onOk: async (): Promise<void> => {
        await deleteMutation.mutateAsync(group.id);
        message.success('模型分组已删除');
      },
    });
  }

  const columns: ColumnsType<ModelGroupResponse> = [
    {
      title: '分组',
      key: 'name',
      width: 240,
      render: (_: unknown, group): ReactElement => (
        <Space direction="vertical" size={0}>
          <Typography.Text strong>{group.name}</Typography.Text>
          <Typography.Text type="secondary" copyable={{ text: group.id }}>{group.id}</Typography.Text>
        </Space>
      ),
    },
    {
      title: '不可用模型',
      dataIndex: 'blockedModels',
      key: 'blockedModels',
      render: (models: string[]): ReactElement => (
        <Space size={[4, 6]} wrap>
          {models.length === 0 ? <Typography.Text type="secondary">未排除</Typography.Text> : models.slice(0, 4).map((model) => <Tag key={model} color="red">{model}</Tag>)}
          {models.length > 4 ? <Tooltip title={models.slice(4).join(', ')}><Tag>+{models.length - 4}</Tag></Tooltip> : null}
        </Space>
      ),
    },
    {
      title: '不可用渠道',
      key: 'blockedChannels',
      width: 220,
      render: (_: unknown, group): ReactElement => <Space size={[4, 6]} wrap>
        {group.blockedChannelIds.length === 0 ? <Tag color="green">全部可用</Tag> : group.blockedChannelIds.map(id => {
          return <Tag key={id}>{exclusions.channelNames.get(id)}</Tag>;
        })}
      </Space>,
    },
    {
      title: '当前支持',
      key: 'effectiveModels',
      render: (_: unknown, group): ReactElement => (
        <Space size={[4, 6]} wrap>
          {group.effectiveModels.length === 0 ? <Typography.Text type="secondary">暂无有效支持</Typography.Text> : group.effectiveModels.slice(0, 4).map((model) => <Tag key={model} color="green">{model}</Tag>)}
          {group.effectiveModels.length > 4 ? <Tooltip title={group.effectiveModels.slice(4).join(', ')}><Tag>+{group.effectiveModels.length - 4}</Tag></Tooltip> : null}
        </Space>
      ),
    },
    {
      title: '已绑定 Key',
      key: 'bindings',
      width: 120,
      render: (_: unknown, group): ReactElement => <Tag color={(bindingCounts.get(group.id) ?? 0) > 0 ? 'blue' : 'default'}>{bindingCounts.get(group.id) ?? 0}</Tag>,
    },
    {
      title: '',
      key: 'actions',
      width: 152,
      align: 'right',
      render: (_: unknown, group): ReactElement => (
        <Space size={4}>
          <Tooltip title="编辑分组"><Button type="text" icon={<EditOutlined />} disabled={!providersReady || query.isFetching} aria-label={`编辑分组 ${group.name}`} onClick={(): void => openEdit(group)} /></Tooltip>
          <Tooltip title="复制分组"><Button type="text" icon={<CopyOutlined />} disabled={!providersReady || query.isFetching} aria-label={`复制分组 ${group.name}`} onClick={(): void => openCopy(group)} /></Tooltip>
          <Tooltip title={(bindingCounts.get(group.id) ?? 0) > 0 ? '仍有 Key 绑定，不能删除' : '删除分组'}>
            <Button type="text" danger icon={<DeleteOutlined />} aria-label={`删除分组 ${group.name}`} onClick={(): void => confirmDelete(group)} />
          </Tooltip>
        </Space>
      ),
    },
  ];

  if (providers.isError && !providers.data) {
    return <PageState status="error" title="渠道列表加载失败" description={providers.error.message} onRetry={() => void providers.refetch()} />;
  }
  if (query.isError) {
    return <PageState status="error" title="模型分组加载失败" description={query.error.message} onRetry={(): void => { query.refetch().catch((): void => undefined); }} />;
  }

  return (
    <>
      <Alert type="info" showIcon message="分组集中管理模型权限" description="每个 API Key 绑定一个分组。只需选择要排除的模型和渠道，新增模型和渠道默认可用。“当前支持”列出排除后仍有可用渠道的模型。" style={{ marginBottom: 16, background: token.colorBgContainer, borderColor: token.colorBorder }} />
      {providers.isError ? <Alert type="error" message="渠道列表刷新失败，请重试后再保存分组。" /> : null}
      <Card className="api-credential-table-card">
        <div className="api-credential-toolbar">
          <div className="api-credential-toolbar__copy">
            <Typography.Title level={4} className="api-credential-toolbar__title">模型分组</Typography.Title>
            <Typography.Text type="secondary">{groups.length} 个分组，共绑定 {credentials.length} 个 Key</Typography.Text>
          </div>
          <Space wrap>
            <Button aria-label="刷新模型分组" icon={<ReloadOutlined />} onClick={() => void Promise.all([query.refetch(), providers.refetch()])} loading={query.isFetching || providers.isFetching} />
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate} disabled={!providersReady}>创建分组</Button>
          </Space>
        </div>
        <Table<ModelGroupResponse> rowKey="id" columns={columns} dataSource={providers.data ? visibleGroups : []} loading={query.isLoading || providers.isLoading} pagination={false} scroll={{ x: 960 }} locale={{ emptyText: <Empty description="暂无模型分组，请先创建" /> }} />
      </Card>
      <ModelGroupFormModal state={formState} exclusions={exclusions} providersReady={providersReady} onClose={(): void => setFormState(null)} onSaved={(): void => { message.success(formState?.mode === 'copy' ? '模型分组已复制' : '模型分组已保存'); }} />
    </>
  );
}
