import type { SaveModelGroupRequest } from '@entities/model-group';
import type { ProviderChannelResponse } from '@entities/provider-channel';

type ExclusionChannel = Pick<ProviderChannelResponse, 'id' | 'name' | 'status'> & {
  supportedModels: Array<{ requestedModel: string }>;
};

export function buildExclusionOptions(channels: ExclusionChannel[]) {
  const channelNames = new Map(channels.map(channel => [String(channel.id), channel.name]));
  const channelOptions = channels.map(channel => ({
    value: String(channel.id),
    label: `${channel.name}${channel.status === 'DISABLED' ? '（已停用）' : ''}`,
  }));
  const counts = new Map<string, number>();
  for (const channel of channels) {
    // Multiple protocols on one channel still count as one provider, regardless of routing status.
    const names = new Set(channel.supportedModels.map(model => model.requestedModel));
    for (const name of names) counts.set(name, (counts.get(name) ?? 0) + 1);
  }
  const modelOptions = [...counts.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([value, count]) => ({ value, label: count > 1 ? `${value}（${count} 个渠道）` : value }));

  function filterExclusions<T extends SaveModelGroupRequest>(group: T): T {
    return {
      ...group,
      blockedModels: group.blockedModels.filter(model => counts.has(model)),
      blockedChannelIds: group.blockedChannelIds.filter(id => channelNames.has(id)),
    };
  }
  return { channelNames, channelOptions, modelOptions, filterExclusions };
}

export type ExclusionOptions = ReturnType<typeof buildExclusionOptions>;
