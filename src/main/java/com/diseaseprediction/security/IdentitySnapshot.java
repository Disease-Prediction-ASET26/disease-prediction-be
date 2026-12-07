package com.diseaseprediction.security;

import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;

import java.util.UUID;

/**
 * What the security chain needs to know about a signed-in user on every request: the role and
 * whether the account is active. Small and immutable, so it can be cached; no personal data.
 */
public record IdentitySnapshot(UUID userId, UserRole role, AccountStatus status) {

    public boolean isActive() {
        return status == AccountStatus.ACTIVE;
    }
}
