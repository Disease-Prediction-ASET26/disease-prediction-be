package com.diseaseprediction.repository;

import com.diseaseprediction.domain.StoredReport;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StoredReportRepository extends JpaRepository<StoredReport, UUID> {

    /**
     * The reports routed to one doctor, newest first, with their assessment and doctor loaded.
     * DRAFT reports are never in a doctor's inbox: they have no doctor.
     */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    List<StoredReport> findByDoctorIdOrderByCreatedAtDesc(UUID doctorId);

    /** One report, only if it was routed to this doctor, with its assessment and doctor loaded. */
    @EntityGraph(attributePaths = {"assessment", "doctor"})
    Optional<StoredReport> findByIdAndDoctorId(UUID id, UUID doctorId);

    /** The doctor a report was routed to, without loading the report's data. */
    @Query("SELECT r.doctor.id FROM StoredReport r WHERE r.id = :id")
    Optional<UUID> findDoctorId(@Param("id") UUID id);
}
