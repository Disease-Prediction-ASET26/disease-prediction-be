package com.diseaseprediction.controller;

import com.diseaseprediction.api.AdminAuditApi;
import com.diseaseprediction.api.model.AdminOverview;
import com.diseaseprediction.api.model.AuditAction;
import com.diseaseprediction.api.model.AuditOutcome;
import com.diseaseprediction.api.model.AuditPage;
import com.diseaseprediction.api.model.AuditResourceType;
import com.diseaseprediction.api.model.CacheStats;
import com.diseaseprediction.service.admin.AdminQueryService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The access audit and the overview in the admin console (MDD Iteration 12c). Implements the
 * generated {@link AdminAuditApi} and delegates to {@link AdminQueryService}.
 */
@RestController
public class AdminAuditController implements AdminAuditApi {

    private final AdminQueryService adminQueryService;

    public AdminAuditController(AdminQueryService adminQueryService) {
        this.adminQueryService = adminQueryService;
    }

    @Override
    public ResponseEntity<AuditPage> listAuditEvents(
            UUID actorUserId,
            AuditAction action,
            AuditResourceType resourceType,
            AuditOutcome outcome,
            OffsetDateTime from,
            OffsetDateTime to,
            Integer page,
            Integer size) {
        return ResponseEntity.ok(
                adminQueryService.auditEvents(
                        actorUserId, action, resourceType, outcome, from, to, page, size));
    }

    @Override
    public ResponseEntity<List<CacheStats>> listCacheStats() {
        return ResponseEntity.ok(adminQueryService.caches());
    }

    @Override
    public ResponseEntity<AdminOverview> getAdminOverview() {
        return ResponseEntity.ok(adminQueryService.overview());
    }
}
