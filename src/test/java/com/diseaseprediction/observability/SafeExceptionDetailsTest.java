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
}
