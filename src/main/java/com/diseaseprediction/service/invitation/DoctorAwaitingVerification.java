package com.diseaseprediction.service.invitation;

import java.util.UUID;

/**
 * A doctor accepted an invitation and waits for an administrator to verify the licence (MDD
 * Iteration 12c). Handled after the transaction commits.
 */
public record DoctorAwaitingVerification(UUID doctorId, String fullName, String specialty) {

    /** Leaves out the name. */
    @Override
    public String toString() {
        return "DoctorAwaitingVerification[doctorId=" + doctorId + "]";
    }
}
