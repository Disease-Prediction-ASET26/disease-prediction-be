package com.diseaseprediction.service.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.URI;
import java.time.Duration;

@ExtendWith(OutputCaptureExtension.class)
class BootstrapAdminInitializerTest {
    @Test
    void invitationFailureDoesNotStopStartupOrLogItsMessage(CapturedOutput output) {
        InvitationService service = mock(InvitationService.class);
        String email = "private-canary@example.test";
        doThrow(
                        new IllegalStateException(
                                "bootstrap-outer-canary",
                                new RuntimeException("bootstrap-cause-canary")))
                .when(service)
                .issueBootstrapInvitation(email);
        BootstrapAdminInitializer initializer =
                new BootstrapAdminInitializer(
                        service,
                        new InvitationProperties(
                                URI.create("https://example.test"), Duration.ofDays(1), email));

        initializer.onApplicationReady();

        assertThat(output.getAll())
                .contains(
                        "type=java.lang.IllegalStateException",
                        "location=com.diseaseprediction.service.invitation.InvitationService:")
                .doesNotContain(email, "bootstrap-outer-canary", "bootstrap-cause-canary");
    }
}
