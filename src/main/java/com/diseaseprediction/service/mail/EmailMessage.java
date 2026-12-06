package com.diseaseprediction.service.mail;

/**
 * One plain-text email (MDD Iteration 12c). The body may hold a secret such as an invitation link,
 * so it is never logged.
 *
 * @param to one recipient address
 * @param subject a fixed text from the code, one line
 * @param text the plain-text body
 */
public record EmailMessage(String to, String subject, String text) {

    public EmailMessage {
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("to must not be blank");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject must not be blank");
        }
        if (subject.indexOf('\r') >= 0 || subject.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("subject must be one line");
        }
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
    }

    /** Leaves out the recipient and the body, which may hold personal data or a secret. */
    @Override
    public String toString() {
        return "EmailMessage[subject=" + subject + "]";
    }
}
