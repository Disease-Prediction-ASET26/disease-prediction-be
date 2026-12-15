package com.diseaseprediction.service.mail;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Sender of the app's email (MDD Iteration 12c). The SMTP connection itself is Spring's {@code
 * spring.mail.*} properties.
 *
 * @param fromAddress the From address; in the cluster it must be an approved OCI Email Delivery
 *     sender
 * @param fromName the display name next to the address
 */
@ConfigurationProperties("app.mail")
public record MailProperties(String fromAddress, @DefaultValue("Pocket Doc") String fromName) {

    public MailProperties {
        if (fromAddress == null || fromAddress.isBlank()) {
            throw new IllegalArgumentException(
                    "app.mail.from-address (MAIL_FROM_ADDRESS) is required");
        }
        try {
            new InternetAddress(fromAddress, true);
        } catch (AddressException invalid) {
            throw new IllegalArgumentException(
                    "app.mail.from-address (MAIL_FROM_ADDRESS) is not a valid address");
        }
    }
}
