package com.diseaseprediction.domain;

import com.diseaseprediction.domain.enums.AccountStatus;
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
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * One change of an account's status by an administrator (MDD Iteration 12c). Rows are never
 * updated, so the table is the history of who blocked or unblocked an account, when and why; the
 * latest row matches {@link User#getStatus()}.
 */
@Entity
@Table(name = "account_status_events")
public class AccountStatusEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private AccountStatus status;

    /** Personal data written by an administrator: stored encrypted. Null for a reactivation. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(updatable = false, length = 4096)
    private String reason;

    /** The administrator who made the change. */
    @Column(name = "changed_by", updatable = false)
    private UUID changedBy;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private OffsetDateTime changedAt;

    /** For JPA only. */
    protected AccountStatusEvent() {}

    /**
     * Created through {@link User#deactivate} and {@link User#reactivate}. The time is kept
     * strictly after the previous entry so the history order is never ambiguous.
     */
    AccountStatusEvent(
            User user,
            AccountStatus status,
            String reason,
            UUID changedBy,
            AccountStatusEvent previous) {
        this.user = user;
        this.status = status;
        this.reason = reason;
        this.changedBy = changedBy;
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        if (previous != null && !now.isAfter(previous.changedAt)) {
            now = previous.changedAt.plus(1, ChronoUnit.MICROS);
        }
        this.changedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public UUID getChangedBy() {
        return changedBy;
    }

    public OffsetDateTime getChangedAt() {
        return changedAt;
    }
}
