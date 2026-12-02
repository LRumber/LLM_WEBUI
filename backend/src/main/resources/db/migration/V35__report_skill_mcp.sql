ALTER TABLE workshop_executor_binding ADD COLUMN approved_mcp_id UUID REFERENCES workshop_resource(id);
UPDATE workshop_executor_binding SET enabled=false WHERE approved_mcp_id IS NULL;
ALTER TABLE report_skill_job ADD COLUMN execution_mode VARCHAR(8) NOT NULL DEFAULT 'http';
ALTER TABLE report_skill_job ADD COLUMN word_bytes BYTEA;
ALTER TABLE report_skill_job ADD COLUMN step_updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
CREATE INDEX idx_report_skill_active ON report_skill_job(user_id, created_at) WHERE status IN ('SUBMITTING','RUNNING');
