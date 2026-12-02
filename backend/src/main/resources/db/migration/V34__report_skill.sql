ALTER TABLE workshop_resource ADD UNIQUE (id, version);

CREATE TABLE workshop_executor_binding (
    resource_id UUID NOT NULL,
    version VARCHAR(40) NOT NULL,
    executor VARCHAR(40) NOT NULL CHECK (executor = 'report_generate'),
    enabled BOOLEAN NOT NULL,
    PRIMARY KEY (resource_id, version),
    FOREIGN KEY (resource_id, version) REFERENCES workshop_resource(id, version)
);

CREATE TABLE report_skill_job (
    id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    conversation_id UUID NOT NULL REFERENCES conversation(id),
    resource_id UUID NOT NULL,
    version VARCHAR(40) NOT NULL,
    title VARCHAR(100) NOT NULL,
    experiment_code TEXT NOT NULL,
    upstream_id VARCHAR(32),
    trace_id VARCHAR(80),
    status VARCHAR(24) NOT NULL DEFAULT 'SUBMITTING',
    step VARCHAR(40),
    progress INTEGER NOT NULL DEFAULT 0,
    reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (resource_id, version) REFERENCES workshop_executor_binding(resource_id, version)
);
CREATE INDEX idx_report_skill_conversation ON report_skill_job(conversation_id, user_id, created_at);
