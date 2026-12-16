package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.exception.ApiProblemException;
import com.diseaseprediction.exception.InvalidAssessmentRequestException;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class TelemetryFailureClassifierTest {

    @Test
    void treatsRecognizedClientErrorsAsExpectedOutcomes() {
        assertFalse(
                TelemetryFailureClassifier.isOperationalFailure(
                        ApiProblemException.profileNotFound()));
        assertFalse(
                TelemetryFailureClassifier.isOperationalFailure(
                        new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY)));
        assertFalse(
                TelemetryFailureClassifier.isOperationalFailure(
                        new InvalidAssessmentRequestException("invalid request")));
    }

    @Test
    void keepsServerAndUnclassifiedExceptionsAsOperationalFailures() {
        assertTrue(
                TelemetryFailureClassifier.isOperationalFailure(
                        new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)));
        assertTrue(
                TelemetryFailureClassifier.isOperationalFailure(
                        new ApiProblemException(
                                HttpStatus.INTERNAL_SERVER_ERROR,
                                "internal-error",
                                "Request failed.")));
        assertTrue(
                TelemetryFailureClassifier.isOperationalFailure(
                        new IllegalStateException("unexpected failure")));
    }
}
