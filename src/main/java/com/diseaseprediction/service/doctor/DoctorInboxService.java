package com.diseaseprediction.service.doctor;

import com.diseaseprediction.api.model.DiseasePrediction;
import com.diseaseprediction.api.model.DoctorReportDetail;
import com.diseaseprediction.api.model.DoctorReportSummary;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.ReportStatus;
import com.diseaseprediction.api.model.ReviewReportRequest;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.security.access.AuditedAccess;
import com.diseaseprediction.service.assessment.AssessmentSnapshots;
import com.diseaseprediction.service.assessment.AssessmentSnapshots.FollowUpState;
import com.diseaseprediction.service.profile.ProfileService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The specialist's inbox (MDD Iteration 12, FR-D1). A verified doctor lists the reports routed to
 * them (FR-P4), opens one (SENT -&gt; OPENED), and reviews it with clinical notes (-&gt; REVIEWED).
 * The notes flow back to the patient on their own assessment, closing the loop.
 *
 * <p>Access is scoped to the signed-in doctor: every query filters by the doctor's id, so a doctor
 * can only see and act on the reports routed to them. {@link AuditedAccess} records each call.
 */
@Service
public class DoctorInboxService {

    private final ProfileService profileService;
    private final com.diseaseprediction.repository.StoredReportRepository reports;
    private final AssessmentSnapshots snapshots;

    public DoctorInboxService(
            ProfileService profileService,
            com.diseaseprediction.repository.StoredReportRepository reports,
            AssessmentSnapshots snapshots) {
        this.profileService = profileService;
        this.reports = reports;
        this.snapshots = snapshots;
    }

    /** The reports routed to the signed-in doctor, newest first (FR-D1). */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.REPORT)
    @Transactional(readOnly = true)
    public List<DoctorReportSummary> listReports() {
        Doctor doctor = profileService.requireVerifiedDoctor();
        return reports
                .findByDoctorIdAndPatientStatusAndLatestConsentGranted(
                        doctor.getId(), AccountStatus.ACTIVE)
                .stream()
                .map(this::summary)
                .toList();
    }

    /**
     * Open one report routed to the signed-in doctor; a SENT report becomes OPENED (FR-D1).
     *
     * @throws ApiProblemException 404 {@code report-not-found} for an unknown or foreign report
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.REPORT,
            resourceId = "#reportId")
    @Transactional
    public DoctorReportDetail openReport(UUID reportId) {
        StoredReport report = load(reportId);
        report.open();
        return detail(report);
    }

    /**
     * Review a report with clinical notes; the report becomes REVIEWED and the notes reach the
     * patient (FR-D1, two-way communication).
     *
     * @throws ApiProblemException 404 {@code report-not-found}, 400 {@code invalid-review} for
     *     blank notes
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.REPORT,
            resourceId = "#reportId")
    @Transactional
    public DoctorReportDetail reviewReport(UUID reportId, ReviewReportRequest request) {
        if (request == null
                || request.getClinicalNotes() == null
                || request.getClinicalNotes().isBlank()) {
            throw ApiProblemException.invalidReview("Clinical notes must not be blank.");
        }
        StoredReport report = load(reportId);
        report.review(request.getClinicalNotes(), now());
        return detail(report);
    }

    /**
     * One report, only if routed to the signed-in verified doctor and its patient is active and has
     * active consent. Hidden reports are a 404, like a foreign one.
     */
    private StoredReport load(UUID reportId) {
        Doctor doctor = profileService.requireVerifiedDoctor();
        return reports.findByIdAndDoctorIdAndPatientStatusAndLatestConsentGranted(
                        reportId, doctor.getId(), AccountStatus.ACTIVE)
                .orElseThrow(ApiProblemException::reportNotFound);
    }

    private DoctorReportSummary summary(StoredReport report) {
        PredictionResult result = snapshots.readResult(report.getAssessment().getResult());
        DiseasePrediction top = topPrediction(result);
        return new DoctorReportSummary()
                .id(report.getId())
                .status(apiStatus(report))
                .createdAt(report.getCreatedAt())
                .sentAt(report.getSentAt())
                .topDisease(top == null ? null : top.getDiseaseName())
                .specialty(report.getDoctor() == null ? null : report.getDoctor().getSpecialty())
                .highestUrgency(result == null ? null : result.getHighestUrgency());
    }

    private DoctorReportDetail detail(StoredReport report) {
        StoredAssessment assessment = report.getAssessment();
        FollowUpState state = snapshots.readState(assessment.getFollowUpState());
        return new DoctorReportDetail()
                .id(report.getId())
                .status(apiStatus(report))
                .createdAt(report.getCreatedAt())
                .sentAt(report.getSentAt())
                .reviewedAt(report.getReviewedAt())
                .confirmedSymptoms(new ArrayList<>(state.confirmedSymptoms()))
                .deniedSymptoms(new ArrayList<>(state.deniedSymptoms()))
                .result(snapshots.readResult(assessment.getResult()))
                .clinicalNotes(report.getClinicalNotes());
    }

    private static DiseasePrediction topPrediction(PredictionResult result) {
        if (result == null || result.getPredictions() == null) {
            return null;
        }
        return result.getPredictions().stream()
                .filter(p -> p != null)
                .min(
                        Comparator.comparing(
                                DiseasePrediction::getRank,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    private static ReportStatus apiStatus(StoredReport report) {
        return ReportStatus.valueOf(report.getStatus().name());
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
