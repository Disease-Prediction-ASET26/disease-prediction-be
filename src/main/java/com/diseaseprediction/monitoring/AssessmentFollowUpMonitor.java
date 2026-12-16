package com.diseaseprediction.monitoring;

import com.diseaseprediction.domain.enums.AssessmentStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Checks the state and round count of a stored assessment's follow-up transition. */
public final class AssessmentFollowUpMonitor {

    private static final Logger log = LoggerFactory.getLogger(AssessmentFollowUpMonitor.class);

    private AssessmentFollowUpMonitor() {}

    /** Observe the persisted assessment's current state before applying an answer. */
    public static Transition before(AssessmentStatus status, int rounds, boolean completed) {
        if (status != AssessmentStatus.IN_PROGRESS) {
            log.warn("MOP assessment.followup violation: operation=RECORD_ANSWER from={}", status);
        }
        AssessmentStatus expected =
                completed ? AssessmentStatus.COMPLETED : AssessmentStatus.IN_PROGRESS;
        return new Transition(status, (long) rounds + 1, expected);
    }

    public record Transition(
            AssessmentStatus from, long expectedRounds, AssessmentStatus expected) {
        /** Observe the actual state once the answer has been applied. */
        public void afterReturning(AssessmentStatus actual, int actualRounds) {
            if (from != AssessmentStatus.IN_PROGRESS) {
                return;
            }
            if (actual == expected && actualRounds == expectedRounds) {
                log.debug(
                        "MOP assessment.followup validated: from={} to={} rounds={}",
                        from,
                        actual,
                        actualRounds);
            } else {
                log.warn(
                        "MOP assessment.followup violation: expected={} actual={} expectedRounds={} actualRounds={}",
                        expected,
                        actual,
                        expectedRounds,
                        actualRounds);
            }
        }
    }
}
