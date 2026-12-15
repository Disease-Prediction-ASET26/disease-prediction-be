package com.diseaseprediction.service.assessment;

import com.diseaseprediction.api.model.DiseasePrediction;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.Urgency;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.repository.DoctorRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Routes a completed assessment's report to the right specialist by specialty (FR-P4).
 *
 * <p>The specialty comes from the top-ranked prediction, which the prediction service mapped
 * (disease -&gt; specialty). A verified doctor in that specialty is chosen deterministically (the
 * lowest doctor id, so routing is stable and testable); the report moves DRAFT -&gt; SENT.
 *
 * <p>Routing is best-effort: if there is no final result, no specialty, or no verified doctor in
 * that specialty, the report stays DRAFT. Routing never fails the assessment.
 */
@Service
public class ReportRoutingService {

    private static final Logger log = LoggerFactory.getLogger(ReportRoutingService.class);

    private final DoctorRepository doctorRepository;

    public ReportRoutingService(DoctorRepository doctorRepository) {
        this.doctorRepository = doctorRepository;
    }

    /**
     * Route the assessment's draft report to a matching specialist, if one exists. Call only for a
     * completed assessment, inside the same transaction that saved it, so the SENT status and the
     * doctor link are persisted.
     *
     * @param assessment the completed assessment, with its DRAFT report attached
     * @param result the latest prediction result (carries the top disease's specialty)
     */
    public void route(StoredAssessment assessment, PredictionResult result) {
        if (result == null || result.getHighestUrgency() == Urgency.EMERGENCY) {
            return;
        }
        StoredReport report = assessment.getReport();
        if (report.getStatus() != ReportStatus.DRAFT) {
            return;
        }
        String specialty = topSpecialty(result);
        if (specialty == null) {
            return;
        }
        Doctor doctor = pickDoctor(specialty);
        if (doctor == null) {
            log.debug("No verified doctor for specialty '{}'; report stays DRAFT", specialty);
            return;
        }
        report.sendTo(doctor, now());
    }

    /**
     * MDD Iteration 12c: the report's doctor was deactivated before reviewing it. Another active,
     * verified doctor of the same specialty takes it over; with none, it returns to DRAFT. Call
     * after the deactivation is flushed, so the deactivated doctor is not picked again.
     *
     * @return true if another doctor took it over
     */
    public boolean handOn(StoredReport report, String specialty, OffsetDateTime when) {
        Doctor other = pickDoctor(specialty);
        if (other == null) {
            report.returnToDraft();
            return false;
        }
        report.handOverTo(other, when);
        return true;
    }

    /** The specialty of the rank-1 prediction, or null when it has none. */
    private static String topSpecialty(PredictionResult result) {
        if (result == null || result.getPredictions() == null) {
            return null;
        }
        DiseasePrediction top =
                result.getPredictions().stream()
                        .filter(p -> p != null)
                        .min(
                                Comparator.comparing(
                                        DiseasePrediction::getRank,
                                        Comparator.nullsLast(Comparator.naturalOrder())))
                        .orElse(null);
        if (top == null || top.getSpecialty() == null) {
            return null;
        }
        String specialty = top.getSpecialty();
        return specialty.isBlank() ? null : specialty.strip();
    }

    /**
     * An active, verified doctor in the specialty, chosen by the lowest user id so routing is
     * deterministic. Returns null when no active, verified doctor matches.
     */
    private Doctor pickDoctor(String specialty) {
        List<Doctor> candidates =
                doctorRepository.findBySpecialtyAndVerifiedTrueAndStatus(
                        specialty, AccountStatus.ACTIVE);
        return candidates.stream()
                .min(Comparator.comparing(Doctor::getId, Comparator.nullsLast(idOrder())))
                .orElse(null);
    }

    private static Comparator<UUID> idOrder() {
        return Comparator.comparing(UUID::toString);
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
