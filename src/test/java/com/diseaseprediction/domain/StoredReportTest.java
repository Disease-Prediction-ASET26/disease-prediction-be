package com.diseaseprediction.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.diseaseprediction.domain.enums.ReportStatus;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * The report state machine (MDD Iteration 12): DRAFT -&gt; SENT -&gt; OPENED -&gt; REVIEWED, with
 * the invariants that protect each transition.
 */
class StoredReportTest {

    private static final OffsetDateTime WHEN = OffsetDateTime.now(ZoneOffset.UTC);

    /** A fresh DRAFT report, created with its assessment. */
    private static StoredReport draftReport() {
        Patient patient = Mockito.mock(Patient.class);
        StoredAssessment assessment = new StoredAssessment(patient, "{}", "{}", 0, "{}", true);
        return assessment.getReport();
    }

    private static Doctor doctor() {
        return new Doctor("sub-1", "doc@example.com", "Dr Who", "Cardiology", "LIC-1");
    }

    @Test
    void aNewReportIsDraft() {
        assertEquals(ReportStatus.DRAFT, draftReport().getStatus());
    }

    @Test
    void sendingADraftRoutesItToTheDoctorAndMarksItSent() {
        StoredReport report = draftReport();
        Doctor doctor = doctor();

        report.sendTo(doctor, WHEN);

        assertEquals(ReportStatus.SENT, report.getStatus());
        assertSame(doctor, report.getDoctor());
        assertEquals(WHEN, report.getSentAt());
    }

    @Test
    void sendingAnAlreadySentReportIsRejected() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);

        assertThrows(IllegalStateException.class, () -> report.sendTo(doctor(), WHEN));
    }

    @Test
    void openingASentReportMovesItToOpened() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);

        report.open();

        assertEquals(ReportStatus.OPENED, report.getStatus());
    }

    @Test
    void openingADraftReportIsRejected() {
        assertThrows(IllegalStateException.class, () -> draftReport().open());
    }

    @Test
    void openingAnOpenedReportIsAHarmlessNoOp() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);
        report.open();

        report.open();

        assertEquals(ReportStatus.OPENED, report.getStatus());
    }

    @Test
    void reviewingRecordsTheNotesAndMovesToReviewed() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);
        report.open();

        report.review("  Likely viral; rest and fluids.  ", WHEN);

        assertEquals(ReportStatus.REVIEWED, report.getStatus());
        assertEquals("Likely viral; rest and fluids.", report.getClinicalNotes());
        assertEquals(WHEN, report.getReviewedAt());
    }

    @Test
    void reviewingASentReportIsAllowedWithoutOpeningFirst() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);

        report.review("Notes.", WHEN);

        assertEquals(ReportStatus.REVIEWED, report.getStatus());
    }

    @Test
    void reviewingADraftReportIsRejected() {
        assertThrows(IllegalStateException.class, () -> draftReport().review("Notes.", WHEN));
    }

    @Test
    void reviewingWithBlankNotesIsRejected() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);

        assertThrows(IllegalArgumentException.class, () -> report.review("   ", WHEN));
    }

    @Test
    void reReviewingUpdatesTheNotes() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);
        report.review("First.", WHEN);

        report.review("Second.", WHEN);

        assertEquals(ReportStatus.REVIEWED, report.getStatus());
        assertEquals("Second.", report.getClinicalNotes());
    }

    @Test
    void aDraftReportHasNoDoctorOrNotes() {
        StoredReport report = draftReport();

        assertNull(report.getDoctor());
        assertNull(report.getClinicalNotes());
        assertNull(report.getReviewedAt());
        assertEquals(List.of(), List.of());
    }

    // MDD Iteration 12c: the doctor was deactivated before reviewing.

    @Test
    void anOpenedReportIsHandedOverAndSentAgain() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);
        report.open();
        Doctor other = new Doctor("sub-2", "other@example.com", "Dr Two", "Cardiology", "LIC-2");

        report.handOverTo(other, WHEN.plusHours(1));

        assertSame(other, report.getDoctor());
        assertEquals(ReportStatus.SENT, report.getStatus());
        assertEquals(WHEN.plusHours(1), report.getSentAt());
    }

    @Test
    void aSentReportCanReturnToDraft() {
        StoredReport report = draftReport();
        report.sendTo(doctor(), WHEN);

        report.returnToDraft();

        assertEquals(ReportStatus.DRAFT, report.getStatus());
        assertNull(report.getDoctor());
        assertNull(report.getSentAt());
    }

    @Test
    void draftAndReviewedReportsDoNotChangeDoctor() {
        StoredReport draft = draftReport();
        assertThrows(IllegalStateException.class, draft::returnToDraft);
        assertThrows(IllegalStateException.class, () -> draft.handOverTo(doctor(), WHEN));

        StoredReport reviewed = draftReport();
        reviewed.sendTo(doctor(), WHEN);
        reviewed.review("Notes", WHEN);
        assertThrows(IllegalStateException.class, reviewed::returnToDraft);
        assertThrows(IllegalStateException.class, () -> reviewed.handOverTo(doctor(), WHEN));
    }
}
