import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildExclusionOptions } from '../src/features/manage-model-groups/model/exclusionOptions';

const group = { name: 'group', blockedModels: ['shared', 'removed'], blockedChannelIds: ['1', '2'] };
const shared = { requestedModel: 'shared' };
const remaining = { id: 1, name: 'remaining', status: 'DISABLED', supportedModels: [shared, shared] };

test('test_keeps_only_configured_exclusions_when_a_channel_was_deleted', () => {
  const options = buildExclusionOptions([remaining]);

  const filtered = options.filterExclusions(group);

  assert.deepEqual(filtered, { name: 'group', blockedModels: ['shared'], blockedChannelIds: ['1'] });
});

test('test_drops_model_but_keeps_channel_when_last_support_was_removed', () => {
  const options = buildExclusionOptions([{ ...remaining, supportedModels: [] }]);

  const filtered = options.filterExclusions(group);

  assert.deepEqual(filtered, { name: 'group', blockedModels: [], blockedChannelIds: ['1'] });
});

test('test_counts_unique_channels_when_a_model_has_multiple_protocols', () => {
  const second = { ...remaining, id: 2, status: 'ENABLED' };

  const options = buildExclusionOptions([remaining, second]);

  assert.deepEqual(options.modelOptions, [{ value: 'shared', label: 'shared（2 个渠道）' }]);
});
