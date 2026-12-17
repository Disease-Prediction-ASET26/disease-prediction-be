package com.diseaseprediction.repository;

import com.diseaseprediction.domain.Patient;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface PatientRepository extends JpaRepository<Patient, UUID> {

    /** Serializes consent history writes for one patient. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Patient p WHERE p.identityId = :identityId")
    Optional<Patient> findByIdentityIdForUpdate(@Param("identityId") String identityId);
}
