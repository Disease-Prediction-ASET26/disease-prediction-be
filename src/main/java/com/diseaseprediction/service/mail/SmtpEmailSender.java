package com.diseaseprediction.service.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

/**
 * {@link EmailSender} over SMTP with Spring's {@link JavaMailSender} (MDD Iteration 12c). Sends
 * plain-text UTF-8 mail. Neither the recipient nor the body is logged: the body may hold an
 * invitation link.
 */
@Service
@EnableConfigurationProperties(MailProperties.class)
public class SmtpEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpEmailSender.class);

    private final JavaMailSender mailSender;
    private final MailProperties properties;

    public SmtpEmailSender(JavaMailSender mailSender, MailProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    @Override
    public void send(EmailMessage message) {
        InternetAddress recipient = recipient(message.to());
        MimeMessage mime = mailSender.createMimeMessage();
        try {
            MimeMessageHelper helper =
                    new MimeMessageHelper(mime, false, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.fromAddress(), properties.fromName());
            helper.setTo(recipient);
            helper.setSubject(message.subject());
            helper.setText(message.text(), false);
        } catch (MessagingException | UnsupportedEncodingException invalid) {
            throw new EmailDeliveryException("The email could not be built.", invalid);
        }
        try {
            mailSender.send(mime);
        } catch (MailException failure) {
            log.warn(
                    "Could not send email '{}': {}",
                    message.subject(),
                    failure.getClass().getSimpleName());
            throw new EmailDeliveryException("The mail server did not accept the email.", failure);
        }
    }

    private static InternetAddress recipient(String address) {
        try {
            return new InternetAddress(address, true);
        } catch (AddressException invalid) {
            throw new IllegalArgumentException("The recipient is not a valid email address.");
        }
    }
}
