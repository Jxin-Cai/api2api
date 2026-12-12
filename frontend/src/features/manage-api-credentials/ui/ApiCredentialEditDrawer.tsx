import type { ModelGroupOption } from '@entities/model-group';
import { Alert, App, Button, Descriptions, Drawer, Input, Select, Space, Tabs } from 'antd';
import { useEffect, useState } from 'react';

import { ApiCredentialStatusTag, type ApiCredentialResponse } from '@entities/api-credential';

import { CredentialQuotaDetails } from './CredentialQuotaDetails';
import type { ApiCredentialEditSection } from '../model/types';
import { useApiCredentialMutations } from '../model/useApiCredentialMutations';

interface ApiCredentialEditDrawerProps {
  /** Drawer 打开状态 */
  open: boolean;
  /** 当前编辑的 API Key */
  credential: ApiCredentialResponse | null;
  /** 关闭 Drawer */
  onClose: () => void;
  /** 可绑定的模型分组 */
  groupOptions?: ModelGroupOption[];
  /** 更新成功回调 */
  onUpdated: (credential: ApiCredentialResponse) => void;
}

export function ApiCredentialEditDrawer({ open, credential, onClose, groupOptions = [], onUpdated }: ApiCredentialEditDrawerProps) {
  const { message } = App.useApp();
  const { renameMutation, groupMutation } = useApiCredentialMutations();
  const [activeSection, setActiveSection] = useState<ApiCredentialEditSection>('name');
  const [nameDraft, setNameDraft] = useState('');
  const [modelGroupIdDraft, setModelGroupIdDraft] = useState('');

  useEffect((): void => {
    if (credential) {
      setNameDraft(credential.name);
      setModelGroupIdDraft(credential.modelGroupId);
      setActiveSection('name');
    }
  }, [credential]);

  const submitting = renameMutation.isPending || groupMutation.isPending;

  async function handleSaveName(): Promise<void> {
    if (!credential || !nameDraft.trim()) {
      return;
    }
    const updated = await renameMutation.mutateAsync({ id: credential.id, params: { name: nameDraft.trim() } });
    message.success('名称已更新');
    onUpdated(updated);
  }

  async function handleSaveGroup(): Promise<void> {
    if (!credential || !modelGroupIdDraft) {
      return;
    }
    const updated = await groupMutation.mutateAsync({ id: credential.id, params: { modelGroupId: modelGroupIdDraft } });
    message.success('模型分组已更新');
    onUpdated(updated);
  }

  return (
    <Drawer title="编辑 API Key" open={open} onClose={onClose} width={680} destroyOnHidden>
      {!credential ? (
        <Alert type="info" showIcon message="请选择要编辑的 API Key" />
      ) : (
        <Space direction="vertical" style={{ width: '100%' }} size={16}>
          <Descriptions size="small" column={1} bordered>
            <Descriptions.Item label="名称">{credential.name}</Descriptions.Item>
            <Descriptions.Item label="ID">{credential.id}</Descriptions.Item>
            <Descriptions.Item label="状态"><ApiCredentialStatusTag status={credential.status} /></Descriptions.Item>
          </Descriptions>
          <Alert type="info" showIcon message="Key 的模型和渠道权限由所绑定分组统一控制；分组额度与此 Key 的专属额度同时生效。" />
          <Tabs
            activeKey={activeSection}
            onChange={(key): void => setActiveSection(key as ApiCredentialEditSection)}
            items={[
              { key: 'quotas', label: 'Token 额度', children: <CredentialQuotaDetails key={credential.id} keyId={credential.id} models={groupOptions.find(group => group.value === credential.modelGroupId)?.effectiveModels ?? []} /> },
              {
                key: 'name',
                label: '名称',
                children: (
                  <Space direction="vertical" style={{ width: '100%' }}>
                    <Input value={nameDraft} onChange={(event): void => setNameDraft(event.target.value)} disabled={submitting} />
                    <Button type="primary" onClick={handleSaveName} loading={renameMutation.isPending} disabled={!nameDraft.trim()}>保存名称</Button>
                  </Space>
                ),
              },
              {
                key: 'group',
                label: '模型分组',
                children: (
                  <Space direction="vertical" style={{ width: '100%' }}>
                    <Select value={modelGroupIdDraft || undefined} onChange={setModelGroupIdDraft} options={groupOptions} disabled={submitting} placeholder="选择模型分组" />
                    <Button type="primary" onClick={handleSaveGroup} loading={groupMutation.isPending} disabled={!modelGroupIdDraft}>保存分组</Button>
                  </Space>
                ),
              },
            ]}
          />
        </Space>
      )}
    </Drawer>
  );
}
