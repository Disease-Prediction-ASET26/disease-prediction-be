-- MDD Iteration 12c (admin console): invitations for doctors and administrators (see docs repo,
-- mdd/iteration12c/). Accepting one needs the single-use token from the email and a Hanko session
-- whose verified email matches. Only the SHA-256 hash of the token is stored. EXPIRED is not a
-- stored status: it is a PENDING row whose expires_at has passed.
CREATE TABLE user_invitations (
    id               UUID         PRIMARY KEY,
    email            VARCHAR(320) NOT NULL,
    full_name        VARCHAR(2048) NOT NULL,  -- personal data, encrypted (V2 converter)
    role             VARCHAR(20)  NOT NULL CHECK (role IN ('DOCTOR', 'ADMIN')),
    specialty        VARCHAR(100),
    token_hash       VARCHAR(64)  NOT NULL UNIQUE,
    status           VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REVOKED')),
    -- NULL for the bootstrap invitation of the first administrator.
    invited_by       UUID         REFERENCES administrators (user_id) ON DELETE SET NULL,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    accepted_at      TIMESTAMP WITH TIME ZONE,
    accepted_user_id UUID         REFERENCES users (id) ON DELETE SET NULL,
    version          BIGINT       NOT NULL DEFAULT 0,
    -- Doctors need a specialty for report routing; administrators have none.
    CHECK ((role = 'DOCTOR') = (specialty IS NOT NULL)),
    CHECK ((status = 'ACCEPTED') = (accepted_at IS NOT NULL))
);

-- One open invitation per address, whatever its case.
CREATE UNIQUE INDEX uq_user_invitations_pending_email
    ON user_invitations (lower(email))
    WHERE status = 'PENDING';

CREATE INDEX idx_user_invitations_created_at ON user_invitations (created_at);

-- Invitations are audited (access audit, Lab 9 Part B), so the audit table accepts the new type.
ALTER TABLE access_audit_events
    DROP CONSTRAINT access_audit_events_resource_type_check;

ALTER TABLE access_audit_events
    ADD CONSTRAINT access_audit_events_resource_type_check
        CHECK (resource_type IN ('PATIENT_PROFILE', 'CONSENT', 'ASSESSMENT', 'REPORT', 'INVITATION'));
