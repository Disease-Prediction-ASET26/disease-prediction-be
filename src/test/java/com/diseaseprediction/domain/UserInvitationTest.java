package com.diseaseprediction.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diseaseprediction.domain.enums.InvitationStatus;
import com.diseaseprediction.domain.enums.UserRole;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** MDD Iteration 12c, {@code invitation_states.mmd}: the invitation state machine. */
class UserInvitationTest {

    private static final OffsetDateTime NOW =
            OffsetDateTime.of(2026, 12, 1, 9, 0, 0, 0, ZoneOffset.UTC);
    private static final Duration WEEK = Duration.ofDays(7);

    @Test
    void aTokenIsReturnedOnceAndOnlyItsHashIsKept() {
        UserInvitation invitation = doctor();

        String token = invitation.issueToken(NOW, WEEK);

        assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]+");
        assertThat(InvitationToken.hash(token)).hasSize(64).isNotEqualTo(token);
        assertThat(invitation.getExpiresAt()).isEqualTo(NOW.plusDays(7));
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.PENDING);
    }

    @Test
    void itExpiresAtTheEndOfItsValidity() {
        UserInvitation invitation = doctor();
        invitation.issueToken(NOW, WEEK);

        assertThat(invitation.isUsable(NOW.plusDays(7).minusSeconds(1))).isTrue();
        assertThat(invitation.isExpired(NOW.plusDays(7))).isTrue();
        assertThat(invitation.isUsable(NOW.plusDays(7))).isFalse();
        assertThatThrownBy(() -> invitation.accept(UUID.randomUUID(), NOW.plusDays(8)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void resendingGivesANewTokenAndExpiry() {
        UserInvitation invitation = doctor();
        String first = invitation.issueToken(NOW, WEEK);

        String second = invitation.issueToken(NOW.plusDays(10), WEEK);

        assertThat(second).isNotEqualTo(first);
        assertThat(invitation.getExpiresAt()).isEqualTo(NOW.plusDays(17));
        assertThat(invitation.isUsable(NOW.plusDays(10))).isTrue();
    }

    @Test
    void acceptedAndRevokedInvitationsAreFinal() {
        UserInvitation accepted = doctor();
        accepted.issueToken(NOW, WEEK);
        accepted.accept(UUID.randomUUID(), NOW);
        assertThat(accepted.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
        assertThat(accepted.getAcceptedAt()).isEqualTo(NOW);
        assertThatThrownBy(accepted::revoke).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> accepted.issueToken(NOW, WEEK))
                .isInstanceOf(IllegalStateException.class);

        UserInvitation revoked = doctor();
        revoked.issueToken(NOW, WEEK);
        revoked.revoke();
        assertThat(revoked.isUsable(NOW)).isFalse();
        assertThatThrownBy(() -> revoked.accept(UUID.randomUUID(), NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theEmailMatchIgnoresCaseAndSpaces() {
        UserInvitation invitation = doctor();

        assertThat(invitation.matchesEmail(" DR.Ion@Example.com ")).isTrue();
        assertThat(invitation.matchesEmail("other@example.com")).isFalse();
        assertThat(invitation.matchesEmail(null)).isFalse();
    }

    @Test
    void theRoleAndSpecialtyMustFit() {
        assertThatThrownBy(
                        () ->
                                new UserInvitation(
                                        "a@example.com", "A", UserRole.PATIENT, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new UserInvitation(
                                        "a@example.com", "A", UserRole.DOCTOR, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new UserInvitation(
                                        "a@example.com",
                                        "A",
                                        UserRole.ADMIN,
                                        "Cardiology",
                                        null,
                                        NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static UserInvitation doctor() {
        return new UserInvitation(
                "dr.ion@example.com",
                "Dr Ion",
                UserRole.DOCTOR,
                "Cardiology",
                UUID.randomUUID(),
                NOW);
    }
}
