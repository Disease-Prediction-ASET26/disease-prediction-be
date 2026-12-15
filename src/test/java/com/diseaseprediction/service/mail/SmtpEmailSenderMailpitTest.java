package com.diseaseprediction.service.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/**
 * MDD Iteration 12c: {@link SmtpEmailSender} against a real Mailpit (the same image as
 * compose.yaml). The test reads the delivered message back through Mailpit's HTTP API.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class SmtpEmailSenderMailpitTest {

    private static final int SMTP_PORT = 1025;
    private static final int API_PORT = 8025;

    @Container
    private static final GenericContainer<?> MAILPIT =
            new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.27"))
                    .withExposedPorts(SMTP_PORT, API_PORT)
                    .waitingFor(Wait.forHttp("/livez").forPort(API_PORT));

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void emptyTheMailbox() throws Exception {
        http.send(
                HttpRequest.newBuilder(api("/api/v1/messages")).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());
    }

    @Test
    void aMessageIsDeliveredWithSenderSubjectAndUtf8Body() throws Exception {
        SmtpEmailSender sender =
                new SmtpEmailSender(
                        mailSender(MAILPIT.getMappedPort(SMTP_PORT)),
                        new MailProperties("noreply@pocket-doc.local", "Pocket Doc"));

        sender.send(
                new EmailMessage(
                        "dr.ionescu@example.com",
                        "You are invited to Pocket Doc",
                        "Bună ziua,\nOpen http://localhost:5173/invite/abc to accept."));

        JsonNode list = getJson("/api/v1/messages");
        assertThat(list.get("total").asInt()).isEqualTo(1);
        JsonNode summary = list.get("messages").get(0);
        assertThat(summary.get("Subject").asString()).isEqualTo("You are invited to Pocket Doc");
        assertThat(summary.get("From").get("Address").asString())
                .isEqualTo("noreply@pocket-doc.local");
        assertThat(summary.get("From").get("Name").asString()).isEqualTo("Pocket Doc");
        assertThat(summary.get("To").get(0).get("Address").asString())
                .isEqualTo("dr.ionescu@example.com");

        JsonNode message = getJson("/api/v1/message/" + summary.get("ID").asString());
        assertThat(message.get("Text").asString())
                .contains("Bună ziua,")
                .contains("http://localhost:5173/invite/abc");
    }

    @Test
    void anUnreachableServerIsReportedWithoutLoggingMessageContent(CapturedOutput output) {
        SmtpEmailSender sender =
                new SmtpEmailSender(
                        mailSender(closedPort()),
                        new MailProperties("noreply@pocket-doc.local", "Pocket Doc"));

        assertThatThrownBy(
                        () ->
                                sender.send(
                                        new EmailMessage(
                                                "recipient-canary@example.test",
                                                "subject-canary",
                                                "body-canary invitation-token-canary")))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageNotContaining("recipient-canary")
                .hasMessageNotContaining("invitation-token-canary");

        assertThat(output)
                .contains("Email delivery failed type=MailSendException")
                .doesNotContain("recipient-canary")
                .doesNotContain("subject-canary")
                .doesNotContain("body-canary")
                .doesNotContain("invitation-token-canary");
    }

    @Test
    void anInvalidRecipientIsRejectedBeforeSending() {
        SmtpEmailSender sender =
                new SmtpEmailSender(
                        mailSender(MAILPIT.getMappedPort(SMTP_PORT)),
                        new MailProperties("noreply@pocket-doc.local", "Pocket Doc"));

        assertThatThrownBy(() -> sender.send(new EmailMessage("not an address", "S", "Body")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static JavaMailSenderImpl mailSender(int port) {
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(MAILPIT.getHost());
        mailSender.setPort(port);
        mailSender.getJavaMailProperties().put("mail.smtp.connectiontimeout", "2000");
        mailSender.getJavaMailProperties().put("mail.smtp.timeout", "2000");
        return mailSender;
    }

    private static int closedPort() {
        try (var socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode getJson(String path) throws Exception {
        HttpResponse<String> response =
                http.send(
                        HttpRequest.newBuilder(api(path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private static URI api(String path) {
        return URI.create(
                "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(API_PORT) + path);
    }
}
