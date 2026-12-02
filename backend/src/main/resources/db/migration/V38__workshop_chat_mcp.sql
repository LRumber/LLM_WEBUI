CREATE TABLE workshop_chat_mcp_approval (
    resource_id UUID PRIMARY KEY REFERENCES workshop_resource(id),
    approved_url VARCHAR(1000) NOT NULL,
    tenant_id BIGINT,
    tool_names JSONB NOT NULL
);
