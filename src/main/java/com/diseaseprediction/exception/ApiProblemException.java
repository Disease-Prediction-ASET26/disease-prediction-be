package com.diseaseprediction.exception;

import org.springframework.http.HttpStatus;

/**
 * A request the service layer refuses, answered as an RFC 9457 problem with type {@code
 * urn:pocket-doc:problem:<code>} by {@link ProblemExceptionHandler}. The message is shown to the
 * client, so it must not contain personal data.
 */
public class ApiProblemException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiProblemException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiProblemException profileNotFound() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND,
                "profile-not-found",
                "No profile exists for this account yet.");
    }

    public static ApiProblemException profileExists() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "profile-exists",
                "A profile already exists for this account.");
    }

    public static ApiProblemException profileRequired() {
        return new ApiProblemException(
                HttpStatus.FORBIDDEN,
                "profile-required",
                "Complete your profile before using this feature.");
    }

    public static ApiProblemException consentRequired(HttpStatus status) {
        return new ApiProblemException(
                status,
                "consent-required",
                "Consent to health-data processing is required for this feature.");
    }

    public static ApiProblemException emailNotVerified(HttpStatus status) {
        return new ApiProblemException(
                status, "email-not-verified", "The account has no verified email address.");
    }

    public static ApiProblemException invalidProfile(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, "invalid-profile", message);
    }

    public static ApiProblemException forbidden() {
        return new ApiProblemException(
                HttpStatus.FORBIDDEN, "forbidden", "Your account is not allowed to do this.");
    }

    /** MDD Iteration 7: the assessment is gone, or never belonged to this patient. */
    public static ApiProblemException assessmentNotFound() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND,
                "assessment-not-found",
                "No such record exists for this account.");
    }

    public static ApiProblemException assessmentCompleted() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "assessment-completed",
                "This assessment is already completed. Start a new one.");
    }

    public static ApiProblemException assessmentConflict() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "assessment-conflict",
                "Another answer was saved for this assessment first. Reload it and try again.");
    }

    public static ApiProblemException invalidFollowup(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, "invalid-followup", message);
    }

    /** MDD Iteration 12: the report is gone, or was never routed to this doctor. */
    public static ApiProblemException reportNotFound() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND,
                "report-not-found",
                "No such report exists for this account.");
    }

    public static ApiProblemException reportNotShareable() {
        return new ApiProblemException(
                HttpStatus.CONFLICT, "report-not-shareable", "This report cannot be sent.");
    }

    public static ApiProblemException specialistUnavailable() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "specialist-unavailable",
                "No specialist is available to receive this report.");
    }

    public static ApiProblemException doctorNotVerified() {
        return new ApiProblemException(
                HttpStatus.FORBIDDEN,
                "doctor-not-verified",
                "This doctor account has not been verified yet.");
    }

    public static ApiProblemException invalidReview(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, "invalid-review", message);
    }

    /** MDD Iteration 12c: invitations. */
    public static ApiProblemException invalidInvitation(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, "invalid-invitation", message);
    }

    public static ApiProblemException accountExists() {
        return new ApiProblemException(
                HttpStatus.CONFLICT, "account-exists", "An account already exists for this email.");
    }

    public static ApiProblemException invitationExists() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "invitation-exists",
                "A pending invitation already exists for this email. Resend it instead.");
    }

    public static ApiProblemException invitationNotFound() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND, "invitation-not-found", "No such invitation exists.");
    }

    public static ApiProblemException invitationNotPending() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "invitation-not-pending",
                "This invitation was already accepted or revoked.");
    }

    /** One code for unknown, used, revoked and expired tokens, so tokens cannot be probed. */
    public static ApiProblemException invitationInvalid() {
        return new ApiProblemException(
                HttpStatus.BAD_REQUEST,
                "invitation-invalid",
                "This invitation link is not valid any more. Ask an administrator for a new one.");
    }

    public static ApiProblemException invitationEmailMismatch() {
        return new ApiProblemException(
                HttpStatus.FORBIDDEN,
                "invitation-email-mismatch",
                "Sign in with the email address the invitation was sent to.");
    }

    /** Patient onboarding for an email that has a usable invitation: accept it instead. */
    public static ApiProblemException invitationPending() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "invitation-pending",
                "This email address has a pending invitation. Open the link in the invitation"
                        + " email to accept it.");
    }

    public static ApiProblemException licenseNumberTaken() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "license-number-taken",
                "Another doctor account already uses this licence number.");
    }

    /** MDD Iteration 12c: account administration. */
    public static ApiProblemException userNotFound() {
        return new ApiProblemException(
                HttpStatus.NOT_FOUND, "user-not-found", "No such account exists.");
    }

    public static ApiProblemException selfDeactivation() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "self-deactivation",
                "You cannot deactivate your own account. Ask another administrator.");
    }

    public static ApiProblemException lastAdmin() {
        return new ApiProblemException(
                HttpStatus.CONFLICT,
                "last-admin",
                "The last active administrator cannot be deactivated.");
    }

    public static ApiProblemException accountStatusUnchanged(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, "account-status-unchanged", message);
    }

    public static ApiProblemException invalidDeactivation(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, "invalid-deactivation", message);
    }

    public static ApiProblemException notADoctor() {
        return new ApiProblemException(
                HttpStatus.CONFLICT, "not-a-doctor", "This account is not a doctor.");
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
