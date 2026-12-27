package com.diseaseprediction.service.admin;

import com.diseaseprediction.api.model.AdminUser;
import com.diseaseprediction.api.model.DeactivateUserRequest;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.repository.StoredReportRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.access.AuditedAccess;
import com.diseaseprediction.service.assessment.ReportRoutingService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Account administration (MDD Iteration 12c, {@code account_states.mmd}): deactivate, reactivate
 * and verify doctors. Every operation is audited as {@link ResourceType#USER_ACCOUNT}.
 */
@Service
public class AccountAdminService {

    private static final Logger log = LoggerFactory.getLogger(AccountAdminService.class);

    private static final List<ReportStatus> AWAITING_REVIEW =
            List.of(ReportStatus.SENT, ReportStatus.OPENED);

    private final CurrentAdministrator currentAdministrator;
    private final UserRepository userRepository;
    private final StoredReportRepository reports;
    private final ReportRoutingService routing;
    private final JdbcTemplate jdbcTemplate;

    public AccountAdminService(
            CurrentAdministrator currentAdministrator,
            UserRepository userRepository,
            StoredReportRepository reports,
            ReportRoutingService routing,
            JdbcTemplate jdbcTemplate) {
        this.currentAdministrator = currentAdministrator;
        this.userRepository = userRepository;
        this.reports = reports;
        this.routing = routing;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Blocks an account and keeps its data. A doctor's reports awaiting review are handed on to
     * another doctor of the same specialty, or return to DRAFT; reviewed ones stay with them.
     *
     * @throws ApiProblemException 400 {@code invalid-deactivation}, 404 {@code user-not-found}, 409
     *     {@code self-deactivation}, {@code last-admin} or {@code account-status-unchanged}
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.USER_ACCOUNT,
            resourceId = "#userId")
    @Transactional
    public AdminUser deactivate(UUID userId, DeactivateUserRequest request) {
        Administrator actor = currentAdministrator.require();
        if (userId.equals(actor.getId())) {
            throw ApiProblemException.selfDeactivation();
        }
        // Lock first, load after: the loaded account then shows any change another request made.
        if ("ADMIN".equals(role(userId))) {
            requireAnotherActiveAdmin(actor, userId);
        } else if (!"ACTIVE".equals(lockStatus(userId))) {
            throw ApiProblemException.accountStatusUnchanged("The account is already deactivated.");
        }
        User target = load(userId);
        try {
            target.deactivate(request == null ? null : request.getReason(), actor);
        } catch (IllegalArgumentException invalid) {
            throw ApiProblemException.invalidDeactivation(invalid.getMessage());
        }
        userRepository.saveAndFlush(target);
        jdbcTemplate.update(
                """
            UPDATE appointment_slots SET withdrawn_at=now()
            WHERE doctor_id=? AND starts_at>now() AND withdrawn_at IS NULL
            """,
                userId);
        jdbcTemplate.update(
                """
            UPDATE appointments a SET cancelled_at=now(), cancelled_by='SYSTEM'
            FROM appointment_slots s WHERE a.slot_id=s.id AND (s.doctor_id=? OR a.patient_id=?)
            AND a.starts_at>now() AND a.cancelled_at IS NULL
            """,
                userId,
                userId);
        if (target instanceof Doctor doctor) {
            handOnReports(doctor);
        }
        return AdminViews.user(target);
    }

    /**
     * Unblocks an account. Reports handed on while it was deactivated are not given back.
     *
     * @throws ApiProblemException 404 {@code user-not-found}, 409 {@code account-status-unchanged}
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.USER_ACCOUNT,
            resourceId = "#userId")
    @Transactional
    public AdminUser reactivate(UUID userId) {
        Administrator actor = currentAdministrator.require();
        if ("ACTIVE".equals(lockStatus(userId))) {
            throw ApiProblemException.accountStatusUnchanged("The account is already active.");
        }
        User target = load(userId);
        target.reactivate(actor);
        userRepository.saveAndFlush(target);
        return AdminViews.user(target);
    }

    /**
     * Marks a doctor's licence as checked, so they receive reports. Verifying again changes
     * nothing.
     *
     * @throws ApiProblemException 404 {@code user-not-found}, 409 {@code not-a-doctor}
     */
    @AuditedAccess(
            action = AccessAction.UPDATE,
            resource = ResourceType.USER_ACCOUNT,
            resourceId = "#userId")
    @Transactional
    public AdminUser verifyDoctor(UUID userId) {
        Administrator actor = currentAdministrator.require();
        if (!(load(userId) instanceof Doctor doctor)) {
            throw ApiProblemException.notADoctor();
        }
        actor.verifyDoctor(doctor);
        userRepository.saveAndFlush(doctor);
        return AdminViews.user(doctor);
    }

    /**
     * Locks the active administrators' {@code users} rows, then checks that the actor is still one
     * of them and that one stays active after the target is deactivated. Two administrators
     * deactivating each other at the same time then run one after the other: PostgreSQL rechecks a
     * row it waited for, so the second request sees that its actor was deactivated. The rows are
     * locked in id order, so two such requests cannot deadlock. Plain SQL on purpose: a lock
     * through the JOINED entity covers the {@code administrators} rows, and their recheck does not
     * see the new status in {@code users}.
     */
    private void requireAnotherActiveAdmin(Administrator actor, UUID targetId) {
        List<UUID> active =
                jdbcTemplate.queryForList(
                        "SELECT id FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE'"
                                + " ORDER BY id FOR UPDATE",
                        UUID.class);
        if (!active.contains(actor.getId())) {
            // Another administrator deactivated the actor while this request waited for the lock.
            throw ApiProblemException.forbidden();
        }
        if (!active.contains(targetId)) {
            throw ApiProblemException.accountStatusUnchanged("The account is already deactivated.");
        }
        if (active.size() < 2) {
            throw ApiProblemException.lastAdmin();
        }
    }

    /**
     * Locks a patient's or doctor's {@code users} row until the transaction ends and returns its
     * current status, so two administrators changing the same account run one after the other.
     */
    private String lockStatus(UUID userId) {
        return jdbcTemplate
                .queryForList(
                        "SELECT status FROM users WHERE id = ? FOR UPDATE", String.class, userId)
                .stream()
                .findFirst()
                .orElseThrow(ApiProblemException::userNotFound);
    }

    private String role(UUID userId) {
        return jdbcTemplate
                .queryForList("SELECT role FROM users WHERE id = ?", String.class, userId)
                .stream()
                .findFirst()
                .orElseThrow(ApiProblemException::userNotFound);
    }

    private void handOnReports(Doctor doctor) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        List<StoredReport> open =
                reports.findByDoctorIdAndStatusIn(doctor.getId(), AWAITING_REVIEW);
        long handedOver =
                open.stream()
                        .filter(report -> routing.handOn(report, doctor.getSpecialty(), now))
                        .count();
        reports.saveAllAndFlush(open);
        if (!open.isEmpty()) {
            log.info(
                    "Doctor deactivated: {} report(s) handed on, {} back to DRAFT",
                    handedOver,
                    open.size() - handedOver);
        }
    }

    private User load(UUID userId) {
        return userRepository.findById(userId).orElseThrow(ApiProblemException::userNotFound);
    }
}
