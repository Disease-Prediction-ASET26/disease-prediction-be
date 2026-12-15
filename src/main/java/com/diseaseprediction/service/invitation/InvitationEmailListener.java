package com.diseaseprediction.service.invitation;

import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.service.mail.EmailMessage;
import com.diseaseprediction.service.mail.EmailSender;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Emails an invitation link after the invitation is committed (MDD Iteration 12c). A failed email
 * is logged and leaves the invitation pending; the administrator can resend it. The link and the
 * address are never logged.
 */
@Component
public class InvitationEmailListener {

    static final String SUBJECT = "You are invited to Pocket Doc";

    private static final Logger log = LoggerFactory.getLogger(InvitationEmailListener.class);
    private static final DateTimeFormatter EXPIRY =
            DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);

    private final EmailSender emailSender;
    private final InvitationProperties properties;

    public InvitationEmailListener(EmailSender emailSender, InvitationProperties properties) {
        this.emailSender = emailSender;
        this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInvitationIssued(InvitationIssued event) {
        try {
            emailSender.send(new EmailMessage(event.email(), SUBJECT, body(event)));
            log.info("Invitation {} emailed", event.invitationId());
        } catch (RuntimeException failure) {
            log.warn(
                    "Invitation {} was saved but not emailed ({}); resend it",
                    event.invitationId(),
                    failure.getClass().getSimpleName());
        }
    }

    private String body(InvitationIssued event) {
        String role = event.role() == UserRole.DOCTOR ? "a doctor" : "an administrator";
        String nextStep =
                event.role() == UserRole.DOCTOR
                        ? "You will be asked for your licence number. An administrator then"
                                + " verifies it before patient reports reach you."
                        : "You get access to the admin console straight away.";
        return """
                Hello %s,

                You have been invited to join Pocket Doc as %s.

                Open this link and sign in with this email address (%s):
                %s

                New to Pocket Doc? Choose "Create account" and use this email address. You will
                get a code by email to confirm it.

                %s

                The link works once and expires on %s.
                If you did not expect this email, you can ignore it.
                """
                .formatted(
                        event.fullName(),
                        role,
                        event.email(),
                        properties.linkFor(event.token()),
                        nextStep,
                        EXPIRY.format(event.expiresAt().withOffsetSameInstant(ZoneOffset.UTC)));
    }
}
