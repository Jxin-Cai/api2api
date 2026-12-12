ALTER TABLE model_groups ADD COLUMN blocked_models TEXT NOT NULL DEFAULT '[]';

-- Include disabled and temporarily unavailable routes, so re-enabling them cannot
-- accidentally grant access to a model that was previously denied.
WITH known_models AS (
    SELECT DISTINCT btrim(requested_model) AS name FROM channel_model_supports
), permissions AS (
    SELECT id, CASE WHEN left(btrim(model_whitelist), 1) = '[' THEN model_whitelist::jsonb
                    ELSE to_jsonb(regexp_split_to_array(btrim(model_whitelist), '\s*,\s*'))
               END AS allowed
    FROM model_groups
)
UPDATE model_groups AS g
SET blocked_models = (
    SELECT COALESCE(json_agg(name ORDER BY name)::text, '[]')
    FROM known_models WHERE NOT (permissions.allowed ? name)
)
FROM permissions WHERE permissions.id = g.id;

ALTER TABLE model_groups DROP COLUMN model_whitelist;
