package com.diseaseprediction.domain.enums;

/**
 * Stored state of an invitation (MDD Iteration 12c). "Expired" is not stored: it is a {@code
 * PENDING} invitation whose expiry has passed, see {@link
 * com.diseaseprediction.domain.UserInvitation#isExpired}.
 */
public enum InvitationStatus {
    PENDING,
    ACCEPTED,
    REVOKED
}
