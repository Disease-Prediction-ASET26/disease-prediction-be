package com.diseaseprediction.service.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.Urgency;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

class AssessmentCompletionPolicyTest {
    static Stream<Arguments> results() {
        return Stream.of(
                Arguments.of(null, false, true),
                Arguments.of(
                        new PredictionResult()
                                .highestUrgency(Urgency.EMERGENCY)
                                .needsFollowUp(true),
                        true,
                        true),
                Arguments.of(
                        new PredictionResult().highestUrgency(Urgency.URGENT).needsFollowUp(true),
                        false,
                        false),
                Arguments.of(new PredictionResult().needsFollowUp(false), false, true),
                Arguments.of(new PredictionResult().needsFollowUp(null), false, true));
    }

    @ParameterizedTest
    @MethodSource("results")
    void determinesEmergencyAndCompletion(
            PredictionResult result, boolean emergency, boolean completed) {
        assertEquals(emergency, AssessmentCompletionPolicy.isEmergency(result));
        assertEquals(completed, AssessmentCompletionPolicy.isFinal(result));
    }
}
