package com.diseaseprediction.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diseaseprediction.api.model.DiseasePrediction;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.api.model.Urgency;
import com.diseaseprediction.domain.AccessAuditEvent;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.AccessOutcome;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.domain.enums.UserRole;
import com.diseaseprediction.repository.AccessAuditEventRepository;
import com.diseaseprediction.repository.DoctorRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.AuthenticatedApiTest;
import com.diseaseprediction.security.TestTokens;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * MDD Iteration 12 (FR-P4, FR-D1): a completed assessment's report is routed to a verified doctor
 * whose specialty matches the top prediction; the doctor lists the inbox, opens the report (SENT
 * -&gt; OPENED), and reviews it with clinical notes (-&gt; REVIEWED); the notes then reach the
 * patient on their own assessment. Runs through the real security chain, the access guard and
 * PostgreSQL.
 */
class DoctorInboxIntegrationTest extends AuthenticatedApiTest {

    private static final String PATIENT_ONBOARDING =
            """
            {"fullName": "Ana Pop", "dateOfBirth": "1990-04-12", "consentGranted": true}
            """;

    @Autowired private UserRepository userRepository;
    @Autowired private DoctorRepository doctorRepository;
    @Autowired private AccessAuditEventRepository auditEvents;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;

    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void clearReportsAndUsers() {
        // The Testcontainers database is shared across this class; start each test from empty so a
        // doctor or report from a previous test cannot affect routing or an inbox listing.
        jdbcTemplate.update("DELETE FROM reports");
        jdbcTemplate.update("DELETE FROM assessments");
        jdbcTemplate.update("DELETE FROM doctors");
        jdbcTemplate.update("DELETE FROM patients");
        jdbcTemplate.update("DELETE FROM users");
    }

    @Test
    void aCompletedAssessmentIsRoutedToAMatchingSpecialistWhoReviewsItBackToThePatient()
            throws Exception {
        // A verified cardiologist exists.
        TestTokens doctorSession = TestTokens.token().email("doc@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        String doctorToken = doctorSession.build();

        // The patient runs an assessment whose top disease maps to Cardiology.
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);

        assertThat(reportStatus(assessmentId)).isEqualTo("DRAFT");
        perform(get("/api/doctor/reports"), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        assertThat(reportStatus(assessmentId)).isEqualTo("SENT");

        // The doctor sees exactly this report in their inbox.
        MvcResult inbox =
                perform(get("/api/doctor/reports"), doctorToken)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].status").value("SENT"))
                        .andExpect(jsonPath("$[0].topDisease").value("Hypertension"))
                        .andExpect(jsonPath("$[0].specialty").value("Cardiology"))
                        .andReturn();
        UUID reportId =
                UUID.fromString(
                        json.readTree(inbox.getResponse().getContentAsString())
                                .get(0)
                                .get("id")
                                .asString());

        // Opening the report moves it to OPENED and exposes the symptoms and result.
        perform(get("/api/doctor/reports/" + reportId), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPENED"))
                .andExpect(jsonPath("$.result.predictions[0].diseaseName").value("Hypertension"))
                .andExpect(jsonPath("$.result.predictions[0].specialty").value("Cardiology"));

        // FR-D1: reviewing with clinical notes moves it to REVIEWED.
        perform(
                        post("/api/doctor/reports/" + reportId + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"Start a low-salt diet.\"}"),
                        doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEWED"))
                .andExpect(jsonPath("$.clinicalNotes").value("Start a low-salt diet."));

        // Two-way: the patient reads the doctor's notes back on their own assessment.
        perform(get("/api/assessments/" + assessmentId), patientToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.report.status").value("REVIEWED"))
                .andExpect(jsonPath("$.report.doctorSpecialty").value("Cardiology"))
                .andExpect(jsonPath("$.report.clinicalNotes").value("Start a low-salt diet."))
                .andExpect(jsonPath("$.report.reviewedAt").isNotEmpty());
    }

    @Test
    void aReportWithoutAMatchingDoctorStaysDraftAndIsNotInAnyInbox() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("derm@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Dermatology");
        String doctorToken = doctorSession.build();

        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);

        sendReport(assessmentId, patientToken)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("specialist-unavailable"));
        assertThat(reportStatus(assessmentId)).isEqualTo("DRAFT");

        // The dermatologist's inbox is empty.
        perform(get("/api/doctor/reports"), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void onlyTheOwnerCanSendAndAnEmergencyStaysDraft() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("cardio@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        when(predictionClient.predict(any(), any()))
                .thenReturn(
                        topPrediction("Hypertension", "Cardiology")
                                .highestUrgency(Urgency.EMERGENCY));
        String owner = onboardPatient(TestTokens.token());
        String other = onboardPatient(TestTokens.token().email("other@example.com", true));
        UUID assessmentId = submitAssessment(owner);

        sendReport(assessmentId, other).andExpect(status().isNotFound());
        sendReport(assessmentId, owner)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("report-not-shareable"));
        assertThat(reportStatus(assessmentId)).isEqualTo("DRAFT");
    }

    @Test
    void aDoctorCannotOpenAReportRoutedToAnotherDoctor() throws Exception {
        TestTokens cardioSession = TestTokens.token().email("c@example.com", true);
        createVerifiedDoctor(cardioSession.subjectValue(), "Cardiology");
        TestTokens dermSession = TestTokens.token().email("d@example.com", true);
        createVerifiedDoctor(dermSession.subjectValue(), "Dermatology");

        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        UUID reportId = reportId(assessmentId);

        // The dermatologist gets a 404 for the cardiologist's report.
        perform(get("/api/doctor/reports/" + reportId), dermSession.build())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:pocket-doc:problem:report-not-found"));
    }

    @Test
    void anUnverifiedDoctorIsForbidden() throws Exception {
        TestTokens session = TestTokens.token().email("new@example.com", true);
        createDoctor(session.subjectValue(), "Cardiology", false);

        perform(get("/api/doctor/reports"), session.build())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("urn:pocket-doc:problem:doctor-not-verified"));
    }

