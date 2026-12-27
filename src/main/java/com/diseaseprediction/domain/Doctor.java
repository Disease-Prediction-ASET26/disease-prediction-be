package com.diseaseprediction.domain;

import com.diseaseprediction.domain.enums.UserRole;

import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.Table;

import java.util.List;

@Entity
@Table(name = "doctors")
@PrimaryKeyJoinColumn(name = "user_id")
@DiscriminatorValue("DOCTOR")
public class Doctor extends User {
    @Column(nullable = false, length = 100)
    private String specialty;

    public static final String DEMO_CLINIC =
            "Demo Clinic Copou, Strada Exemplu 1, Iași (fictional)";

    @Column(nullable = false)
    private String clinic;

    public String getClinic() {
        return clinic;
    }

    @Column(name = "license_number", nullable = false, unique = true, length = 64)
    private String licenseNumber;

    @Column(name = "is_verified", nullable = false)
    private boolean verified = false;

    /** For JPA only. */
    protected Doctor() {}

    public Doctor(
            String identityId,
            String email,
            String fullName,
            String specialty,
            String licenseNumber) {
        this(identityId, email, fullName, specialty, licenseNumber, DEMO_CLINIC);
    }

    public Doctor(
            String identityId,
            String email,
            String fullName,
            String specialty,
            String licenseNumber,
            String clinic) {
        super(UserRole.DOCTOR, identityId, email, fullName);
        this.specialty = specialty;
        this.clinic = clinic;
        this.licenseNumber = licenseNumber;
    }

    public String getSpecialty() {
        return specialty;
    }

    public String getLicenseNumber() {
        return licenseNumber;
    }

    public boolean isVerified() {
        return verified;
    }

    /** Called when an administrator has checked the doctor's license. */
    void markVerified() {
        this.verified = true;
    }

    public List<Report> viewInbox() {
        return null;
    }

    public Report openReport(Report report) {
        return null;
    }

    public void addClinicalNotes(Report report, String notes) {}
}
