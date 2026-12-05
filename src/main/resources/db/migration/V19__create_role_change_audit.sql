CREATE TABLE role_change_audit (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT clock_timestamp(),
    actor_user_id BIGINT NOT NULL,
    target_user_id BIGINT NOT NULL,
    previous_role VARCHAR(20) NOT NULL CHECK (previous_role IN ('USER', 'ADMIN')),
    new_role VARCHAR(20) NOT NULL CHECK (new_role IN ('USER', 'ADMIN')),
    CHECK (actor_user_id <> target_user_id),
    CHECK (previous_role <> new_role)
);

-- Retain the historical IDs even when the corresponding accounts are deleted.
CREATE INDEX idx_role_change_audit_target ON role_change_audit (target_user_id, changed_at DESC);
