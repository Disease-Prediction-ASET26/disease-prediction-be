package com.diseaseprediction.service.mail;

/**
 * Sends email from the app (MDD Iteration 12c): invitations now, report notifications later. The
 * SMTP implementation talks to Mailpit locally and to OCI Email Delivery in the cluster.
 */
public interface EmailSender {

    /**
     * Sends one message. Callers decide what a failure means; an invitation, for example, stays
     * pending and can be resent.
     *
     * @throws EmailDeliveryException if the mail server refused or could not be reached
     */
    void send(EmailMessage message);
}
