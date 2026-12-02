UPDATE system_setting
SET setting_value = jsonb_set(setting_value::jsonb, '{platformName}', to_jsonb('智能工作台'::text))::text,
    updated_at = CURRENT_TIMESTAMP
WHERE setting_key = 'platform_settings'
  AND NULLIF(btrim(setting_value), '')::jsonb ->> 'platformName' = 'SITP智能AI工作台';
