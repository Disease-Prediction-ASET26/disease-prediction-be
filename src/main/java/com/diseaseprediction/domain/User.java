package com.diseaseprediction.domain;

import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.persistence.EncryptedStringConverter;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A user of the system (MDD Iteration 5). Mapped with JOINED inheritance: shared fields live in
 * {@code users}, each subclass has its own table sharing this id. Passwords and login are handled
 * by the identity provider (Hanko); {@code identityId} holds the Hanko user id (the session token's
 * {@code sub} claim).
 */
@Entity
@Table(name = "users")
@Inheritance(strategy = InheritanceType.JOINED)
@DiscriminatorColumn(name = "role", discriminatorType = DiscriminatorType.STRING, length = 20)
public abstract class User {

    /** Keeps the encrypted reason within its 4096-character column. */
    public static final int MAX_REASON_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "identity_id", nullable = false, unique = true)
    private String identityId;

    @Column(nullable = false, length = 320)
    private String email;

    /** Personal data: stored encrypted (Flyway V2), readable only with the application key. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "full_name", nullable = false, length = 2048)
    private String fullName;

    /**
     * Read-only view of the discriminator: the subclass decides the role, code cannot change it.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, insertable = false, updatable = false, length = 20)
    private UserRole role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    /** MDD Iteration 12c: changed only through {@link #deactivate} and {@link #reactivate}. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AccountStatus status = AccountStatus.ACTIVE;

    /**
     * Append-only status history. PERSIST and MERGE cascade so that saving a user also stores a new
     * entry; existing rows are never changed because every column is updatable = false.
     */
    @OneToMany(
            mappedBy = "user",
            cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @OrderBy("changedAt ASC")
    private List<AccountStatusEvent> statusEvents = new ArrayList<>();

    /** For JPA only. */
    protected User() {}

    protected User(UserRole role, String identityId, String email, String fullName) {
        this.role = role;
        this.identityId = identityId;
        this.email = email;
        this.fullName = fullName;
        this.createdAt = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() {
        return id;
    }

    public String getIdentityId() {
        return identityId;
    }

    public String getEmail() {
        return email;
    }

    /**
     * Keeps the stored copy in line with the identity provider, which owns the address. Only called
     * with a verified address from the session token.
     */
    public void changeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("email must not be blank");
        }
        this.email = email;
    }

    public String getFullName() {
        return fullName;
    }

    public UserRole getRole() {
        return role;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public boolean isActive() {
        return status == AccountStatus.ACTIVE;
    }

    public List<AccountStatusEvent> getStatusEvents() {
        return Collections.unmodifiableList(statusEvents);
    }

    /**
     * An administrator blocks this account (MDD Iteration 12c). The data is kept. The rule that the
     * last active administrator stays active needs the other accounts, so the service checks it.
     *
     * @param reason why, required; shown to administrators only
     * @param by the administrator making the change
     * @throws IllegalStateException if the account is already deactivated
     * @throws IllegalArgumentException if the reason is blank or too long, or {@code by} is this
     *     account
     */
    public AccountStatusEvent deactivate(String reason, Administrator by) {
        Objects.requireNonNull(by, "by");
        if (status == AccountStatus.DEACTIVATED) {
            throw new IllegalStateException("The account is already deactivated.");
        }
        if (by == this || (id != null && id.equals(by.getId()))) {
            throw new IllegalArgumentException("An administrator cannot deactivate themselves.");
        }
        String trimmed = reason == null ? "" : reason.strip();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("A reason is required to deactivate an account.");
        }
        if (trimmed.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException(
                    "The reason must be at most " + MAX_REASON_LENGTH + " characters.");
        }
        return record(AccountStatus.DEACTIVATED, trimmed, by);
    }

    /**
     * An administrator unblocks this account (MDD Iteration 12c).
     *
     * @throws IllegalStateException if the account is already active
     */
    public AccountStatusEvent reactivate(Administrator by) {
        Objects.requireNonNull(by, "by");
        if (status == AccountStatus.ACTIVE) {
            throw new IllegalStateException("The account is already active.");
        }
        return record(AccountStatus.ACTIVE, null, by);
    }

    private AccountStatusEvent record(AccountStatus newStatus, String reason, Administrator by) {
        AccountStatusEvent previous = statusEvents.isEmpty() ? null : statusEvents.getLast();
        AccountStatusEvent event =
                new AccountStatusEvent(this, newStatus, reason, by.getId(), previous);
        statusEvents.add(event);
        status = newStatus;
        return event;
    }
}
