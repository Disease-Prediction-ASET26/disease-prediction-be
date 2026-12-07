package com.diseaseprediction.service.admin;

import com.diseaseprediction.api.model.AccountStatus;
import com.diseaseprediction.api.model.AdminOverview;
import com.diseaseprediction.api.model.AdminUser;
import com.diseaseprediction.api.model.AuditAction;
import com.diseaseprediction.api.model.AuditEvent;
import com.diseaseprediction.api.model.AuditOutcome;
import com.diseaseprediction.api.model.AuditPage;
import com.diseaseprediction.api.model.AuditResourceType;
import com.diseaseprediction.api.model.CacheStats;
import com.diseaseprediction.api.model.Role;
import com.diseaseprediction.api.model.UserPage;
import com.diseaseprediction.cache.CacheRegistry;
import com.diseaseprediction.domain.AccessAuditEvent;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.AccessOutcome;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.repository.AccessAuditEventRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.access.AuditedAccess;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The administrator's read views (MDD Iteration 12c): the user list, the access audit and the
 * overview counts. None of them returns health data.
 */
@Service
public class AdminQueryService {

    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;

    private final CurrentAdministrator currentAdministrator;
    private final UserRepository userRepository;
    private final AccessAuditEventRepository auditEvents;
    private final JdbcTemplate jdbcTemplate;
    private final CacheRegistry cacheRegistry;

    public AdminQueryService(
            CurrentAdministrator currentAdministrator,
            UserRepository userRepository,
            AccessAuditEventRepository auditEvents,
            JdbcTemplate jdbcTemplate,
            CacheRegistry cacheRegistry) {
        this.currentAdministrator = currentAdministrator;
        this.userRepository = userRepository;
        this.auditEvents = auditEvents;
        this.jdbcTemplate = jdbcTemplate;
        this.cacheRegistry = cacheRegistry;
    }

