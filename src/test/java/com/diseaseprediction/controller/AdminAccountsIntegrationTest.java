package com.diseaseprediction.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diseaseprediction.api.model.DiseasePrediction;
import com.diseaseprediction.api.model.PredictionResult;
import com.diseaseprediction.domain.AccessAuditEvent;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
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

import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * MDD Iteration 12c, step 4: account administration through the real security chain, the access
 * guard and PostgreSQL. Each test starts from an empty user table, so counts and routing are
 * predictable.
 */
class AdminAccountsIntegrationTest extends AuthenticatedApiTest {

    private static final String PROBLEM = "urn:pocket-doc:problem:";

    @Autowired private UserRepository userRepository;
    @Autowired private DoctorRepository doctorRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AccessAuditEventRepository auditEvents;

    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void startFromEmpty() {
        jdbcTemplate.update("DELETE FROM reports");
        jdbcTemplate.update("DELETE FROM assessments");
        jdbcTemplate.update("DELETE FROM user_invitations");
        jdbcTemplate.update("DELETE FROM users");
    }

    @Test
    void aDeactivatedPatientIsBlockedUntilReactivated() throws Exception {
        String admin = adminToken();
        TestTokens patient = TestTokens.token();
        UUID patientId = onboardPatient(patient);

        perform(deactivate(patientId, "  Abusive messages  "), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEACTIVATED"))
                .andExpect(jsonPath("$.statusReason").value("Abusive messages"))
                .andExpect(jsonPath("$.statusChangedAt").isNotEmpty());
        perform(get("/api/assessments"), patient.build())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-deactivated"));
        perform(deactivate(patientId, "Again"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-status-unchanged"));

        perform(post("/api/admin/users/" + patientId + "/reactivate"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.statusReason").doesNotExist());
        perform(get("/api/assessments"), patient.build()).andExpect(status().isOk());
        perform(post("/api/admin/users/" + patientId + "/reactivate"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-status-unchanged"));
    }

    @Test
    void invalidDeactivationsAreRefused() throws Exception {
        TestTokens adminSession = TestTokens.token();
        UUID adminId = createAdmin(adminSession);
        String admin = adminSession.build();
        UUID patientId = onboardPatient(TestTokens.token());

        perform(deactivate(patientId, "   "), admin)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invalid-deactivation"));
        // The contract's maxLength rejects this before the service, as for every other body.
        perform(deactivate(patientId, "x".repeat(501)), admin).andExpect(status().isBadRequest());
        perform(deactivate(UUID.randomUUID(), "Spam"), admin)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(PROBLEM + "user-not-found"));
        perform(deactivate(adminId, "Leaving"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "self-deactivation"));
    }

    @Test
    void anAdministratorCanDeactivateAnotherWhoIsThenBlocked() throws Exception {
        String admin = adminToken();
        TestTokens otherSession = TestTokens.token();
        UUID other = createAdmin(otherSession);

        perform(deactivate(other, "Left the team"), admin).andExpect(status().isOk());

        perform(get("/api/admin/users"), otherSession.build())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-deactivated"));
    }

    @Test
    void twoAdministratorsDeactivatingEachOtherLeaveOneActive() throws Exception {
        TestTokens a = TestTokens.token();
        TestTokens b = TestTokens.token();
        UUID aId = createAdmin(a);
        UUID bId = createAdmin(b);
        String aToken = a.build();
        String bToken = b.build();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(statusOf(start, deactivate(bId, "Race"), aToken));
            Future<Integer> second = pool.submit(statusOf(start, deactivate(aId, "Race"), bToken));
            start.countDown();

            List<Integer> statuses = List.of(first.get(), second.get());
            assertThat(statuses).containsOnlyOnce(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM users WHERE role = 'ADMIN' AND status ="
                                        + " 'ACTIVE'",
                                Long.class))
                .isEqualTo(1);
    }

    @Test
    void verifyingADoctorLetsReportsReachThem() throws Exception {
        String admin = adminToken();
        TestTokens doctorSession = TestTokens.token();
        UUID doctorId = createDoctor(doctorSession, "Cardiology", false);
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));

        UUID beforeVerification = submitAssessment(TestTokens.token());
        assertThat(reportStatus(beforeVerification)).isEqualTo("DRAFT");

        perform(post("/api/admin/doctors/" + doctorId + "/verify"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("DOCTOR"))
                .andExpect(jsonPath("$.doctorVerified").value(true))
                .andExpect(jsonPath("$.specialty").value("Cardiology"));
        perform(post("/api/admin/doctors/" + doctorId + "/verify"), admin)
                .andExpect(status().isOk());

        UUID afterVerification = submitAndSendReport(TestTokens.token());
        assertThat(reportStatus(afterVerification)).isEqualTo("SENT");
        perform(get("/api/doctor/reports"), doctorSession.build())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        UUID patientId = onboardPatient(TestTokens.token());
        perform(post("/api/admin/doctors/" + patientId + "/verify"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "not-a-doctor"));
    }

    @Test
    void aDeactivatedDoctorsOpenReportsAreHandedOnAndReviewedOnesStay() throws Exception {
        String admin = adminToken();
        TestTokens firstSession = TestTokens.token();
        UUID first = createDoctor(firstSession, "Cardiology", true);
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Hypertension", "Cardiology"));
        UUID sent = submitAndSendReport(TestTokens.token());
        UUID opened = submitAndSendReport(TestTokens.token());
        UUID reviewed = submitAndSendReport(TestTokens.token());
        String firstToken = firstSession.build();
        perform(get("/api/doctor/reports/" + reportId(opened)), firstToken)
                .andExpect(status().isOk());
        perform(
                        post("/api/doctor/reports/" + reportId(reviewed) + "/review")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clinicalNotes\": \"Low-salt diet.\"}"),
                        firstToken)
                .andExpect(status().isOk());
        UUID second = createDoctor(TestTokens.token(), "Cardiology", true);

        perform(deactivate(first, "Left the clinic"), admin).andExpect(status().isOk());

        assertThat(reportRow(sent)).isEqualTo("SENT:" + second);
        assertThat(reportRow(opened)).isEqualTo("SENT:" + second);
        assertThat(reportRow(reviewed)).isEqualTo("REVIEWED:" + first);

        // With no other cardiologist left, the open reports wait as drafts.
        perform(deactivate(second, "Left the clinic"), admin).andExpect(status().isOk());
        assertThat(reportRow(sent)).isEqualTo("DRAFT:null");
        assertThat(reportRow(opened)).isEqualTo("DRAFT:null");
        assertThat(reportRow(reviewed)).isEqualTo("REVIEWED:" + first);

        // Reactivation gives nothing back.
        perform(post("/api/admin/users/" + first + "/reactivate"), admin)
                .andExpect(status().isOk());
        assertThat(reportRow(sent)).isEqualTo("DRAFT:null");
    }

    @Test
    void theUserListFiltersSearchesAndPagesWithoutHealthData() throws Exception {
        String admin = adminToken();
        createDoctor(TestTokens.token(), "Neurology", false);
        TestTokens patient = TestTokens.token().email("maria.pop@example.com", true);
        onboardPatient(patient, "Maria Popescu");
        onboardPatient(TestTokens.token(), "Ion Ionescu");

        perform(get("/api/admin/users?role=DOCTOR"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].specialty").value("Neurology"))
                .andExpect(jsonPath("$.items[0].doctorVerified").value(false))
                .andExpect(jsonPath("$.items[0].licenseNumber").isNotEmpty());
        // The name is encrypted in the database and still searchable.
        perform(get("/api/admin/users?q=popescu"), admin)
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value("maria.pop@example.com"));
        perform(get("/api/admin/users?q=MARIA.POP"), admin).andExpect(jsonPath("$.total").value(1));
        perform(get("/api/admin/users?role=PATIENT&size=1&page=1"), admin)
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.items.length()").value(1));
        MvcResult all = perform(get("/api/admin/users"), admin).andReturn();
        assertThat(all.getResponse().getContentAsString())
                .doesNotContain("consent")
                .doesNotContain("dateOfBirth");
    }

    @Test
    void theAuditListsAdminActionsAndReadingItIsAuditedToo() throws Exception {
        TestTokens adminSession = TestTokens.token();
        UUID adminId = createAdmin(adminSession);
        String admin = adminSession.build();
        UUID patientId = onboardPatient(TestTokens.token());
        perform(deactivate(patientId, "Spam"), admin).andExpect(status().isOk());

        perform(
                        get(
                                "/api/admin/audit-events?actorUserId="
                                        + adminId
                                        + "&resourceType=USER_ACCOUNT&action=UPDATE"),
                        admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].resourceId").value(patientId.toString()))
                .andExpect(jsonPath("$.items[0].actorRole").value("ADMIN"))
                .andExpect(jsonPath("$.items[0].outcome").value("ALLOWED"));

        perform(
                        get(
                                "/api/admin/audit-events?actorUserId="
                                        + adminId
                                        + "&resourceType=ACCESS_AUDIT"),
                        admin)
                .andExpect(jsonPath("$.total").value(1));
        perform(get("/api/admin/audit-events?from=2999-01-01T00:00:00Z"), admin)
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void theAuditListsAndFiltersEveryRecordedResourceType() throws Exception {
        TestTokens adminSession = TestTokens.token();
        UUID adminId = createAdmin(adminSession);
        String admin = adminSession.build();
        for (ResourceType resource : ResourceType.values()) {
            auditEvents.save(
                    new AccessAuditEvent(
                            adminId,
                            UserRole.ADMIN,
                            AccessAction.READ,
                            resource,
                            UUID.randomUUID(),
                            AccessOutcome.ALLOWED,
                            null));
        }

        // A single unknown type must not make the entire audit page fail.
        perform(get("/api/admin/audit-events?actorUserId=" + adminId + "&size=100"), admin)
                .andExpect(status().isOk());
        for (ResourceType resource : ResourceType.values()) {
            perform(
                            get(
                                    "/api/admin/audit-events?actorUserId="
                                            + adminId
                                            + "&resourceType="
                                            + resource.name()),
                            admin)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].resourceType").value(resource.name()));
        }
    }

    @Test
    void theOverviewCountsAccountsInvitationsAndUnroutedReports() throws Exception {
        String admin = adminToken();
        createDoctor(TestTokens.token(), "Cardiology", true);
        createDoctor(TestTokens.token(), "Neurology", false);
        UUID deactivated = onboardPatient(TestTokens.token());
        perform(deactivate(deactivated, "Spam"), admin).andExpect(status().isOk());
        when(predictionClient.predict(any(), any()))
                .thenReturn(topPrediction("Migraine", "Neurology"));
        submitAssessment(TestTokens.token());
        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"email\": \"new@example.com\", \"fullName\": \"New\","
                                                + " \"role\": \"ADMIN\"}"),
                        admin)
                .andExpect(status().isCreated());

        perform(get("/api/admin/overview"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activePatients").value(1))
                .andExpect(jsonPath("$.verifiedDoctors").value(1))
                .andExpect(jsonPath("$.unverifiedDoctors").value(1))
                .andExpect(jsonPath("$.activeAdministrators").value(1))
                .andExpect(jsonPath("$.deactivatedAccounts").value(1))
                .andExpect(jsonPath("$.pendingInvitations").value(1))
                .andExpect(jsonPath("$.assessmentsLast7Days").value(1))
                .andExpect(jsonPath("$.unroutedReports").value(1));
    }

    @Test
    void onlyAdministratorsReachTheAccountEndpoints() throws Exception {
        TestTokens patient = TestTokens.token();
        UUID patientId = onboardPatient(patient);
        String token = patient.build();

        perform(get("/api/admin/users"), token).andExpect(status().isForbidden());
        perform(get("/api/admin/overview"), token).andExpect(status().isForbidden());
        perform(get("/api/admin/audit-events"), token).andExpect(status().isForbidden());
        perform(deactivate(patientId, "Self"), token).andExpect(status().isForbidden());
        perform(post("/api/admin/doctors/" + patientId + "/verify"), token)
                .andExpect(status().isForbidden());
    }

    // --- helpers -------------------------------------------------------------------------

    private Callable<Integer> statusOf(
            CountDownLatch start, MockHttpServletRequestBuilder request, String token) {
        return () -> {
            start.await();
            return perform(request, token).andReturn().getResponse().getStatus();
        };
    }

    private String adminToken() {
        TestTokens session = TestTokens.token();
        createAdmin(session);
        return session.build();
    }

    private UUID createAdmin(TestTokens session) {
        String identity = session.subjectValue();
        return userRepository
                .saveAndFlush(new Administrator(identity, identity + "@example.com", "Admin"))
                .getId();
    }

    private UUID createDoctor(TestTokens session, String specialty, boolean verified) {
        Doctor doctor =
                doctorRepository.saveAndFlush(
                        new Doctor(
                                session.subjectValue(),
                                session.subjectValue() + "@example.com",
                                "Dr " + specialty,
                                specialty,
                                "LIC-" + UUID.randomUUID()));
        if (verified) {
            jdbcTemplate.update(
                    "UPDATE doctors SET is_verified = TRUE WHERE user_id = ?", doctor.getId());
        }
        return doctor.getId();
    }

    private UUID onboardPatient(TestTokens session) throws Exception {
        return onboardPatient(session, "Ana Pop");
    }

    private UUID onboardPatient(TestTokens session, String name) throws Exception {
        perform(
                        post("/api/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"fullName\": \""
                                                + name
                                                + "\", \"consentGranted\": true}"),
                        session.build())
                .andExpect(status().isCreated());
        return userRepository.findByIdentityId(session.subjectValue()).orElseThrow().getId();
    }

    private UUID submitAssessment(TestTokens patient) throws Exception {
        onboardPatient(patient);
        MvcResult result =
                perform(
                                post("/api/assessments")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"freeText\": \"chest tightness\"}"),
                                patient.build())
                        .andExpect(status().isOk())
                        .andReturn();
        return UUID.fromString(
                json.readTree(result.getResponse().getContentAsString())
                        .get("assessmentId")
                        .asString());
    }

    private UUID submitAndSendReport(TestTokens patient) throws Exception {
        UUID assessmentId = submitAssessment(patient);
        perform(post("/api/assessments/" + assessmentId + "/report/send"), patient.build())
                .andExpect(status().isOk());
        return assessmentId;
    }

    private String reportStatus(UUID assessmentId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM reports WHERE assessment_id = ?", String.class, assessmentId);
    }

    private String reportRow(UUID assessmentId) {
        return jdbcTemplate.queryForObject(
                "SELECT status || ':' || coalesce(doctor_id::text, 'null') FROM reports WHERE"
                        + " assessment_id = ?",
                String.class,
                assessmentId);
    }

    private UUID reportId(UUID assessmentId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM reports WHERE assessment_id = ?", UUID.class, assessmentId);
    }

    private static MockHttpServletRequestBuilder deactivate(UUID userId, String reason) {
        return post("/api/admin/users/" + userId + "/deactivate")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\": \"" + reason + "\"}");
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