    @Test
    void aPatientCannotReachTheDoctorInbox() throws Exception {
        String patientToken = onboardPatient(TestTokens.token());

        // The DOCTOR role is required; a patient is rejected by the security chain (403).
        perform(get("/api/doctor/reports"), patientToken).andExpect(status().isForbidden());
    }

    @Test
    void everyInboxCallIsRecordedInTheAccessAudit() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("audit-doc@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        String doctorToken = doctorSession.build();
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        UUID reportId = reportId(assessmentId);

        perform(get("/api/doctor/reports"), doctorToken).andExpect(status().isOk());
        perform(get("/api/doctor/reports/" + reportId), doctorToken).andExpect(status().isOk());
        perform(
                        post("/api/doctor/reports/" + reportId + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"Start a low-salt diet.\"}"),
                        doctorToken)
                .andExpect(status().isOk());

        UUID doctorId =
                userRepository.findByIdentityId(doctorSession.subjectValue()).orElseThrow().getId();
        assertThat(auditEvents.findByActorUserIdOrderByOccurredAtAsc(doctorId))
                .extracting(
                        AccessAuditEvent::getAction,
                        AccessAuditEvent::getResourceType,
                        AccessAuditEvent::getResourceId,
                        AccessAuditEvent::getOutcome,
                        AccessAuditEvent::getActorRole)
                .containsExactly(
                        tuple(
                                AccessAction.READ,
                                ResourceType.REPORT,
                                null,
                                AccessOutcome.ALLOWED,
                                UserRole.DOCTOR),
                        tuple(
                                AccessAction.UPDATE,
                                ResourceType.REPORT,
                                reportId,
                                AccessOutcome.ALLOWED,
                                UserRole.DOCTOR),
                        tuple(
                                AccessAction.UPDATE,
                                ResourceType.REPORT,
                                reportId,
                                AccessOutcome.ALLOWED,
                                UserRole.DOCTOR));
    }

    @Test
    void aDeactivatedDoctorReceivesNoReports() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("gone@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        deactivate(doctorSession.subjectValue());

        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isConflict());

