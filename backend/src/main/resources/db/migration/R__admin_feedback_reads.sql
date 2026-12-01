CREATE TABLE IF NOT EXISTS admin_feedback_read (
    admin_source VARCHAR(32) NOT NULL,
    admin_id BIGINT NOT NULL,
    feedback_id UUID NOT NULL REFERENCES user_feedback(id) ON DELETE CASCADE,
    PRIMARY KEY (admin_source, admin_id, feedback_id)
);
