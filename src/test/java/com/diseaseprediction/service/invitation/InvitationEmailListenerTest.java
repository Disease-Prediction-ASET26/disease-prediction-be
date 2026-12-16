package com.diseaseprediction.service.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.service.mail.EmailSender;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

@ExtendWith(OutputCaptureExtension.class)
class InvitationEmailListenerTest {
    private static final UUID INVITATION_ID =
            UUID.fromString("e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final String EMAIL = "private-canary@example.test";
    private static final String FULL_NAME = "private-name-canary";
    private static final String TOKEN = "private-token-canary";

    @Test
    void logsSuccessfulDeliveryWithoutInvitationIdentityOrEmail(CapturedOutput output) {
        EmailSender sender = mock(EmailSender.class);
        InvitationEmailListener listener = listener(sender);

        listener.onInvitationIssued(event());

        assertThat(output.getAll())
                .contains("Invitation email sent")
                .doesNotContain(INVITATION_ID.toString(), EMAIL, FULL_NAME, TOKEN);
    }

    @Test
    void logsDeliveryFailureTypeWithoutInvitationIdentityOrEmail(CapturedOutput output) {
        EmailSender sender = mock(EmailSender.class);
        doThrow(new IllegalStateException("private-body-canary")).when(sender).send(any());
        InvitationEmailListener listener = listener(sender);

        listener.onInvitationIssued(event());

        assertThat(output.getAll())
                .contains("Invitation was saved but email delivery failed")
                .contains("type=IllegalStateException")
                .contains("resend it")
                .doesNotContain(
                        INVITATION_ID.toString(), EMAIL, FULL_NAME, TOKEN, "private-body-canary");
    }

    private static InvitationEmailListener listener(EmailSender sender) {
        return new InvitationEmailListener(
                sender,
                new InvitationProperties(
                        URI.create("https://example.test"), Duration.ofDays(7), null));
    }

    private static InvitationIssued event() {
        return new InvitationIssued(
                INVITATION_ID,
                EMAIL,
                FULL_NAME,
                UserRole.DOCTOR,
                TOKEN,
                OffsetDateTime.parse("2026-12-22T00:00:00Z"));
    }
}
