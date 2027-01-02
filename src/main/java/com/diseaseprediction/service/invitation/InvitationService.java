package com.diseaseprediction.service.invitation;

import com.diseaseprediction.api.model.AcceptInvitationRequest;
import com.diseaseprediction.api.model.CreateInvitationRequest;
import com.diseaseprediction.api.model.Invitation;
import com.diseaseprediction.api.model.InvitationLookupRequest;
import com.diseaseprediction.api.model.InvitationPreview;
import com.diseaseprediction.api.model.InvitationRole;
import com.diseaseprediction.api.model.Profile;
import com.diseaseprediction.api.model.Role;
import com.diseaseprediction.api.model.Specialty;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.InvitationToken;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.UserInvitation;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.repository.DoctorRepository;
import com.diseaseprediction.repository.UserInvitationRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.AuthenticatedIdentity;
import com.diseaseprediction.security.CurrentUserService;
import com.diseaseprediction.security.access.AuditedAccess;
import com.diseaseprediction.service.admin.CurrentAdministrator;
import com.diseaseprediction.service.profile.ProfileService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Invitations for doctors and administrators (MDD Iteration 12c, {@code invitation_sequence.mmd}).
 * Administrators invite, resend and revoke; the invitee accepts with the token from the email and a
 * verified email that matches. The token is never stored, returned or logged.
 */
@Service
@EnableConfigurationProperties(InvitationProperties.class)
public class InvitationService {

    private static final Logger log = LoggerFactory.getLogger(InvitationService.class);

    static final String BOOTSTRAP_ADMIN_NAME = "Administrator";

    /** A bootstrap invitation younger than this is not replaced: another replica just sent it. */
    static final Duration BOOTSTRAP_REISSUE_AFTER = Duration.ofMinutes(10);

    /** Key of the PostgreSQL advisory lock that serialises bootstrap across replicas. */
    private static final long BOOTSTRAP_LOCK_KEY = 0x506f636b6574L; // "Pocket"

    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_LICENSE_LENGTH = 64;

    private final UserInvitationRepository invitations;
    private final UserRepository userRepository;
    private final DoctorRepository doctorRepository;
    private final CurrentUserService currentUserService;
    private final ApplicationEventPublisher events;
    private final InvitationProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final CurrentAdministrator currentAdministrator;

    public InvitationService(
            UserInvitationRepository invitations,
            UserRepository userRepository,
            DoctorRepository doctorRepository,
            CurrentUserService currentUserService,
            ApplicationEventPublisher events,
            InvitationProperties properties,
            JdbcTemplate jdbcTemplate,
            CurrentAdministrator currentAdministrator) {
        this.invitations = invitations;
        this.userRepository = userRepository;
        this.doctorRepository = doctorRepository;
        this.currentUserService = currentUserService;
        this.events = events;
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
        this.currentAdministrator = currentAdministrator;
    }