        // MDD Iteration 12c: the only cardiologist is deactivated, so the report stays DRAFT.
        assertThat(reportStatus(assessmentId)).isEqualTo("DRAFT");
    }

    @Test
    void aDeactivatedPatientsReportsLeaveTheInboxUntilReactivation() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("inbox@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        String doctorToken = doctorSession.build();
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        TestTokens patientSession = TestTokens.token();
        String patientToken = onboardPatient(patientSession);
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        UUID reportId = reportId(assessmentId);

        Administrator admin = deactivate(patientSession.subjectValue());

        // MDD Iteration 12c: hidden from the list, and opening it is a 404 like a foreign report.
        perform(get("/api/doctor/reports"), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        perform(get("/api/doctor/reports/" + reportId), doctorToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:pocket-doc:problem:report-not-found"));
        perform(
                        post("/api/doctor/reports/" + reportId + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"Notes\"}"),
                        doctorToken)
                .andExpect(status().isNotFound());
        // The data is kept: the report is still routed to the doctor.
        assertThat(reportStatus(reportIdAssessment(reportId))).isEqualTo("SENT");

        reactivate(patientSession.subjectValue(), admin);

        perform(get("/api/doctor/reports"), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(reportId.toString()));
    }

    @Test
    void withdrawingConsentHidesReportsFromTheDoctorAndBlocksReview() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("consent-doc@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");
        String doctorToken = doctorSession.build();
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));

        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        UUID reportId = reportId(assessmentId);
        perform(
                        post("/api/me/consents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"granted\": false}"),
                        patientToken)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.consentGranted").value(false));

        perform(get("/api/doctor/reports"), doctorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        perform(get("/api/doctor/reports/" + reportId), doctorToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:pocket-doc:problem:report-not-found"));
        perform(
                        post("/api/doctor/reports/" + reportId + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"Notes\"}"),
                        doctorToken)
                .andExpect(status().isNotFound());
        assertThat(reportStatus(assessmentId)).isEqualTo("SENT");
    }

    @Test
    void reviewingWithBlankNotesIsRejected() throws Exception {
        TestTokens doctorSession = TestTokens.token().email("doc2@example.com", true);
        createVerifiedDoctor(doctorSession.subjectValue(), "Cardiology");

        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        String patientToken = onboardPatient(TestTokens.token());
        UUID assessmentId = submitAssessment(patientToken);
        sendReport(assessmentId, patientToken).andExpect(status().isOk());
        UUID reportId = reportId(assessmentId);

        perform(
                        post("/api/doctor/reports/" + reportId + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"   \"}"),
                        doctorSession.build())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:pocket-doc:problem:invalid-review"));
    }

    // --- helpers -------------------------------------------------------------------------

    private org.springframework.test.web.servlet.ResultActions sendReport(UUID id, String token)
            throws Exception {
        return perform(post("/api/assessments/" + id + "/report/send"), token);
    }

    private void createVerifiedDoctor(String identityId, String specialty) {
        createDoctor(identityId, specialty, true);
    }

    private void createDoctor(String identityId, String specialty, boolean verified) {
        transactionTemplate.executeWithoutResult(
                ignored -> {
                    Doctor doctor =
                            new Doctor(
                                    identityId,
                                    identityId + "@example.com",
                                    "Dr " + specialty,
                                    specialty,
                                    "LIC-" + UUID.randomUUID());
                    doctorRepository.saveAndFlush(doctor);
                    if (verified) {
                        jdbcTemplate.update(
                                "UPDATE doctors SET is_verified = TRUE WHERE user_id = ?",
                                doctor.getId());
                    }
                });
    }

    /** Deactivates an account through the domain; the admin endpoints come in a later step. */
    private Administrator deactivate(String identityId) {
        return transactionTemplate.execute(
                ignored -> {
                    String adminIdentity = UUID.randomUUID().toString();
                    Administrator admin =
                            userRepository.saveAndFlush(
                                    new Administrator(
                                            adminIdentity, adminIdentity + "@example.com", "A"));
                    User user = userRepository.findByIdentityId(identityId).orElseThrow();
                    user.deactivate("Test deactivation", admin);
                    userRepository.save(user);
                    return admin;
                });
    }

    private void reactivate(String identityId, Administrator admin) {
        transactionTemplate.executeWithoutResult(
                ignored -> {
                    User user = userRepository.findByIdentityId(identityId).orElseThrow();
                    user.reactivate(admin);
                    userRepository.save(user);
                });
    }

    private UUID reportIdAssessment(UUID reportId) {
        return jdbcTemplate.queryForObject(
                "SELECT assessment_id FROM reports WHERE id = ?", UUID.class, reportId);
    }

    private String onboardPatient(TestTokens session) throws Exception {
        String token = session.build();
        perform(
                        post("/api/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(PATIENT_ONBOARDING),
                        token)
                .andExpect(status().isCreated());
        return token;
    }

    private UUID submitAssessment(String token) throws Exception {
        MvcResult result =
                perform(
                                post("/api/assessments")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"freeText\": \"chest tightness\"}"),
                                token)
                        .andExpect(status().isOk())
                        .andReturn();
        return UUID.fromString(
                json.readTree(result.getResponse().getContentAsString())
                        .get("assessmentId")
                        .asString());
    }

    private String reportStatus(UUID assessmentId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM reports WHERE assessment_id = ?", String.class, assessmentId);
    }

    private UUID reportId(UUID assessmentId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM reports WHERE assessment_id = ?", UUID.class, assessmentId);
    }

    private static PredictionResult topPrediction(String disease, String specialty) {
        return new PredictionResult()
                .resultId(UUID.randomUUID())
                .generatedAt(OffsetDateTime.parse("2026-11-20T10:00:00Z"))
                .disclaimer("Not a medical diagnosis.")
                .predictions(
                        List.of(
                                new DiseasePrediction()
                                        .rank(1)
                                        .probability(0.81)
                                        .diseaseName(disease)
                                        .specialty(specialty)
                                        .precautions(List.of("Rest"))))
                .activeSymptoms(List.of("chest_pain"))
                .needsFollowUp(false)
                .redFlags(List.of());
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }
}
