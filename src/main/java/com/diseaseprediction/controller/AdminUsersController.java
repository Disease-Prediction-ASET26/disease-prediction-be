package com.diseaseprediction.controller;

import com.diseaseprediction.api.AdminUsersApi;
import com.diseaseprediction.api.model.AccountStatus;
import com.diseaseprediction.api.model.AdminUser;
import com.diseaseprediction.api.model.DeactivateUserRequest;
import com.diseaseprediction.api.model.Role;
import com.diseaseprediction.api.model.UserPage;
import com.diseaseprediction.service.admin.AccountAdminService;
import com.diseaseprediction.service.admin.AdminQueryService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Accounts in the admin console (MDD Iteration 12c). Implements the generated {@link AdminUsersApi}
 * from {@code openapi/admin-api.yaml} and delegates to the admin services.
 */
@RestController
public class AdminUsersController implements AdminUsersApi {

    private final AccountAdminService accountAdminService;
    private final AdminQueryService adminQueryService;

    public AdminUsersController(
            AccountAdminService accountAdminService, AdminQueryService adminQueryService) {
        this.accountAdminService = accountAdminService;
        this.adminQueryService = adminQueryService;
    }

    @Override
    public ResponseEntity<UserPage> listUsers(
            Role role, AccountStatus status, String q, Integer page, Integer size) {
        return ResponseEntity.ok(adminQueryService.users(role, status, q, page, size));
    }

    @Override
    public ResponseEntity<AdminUser> deactivateUser(UUID userId, DeactivateUserRequest request) {
        return ResponseEntity.ok(accountAdminService.deactivate(userId, request));
    }

    @Override
    public ResponseEntity<AdminUser> reactivateUser(UUID userId) {
        return ResponseEntity.ok(accountAdminService.reactivate(userId));
    }

    @Override
    public ResponseEntity<AdminUser> verifyDoctor(UUID userId) {
        return ResponseEntity.ok(accountAdminService.verifyDoctor(userId));
    }
}
