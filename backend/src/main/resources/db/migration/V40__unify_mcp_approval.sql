ALTER TABLE workshop_chat_mcp_approval ADD COLUMN report_enabled BOOLEAN NOT NULL DEFAULT false;

-- Carry forward approvals already granted to the report service; do not expand organizational scope.
INSERT INTO workshop_chat_mcp_approval(resource_id, approved_url, tenant_id, tool_names, report_enabled)
SELECT resource_id, approved_url, tenant_id,
       '["list_experiments","get_experiment_context","check_report_data_quality","analyze_device","list_report_templates"]'::jsonb,
       true
FROM workshop_report_mcp_approval
WHERE enabled
ON CONFLICT (resource_id) DO UPDATE SET
    report_enabled=true,
    tool_names=EXCLUDED.tool_names
WHERE workshop_chat_mcp_approval.approved_url=EXCLUDED.approved_url
  AND workshop_chat_mcp_approval.tenant_id IS NOT DISTINCT FROM EXCLUDED.tenant_id;
