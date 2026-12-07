-- MDD Iteration 12c (admin console): account status (see docs repo, mdd/iteration12c/).
-- An administrator can deactivate any account and reactivate it later. Deactivation blocks access
-- and keeps all data; deleting data is the separate right to be forgotten.
ALTER TABLE users
    ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'DEACTIVATED'));

-- Append-only status history, the same pattern as consents: one row per change, the latest row
-- matches users.status. The reason is personal data written by an administrator, so it is stored
-- encrypted (V2 converter) and is required when deactivating. changed_by is the administrator who
-- made the change; it is kept as NULL if that administrator's account is deleted.
CREATE TABLE account_status_events (
    id         UUID         PRIMARY KEY,
    user_id    UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status     VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'DEACTIVATED')),
    reason     VARCHAR(4096),
    changed_by UUID         REFERENCES administrators (user_id) ON DELETE SET NULL,
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CHECK (status = 'ACTIVE' OR reason IS NOT NULL)
);

CREATE INDEX idx_account_status_events_user_changed_at
    ON account_status_events (user_id, changed_at);
