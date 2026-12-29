package com.diseaseprediction.service.assessment;

import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.Urgency;

final class AssessmentCompletionPolicy {
    private AssessmentCompletionPolicy() {}

    static boolean isEmergency(PredictionResult result) {
        return result != null && result.getHighestUrgency() == Urgency.EMERGENCY;
    }

    static boolean isFinal(PredictionResult result) {
        return result == null
                || !Boolean.TRUE.equals(result.getNeedsFollowUp())
                || isEmergency(result);
    }
}
