package com.diseaseprediction.service.invitation;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/** Validates the single bare mailbox format used to match invitations to verified identities. */
final class EmailAddressValidator {

    static final int MAX_LENGTH = 320;

    private EmailAddressValidator() {}

    static String requireBareMailbox(String email) {
        String value = email == null ? "" : email.strip();
        if (value.isEmpty() || value.length() > MAX_LENGTH) {
            throw invalidAddress();
        }
        try {
            InternetAddress[] addresses = InternetAddress.parse(value, true);
            if (addresses.length != 1) {
                throw invalidAddress();
            }
            InternetAddress address = addresses[0];
            address.validate();
            if (address.isGroup()
                    || address.getPersonal() != null
                    || !value.equals(address.getAddress())) {
                throw invalidAddress();
            }
            return value;
        } catch (AddressException invalid) {
            throw invalidAddress();
        }
    }

    private static IllegalArgumentException invalidAddress() {
        return new IllegalArgumentException("A single bare email address is required.");
    }
}
