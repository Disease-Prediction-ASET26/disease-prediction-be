package com.diseaseprediction.observability;

import com.diseaseprediction.exception.ApiProblemException;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Classifies expected client outcomes separately from operational telemetry failures. */
public final class TelemetryFailureClassifier {

    private TelemetryFailureClassifier() {}

    /** A recognized HTTP 4xx outcome is not a failed backend stage. */
    public static boolean isOperationalFailure(Throwable failure) {
        if (failure instanceof ApiProblemException problem) {
            return !problem.getStatus().is4xxClientError();
        }
        if (failure instanceof ErrorResponse response) {
            return !response.getStatusCode().is4xxClientError();
        }

        ResponseStatus responseStatus =
                AnnotatedElementUtils.findMergedAnnotation(
                        failure.getClass(), ResponseStatus.class);
        return responseStatus == null || !responseStatus.code().is4xxClientError();
    }
}
