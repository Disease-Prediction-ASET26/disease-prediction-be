package com.diseaseprediction.service.invitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;

class EmailAddressValidatorTest {

    @Test
    void acceptsOneBareMailboxAndTrimsOuterWhitespace() {
        assertThat(EmailAddressValidator.requireBareMailbox("  mara@example.com  "))
                .isEqualTo("mara@example.com");
    }

    @Test
    void rejectsDisplayNamesListsAndGroups() {
        assertInvalid("Mara <mara@example.com>");
        assertInvalid("mara@example.com, ana@example.com");
        assertInvalid("admins: mara@example.com;");
    }

    @Test
    void bootstrapConfigurationRejectsDisplayNames() {
        assertThatThrownBy(
                        () ->
                                new InvitationProperties(
                                        URI.create("https://app.example.com"),
                                        Duration.ofDays(7),
                                        "Mara <mara@example.com>"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bare email address");
    }

    private static void assertInvalid(String email) {
        assertThatThrownBy(() -> EmailAddressValidator.requireBareMailbox(email))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
