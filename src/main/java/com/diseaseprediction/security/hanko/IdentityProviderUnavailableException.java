package com.diseaseprediction.security.hanko;

/**
 * Hanko could not confirm a session. Do not log the message or cause; use a fixed category and safe
 * exception type.
 */
public class IdentityProviderUnavailableException extends RuntimeException {

    public IdentityProviderUnavailableException(String message) {
        super(message);
    }

    public IdentityProviderUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
