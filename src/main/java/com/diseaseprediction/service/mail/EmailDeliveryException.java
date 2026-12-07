package com.diseaseprediction.service.mail;

/** An email could not be handed to the mail server. The message never holds the recipient. */
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
