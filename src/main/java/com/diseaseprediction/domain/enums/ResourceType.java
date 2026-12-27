package com.diseaseprediction.domain.enums;

/** The kind of personal or health data a guarded call touches (Personal Data Access Guard). */
public enum ResourceType {
    PATIENT_PROFILE,
    CONSENT,
    ASSESSMENT,
    REPORT,
    SLOT,
    APPOINTMENT,
    /** MDD Iteration 12c: an invitation for a doctor or an administrator. */
    INVITATION,
    /** MDD Iteration 12c: an account as managed by an administrator (status, verification). */
    USER_ACCOUNT,
    /** MDD Iteration 12c: the access audit itself and the overview counts. */
    ACCESS_AUDIT
}
