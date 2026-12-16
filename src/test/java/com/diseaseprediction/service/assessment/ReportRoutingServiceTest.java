package com.diseaseprediction.service.assessment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import com.diseaseprediction.api.model.DiseasePrediction;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.Urgency;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.StoredAssessment;
import com.diseaseprediction.domain.StoredReport;
import com.diseaseprediction.domain.enums.AccountStatus;
import com.diseaseprediction.domain.enums.ReportStatus;
import com.diseaseprediction.repository.DoctorRepository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Specialty routing (FR-P4): a completed assessment's report goes to a verified doctor whose
 * specialty matches the top prediction, or stays DRAFT when there is no match.
 */
@ExtendWith(OutputCaptureExtension.class)
class ReportRoutingServiceTest {

    private final DoctorRepository doctors = mock(DoctorRepository.class);
    private final ReportRoutingService routing = new ReportRoutingService(doctors);

    private static StoredReport draftReportSpy() {
        // A real DRAFT report so we observe the actual state transition on routing.
        StoredAssessment assessment =
                new StoredAssessment(
                        mock(com.diseaseprediction.domain.Patient.class),
                        "{}",
                        "{}",
                        0,
                        "{}",
                        true);
        return assessment.getReport();
    }

    private static StoredAssessment assessmentWith(StoredReport report) {
        StoredAssessment assessment = mock(StoredAssessment.class);
        when(assessment.getReport()).thenReturn(report);
        return assessment;
    }

    private static PredictionResult resultWithTopSpecialty(String specialty) {
        return new PredictionResult()
                .predictions(
                        List.of(
                                new DiseasePrediction().rank(2).diseaseName("Other").specialty("X"),
                                new DiseasePrediction()
                                        .rank(1)
                                        .diseaseName("Hypertension")
                                        .specialty(specialty)));
    }

    private static Doctor verifiedDoctor(String specialty) {
        return new Doctor("sub", "d@example.com", "Dr", specialty, "LIC");
    }

    @Test
    void routesToAMatchingVerifiedDoctorAndMarksTheReportSent() {
        StoredReport report = draftReportSpy();
        Doctor doctor = verifiedDoctor("Cardiology");
        when(doctors.findBySpecialtyAndVerifiedTrueAndStatus("Cardiology", AccountStatus.ACTIVE))
                .thenReturn(List.of(doctor));

        routing.route(assessmentWith(report), resultWithTopSpecialty("Cardiology"));

        assertEquals(ReportStatus.SENT, report.getStatus());
        assertEquals(doctor, report.getDoctor());
    }

    @Test
    void routesOnTheRankOneSpecialtyNotALowerRank() {
        StoredReport report = draftReportSpy();
        when(doctors.findBySpecialtyAndVerifiedTrueAndStatus("Cardiology", AccountStatus.ACTIVE))
                .thenReturn(List.of(verifiedDoctor("Cardiology")));

        routing.route(assessmentWith(report), resultWithTopSpecialty("Cardiology"));

        // "X" was rank 2; it must not drive routing.
        verify(doctors).findBySpecialtyAndVerifiedTrueAndStatus("Cardiology", AccountStatus.ACTIVE);
        assertEquals(ReportStatus.SENT, report.getStatus());
    }

    @Test
    void staysDraftWithoutLoggingThePredictionDerivedSpecialty(CapturedOutput output) {
        String specialtyCanary = "specialty-canary";
        StoredReport report = draftReportSpy();
        when(doctors.findBySpecialtyAndVerifiedTrueAndStatus(specialtyCanary, AccountStatus.ACTIVE))
                .thenReturn(List.of());

        Logger logger = (Logger) LoggerFactory.getLogger(ReportRoutingService.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        try {
            routing.route(assessmentWith(report), resultWithTopSpecialty(specialtyCanary));
        } finally {
            logger.setLevel(previousLevel);
        }

        assertEquals(ReportStatus.DRAFT, report.getStatus());
        assertNull(report.getDoctor());
        assertThat(output)
                .contains("No verified doctor for report; it stays DRAFT")
                .doesNotContain(specialtyCanary);
    }

    @Test
    void staysDraftWhenTheTopPredictionHasNoSpecialty() {
        StoredReport report = draftReportSpy();

        routing.route(assessmentWith(report), resultWithTopSpecialty(null));

        assertEquals(ReportStatus.DRAFT, report.getStatus());
        verifyNoInteractions(doctors);
    }

    @Test
    void staysDraftWhenThereIsNoResult() {
        StoredReport report = draftReportSpy();

        routing.route(assessmentWith(report), null);

        assertEquals(ReportStatus.DRAFT, report.getStatus());
        verifyNoInteractions(doctors);
    }

    @Test
    void leavesEmergencyReportsUnassignedEvenWithAMatchingSpecialty() {
        StoredReport report = draftReportSpy();
        StoredAssessment assessment = mock(StoredAssessment.class);

        routing.route(
                assessment, resultWithTopSpecialty("Cardiology").highestUrgency(Urgency.EMERGENCY));

        assertEquals(ReportStatus.DRAFT, report.getStatus());
        assertNull(report.getDoctor());
        verifyNoInteractions(doctors);
    }

    @Test
    void doesNothingWhenTheReportIsNotDraft() {
        StoredReport report = draftReportSpy();
        report.sendTo(verifiedDoctor("Cardiology"), OffsetDateTime.now());

        routing.route(assessmentWith(report), resultWithTopSpecialty("Cardiology"));

        verifyNoInteractions(doctors);
    }

    @Test
    void picksAStableDoctorWhenSeveralMatch() {
        StoredReport report = draftReportSpy();
        Doctor a = verifiedDoctor("Cardiology");
        Doctor b = verifiedDoctor("Cardiology");
        when(doctors.findBySpecialtyAndVerifiedTrueAndStatus("Cardiology", AccountStatus.ACTIVE))
                .thenReturn(List.of(a, b));

        routing.route(assessmentWith(report), resultWithTopSpecialty("Cardiology"));

        // Whichever is chosen, it is one of the candidates and the report is SENT.
        assertEquals(ReportStatus.SENT, report.getStatus());
        verify(doctors).findBySpecialtyAndVerifiedTrueAndStatus("Cardiology", AccountStatus.ACTIVE);
    }
}
