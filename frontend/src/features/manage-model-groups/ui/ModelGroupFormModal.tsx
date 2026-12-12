import { Alert, Button, Form, Input, Modal, Select, Space } from 'antd';
import { useEffect, useState } from 'react';
import type { ModelGroupResponse, SaveModelGroupRequest } from '@entities/model-group';
import type { ExclusionOptions } from '../model/exclusionOptions';
import { useModelGroupMutations } from '../model/useModelGroupMutations';
import type { ModelGroupFormState } from '../model/modelGroupForm';

interface Props {
  state: ModelGroupFormState | null;
  exclusions: ExclusionOptions;
  providersReady: boolean;
  onClose: () => void;
  onSaved: (group: ModelGroupResponse) => void;
}
const EMPTY: SaveModelGroupRequest = { name: '', blockedModels: [], blockedChannelIds: [] };

export function ModelGroupFormModal({ state, exclusions, providersReady, onClose, onSaved }: Props) {
  const { createMutation, updateMutation } = useModelGroupMutations();
  const open = state !== null;
  const [draft, setDraft] = useState<SaveModelGroupRequest>(EMPTY);
  const form = exclusions.filterExclusions(draft);
  const { reset: resetCreate } = createMutation;
  const { reset: resetUpdate } = updateMutation;
  useEffect(() => {
    if (!state) return;
    resetCreate();
    resetUpdate();
    setDraft(state.mode === 'create' ? EMPTY : {
      name: state.mode === 'copy' ? state.name : state.group.name,
      blockedModels: [...state.group.blockedModels],
      blockedChannelIds: [...state.group.blockedChannelIds],
    });
  }, [state, resetCreate, resetUpdate]);
  const mutation = state?.mode === 'edit' ? updateMutation : createMutation;
  async function submit(): Promise<void> {
    if (!state || mutation.isPending || !providersReady) return;
    const params = { ...form, name: form.name.trim() };
    if (!params.name) return;
    try {
      const saved = state.mode === 'edit'
        ? await updateMutation.mutateAsync({ id: state.group.id, params })
        : await createMutation.mutateAsync(params);
      onSaved(saved);
      onClose();
    } catch {
      // The mutation error is displayed below; keep the form open for correction.
    }
  }
  return (
    <Modal title={state?.mode === 'edit' ? '编辑模型分组' : state?.mode === 'copy' ? '复制模型分组' : '创建模型分组'} open={open} onCancel={() => { if (!mutation.isPending) onClose(); }} closable={!mutation.isPending} maskClosable={!mutation.isPending} keyboard={!mutation.isPending} footer={null} width={600} destroyOnHidden>
      <Form layout="vertical" onFinish={submit}>
        {!providersReady ? <Alert type="warning" showIcon message="渠道数据尚未就绪，暂时无法保存。若刷新失败，请关闭弹窗并重试。" /> : null}
        {state?.mode === 'copy' ? <Alert type="info" showIcon message={`已复制“${state.group.name}”的模型和渠道配置，可修改后保存为新分组。`} style={{ marginBottom: 16 }} /> : null}
        <Form.Item label="分组名称" htmlFor="model-group-name" required>
          <Input id="model-group-name" autoFocus value={form.name} maxLength={100} onChange={(event) => setDraft({ ...form, name: event.target.value })} placeholder="例如：标准模型" disabled={mutation.isPending} />
        </Form.Item>
        <Form.Item label="不可用模型" htmlFor="model-group-models" extra="选中的模型将禁止调用。留空不限制模型，后续新增的模型默认可用。">
          <Select id="model-group-models" mode="multiple" allowClear showSearch optionFilterProp="label"
            value={form.blockedModels} options={exclusions.modelOptions} disabled={mutation.isPending}
            onChange={(blockedModels: string[]) => setDraft({ ...form, blockedModels })}
            placeholder="选择要排除的模型" />
        </Form.Item>
        <Form.Item label="不可用渠道" htmlFor="model-group-channels" extra="默认全部渠道可用，包括之后新建的渠道。这里选出的渠道不参与该分组的路由。">
          <Select id="model-group-channels" mode="multiple" allowClear showSearch optionFilterProp="label"
            value={form.blockedChannelIds}
            options={exclusions.channelOptions} disabled={mutation.isPending}
            onChange={(blockedChannelIds: string[]) => setDraft({ ...form, blockedChannelIds })} placeholder="选择要排除的渠道，留空表示全部可用" />
          <Space style={{ marginTop: 8 }}>
            <Button size="small" disabled={mutation.isPending || form.blockedChannelIds.length === 0} onClick={() => setDraft({ ...form, blockedChannelIds: [] })}>清空排除</Button>
          </Space>
        </Form.Item>
        {form.blockedChannelIds.length > 0 ? <Alert type="info" showIcon message={`已排除 ${form.blockedChannelIds.length} 个渠道，其余渠道和之后新建的渠道仍然可用。`} style={{ marginBottom: 16 }} /> : null}
        <Alert type="info" showIcon message={state?.mode === 'copy' ? '新分组不继承原分组的 Key 绑定和限流额度，请在后台“限流”页单独配置额度。' : '额度请在后台“限流”页配置。分组内所有 Key 共享分组额度。'} style={{ marginBottom: 16 }} />
        {mutation.isError ? <Alert type="error" showIcon message="保存失败" description={mutation.error.message} style={{ marginBottom: 16 }} /> : null}
        <Space style={{ width: '100%', justifyContent: 'flex-end' }}>
          <Button onClick={onClose} disabled={mutation.isPending}>取消</Button>
          <Button type="primary" htmlType="submit" loading={mutation.isPending} disabled={!providersReady || !form.name.trim()}>{state?.mode === 'copy' ? '创建副本' : '保存分组'}</Button>
        </Space>
      </Form>
    </Modal>
  );
}