    /**
     * Accounts, newest first. Names are encrypted in the database, so filtering and the search run
     * in the application. That is fine for the expected number of accounts; a large user base would
     * need a searchable name index.
     */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.USER_ACCOUNT)
    @Transactional(readOnly = true)
    public UserPage users(Role role, AccountStatus status, String q, Integer page, Integer size) {
        currentAdministrator.require();
        String search = q == null || q.isBlank() ? null : q.strip().toLowerCase(Locale.ROOT);
        List<User> matching =
                userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt")).stream()
                        .filter(user -> role == null || user.getRole().name().equals(role.name()))
                        .filter(
                                user ->
                                        status == null
                                                || user.getStatus().name().equals(status.name()))
                        .filter(user -> search == null || matches(user, search))
                        .toList();
        int pageNumber = page(page);
        int pageSize = size(size);
        List<AdminUser> items =
                matching.stream()
                        .skip((long) pageNumber * pageSize)
                        .limit(pageSize)
                        .map(AdminViews::user)
                        .toList();
        return new UserPage()
                .items(new ArrayList<>(items))
                .page(pageNumber)
                .size(pageSize)
                .total((long) matching.size());
    }

    /** The access audit, newest first, with optional filters. */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.ACCESS_AUDIT)
    @Transactional(readOnly = true)
    public AuditPage auditEvents(
            UUID actorUserId,
            AuditAction action,
            AuditResourceType resourceType,
            AuditOutcome outcome,
            OffsetDateTime from,
            OffsetDateTime to,
            Integer page,
            Integer size) {
        currentAdministrator.require();
        Specification<AccessAuditEvent> filter =
                (root, query, cb) -> {
                    List<Predicate> predicates = new ArrayList<>();
                    if (actorUserId != null) {
                        predicates.add(cb.equal(root.get("actorUserId"), actorUserId));
                    }
                    if (action != null) {
                        predicates.add(
                                cb.equal(root.get("action"), AccessAction.valueOf(action.name())));
                    }
                    if (resourceType != null) {
                        predicates.add(
                                cb.equal(
                                        root.get("resourceType"),
                                        ResourceType.valueOf(resourceType.name())));
                    }
                    if (outcome != null) {
                        predicates.add(
                                cb.equal(
                                        root.get("outcome"),
                                        AccessOutcome.valueOf(outcome.name())));
                    }
                    if (from != null) {
                        predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
                    }
                    if (to != null) {
                        predicates.add(cb.lessThan(root.get("occurredAt"), to));
                    }
                    return cb.and(predicates.toArray(Predicate[]::new));
                };
        int pageNumber = page(page);
        int pageSize = size(size);
        Page<AccessAuditEvent> result =
                auditEvents.findAll(
                        filter,
                        PageRequest.of(
                                pageNumber,
                                pageSize,
                                Sort.by(Sort.Direction.DESC, "occurredAt", "id")));
        return new AuditPage()
                .items(new ArrayList<>(result.map(AdminQueryService::event).toList()))
                .page(pageNumber)
                .size(pageSize)
                .total(result.getTotalElements());
    }

    /** Counts for the dashboard; no personal data. */
    @AuditedAccess(action = AccessAction.READ, resource = ResourceType.ACCESS_AUDIT)
    @Transactional(readOnly = true)
    public AdminOverview overview() {
        currentAdministrator.require();
        return jdbcTemplate.queryForObject(
                """
                SELECT
                  (SELECT count(*) FROM users WHERE role = 'PATIENT' AND status = 'ACTIVE'),
                  (SELECT count(*) FROM doctors d JOIN users u ON u.id = d.user_id
                     WHERE u.status = 'ACTIVE' AND d.is_verified),
                  (SELECT count(*) FROM doctors d JOIN users u ON u.id = d.user_id
                     WHERE u.status = 'ACTIVE' AND NOT d.is_verified),
                  (SELECT count(*) FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE'),
                  (SELECT count(*) FROM users WHERE status = 'DEACTIVATED'),
                  (SELECT count(*) FROM user_invitations
                     WHERE status = 'PENDING' AND expires_at > now()),
                  (SELECT count(*) FROM assessments
                     WHERE created_at >= now() - interval '7 days'),
                  (SELECT count(*) FROM reports r JOIN assessments a ON a.id = r.assessment_id
                     WHERE r.status = 'DRAFT' AND a.status = 'COMPLETED'),
                  (SELECT count(*) FROM access_audit_events
                     WHERE outcome = 'DENIED' AND occurred_at >= now() - interval '7 days')
                """,
                (rs, row) ->
                        new AdminOverview()
                                .activePatients(rs.getLong(1))
                                .verifiedDoctors(rs.getLong(2))
                                .unverifiedDoctors(rs.getLong(3))
                                .activeAdministrators(rs.getLong(4))
                                .deactivatedAccounts(rs.getLong(5))
                                .pendingInvitations(rs.getLong(6))
                                .assessmentsLast7Days(rs.getLong(7))
                                .unroutedReports(rs.getLong(8))
                                .deniedAccessesLast7Days(rs.getLong(9)));
    }

    /** Counters of the method caches of this instance (bonus AOP component); no personal data. */
    public List<CacheStats> caches() {
        currentAdministrator.require();
        return cacheRegistry.statistics().stream()
                .map(
                        stats ->
                                new CacheStats()
                                        .name(stats.name())
                                        .ttlSeconds(stats.ttl().toSeconds())
                                        .maxSize(stats.maxSize())
                                        .size(stats.size())
                                        .hits(stats.hits())
                                        .misses(stats.misses())
                                        .hitRate(stats.hitRate())
                                        .expiredOrEvictedBySize(stats.expiredOrEvictedBySize())
                                        .localEvictions(stats.localEvictions())
                                        .remoteEvictions(stats.remoteEvictions())
                                        .resets(stats.resets())
                                        .stalePutsRejected(stats.stalePutsRejected()))
                .toList();
    }

    private static boolean matches(User user, String search) {
        return user.getEmail().toLowerCase(Locale.ROOT).contains(search)
                || user.getFullName().toLowerCase(Locale.ROOT).contains(search);
    }

    private static AuditEvent event(AccessAuditEvent event) {
        return new AuditEvent()
                .id(event.getId())
                .occurredAt(event.getOccurredAt())
                .actorUserId(event.getActorUserId())
                .actorRole(
                        event.getActorRole() == null
                                ? null
                                : Role.fromValue(event.getActorRole().name()))
                .action(AuditAction.fromValue(event.getAction().name()))
                .resourceType(AuditResourceType.fromValue(event.getResourceType().name()))
                .resourceId(event.getResourceId())
                .outcome(AuditOutcome.fromValue(event.getOutcome().name()))
                .reasonCode(event.getReasonCode());
    }

    private static int page(Integer page) {
        return page == null || page < 0 ? 0 : page;
    }

    private static int size(Integer size) {
        if (size == null || size < 1) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }
}
