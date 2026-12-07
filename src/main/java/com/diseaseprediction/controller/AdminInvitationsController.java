package com.diseaseprediction.controller;

import com.diseaseprediction.api.AdminInvitationsApi;
import com.diseaseprediction.api.model.CreateInvitationRequest;
import com.diseaseprediction.api.model.Invitation;
import com.diseaseprediction.api.model.InvitationStatus;
import com.diseaseprediction.service.invitation.InvitationService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Invitations in the admin console (MDD Iteration 12c). Implements the generated {@link
 * AdminInvitationsApi} from {@code openapi/admin-api.yaml} and delegates to {@link
 * InvitationService}.
 */
@RestController
public class AdminInvitationsController implements AdminInvitationsApi {

    private final InvitationService invitationService;

    public AdminInvitationsController(InvitationService invitationService) {
        this.invitationService = invitationService;
    }

    @Override
    public ResponseEntity<Invitation> createInvitation(CreateInvitationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(invitationService.invite(request));
    }

    @Override
    public ResponseEntity<List<Invitation>> listInvitations(InvitationStatus status) {
        return ResponseEntity.ok(invitationService.list(status));
    }

    @Override
    public ResponseEntity<Invitation> resendInvitation(UUID invitationId) {
        return ResponseEntity.ok(invitationService.resend(invitationId));
    }

    @Override
    public ResponseEntity<Invitation> revokeInvitation(UUID invitationId) {
        return ResponseEntity.ok(invitationService.revoke(invitationId));
    }
}
