ALTER TABLE workshop_chat_mcp_approval ADD COLUMN workflow_tools JSONB NOT NULL DEFAULT '[]'::jsonb;
UPDATE workshop_chat_mcp_approval
SET workflow_tools = '["list_experiments","get_experiment_context","list_report_templates","prepare_report","render_report_document","read_report_artifact"]'::jsonb
WHERE report_enabled;
ALTER TABLE workshop_chat_mcp_approval DROP COLUMN report_enabled;
