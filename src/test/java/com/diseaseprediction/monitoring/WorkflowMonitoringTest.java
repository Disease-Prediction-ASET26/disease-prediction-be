package com.diseaseprediction.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;

import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.Patient;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AssessmentStatus;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.monitoring.ReportLifecycleMonitor.Operation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@ExtendWith(OutputCaptureExtension.class)
class WorkflowMonitoringTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC);

    @Test
    void reportMonitorObservesNormalWorkflowAndHandoff(CapturedOutput output) {
        StoredReport report = assessment(0, true).getReport();
        Doctor doctor = mock(Doctor.class);
        report.sendTo(doctor, NOW);
        report.open();
        report.handOverTo(mock(Doctor.class), NOW);
        report.returnToDraft();
        report.sendTo(doctor, NOW);
        report.review("Private notes", NOW);
        report.open();

        assertThat(output.getAll())
                .contains(
                        "MOP report.lifecycle validated: operation=SEND from=DRAFT to=SENT",
                        "MOP report.lifecycle validated: operation=OPEN from=SENT to=OPENED",
                        "MOP report.lifecycle validated: operation=HAND_OVER from=OPENED to=SENT",
                        "MOP report.lifecycle validated: operation=RETURN_TO_DRAFT from=SENT to=DRAFT",
                        "MOP report.lifecycle validated: operation=REVIEW from=SENT to=REVIEWED",
                        "MOP report.lifecycle validated: operation=OPEN from=REVIEWED to=REVIEWED")
                .doesNotContain("violation", "Private notes");
    }

    @Test
    void reportMonitorDistinguishesAForbiddenTransitionFromAnInputError(CapturedOutput output) {
        StoredReport report = assessment(0, true).getReport();
        assertThatIllegalStateException().isThrownBy(() -> report.review("Private notes", NOW));
        report.sendTo(mock(Doctor.class), NOW);
        assertThatIllegalArgumentException().isThrownBy(() -> report.review("  ", NOW));

        assertThat(output.getAll())
                .contains("MOP report.lifecycle violation: operation=REVIEW from=DRAFT")
                .doesNotContain("operation=REVIEW from=SENT", "Private notes");
    }

    @Test
    void reportMonitorDetectsAnIncorrectResultFromAnAllowedOperation(CapturedOutput output) {
        ReportLifecycleMonitor.before(Operation.SEND, ReportStatus.DRAFT)
                .afterReturning(ReportStatus.OPENED);

        assertThat(output.getAll())
                .contains("operation=SEND from=DRAFT expected=SENT actual=OPENED")
                .doesNotContain("validated");
    }

    @Test
    void followUpMonitorUsesEachAssessmentsExistingState(CapturedOutput output) {
        StoredAssessment first = assessment(3, false);
        StoredAssessment second = assessment(0, false);
        first.recordFollowUp("Private follow-up state", "{}", true);
        assertThatIllegalStateException().isThrownBy(() -> first.recordFollowUp("{}", "{}", false));
        second.recordFollowUp("{}", "{}", false);

        assertThat(output.getAll())
                .contains(
                        "MOP assessment.followup validated: from=IN_PROGRESS to=COMPLETED rounds=4",
                        "MOP assessment.followup violation: operation=RECORD_ANSWER from=COMPLETED",
                        "MOP assessment.followup validated: from=IN_PROGRESS to=IN_PROGRESS rounds=1")
                .doesNotContain("Private follow-up state");
    }

    @Test
    void followUpMonitorDetectsAnIncorrectRoundOrFinalState(CapturedOutput output) {
        AssessmentFollowUpMonitor.before(AssessmentStatus.IN_PROGRESS, 3, true)
                .afterReturning(AssessmentStatus.COMPLETED, 5);
        AssessmentFollowUpMonitor.before(AssessmentStatus.IN_PROGRESS, 3, true)
                .afterReturning(AssessmentStatus.IN_PROGRESS, 4);

        assertThat(output.getAll())
                .contains(
                        "expected=COMPLETED actual=COMPLETED expectedRounds=4 actualRounds=5",
                        "expected=COMPLETED actual=IN_PROGRESS expectedRounds=4 actualRounds=4")
                .doesNotContain("validated");
    }

    private static StoredAssessment assessment(int rounds, boolean completed) {
        return new StoredAssessment(mock(Patient.class), "{}", "{}", rounds, "{}", completed);
    }
}
