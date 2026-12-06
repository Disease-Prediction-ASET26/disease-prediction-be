package com.diseaseprediction.service.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** MDD Iteration 12c: email input checks, and nothing secret in log output. */
class EmailMessageTest {

    @Test
    void blankFieldsAreRejected() {
        assertThatThrownBy(() -> new EmailMessage(" ", "S", "T"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmailMessage("a@example.com", " ", "T"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmailMessage("a@example.com", "S", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSubjectWithALineBreakIsRejected() {
        assertThatThrownBy(() -> new EmailMessage("a@example.com", "Hi\r\nBcc: x@evil.test", "T"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringLeavesOutTheRecipientAndTheBody() {
        EmailMessage message =
                new EmailMessage("ana@example.com", "Invitation", "Open /invite/secret-token");

        assertThat(message.toString())
                .contains("Invitation")
                .doesNotContain("ana@example.com")
                .doesNotContain("secret-token");
    }

    @Test
    void theSenderAddressMustBeValid() {
        assertThatThrownBy(() -> new MailProperties(null, "Pocket Doc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MailProperties("not an address", "Pocket Doc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new MailProperties("noreply@pocket-doc.app", "Pocket Doc").fromAddress())
                .isEqualTo("noreply@pocket-doc.app");
    }
}
