ALTER TABLE model_groups ADD COLUMN blocked_channel_ids BIGINT[] NOT NULL DEFAULT '{}';

-- Preserve the channels each group can use today. Anything absent from the old
-- allowlist becomes blocked; channels created after this migration stay available.
UPDATE model_groups AS model_group
SET blocked_channel_ids = COALESCE((
    SELECT ARRAY_AGG(channel.id ORDER BY channel.id)
    FROM provider_channels AS channel
    WHERE NOT channel.deleted
      AND NOT (channel.id = ANY (model_group.allowed_channel_ids))
), '{}'::BIGINT[]);

ALTER TABLE model_groups DROP COLUMN allowed_channel_ids;
