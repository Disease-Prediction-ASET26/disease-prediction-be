-- MDD Iteration 12c (admin console): administrators manage accounts and read the access audit.
-- Both are audited, so the audit table accepts the two new resource types. The new index serves
-- the admin's audit page, which lists events newest first.
ALTER TABLE access_audit_events
    DROP CONSTRAINT access_audit_events_resource_type_check;

ALTER TABLE access_audit_events
    ADD CONSTRAINT access_audit_events_resource_type_check
        CHECK (resource_type IN ('PATIENT_PROFILE', 'CONSENT', 'ASSESSMENT', 'REPORT', 'INVITATION',
                                 'USER_ACCOUNT', 'ACCESS_AUDIT'));

CREATE INDEX idx_access_audit_events_occurred_at ON access_audit_events (occurred_at);
