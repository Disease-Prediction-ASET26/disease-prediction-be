CREATE TABLE appointment_slots (
    id UUID PRIMARY KEY,
    doctor_id UUID NOT NULL REFERENCES doctors(user_id) ON DELETE CASCADE,
    starts_at TIMESTAMPTZ NOT NULL CHECK (mod(extract(epoch FROM starts_at), 1800) = 0),
    address TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    withdrawn_at TIMESTAMPTZ,
    UNIQUE (id, starts_at)
);
CREATE UNIQUE INDEX published_doctor_time ON appointment_slots(doctor_id, starts_at)
    WHERE withdrawn_at IS NULL;
CREATE INDEX published_times ON appointment_slots(starts_at) WHERE withdrawn_at IS NULL;

CREATE TABLE appointments (
    id UUID PRIMARY KEY,
    patient_id UUID NOT NULL REFERENCES patients(user_id) ON DELETE CASCADE,
    slot_id UUID NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    request_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    cancelled_at TIMESTAMPTZ,
    cancelled_by TEXT CHECK (cancelled_by IN ('PATIENT', 'DOCTOR', 'SYSTEM')),
    CHECK ((cancelled_at IS NULL) = (cancelled_by IS NULL)),
    FOREIGN KEY (slot_id, starts_at) REFERENCES appointment_slots(id, starts_at) ON DELETE CASCADE,
    UNIQUE (patient_id, request_id)
);
CREATE UNIQUE INDEX booked_slot ON appointments(slot_id) WHERE cancelled_at IS NULL;
CREATE UNIQUE INDEX patient_time ON appointments(patient_id, starts_at) WHERE cancelled_at IS NULL;
CREATE INDEX patient_visits ON appointments(patient_id, starts_at);

ALTER TABLE access_audit_events DROP CONSTRAINT access_audit_events_resource_type_check;
ALTER TABLE access_audit_events ADD CONSTRAINT access_audit_events_resource_type_check
    CHECK (resource_type IN ('PATIENT_PROFILE', 'CONSENT', 'ASSESSMENT', 'REPORT', 'INVITATION',
                             'USER_ACCOUNT', 'ACCESS_AUDIT', 'SLOT', 'APPOINTMENT'));
