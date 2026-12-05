package com.diseaseprediction.repository;

import com.diseaseprediction.domain.Doctor;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DoctorRepository extends JpaRepository<Doctor, UUID> {
    Optional<Doctor> findByLicenseNumber(String licenseNumber);

    /** Verified doctors in one specialty, for routing a report (FR-P4). */
    List<Doctor> findBySpecialtyAndVerifiedTrue(String specialty);
}
