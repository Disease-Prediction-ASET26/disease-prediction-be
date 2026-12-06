package com.diseaseprediction.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diseaseprediction.domain.enums.AccountStatus;

import org.junit.jupiter.api.Test;

/** MDD Iteration 12c: the account status state machine on {@link User}. */
class UserAccountStatusTest {

    private final Administrator admin = new Administrator("admin-1", "admin@example.com", "Admin");

    @Test
    void aNewAccountIsActiveWithNoHistory() {
        Patient patient = patient();

        assertThat(patient.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(patient.isActive()).isTrue();
        assertThat(patient.getStatusEvents()).isEmpty();
    }

    @Test
    void deactivateThenReactivateKeepsBothEntriesInOrder() {
        Patient patient = patient();

        AccountStatusEvent deactivated = patient.deactivate("  Abusive messages  ", admin);
        assertThat(patient.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        assertThat(patient.isActive()).isFalse();
        assertThat(deactivated.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        assertThat(deactivated.getReason()).isEqualTo("Abusive messages");

        AccountStatusEvent reactivated = patient.reactivate(admin);
        assertThat(patient.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(reactivated.getReason()).isNull();

        assertThat(patient.getStatusEvents()).containsExactly(deactivated, reactivated);
        assertThat(reactivated.getChangedAt()).isAfter(deactivated.getChangedAt());
    }

    @Test
    void aReasonIsRequired() {
        Patient patient = patient();

        assertThatThrownBy(() -> patient.deactivate("   ", admin))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> patient.deactivate(null, admin))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(patient.isActive()).isTrue();
        assertThat(patient.getStatusEvents()).isEmpty();
    }

    @Test
    void aTooLongReasonIsRejected() {
        Patient patient = patient();
        String reason = "x".repeat(User.MAX_REASON_LENGTH + 1);

        assertThatThrownBy(() -> patient.deactivate(reason, admin))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(patient.deactivate("x".repeat(User.MAX_REASON_LENGTH), admin)).isNotNull();
    }

    @Test
    void anAdministratorCannotDeactivateThemselves() {
        assertThatThrownBy(() -> admin.deactivate("Leaving", admin))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(admin.isActive()).isTrue();
    }

    @Test
    void anAdministratorCanDeactivateAnotherAdministrator() {
        Administrator other = new Administrator("admin-2", "other@example.com", "Other");

        other.deactivate("Left the team", admin);

        assertThat(other.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
    }

    @Test
    void transitionsToTheCurrentStatusAreRejected() {
        Patient patient = patient();

        assertThatThrownBy(() -> patient.reactivate(admin))
                .isInstanceOf(IllegalStateException.class);
        patient.deactivate("Spam", admin);
        assertThatThrownBy(() -> patient.deactivate("Spam again", admin))
                .isInstanceOf(IllegalStateException.class);
        assertThat(patient.getStatusEvents()).hasSize(1);
    }

    private static Patient patient() {
        return new Patient("patient-1", "ana@example.com", "Ana Pop", null);
    }
}
