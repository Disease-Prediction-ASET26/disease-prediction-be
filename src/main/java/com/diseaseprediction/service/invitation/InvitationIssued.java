package com.diseaseprediction.service.invitation;

import com.diseaseprediction.domain.enums.UserRole;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * An invitation got a new token and must be emailed (MDD Iteration 12c). Published inside the
 * transaction and handled after it commits, so no email goes out for an invitation that was not
 * saved.
 */
public record InvitationIssued(
        UUID invitationId,
        String email,
        String fullName,
        UserRole role,
        String token,
        OffsetDateTime expiresAt) {

    /** Leaves out the token and the personal data. */
    @Override
    public String toString() {
        return "InvitationIssued[invitationId=" + invitationId + ", role=" + role + "]";
    }
}
