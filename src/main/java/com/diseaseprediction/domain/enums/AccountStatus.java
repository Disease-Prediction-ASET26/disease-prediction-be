package com.diseaseprediction.domain.enums;

/** Whether an account may use the app (MDD Iteration 12c). Deactivation keeps the data. */
public enum AccountStatus {
    ACTIVE,
    /** Blocked by an administrator: every request except {@code GET /api/me} is refused. */
    DEACTIVATED
}
