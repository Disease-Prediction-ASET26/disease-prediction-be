package com.diseaseprediction.repository;

import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.ReportStatus;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StoredReportRepository extends JpaRepository<StoredReport, UUID> {

    /**
     * The reports routed to one doctor whose patient has the given account status, newest first,
     * with their assessment and doctor loaded. DRAFT reports are never in a doctor's inbox: they
     * have no doctor. The inbox asks for {@code ACTIVE}: a deactivated patient's reports are hidden
     * (MDD Iteration 12c).
     */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    List<StoredReport> findByDoctorIdAndAssessmentPatientStatusOrderByCreatedAtDesc(
            UUID doctorId, AccountStatus patientStatus);

    /**
     * One report, only if it was routed to this doctor and its patient has the given account
     * status, with its assessment and doctor loaded.
     */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    Optional<StoredReport> findByIdAndDoctorIdAndAssessmentPatientStatus(
            UUID id, UUID doctorId, AccountStatus patientStatus);

    /** A doctor's reports in some statuses, e.g. the open ones to hand on (MDD Iteration 12c). */
    List<StoredReport> findByDoctorIdAndStatusIn(UUID doctorId, Collection<ReportStatus> statuses);

    /** The doctor a report was routed to, without loading the report's data. */
    @Query("SELECT r.doctor.id FROM StoredReport r WHERE r.id = :id")
    Optional<UUID> findDoctorId(@Param("id") UUID id);
}
