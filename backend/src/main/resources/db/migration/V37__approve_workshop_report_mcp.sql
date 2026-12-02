-- Approvals are scoped to the service address and the owning workshop organization.
CREATE TABLE workshop_report_mcp_approval (
    resource_id UUID PRIMARY KEY REFERENCES workshop_resource(id),
    approved_url VARCHAR(1000) NOT NULL,
    tenant_id BIGINT,
    enabled BOOLEAN NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A report stays linked to its published Skill version after service authorization changes.
ALTER TABLE report_skill_job DROP CONSTRAINT report_skill_job_resource_id_version_fkey;
ALTER TABLE report_skill_job ADD CONSTRAINT report_skill_job_skill_version_fkey
    FOREIGN KEY (resource_id, version) REFERENCES workshop_resource(id, version);
