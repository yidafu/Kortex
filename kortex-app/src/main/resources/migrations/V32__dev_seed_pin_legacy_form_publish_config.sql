-- TD-01: freeze only the exact configuration declared by the V26/V27 dev seeds.
-- Never derive a historical configuration from the mutable form definition.
UPDATE kx_form_version AS v
SET snapshot = v.snapshot || jsonb_build_object('publishConfig', seed.config)
FROM (
    VALUES
        ('remote-meter-alarm', '{"approvalKey":"remote-meter-alarm-flow","approvalGates":[{"gate":"COMPLETION","approvalKey":"std-approval"}]}'::jsonb),
        ('abnormal-report', '{"approvalKey":"abnormal-report-flow"}'::jsonb)
) AS seed(form_key, config)
WHERE v.form_key = seed.form_key
  AND v.version = 1
  AND v.create_by = 'seed'
  AND v.snapshot -> 'json' ->> 'formKey' = seed.form_key
  AND NOT (v.snapshot ? 'publishConfig');
