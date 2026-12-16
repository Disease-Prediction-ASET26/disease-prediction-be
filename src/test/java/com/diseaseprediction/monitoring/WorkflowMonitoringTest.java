package com.diseaseprediction.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.Patient;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AssessmentStatus;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.monitoring.ReportLifecycleMonitor.Operation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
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
                .doesNotContain("MOP report.lifecycle validated")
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
                        "MOP assessment.followup violation: operation=RECORD_ANSWER from=COMPLETED")
                .doesNotContain("Private follow-up state", "MOP assessment.followup validated");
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

    @Test
    void validatedTransitionsUseDebugAndInvariantViolationsStayWarn() {
        Logger reportLogger = (Logger) LoggerFactory.getLogger(ReportLifecycleMonitor.class);
        Logger followUpLogger = (Logger) LoggerFactory.getLogger(AssessmentFollowUpMonitor.class);
        Level previousReportLevel = reportLogger.getLevel();
        Level previousFollowUpLevel = followUpLogger.getLevel();
        ListAppender<ILoggingEvent> reportEvents = new ListAppender<>();
        ListAppender<ILoggingEvent> followUpEvents = new ListAppender<>();
        reportEvents.start();
        followUpEvents.start();
        reportLogger.setLevel(Level.DEBUG);
        followUpLogger.setLevel(Level.DEBUG);
        reportLogger.addAppender(reportEvents);
        followUpLogger.addAppender(followUpEvents);

        try {
            ReportLifecycleMonitor.before(Operation.SEND, ReportStatus.DRAFT)
                    .afterReturning(ReportStatus.SENT);
            ReportLifecycleMonitor.before(Operation.OPEN, ReportStatus.DRAFT);
            AssessmentFollowUpMonitor.before(AssessmentStatus.IN_PROGRESS, 0, false)
                    .afterReturning(AssessmentStatus.IN_PROGRESS, 1);
            AssessmentFollowUpMonitor.before(AssessmentStatus.COMPLETED, 1, false);

            assertThat(reportEvents.list)
                    .extracting(ILoggingEvent::getLevel)
                    .containsExactly(Level.DEBUG, Level.WARN);
            assertThat(followUpEvents.list)
                    .extracting(ILoggingEvent::getLevel)
                    .containsExactly(Level.DEBUG, Level.WARN);
        } finally {
            reportLogger.detachAppender(reportEvents);
            followUpLogger.detachAppender(followUpEvents);
            reportEvents.stop();
            followUpEvents.stop();
            reportLogger.setLevel(previousReportLevel);
            followUpLogger.setLevel(previousFollowUpLevel);
        }
    }

    private static StoredAssessment assessment(int rounds, boolean completed) {
        return new StoredAssessment(mock(Patient.class), "{}", "{}", rounds, "{}", completed);
    }
}
