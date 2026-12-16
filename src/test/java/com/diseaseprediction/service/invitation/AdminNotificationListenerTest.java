package com.diseaseprediction.service.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.service.mail.EmailSender;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@ExtendWith(OutputCaptureExtension.class)
class AdminNotificationListenerTest {
    private static final UUID DOCTOR_ID = UUID.fromString("e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final UUID ADMIN_ID = UUID.fromString("f7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final String ADMIN_EMAIL = "admin-canary@example.test";
    private static final String DOCTOR_NAME = "doctor-name-canary";
    private static final String SPECIALTY = "specialty-canary";

    @Test
    void logsNotificationFailureCountAndTypeWithoutPersonalOrEntityIdentifiers(
            CapturedOutput output) {
        UserRepository users = mock(UserRepository.class);
        User admin = mock(User.class);
        when(admin.getId()).thenReturn(ADMIN_ID);
        when(admin.getEmail()).thenReturn(ADMIN_EMAIL);
        when(users.findByRoleAndStatus(UserRole.ADMIN, AccountStatus.ACTIVE))
                .thenReturn(List.of(admin));
        EmailSender sender = mock(EmailSender.class);
        doThrow(new IllegalStateException("private-email-body-canary"))
                .when(sender)
                .send(org.mockito.ArgumentMatchers.any());
        AdminNotificationListener listener =
                new AdminNotificationListener(
                        users,
                        sender,
                        new InvitationProperties(
                                URI.create("https://example.test"), Duration.ofDays(7), null));

        listener.onDoctorAwaitingVerification(
                new DoctorAwaitingVerification(DOCTOR_ID, DOCTOR_NAME, SPECIALTY));

        assertThat(output.getAll())
                .contains("Could not email administrator notification about pending doctor")
                .contains("type=IllegalStateException")
                .contains("Doctor verification pending; 0 of 1 administrator(s) emailed")
                .doesNotContain(
                        DOCTOR_ID.toString(),
                        ADMIN_ID.toString(),
                        ADMIN_EMAIL,
                        DOCTOR_NAME,
                        SPECIALTY,
                        "private-email-body-canary");
    }

    @Test
    void preservesSuccessfulAdministratorEmailCount(CapturedOutput output) {
        UserRepository users = mock(UserRepository.class);
        User admin = mock(User.class);
        when(admin.getEmail()).thenReturn(ADMIN_EMAIL);
        when(users.findByRoleAndStatus(UserRole.ADMIN, AccountStatus.ACTIVE))
                .thenReturn(List.of(admin));
        EmailSender sender = mock(EmailSender.class);
        AdminNotificationListener listener =
                new AdminNotificationListener(
                        users,
                        sender,
                        new InvitationProperties(
                                URI.create("https://example.test"), Duration.ofDays(7), null));

        listener.onDoctorAwaitingVerification(
                new DoctorAwaitingVerification(DOCTOR_ID, DOCTOR_NAME, SPECIALTY));

        assertThat(output.getAll())
                .contains("Doctor verification pending; 1 of 1 administrator(s) emailed")
                .doesNotContain(DOCTOR_ID.toString(), ADMIN_EMAIL, DOCTOR_NAME, SPECIALTY);
    }
}
