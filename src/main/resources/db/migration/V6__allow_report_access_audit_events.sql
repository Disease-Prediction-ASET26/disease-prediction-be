-- Fix: the doctor inbox (MDD Iteration 12b) audits its calls with resource type REPORT, but the V3
-- constraint did not allow it. The insert failed, AccessAuditAspect logged the error, and the row
-- was lost, so doctor reads of patient reports were never recorded. Replace the constraint with one
-- that lists every ResourceType value. AccessAuditIntegrationTest checks that every enum value can
-- be stored, so the next new value fails a test instead of the audit.
-- Adding a CHECK constraint only reads the existing rows, so the append-only triggers do not fire.
ALTER TABLE access_audit_events
    DROP CONSTRAINT access_audit_events_resource_type_check;

ALTER TABLE access_audit_events
    ADD CONSTRAINT access_audit_events_resource_type_check
        CHECK (resource_type IN ('PATIENT_PROFILE', 'CONSENT', 'ASSESSMENT', 'REPORT'));
