package com.diseaseprediction.service.invitation;

import com.diseaseprediction.observability.SafeExceptionDetails;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Invites the first administrator of an environment from {@code ADMIN_BOOTSTRAP_EMAIL} (MDD
 * Iteration 12c). Runs once per start; does nothing once an active administrator exists. A failure
 * is logged and never stops the app.
 */
@Component
public class BootstrapAdminInitializer {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final InvitationService invitationService;
    private final InvitationProperties properties;

    public BootstrapAdminInitializer(
            InvitationService invitationService, InvitationProperties properties) {
        this.invitationService = invitationService;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        String email = properties.bootstrapAdminEmail();
        if (email == null) {
            return;
        }
        try {
            invitationService.issueBootstrapInvitation(email);
        } catch (RuntimeException failure) {
            log.error(
                    "Could not issue the bootstrap administrator invitation type={} location={}",
                    SafeExceptionDetails.type(failure),
                    SafeExceptionDetails.location(failure));
        }
    }
}
