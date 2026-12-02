ALTER TABLE conversation
    ADD COLUMN report_mcp_id UUID,
    ADD COLUMN report_experiment_code VARCHAR(160),
    ADD COLUMN report_experiment_name VARCHAR(240);

WITH previous_report AS (
    SELECT DISTINCT ON (j.conversation_id) j.conversation_id, j.user_id, j.experiment_code,
        CASE WHEN r.kind='mcp' THEN r.id ELSE r.required_mcp_id END AS mcp_id
    FROM report_skill_job j
    LEFT JOIN workshop_resource r ON r.id=j.resource_id
    WHERE char_length(j.experiment_code) BETWEEN 1 AND 160
    ORDER BY j.conversation_id,j.created_at DESC,j.id DESC
)
UPDATE conversation c SET report_mcp_id=p.mcp_id,report_experiment_code=p.experiment_code
FROM previous_report p WHERE c.id=p.conversation_id AND c.user_id=p.user_id;
