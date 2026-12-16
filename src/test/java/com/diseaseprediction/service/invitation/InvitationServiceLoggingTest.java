package com.diseaseprediction.service.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.diseaseprediction.domain.UserInvitation;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.repository.DoctorRepository;
import com.diseaseprediction.repository.UserInvitationRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.CurrentUserService;
import com.diseaseprediction.service.admin.CurrentAdministrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ExtendWith(OutputCaptureExtension.class)
class InvitationServiceLoggingTest {
    private static final UUID INVITATION_ID =
            UUID.fromString("e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
    private static final String EMAIL = "private-canary@example.test";

    @Test
    void bootstrapInvitationLogDoesNotExposeItsEntityIdOrAddress(CapturedOutput output) {
        UserInvitationRepository invitations = mock(UserInvitationRepository.class);
        when(invitations.findPendingBootstrapInvitations()).thenReturn(List.of());
        when(invitations.findPendingByEmail(EMAIL)).thenReturn(Optional.empty());
        when(invitations.saveAndFlush(any(UserInvitation.class)))
                .thenAnswer(
                        invocation -> {
                            UserInvitation saved = invocation.getArgument(0);
                            ReflectionTestUtils.setField(saved, "id", INVITATION_ID);
                            return saved;
                        });

        UserRepository users = mock(UserRepository.class);
        when(users.existsByRoleAndStatus(UserRole.ADMIN, AccountStatus.ACTIVE)).thenReturn(false);
        when(users.existsByEmailIgnoreCase(EMAIL)).thenReturn(false);

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(
                        eq("SELECT true FROM pg_advisory_xact_lock(?)"),
                        eq(Boolean.class),
                        anyLong()))
                .thenReturn(true);

        InvitationService service =
                new InvitationService(
                        invitations,
                        users,
                        mock(DoctorRepository.class),
                        mock(CurrentUserService.class),
                        mock(org.springframework.context.ApplicationEventPublisher.class),
                        new InvitationProperties(
                                URI.create("https://example.test"), Duration.ofDays(7), EMAIL),
                        jdbc,
                        mock(CurrentAdministrator.class));

        assertThatCode(() -> service.issueBootstrapInvitation(EMAIL)).doesNotThrowAnyException();

        assertThat(output.getAll())
                .contains("Bootstrap invitation issued for the first administrator")
                .doesNotContain(INVITATION_ID.toString(), EMAIL);
    }
}
