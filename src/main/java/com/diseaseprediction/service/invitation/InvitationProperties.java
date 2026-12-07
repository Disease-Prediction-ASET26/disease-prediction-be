package com.diseaseprediction.service.invitation;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

/**
 * Invitation settings (MDD Iteration 12c).
 *
 * @param appUrl the web app's address; the email links to {@code <appUrl>/invite/<token>}
 * @param validity how long an invitation link works
 * @param bootstrapAdminEmail while no active administrator exists, startup invites this address as
 *     the first one; empty to turn it off
 */
@ConfigurationProperties("app.invitations")
public record InvitationProperties(
        URI appUrl, @DefaultValue("7d") Duration validity, String bootstrapAdminEmail) {

    public InvitationProperties {
        if (appUrl == null
                || appUrl.getHost() == null
                || !("https".equals(appUrl.getScheme()) || "http".equals(appUrl.getScheme()))) {
            throw new IllegalArgumentException(
                    "app.invitations.app-url (APP_PUBLIC_URL) must be an http(s) URL");
        }
        if (validity.isNegative() || validity.isZero()) {
            throw new IllegalArgumentException(
                    "app.invitations.validity (INVITATION_VALIDITY) must be positive");
        }
        bootstrapAdminEmail =
                bootstrapAdminEmail == null || bootstrapAdminEmail.isBlank()
                        ? null
                        : bootstrapAdminEmail.strip();
        if (bootstrapAdminEmail != null) {
            try {
                new InternetAddress(bootstrapAdminEmail, true);
            } catch (AddressException invalid) {
                throw new IllegalArgumentException(
                        "app.invitations.bootstrap-admin-email (ADMIN_BOOTSTRAP_EMAIL) is not a"
                                + " valid address");
            }
        }
    }

    /** The link for one token, without a trailing slash problem. */
    public String linkFor(String token) {
        return pageUrl("invite/" + token);
    }

    /** A page of the web app, e.g. {@code admin/doctors}. */
    public String pageUrl(String path) {
        String base = appUrl.toString();
        return (base.endsWith("/") ? base : base + "/") + path;
    }
}
