ALTER TABLE workshop_resource
    ADD COLUMN mcp_scope TEXT CHECK (mcp_scope IN ('private', 'teams', 'everyone')),
    ADD COLUMN mcp_paused BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN mcp_pause_reason TEXT;

CREATE TABLE workshop_mcp_team (
    resource_id UUID NOT NULL REFERENCES workshop_resource(id) ON DELETE CASCADE,
    team_id UUID NOT NULL REFERENCES team_space(id) ON DELETE CASCADE,
    PRIMARY KEY (resource_id, team_id)
);

CREATE FUNCTION workshop_mcp_visible(resource UUID, publisher BIGINT, scope TEXT, viewer BIGINT, same_org BOOLEAN)
RETURNS BOOLEAN LANGUAGE SQL STABLE AS $$
    SELECT publisher = viewer
        OR COALESCE((scope = 'everyone'), FALSE)
        OR (scope IS NULL AND same_org)
        OR (scope = 'teams' AND EXISTS (
            SELECT 1 FROM workshop_mcp_team s
            JOIN team_space t ON t.id=s.team_id AND t.status='active'
            JOIN team_member recipient ON recipient.team_id=t.id AND recipient.user_id=viewer
            JOIN team_member owner ON owner.team_id=t.id AND owner.user_id=publisher
            WHERE s.resource_id=resource
        ))
$$;

CREATE TABLE workshop_mcp_network (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK(singleton),
    networks CIDR[] NOT NULL
);

CREATE TABLE workshop_mcp_health (
    resource_id UUID PRIMARY KEY REFERENCES workshop_resource(id) ON DELETE CASCADE,
    checked_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    outcome TEXT NOT NULL CHECK (outcome IN ('ok','error','timeout','blocked')),
    failures BIGINT NOT NULL DEFAULT 0,
    timeouts BIGINT NOT NULL DEFAULT 0
);
