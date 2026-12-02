ALTER TABLE report_skill_job
    ADD COLUMN preview_content JSONB,
    ADD COLUMN export_parameters JSONB,
    ADD COLUMN preview_expires_at TIMESTAMPTZ,
    ADD COLUMN report_mcp_id UUID,
    ADD COLUMN report_mcp_url TEXT;
