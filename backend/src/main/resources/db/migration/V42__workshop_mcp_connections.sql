CREATE TABLE workshop_mcp_connection (
    resource_id UUID PRIMARY KEY REFERENCES workshop_resource(id) ON DELETE CASCADE,
    endpoint_url VARCHAR(1000) NOT NULL,
    tenant_id BIGINT,
    encrypted_key BYTEA
);
