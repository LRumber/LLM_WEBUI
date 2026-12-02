CREATE TABLE workshop_resource (
    id UUID PRIMARY KEY,
    publisher_id BIGINT NOT NULL REFERENCES app_user(id),
    kind VARCHAR(8) NOT NULL CHECK (kind IN ('skill', 'mcp')),
    title VARCHAR(100) NOT NULL,
    description VARCHAR(2000) NOT NULL,
    version VARCHAR(40) NOT NULL,
    skill_name VARCHAR(64),
    skill_zip BYTEA,
    skill_sha256 CHAR(64),
    mcp_url VARCHAR(1000),
    required_mcp_id UUID REFERENCES workshop_resource(id),
    published_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    withdrawn_at TIMESTAMPTZ,
    CHECK ((kind = 'skill' AND skill_zip IS NOT NULL AND skill_name IS NOT NULL AND skill_sha256 IS NOT NULL AND mcp_url IS NULL)
        OR (kind = 'mcp' AND mcp_url IS NOT NULL AND skill_zip IS NULL AND required_mcp_id IS NULL))
);

CREATE INDEX idx_workshop_published ON workshop_resource (published_at DESC) WHERE withdrawn_at IS NULL;
