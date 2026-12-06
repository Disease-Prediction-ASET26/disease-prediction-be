-- MDD Iteration 12: specialty routing (FR-P4) and doctor review (FR-D1).
-- Reports are now routed to a verified doctor whose specialty matches the top prediction, and the
-- doctor reviews them with clinical notes. This adds the review timestamp and the lookup index used
-- to find a matching specialist.

ALTER TABLE reports
    ADD COLUMN reviewed_at TIMESTAMP WITH TIME ZONE;

-- Routing finds a verified doctor by specialty. The partial index covers that lookup.
CREATE INDEX idx_doctors_specialty_verified
    ON doctors (specialty)
    WHERE is_verified = TRUE;
