-- Keep each published slot's original address. Reuse the latest one for existing doctors.
ALTER TABLE doctors ADD COLUMN clinic VARCHAR(255);
UPDATE doctors d SET clinic = COALESCE(
    (SELECT s.address FROM appointment_slots s
     WHERE s.doctor_id = d.user_id AND length(trim(s.address)) BETWEEN 1 AND 255
       AND length(s.address) <= 255
     ORDER BY s.created_at DESC, s.id DESC LIMIT 1),
    'Demo Clinic North, 1 Example Lane, Bucharest (fictional)'
);
ALTER TABLE doctors ALTER COLUMN clinic SET NOT NULL;
ALTER TABLE doctors ADD CONSTRAINT doctors_clinic_present CHECK (trim(clinic) <> '');

ALTER TABLE user_invitations ADD COLUMN clinic VARCHAR(255);
UPDATE user_invitations i SET clinic = COALESCE(
    (SELECT d.clinic FROM doctors d WHERE d.user_id = i.accepted_user_id),
    'Demo Clinic North, 1 Example Lane, Bucharest (fictional)'
) WHERE role = 'DOCTOR';
ALTER TABLE user_invitations ADD CONSTRAINT invitation_clinic_role
    CHECK ((role = 'DOCTOR') = (clinic IS NOT NULL) AND (clinic IS NULL OR trim(clinic) <> ''));
