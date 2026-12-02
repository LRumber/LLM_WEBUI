ALTER TABLE workshop_resource
    ADD COLUMN max_tool_calls SMALLINT NOT NULL DEFAULT 12,
    ADD CONSTRAINT workshop_skill_tool_calls_range CHECK (max_tool_calls BETWEEN 1 AND 30);
