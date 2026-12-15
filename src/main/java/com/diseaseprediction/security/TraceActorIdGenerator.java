package com.diseaseprediction.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Makes stable, keyed trace actor IDs without exposing the identity provider subject. */
@Component
final class TraceActorIdGenerator {
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final byte[] KEY_DERIVATION_DOMAIN =
            "com.diseaseprediction/observability/enduser.pseudo.id/v1"
                    .getBytes(StandardCharsets.US_ASCII);
    private static final Pattern CANONICAL_UUID =
            Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final int MASTER_KEY_BYTES = 32;
    private static final int PSEUDONYM_BYTES = 16;

    private final SecretKeySpec macKey;

    TraceActorIdGenerator(@Value("${app.encryption.key:}") String base64Key) {
        byte[] masterKey = decodeMasterKey(base64Key);
        try {
            Mac derivation = Mac.getInstance(HMAC_ALGORITHM);
            derivation.init(new SecretKeySpec(masterKey, HMAC_ALGORITHM));
            byte[] derivedKey = derivation.doFinal(KEY_DERIVATION_DOMAIN);
            this.macKey = new SecretKeySpec(derivedKey, HMAC_ALGORITHM);
            Arrays.fill(derivedKey, (byte) 0);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Could not initialize trace actor pseudonymization.");
        } finally {
            Arrays.fill(masterKey, (byte) 0);
        }
    }

    Optional<String> forSubject(String subject) {
        if (subject == null || !CANONICAL_UUID.matcher(subject).matches()) {
            return Optional.empty();
        }

        UUID userId;
        try {
            userId = UUID.fromString(subject);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }

        byte[] subjectBytes =
                ByteBuffer.allocate(Long.BYTES * 2)
                        .putLong(userId.getMostSignificantBits())
                        .putLong(userId.getLeastSignificantBits())
                        .array();
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(macKey);
            byte[] digest = mac.doFinal(subjectBytes);
            try {
                return Optional.of("usr_" + HexFormat.of().formatHex(digest, 0, PSEUDONYM_BYTES));
            } finally {
                Arrays.fill(digest, (byte) 0);
            }
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Could not create trace actor pseudonym.");
        } finally {
            Arrays.fill(subjectBytes, (byte) 0);
        }
    }

    private static byte[] decodeMasterKey(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(
                    "app.encryption.key is not set. Set DATA_ENCRYPTION_KEY in .env");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException(
                    "app.encryption.key must be a Base64-encoded 32-byte key");
        }
        if (key.length != MASTER_KEY_BYTES) {
            Arrays.fill(key, (byte) 0);
            throw new IllegalStateException(
                    "app.encryption.key must be a Base64-encoded 32-byte key");
        }
        return key;
    }
}
