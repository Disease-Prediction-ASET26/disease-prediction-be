package com.diseaseprediction.domain;

import com.diseaseprediction.domain.enums.InvitationStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.persistence.EncryptedStringConverter;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * An invitation for a doctor or an administrator (MDD Iteration 12c, {@code
 * invitation_states.mmd}). It is accepted with the single-use token from the email by a signed-in
 * user whose verified email matches. Only the token's hash is stored; {@link #issueToken} returns
 * the token once, to be put in the email.
 */
@Entity
@Table(name = "user_invitations")
public class UserInvitation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false, length = 320)
    private String email;

    /** Personal data: stored encrypted. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "full_name", nullable = false, updatable = false, length = 2048)
    private String fullName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private UserRole role;

    /** The doctor's specialty, one of the prediction service's values; null for administrators. */
    @Column(updatable = false, length = 100)
    private String specialty;

    @Column(updatable = false)
    private String clinic;

    public String getClinic() {
        return clinic;
    }

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InvitationStatus status = InvitationStatus.PENDING;

    /** The inviting administrator; null for the bootstrap invitation of the first one. */
    @Column(name = "invited_by", updatable = false)
    private UUID invitedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    @Column(name = "accepted_at")
    private OffsetDateTime acceptedAt;

    @Column(name = "accepted_user_id")
    private UUID acceptedUserId;

    /** Two acceptances of the same token cannot both succeed. */
    @Version private long version;

    /** For JPA only. */
    protected UserInvitation() {}

    /**
     * A new pending invitation without a token yet; call {@link #issueToken} before saving it.
     *
     * @throws IllegalArgumentException for a patient role, or a specialty that does not fit the
     *     role
     */
    public UserInvitation(
            String email,
            String fullName,
            UserRole role,
            String specialty,
            UUID invitedBy,
            OffsetDateTime now) {
        this(
                email,
                fullName,
                role,
                specialty,
                invitedBy,
                now,
                role == UserRole.DOCTOR ? Doctor.DEMO_CLINIC : null);
    }

    public UserInvitation(
            String email,
            String fullName,
            UserRole role,
            String specialty,
            UUID invitedBy,
            OffsetDateTime now,
            String clinic) {
        if ((role == UserRole.DOCTOR) != (clinic != null) || (clinic != null && clinic.isBlank()))
            throw new IllegalArgumentException("Only doctors need a clinic.");
        this.clinic = clinic;
        if (role != UserRole.DOCTOR && role != UserRole.ADMIN) {
            throw new IllegalArgumentException("Only doctors and administrators are invited.");
        }
        if ((role == UserRole.DOCTOR) != (specialty != null)) {
            throw new IllegalArgumentException(
                    "Doctors need a specialty and administrators have none.");
        }
        this.email = requireText(email, "email");
        this.fullName = requireText(fullName, "fullName");
        this.role = role;
        this.specialty = specialty;
        this.invitedBy = invitedBy;
        this.createdAt = truncate(now);
        this.expiresAt = this.createdAt;
    }

    /**
     * Gives the invitation a new token and a new expiry, used when inviting and when resending. The
     * previous token stops working.
     *
     * @return the token, to be sent in the email and never stored
     * @throws IllegalStateException if the invitation was accepted or revoked
     */
    public String issueToken(OffsetDateTime now, Duration validity) {
        requirePending();
        if (validity.isNegative() || validity.isZero()) {
            throw new IllegalArgumentException("validity must be positive");
        }
        String token = InvitationToken.generate();
        this.tokenHash = InvitationToken.hash(token);
        this.expiresAt = truncate(now).plus(validity);
        return token;
    }

    public boolean isExpired(OffsetDateTime now) {
        return status == InvitationStatus.PENDING && !now.isBefore(expiresAt);
    }

    /** Pending and not expired: the token can still be used. */
    public boolean isUsable(OffsetDateTime now) {
        return status == InvitationStatus.PENDING && !isExpired(now);
    }

    /** Whether a verified email is the invited one, ignoring case. */
    public boolean matchesEmail(String verifiedEmail) {
        return verifiedEmail != null
                && email.toLowerCase(Locale.ROOT)
                        .equals(verifiedEmail.strip().toLowerCase(Locale.ROOT));
    }

    /**
     * The invitee created their profile.
     *
     * @throws IllegalStateException if the invitation is not usable any more
     */
    public void accept(UUID userId, OffsetDateTime now) {
        if (!isUsable(now)) {
            throw new IllegalStateException("The invitation is not pending or has expired.");
        }
        this.status = InvitationStatus.ACCEPTED;
        this.acceptedAt = truncate(now);
        this.acceptedUserId = Objects.requireNonNull(userId, "userId");
    }

    /**
     * An administrator withdraws the invitation; its link stops working. Allowed while pending,
     * expired or not.
     *
     * @throws IllegalStateException if the invitation was accepted or revoked
     */
    public void revoke() {
        requirePending();
        this.status = InvitationStatus.REVOKED;
    }

    private void requirePending() {
        if (status != InvitationStatus.PENDING) {
            throw new IllegalStateException("The invitation was already " + status + ".");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.strip();
    }

    private static OffsetDateTime truncate(OffsetDateTime time) {
        return Objects.requireNonNull(time, "now").truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getFullName() {
        return fullName;
    }

    public UserRole getRole() {
        return role;
    }

    public String getSpecialty() {
        return specialty;
    }

    public InvitationStatus getStatus() {
        return status;
    }

    public UUID getInvitedBy() {
        return invitedBy;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getExpiresAt() {
        return expiresAt;
    }

    public OffsetDateTime getAcceptedAt() {
        return acceptedAt;
    }

    public UUID getAcceptedUserId() {
        return acceptedUserId;
    }
}
