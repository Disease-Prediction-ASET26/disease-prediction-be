package com.diseaseprediction.domain;

import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.monitoring.ReportLifecycleMonitor;
import com.diseaseprediction.monitoring.ReportLifecycleMonitor.Operation;
import com.diseaseprediction.persistence.EncryptedStringConverter;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * The report of one stored assessment, for a specialist (UC1 step 5, FR-D1).
 *
 * <p>Lifecycle (MDD Iteration 12): created {@link ReportStatus#DRAFT} with the assessment; routed
 * to a matching specialist by specialty (FR-P4), which moves it to {@link ReportStatus#SENT}; the
 * doctor opens it ({@link ReportStatus#OPENED}) and reviews it with clinical notes ({@link
 * ReportStatus#REVIEWED}). The clinical notes are read back by the patient, closing the loop.
 *
 * <p>Named {@code StoredReport} because {@link Report} is the Iteration 2 analysis class.
 */
@Entity
@Table(name = "reports")
public class StoredReport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assessment_id", nullable = false, updatable = false, unique = true)
    private StoredAssessment assessment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReportStatus status = ReportStatus.DRAFT;

    /** The specialist the report was sent to; empty until it is sent. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "doctor_id")
    private Doctor doctor;

    /** The doctor's notes after the review. Health data: encrypted. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "clinical_notes", columnDefinition = "TEXT")
    private String clinicalNotes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    @Column(name = "reviewed_at")
    private OffsetDateTime reviewedAt;

    /** For JPA only. */
    protected StoredReport() {}

    StoredReport(StoredAssessment assessment, OffsetDateTime createdAt) {
        this.assessment = assessment;
        this.createdAt = createdAt;
    }

    /**
     * Route the draft report to a specialist and mark it SENT (FR-P4).
     *
     * @throws IllegalStateException if the report has already been routed
     */
    public void sendTo(Doctor doctor, OffsetDateTime when) {
        var transition = ReportLifecycleMonitor.before(Operation.SEND, status);
        if (status != ReportStatus.DRAFT) {
            throw new IllegalStateException("Only a DRAFT report can be sent; was " + status);
        }
        this.doctor = Objects.requireNonNull(doctor, "doctor");
        this.sentAt = Objects.requireNonNull(when, "when");
        this.status = ReportStatus.SENT;
        transition.afterReturning(status);
    }

    /**
     * MDD Iteration 12c: the report's doctor was deactivated before reviewing it, so another
     * specialist takes it over; it is SENT again, also when the first doctor had opened it.
     *
     * @throws IllegalStateException unless the report is SENT or OPENED
     */
    public void handOverTo(Doctor other, OffsetDateTime when) {
        var transition = ReportLifecycleMonitor.before(Operation.HAND_OVER, status);
        requireAwaitingReview();
        this.doctor = Objects.requireNonNull(other, "other");
        this.sentAt = Objects.requireNonNull(when, "when");
        this.status = ReportStatus.SENT;
        transition.afterReturning(status);
    }

    /**
     * MDD Iteration 12c: the report's doctor was deactivated and no other specialist matches, so
     * the report waits as a DRAFT again.
     *
     * @throws IllegalStateException unless the report is SENT or OPENED
     */
    public void returnToDraft() {
        var transition = ReportLifecycleMonitor.before(Operation.RETURN_TO_DRAFT, status);
        requireAwaitingReview();
        this.doctor = null;
        this.sentAt = null;
        this.status = ReportStatus.DRAFT;
        transition.afterReturning(status);
    }

    private void requireAwaitingReview() {
        if (status != ReportStatus.SENT && status != ReportStatus.OPENED) {
            throw new IllegalStateException(
                    "Only a SENT or OPENED report can change doctor; was " + status);
        }
    }

    /** The specialist opens the report (SENT -> OPENED). A no-op once OPENED or REVIEWED. */
    public void open() {
        var transition = ReportLifecycleMonitor.before(Operation.OPEN, status);
        if (status == ReportStatus.SENT) {
            this.status = ReportStatus.OPENED;
        } else if (status == ReportStatus.DRAFT) {
            throw new IllegalStateException("A DRAFT report has not been sent to a doctor yet.");
        }
        transition.afterReturning(status);
    }

    /**
     * The specialist records clinical notes and marks the report REVIEWED (FR-D1). Allowed from
     * SENT, OPENED or REVIEWED (to update the notes); never from DRAFT.
     *
     * @throws IllegalStateException if the report has not been sent to a doctor
     * @throws IllegalArgumentException if the notes are blank
     */
    public void review(String notes, OffsetDateTime when) {
        var transition = ReportLifecycleMonitor.before(Operation.REVIEW, status);
        if (status == ReportStatus.DRAFT) {
            throw new IllegalStateException("A DRAFT report has not been sent to a doctor yet.");
        }
        if (notes == null || notes.isBlank()) {
            throw new IllegalArgumentException("Clinical notes must not be blank.");
        }
        this.clinicalNotes = notes.strip();
        this.reviewedAt = Objects.requireNonNull(when, "when");
        this.status = ReportStatus.REVIEWED;
        transition.afterReturning(status);
    }

    public UUID getId() {
        return id;
    }

    public StoredAssessment getAssessment() {
        return assessment;
    }

    public ReportStatus getStatus() {
        return status;
    }

    public Doctor getDoctor() {
        return doctor;
    }

    public String getClinicalNotes() {
        return clinicalNotes;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getSentAt() {
        return sentAt;
    }

    public OffsetDateTime getReviewedAt() {
        return reviewedAt;
    }
}
