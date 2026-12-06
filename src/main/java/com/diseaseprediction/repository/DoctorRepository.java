package com.diseaseprediction.repository;

import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.enums.AccountStatus;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DoctorRepository extends JpaRepository<Doctor, UUID> {
    Optional<Doctor> findByLicenseNumber(String licenseNumber);

    /**
     * Verified doctors in one specialty with the given account status, for routing a report
     * (FR-P4). Routing asks for {@code ACTIVE}: a deactivated doctor receives no reports (MDD
     * Iteration 12c).
     */
    List<Doctor> findBySpecialtyAndVerifiedTrueAndStatus(String specialty, AccountStatus status);
}