    /**
     * An administrator invites a doctor or another administrator.
     *
     * @throws ApiProblemException 400 {@code invalid-invitation}, 409 {@code account-exists} or
     *     {@code invitation-exists}
     */
    @AuditedAccess(
            action = AccessAction.CREATE,
            resource = ResourceType.INVITATION,
            resourceId = "#result?.id")
    @Transactional
    public Invitation invite(CreateInvitationRequest request) {
        Administrator admin = requireAdmin();
        if (request == null || request.getRole() == null) {
            throw ApiProblemException.invalidInvitation("A role is required.");
        }
        String email = validEmail(request.getEmail());
        String fullName = validName(request.getFullName());
        UserRole role = UserRole.valueOf(request.getRole().getValue());
        String clinic = request.getClinic();
        if (role == UserRole.ADMIN && clinic != null)
            throw ApiProblemException.invalidInvitation("Administrators cannot have a clinic.");
        if (role == UserRole.DOCTOR) {
            clinic = clinic == null ? Doctor.DEMO_CLINIC : clinic.strip();
            if (clinic.isEmpty()
                    || clinic.length() > 255
                    || clinic.chars().anyMatch(Character::isISOControl))
                throw ApiProblemException.invalidInvitation(
                        "Enter a public clinic name and address on one line.");
        }
        String specialty =
                request.getSpecialty() == null ? null : request.getSpecialty().getValue();
        if (role == UserRole.DOCTOR && specialty == null) {
            throw ApiProblemException.invalidInvitation("A doctor needs a specialty.");
        }
        if (role == UserRole.ADMIN && specialty != null) {
            throw ApiProblemException.invalidInvitation("An administrator has no specialty.");
        }
        OffsetDateTime now = now();
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw ApiProblemException.accountExists();
        }
        Optional<UserInvitation> pending = invitations.findPendingByEmail(email);
        if (pending.isPresent()) {
            if (!pending.get().isExpired(now)) {
                throw ApiProblemException.invitationExists();
            }
            pending.get().revoke();
            invitations.saveAndFlush(pending.get());
        }
        UserInvitation invitation =
                new UserInvitation(email, fullName, role, specialty, admin.getId(), now, clinic);
        return toApi(issue(invitation, now), now);
    }

    /** All invitations, newest first, optionally only one status (EXPIRED is derived). */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.INVITATION)
    @Transactional(readOnly = true)
    public List<Invitation> list(com.diseaseprediction.api.model.InvitationStatus status) {
        requireAdmin();
        OffsetDateTime now = now();
        return invitations.findAllByOrderByCreatedAtDesc().stream()
                .map(invitation -> toApi(invitation, now))
                .filter(invitation -> status == null || invitation.getStatus() == status)
                .toList();
    }

    /**
     * A new token and expiry for a pending or expired invitation; the old link stops working.
     *
     * @throws ApiProblemException 404 {@code invitation-not-found}, 409 {@code
     *     invitation-not-pending}
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.INVITATION,
            resourceId = "#invitationId")
    @Transactional
    public Invitation resend(UUID invitationId) {
        requireAdmin();
        UserInvitation invitation = pendingInvitation(invitationId);
        OffsetDateTime now = now();
        return toApi(issue(invitation, now), now);
    }

    /**
     * Withdraws a pending or expired invitation.
     *
     * @throws ApiProblemException 404 {@code invitation-not-found}, 409 {@code
     *     invitation-not-pending}
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.INVITATION,
            resourceId = "#invitationId")
    @Transactional
    public Invitation revoke(UUID invitationId) {
        requireAdmin();
        UserInvitation invitation = pendingInvitation(invitationId);
        invitation.revoke();
        return toApi(invitations.saveAndFlush(invitation), now());
    }

    /**
     * What an invitation link is for, before the invitee signs in: role, email and expiry only.
     *
     * @throws ApiProblemException 400 {@code invitation-invalid} unless the token is usable
     */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.INVITATION)
    @Transactional(readOnly = true)
    public InvitationPreview lookup(InvitationLookupRequest request) {
        if (request == null || request.getToken() == null || request.getToken().isBlank()) {
            throw ApiProblemException.invitationInvalid();
        }
        OffsetDateTime now = now();
        UserInvitation invitation =
                invitations
                        .findByTokenHash(InvitationToken.hash(request.getToken().strip()))
                        .filter(found -> found.isUsable(now))
                        .orElseThrow(ApiProblemException::invitationInvalid);
        return new InvitationPreview()
                .role(Role.fromValue(invitation.getRole().name()))
                .email(invitation.getEmail())
                .expiresAt(invitation.getExpiresAt());
    }

    /**
     * The signed-in user creates their profile from an invitation instead of the patient
     * onboarding. A doctor starts unverified.
     *
     * @throws ApiProblemException 400 {@code email-not-verified}, {@code invitation-invalid} or
     *     {@code invalid-profile}; 403 {@code invitation-email-mismatch}; 409 {@code
     *     account-exists} or {@code license-number-taken}
     */
    @AuditedAccess(action = AccessAction.UPDATE, resource = ResourceType.INVITATION)
    @Transactional
    public Profile accept(AcceptInvitationRequest request) {
        AuthenticatedIdentity identity = currentUserService.identity();
        if (identity.email() == null || identity.email().isBlank() || !identity.emailVerified()) {
            throw ApiProblemException.emailNotVerified(HttpStatus.BAD_REQUEST);
        }
        if (userRepository.findByIdentityId(identity.subject()).isPresent()) {
            throw ApiProblemException.accountExists();
        }
        if (request == null || request.getToken() == null || request.getToken().isBlank()) {
            throw ApiProblemException.invitationInvalid();
        }
        OffsetDateTime now = now();
        UserInvitation invitation =
                invitations
                        .findByTokenHash(InvitationToken.hash(request.getToken().strip()))
                        .filter(found -> found.isUsable(now))
                        .orElseThrow(ApiProblemException::invitationInvalid);
        if (!invitation.matchesEmail(identity.email())) {
            throw ApiProblemException.invitationEmailMismatch();
        }
        String fullName =
                request.getFullName() == null || request.getFullName().isBlank()
                        ? invitation.getFullName()
                        : validProfileName(request.getFullName());
        User user = newUser(invitation, identity, fullName, request.getLicenseNumber());
        try {
            userRepository.saveAndFlush(user);
            invitation.accept(user.getId(), now);
            invitations.saveAndFlush(invitation);
            if (user instanceof Doctor doctor) {
                events.publishEvent(
                        new DoctorAwaitingVerification(
                                doctor.getId(), doctor.getFullName(), doctor.getSpecialty()));
            }
        } catch (DataIntegrityViolationException concurrentProfile) {
            // identity_id or license_number is unique: a parallel request won.
            throw ApiProblemException.accountExists();
        } catch (ObjectOptimisticLockingFailureException concurrentAcceptance) {
            throw ApiProblemException.invitationInvalid();
        }
        return ProfileService.toProfile(user);
    }

    /**
     * Invites the configured address as the first administrator while no active administrator
     * exists (see {@link BootstrapAdminInitializer}). Replaces an older bootstrap invitation, so a
     * restart sends a working link again; one younger than {@link #BOOTSTRAP_REISSUE_AFTER} is
     * kept, because another replica just sent it.
     *
     * @return the id of the new invitation, or empty when nothing was sent
     */
    @Transactional
    public Optional<UUID> issueBootstrapInvitation(String email) {
        jdbcTemplate.queryForObject(
                "SELECT true FROM pg_advisory_xact_lock(?)", Boolean.class, BOOTSTRAP_LOCK_KEY);
        if (userRepository.existsByRoleAndStatus(UserRole.ADMIN, AccountStatus.ACTIVE)) {
            return Optional.empty();
        }
        if (userRepository.existsByEmailIgnoreCase(email)) {
            log.warn(
                    "No bootstrap invitation: ADMIN_BOOTSTRAP_EMAIL belongs to an existing account."
                            + " Use an address without an account.");
            return Optional.empty();
        }
        OffsetDateTime now = now();
        List<UserInvitation> previous = invitations.findPendingBootstrapInvitations();
        boolean justSent =
                previous.stream()
                        .anyMatch(
                                invitation ->
                                        invitation.isUsable(now)
                                                && invitation
                                                        .getCreatedAt()
                                                        .isAfter(
                                                                now.minus(
                                                                        BOOTSTRAP_REISSUE_AFTER)));
        if (justSent) {
            return Optional.empty();
        }
        previous.forEach(UserInvitation::revoke);
        invitations.findPendingByEmail(email).ifPresent(UserInvitation::revoke);
        invitations.flush();
        UserInvitation invitation =
                new UserInvitation(
                        validEmail(email), BOOTSTRAP_ADMIN_NAME, UserRole.ADMIN, null, null, now);
        UUID id = issue(invitation, now).getId();
        log.info("Bootstrap invitation issued for the first administrator");
        return Optional.of(id);
    }

    private UserInvitation issue(UserInvitation invitation, OffsetDateTime now) {
        String token = invitation.issueToken(now, properties.validity());
        UserInvitation saved;
        try {
            saved = invitations.saveAndFlush(invitation);
        } catch (DataIntegrityViolationException concurrentInvitation) {
            throw ApiProblemException.invitationExists();
        }
        events.publishEvent(
                new InvitationIssued(
                        saved.getId(),
                        saved.getEmail(),
                        saved.getFullName(),
                        saved.getRole(),
                        token,
                        saved.getExpiresAt()));
        return saved;
    }

    private User newUser(
            UserInvitation invitation,
            AuthenticatedIdentity identity,
            String fullName,
            String licenseNumber) {
        if (invitation.getRole() == UserRole.ADMIN) {
            return new Administrator(identity.subject(), identity.email(), fullName);
        }
        String license = licenseNumber == null ? "" : licenseNumber.strip();
        if (license.isEmpty()) {
            throw ApiProblemException.invalidProfile("A licence number is required for doctors.");
        }
        if (license.length() > MAX_LICENSE_LENGTH) {
            throw ApiProblemException.invalidProfile(
                    "The licence number must be at most " + MAX_LICENSE_LENGTH + " characters.");
        }
        if (doctorRepository.findByLicenseNumber(license).isPresent()) {
            throw ApiProblemException.licenseNumberTaken();
        }
        return new Doctor(
                identity.subject(),
                identity.email(),
                fullName,
                invitation.getSpecialty(),
                license,
                invitation.getClinic());
    }

    private UserInvitation pendingInvitation(UUID invitationId) {
        UserInvitation invitation =
                invitations
                        .findById(invitationId)
                        .orElseThrow(ApiProblemException::invitationNotFound);
        if (invitation.getStatus() != com.diseaseprediction.domain.enums.InvitationStatus.PENDING) {
            throw ApiProblemException.invitationNotPending();
        }
        return invitation;
    }

    private Administrator requireAdmin() {
        return currentAdministrator.require();
    }

    private static String validEmail(String email) {
        try {
            return EmailAddressValidator.requireBareMailbox(email);
        } catch (IllegalArgumentException invalid) {
            throw ApiProblemException.invalidInvitation("A valid email address is required.");
        }
    }

    private static String validName(String name) {
        String value = name == null ? "" : name.strip();
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH) {
            throw ApiProblemException.invalidInvitation(
                    "A full name of 1 to " + MAX_NAME_LENGTH + " characters is required.");
        }
        return value;
    }

    private static String validProfileName(String name) {
        String value = name.strip();
        if (value.length() > MAX_NAME_LENGTH) {
            throw ApiProblemException.invalidProfile(
                    "The full name must be at most " + MAX_NAME_LENGTH + " characters.");
        }
        return value;
    }

    private static Invitation toApi(UserInvitation invitation, OffsetDateTime now) {
        return new Invitation()
                .id(invitation.getId())
                .email(invitation.getEmail())
                .fullName(invitation.getFullName())
                .role(InvitationRole.fromValue(invitation.getRole().name()))
                .clinic(invitation.getClinic())
                .specialty(
                        invitation.getSpecialty() == null
                                ? null
                                : Specialty.fromValue(invitation.getSpecialty()))
                .status(apiStatus(invitation, now))
                .invitedBy(invitation.getInvitedBy())
                .createdAt(invitation.getCreatedAt())
                .expiresAt(invitation.getExpiresAt())
                .acceptedAt(invitation.getAcceptedAt())
                .acceptedUserId(invitation.getAcceptedUserId());
    }

    private static com.diseaseprediction.api.model.InvitationStatus apiStatus(
            UserInvitation invitation, OffsetDateTime now) {
        if (invitation.isExpired(now)) {
            return com.diseaseprediction.api.model.InvitationStatus.EXPIRED;
        }
        return com.diseaseprediction.api.model.InvitationStatus.valueOf(
                invitation.getStatus().name());
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
