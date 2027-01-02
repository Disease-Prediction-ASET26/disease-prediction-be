-- Replace only the original fictional locations. Keep booked and historical visits at their
-- published address. Flyway executes this migration in one PostgreSQL transaction.
CREATE TEMP TABLE demo_clinic_map (old_address text PRIMARY KEY, new_address text NOT NULL)
    ON COMMIT DROP;
INSERT INTO demo_clinic_map VALUES
    ('Demo Clinic North, 1 Example Lane, Bucharest (fictional)', 'Demo Clinic Copou, Strada Exemplu 1, Iași (fictional)'),
    ('Demo Clinic Central, 2 Example Square, Bucharest (fictional)', 'Demo Clinic Centru, Piața Exemplu 2, Iași (fictional)'),
    ('Demo Clinic West, 3 Example Road, Bucharest (fictional)', 'Demo Clinic Păcurari, Aleea Exemplu 3, Iași (fictional)');

UPDATE doctors d SET clinic = m.new_address
FROM demo_clinic_map m WHERE d.clinic = m.old_address;

UPDATE user_invitations i SET clinic = m.new_address
FROM demo_clinic_map m WHERE i.clinic = m.old_address AND i.status = 'PENDING';

UPDATE appointment_slots s SET address = m.new_address
FROM demo_clinic_map m
WHERE s.address = m.old_address AND s.starts_at > now() AND s.withdrawn_at IS NULL
  AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.slot_id = s.id);
