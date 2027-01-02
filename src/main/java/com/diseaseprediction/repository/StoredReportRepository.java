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
     * The reports routed to one doctor whose patient has the given account status and whose latest
     * consent is granted, newest first, with their assessment and doctor loaded. DRAFT reports are
     * never in a doctor's inbox because they have no doctor.
     */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    @Query(
            """
            SELECT r FROM StoredReport r
            JOIN r.assessment a
            JOIN a.patient p
            JOIN p.consents c
            WHERE r.doctor.id = :doctorId
              AND p.status = :patientStatus
              AND c.granted = true
              AND NOT EXISTS (
                SELECT newer FROM Consent newer
                WHERE newer.patient = p
                  AND (newer.recordedAt > c.recordedAt
                    OR (newer.recordedAt = c.recordedAt AND newer.id > c.id))
              )
            ORDER BY r.createdAt DESC
            """)
    List<StoredReport> findByDoctorIdAndPatientStatusAndLatestConsentGranted(
            @Param("doctorId") UUID doctorId, @Param("patientStatus") AccountStatus patientStatus);

    /**
     * One report, only if it was routed to this doctor and its patient has the given account status
     * and latest consent granted, with its assessment and doctor loaded.
     */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    @Query(
            """
            SELECT r FROM StoredReport r
            JOIN r.assessment a
            JOIN a.patient p
            JOIN p.consents c
            WHERE r.id = :reportId
              AND r.doctor.id = :doctorId
              AND p.status = :patientStatus
              AND c.granted = true
              AND NOT EXISTS (
                SELECT newer FROM Consent newer
                WHERE newer.patient = p
                  AND (newer.recordedAt > c.recordedAt
                    OR (newer.recordedAt = c.recordedAt AND newer.id > c.id))
              )
            """)
    Optional<StoredReport> findByIdAndDoctorIdAndPatientStatusAndLatestConsentGranted(
            @Param("reportId") UUID reportId,
            @Param("doctorId") UUID doctorId,
            @Param("patientStatus") AccountStatus patientStatus);

    /** A doctor's reports in some statuses, e.g. the open ones to hand on (MDD Iteration 12c). */
    List<StoredReport> findByDoctorIdAndStatusIn(UUID doctorId, Collection<ReportStatus> statuses);

    /** The doctor a report was routed to, without loading the report's data. */
    @Query("SELECT r.doctor.id FROM StoredReport r WHERE r.id = :id")
    Optional<UUID> findDoctorId(@Param("id") UUID id);
}
