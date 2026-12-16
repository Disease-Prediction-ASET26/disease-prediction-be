package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SafeExceptionDetailsTest {
    @Test
    void unusualThrowablesCannotBreakTheFailurePath() {
        RuntimeException failure =
                new RuntimeException("private-canary") {
                    @Override
                    public StackTraceElement[] getStackTrace() {
                        throw new IllegalStateException("another-private-canary");
                    }
                };
        assertThat(SafeExceptionDetails.type(failure)).startsWith("com.diseaseprediction.");
        assertThat(SafeExceptionDetails.location(failure)).isEqualTo("unknown");
        assertThat(SafeExceptionDetails.type(null)).isEqualTo("unknown");
        assertThat(SafeExceptionDetails.location(null)).isEqualTo("unknown");
    }

    @Test
    void findsApplicationLocationAcrossCauseChain() {
        RuntimeException nativeFailure = new RuntimeException("private-native-message");
        nativeFailure.setStackTrace(
                new StackTraceElement[] {
                    new StackTraceElement("org.example.Database", "execute", "Database.java", 9)
                });
        RuntimeException wrappedFailure =
                new RuntimeException("private-wrapper-message", nativeFailure);
        wrappedFailure.setStackTrace(
                new StackTraceElement[] {
                    new StackTraceElement(
                            "org.springframework.jdbc.Template", "query", "Template.java", 27)
                });
        RuntimeException applicationFailure =
                new RuntimeException("private-application-message", wrappedFailure);
        applicationFailure.setStackTrace(
                new StackTraceElement[] {
                    new StackTraceElement(
                            "com.diseaseprediction.service.AssessmentService",
                            "load",
                            "AssessmentService.java",
                            42)
                });

        assertThat(SafeExceptionDetails.location(applicationFailure))
                .isEqualTo("com.diseaseprediction.service.AssessmentService:42");
    }

    @Test
    void stopsAfterTheBoundedCauseDepth() {
        Throwable failure = new RuntimeException("private-deep-message");
        failure.setStackTrace(
                new StackTraceElement[] {
                    new StackTraceElement(
                            "com.diseaseprediction.service.AssessmentService",
                            "load",
                            "AssessmentService.java",
                            42)
                });
        for (int depth = 0; depth < 8; depth++) {
            RuntimeException wrapper = new RuntimeException("private-wrapper", failure);
            wrapper.setStackTrace(new StackTraceElement[0]);
            failure = wrapper;
        }

        assertThat(SafeExceptionDetails.location(failure)).isEqualTo("unknown");
    }
}
