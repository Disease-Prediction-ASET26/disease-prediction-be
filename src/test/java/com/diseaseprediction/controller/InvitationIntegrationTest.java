package com.diseaseprediction.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diseaseprediction.domain.AccessAuditEvent;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.enums.AccessAction;
import com.diseaseprediction.domain.enums.AccessOutcome;
import com.diseaseprediction.domain.enums.ResourceType;
import com.diseaseprediction.repository.AccessAuditEventRepository;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.AuthenticatedApiTest;
import com.diseaseprediction.security.TestTokens;
import com.diseaseprediction.service.invitation.InvitationService;
import com.diseaseprediction.service.mail.EmailDeliveryException;
import com.diseaseprediction.service.mail.EmailMessage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MDD Iteration 12c, {@code invitation_sequence.mmd}: an administrator invites a doctor or an
 * administrator, the email carries a single-use link, and the invitee accepts it with a matching
 * verified email. Real security chain, access guard and PostgreSQL; the email sender is mocked.
 */
class InvitationIntegrationTest extends AuthenticatedApiTest {

    private static final Pattern LINK = Pattern.compile("/invite/([A-Za-z0-9_-]{43})");
    private static final String PROBLEM = "urn:pocket-doc:problem:";

    @Autowired private UserRepository userRepository;
    @Autowired private AccessAuditEventRepository auditEvents;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private InvitationService invitationService;

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aDoctorIsInvitedAcceptsAndWaitsForVerification() throws Exception {
        String admin = adminToken();
        String email = uniqueEmail("doctor");

        MvcResult created =
                perform(
                                post("/api/admin/invitations")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                doctorInvite(email, "Cardiology")
                                                        .replace(
                                                                "}",
                                                                ", \"clinic\": \"Test Clinic East, 2 Example Road\"}")),
                                admin)
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.status").value("PENDING"))
                        .andExpect(jsonPath("$.role").value("DOCTOR"))
                        .andExpect(jsonPath("$.specialty").value("Cardiology"))
                        .andExpect(jsonPath("$.clinic").value("Test Clinic East, 2 Example Road"))
                        .andExpect(jsonPath("$.token").doesNotExist())
                        .andReturn();
        UUID invitationId = idOf(created);

        EmailMessage sent = lastEmail();
        assertThat(sent.to()).isEqualTo(email);
        assertThat(sent.text()).contains("Dr Ana Ionescu").contains("licence number");
        String token = tokenFrom(sent);

        // Only the hash is stored, and the name is encrypted.
        Map<String, Object> row =
                jdbcTemplate.queryForMap(
                        "SELECT token_hash, full_name FROM user_invitations WHERE id = ?",
                        invitationId);
        assertThat((String) row.get("token_hash")).hasSize(64).isNotEqualTo(token);
        assertThat((String) row.get("full_name")).startsWith("v1:").doesNotContain("Ionescu");

        TestTokens doctorSession = TestTokens.token().email(email.toUpperCase(), true);
        perform(accept(token, "LIC-" + UUID.randomUUID()), doctorSession.build())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("DOCTOR"))
                .andExpect(jsonPath("$.fullName").value("Dr Ana Ionescu"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.clinic").value("Test Clinic East, 2 Example Road"))
                .andExpect(jsonPath("$.doctorVerified").value(false));

        // The doctor exists, unverified, with the invited specialty.
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT d.specialty || ':' || d.is_verified FROM doctors d JOIN"
                                        + " users u ON u.id = d.user_id WHERE u.identity_id = ?",
                                String.class,
                                doctorSession.subjectValue()))
                .isEqualTo("Cardiology:false");
        perform(get("/api/doctor/reports"), doctorSession.build())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(PROBLEM + "doctor-not-verified"));

        perform(get("/api/admin/invitations?status=ACCEPTED"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + invitationId + "')].acceptedAt").exists());

        // The link works once.
        perform(
                        accept(token, "LIC-" + UUID.randomUUID()),
                        TestTokens.token().email(email, true).build())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-invalid"));
    }

    @Test
    void anInvitedAdministratorCanUseTheAdminApi() throws Exception {
        String email = uniqueEmail("admin");
        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(adminInvite(email)),
                        adminToken())
                .andExpect(status().isCreated());
        String token = tokenFrom(lastEmail());

        TestTokens newAdmin = TestTokens.token().email(email, true);
        perform(
                        acceptBody("{\"token\": \"" + token + "\", \"fullName\": \"Mara Pop\"}"),
                        newAdmin.build())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.fullName").value("Mara Pop"));

        perform(get("/api/admin/invitations"), newAdmin.build()).andExpect(status().isOk());
    }

    @Test
    void theAdministratorsAreToldWhenADoctorWaitsForVerification() throws Exception {
        TestTokens adminSession = TestTokens.token();
        createAdmin(adminSession);
        String adminEmail = adminSession.subjectValue() + "@example.com";
        TestTokens goneSession = TestTokens.token();
        UUID gone = createAdmin(goneSession);
        String goneEmail = goneSession.subjectValue() + "@example.com";
        jdbcTemplate.update("UPDATE users SET status = 'DEACTIVATED' WHERE id = ?", gone);
        String email = uniqueEmail("doctor");
        invite(adminSession.build(), doctorInvite(email, "Neurology"));
        String token = tokenFrom(lastEmail());
        clearInvocations(emailSender);

        perform(accept(token, "LIC-SECRET-42"), TestTokens.token().email(email, true).build())
                .andExpect(status().isCreated());

        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender, atLeastOnce()).send(sent.capture());
        assertThat(sent.getAllValues())
                .allSatisfy(
                        message ->
                                assertThat(message.subject())
                                        .isEqualTo("A doctor is waiting for verification"));
        assertThat(sent.getAllValues())
                .extracting(EmailMessage::to)
                .contains(adminEmail)
                .doesNotContain(goneEmail, email);
        EmailMessage toAdmin =
                sent.getAllValues().stream()
                        .filter(message -> message.to().equals(adminEmail))
                        .findFirst()
                        .orElseThrow();
        assertThat(toAdmin.text())
                .contains("Dr Ana Ionescu (Neurology)")
                .contains("http://localhost:5173/admin/doctors")
                .doesNotContain("LIC-SECRET-42");
    }

    @Test
    void anAcceptedAdministratorInvitationNotifiesNobody() throws Exception {
        String email = uniqueEmail("admin");
        invite(adminToken(), adminInvite(email));
        String token = tokenFrom(lastEmail());
        clearInvocations(emailSender);

        perform(
                        acceptBody("{\"token\": \"" + token + "\"}"),
                        TestTokens.token().email(email, true).build())
                .andExpect(status().isCreated());

        verify(emailSender, never()).send(any());
    }

    @Test
    void theLookupTellsAnInviteeTheRoleAndEmailWithoutASession() throws Exception {
        String email = uniqueEmail("doctor");
        invite(adminToken(), doctorInvite(email, "Cardiology"));
        EmailMessage sent = lastEmail();
        String token = tokenFrom(sent);
        assertThat(sent.text()).contains("Create account");

        mockMvc.perform(lookup(token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("DOCTOR"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andExpect(jsonPath("$.fullName").doesNotExist())
                .andExpect(jsonPath("$.specialty").doesNotExist());

        mockMvc.perform(lookup("x".repeat(43)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-invalid"));

        perform(
                        accept(token, "LIC-" + UUID.randomUUID()),
                        TestTokens.token().email(email, true).build())
                .andExpect(status().isCreated());
        mockMvc.perform(lookup(token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-invalid"));
    }

    @Test
    void anInvitedEmailCannotOnboardAsAPatient() throws Exception {
        String admin = adminToken();
        String email = uniqueEmail("doctor");
        UUID id = invite(admin, doctorInvite(email, "Cardiology"));
        TestTokens invitee = TestTokens.token().email(email, true);

        perform(
                        post("/api/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"fullName\": \"Ana\", \"consentGranted\": true}"),
                        invitee.build())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-pending"));
        assertThat(userRepository.findByIdentityId(invitee.subjectValue())).isEmpty();

        // Once the invitation is revoked, the address can onboard as a patient again.
        perform(post("/api/admin/invitations/" + id + "/revoke"), admin).andExpect(status().isOk());
        onboardPatient(invitee);
    }

    @Test
    void anotherVerifiedEmailCannotUseTheLink() throws Exception {
        String email = uniqueEmail("doctor");
        UUID id = invite(adminToken(), doctorInvite(email, "Neurology"));
        String token = tokenFrom(lastEmail());

        perform(
                        accept(token, "LIC-1"),
                        TestTokens.token().email(uniqueEmail("other"), true).build())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-email-mismatch"));
        perform(accept(token, "LIC-1"), TestTokens.token().email(email, false).build())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "email-not-verified"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
    }

    @Test
    void anExpiredLinkFailsAndAResendIssuesAWorkingOne() throws Exception {
        String admin = adminToken();
        String email = uniqueEmail("doctor");
        UUID id = invite(admin, doctorInvite(email, "Dermatology"));
        String oldToken = tokenFrom(lastEmail());
        jdbcTemplate.update(
                "UPDATE user_invitations SET expires_at = now() - interval '1 minute' WHERE id = ?",
                id);

        perform(get("/api/admin/invitations?status=EXPIRED"), admin)
                .andExpect(jsonPath("$[?(@.id == '" + id + "')]").exists());
        perform(
                        accept(oldToken, "LIC-" + UUID.randomUUID()),
                        TestTokens.token().email(email, true).build())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-invalid"));

        perform(post("/api/admin/invitations/" + id + "/resend"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        String newToken = tokenFrom(lastEmail());
        assertThat(newToken).isNotEqualTo(oldToken);

        TestTokens doctor = TestTokens.token().email(email, true);
        perform(accept(oldToken, "LIC-" + UUID.randomUUID()), doctor.build())
                .andExpect(status().isBadRequest());
        perform(accept(newToken, "LIC-" + UUID.randomUUID()), doctor.build())
                .andExpect(status().isCreated());
    }

    @Test
    void aRevokedLinkFailsAndCannotBeRevokedOrResentAgain() throws Exception {
        String admin = adminToken();
        String email = uniqueEmail("doctor");
        UUID id = invite(admin, doctorInvite(email, "Urology"));
        String token = tokenFrom(lastEmail());

        perform(post("/api/admin/invitations/" + id + "/revoke"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        perform(accept(token, "LIC-1"), TestTokens.token().email(email, true).build())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-invalid"));
        perform(post("/api/admin/invitations/" + id + "/revoke"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-not-pending"));
        perform(post("/api/admin/invitations/" + id + "/resend"), admin)
                .andExpect(status().isConflict());
        perform(post("/api/admin/invitations/" + UUID.randomUUID() + "/revoke"), admin)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-not-found"));

        // A revoked invitation does not block a new one for the same address.
        invite(admin, doctorInvite(email, "Urology"));
    }

    @Test
    void conflictsAndInvalidInvitationsAreRefused() throws Exception {
        String admin = adminToken();
        String email = uniqueEmail("doctor");
        invite(admin, doctorInvite(email, "Cardiology"));

        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(doctorInvite(email.toUpperCase(), "Cardiology")),
                        admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invitation-exists"));

        TestTokens patient = TestTokens.token().email(uniqueEmail("patient"), true);
        onboardPatient(patient);
        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(adminInvite(emailOf(patient))),
                        admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-exists"));

        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"email\": \""
                                                + uniqueEmail("d")
                                                + "\", \"fullName\":"
                                                + " \"Dr X\", \"role\": \"DOCTOR\"}"),
                        admin)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invalid-invitation"));
        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"email\": \""
                                                + uniqueEmail("a")
                                                + "\", \"fullName\":"
                                                + " \"A\", \"role\": \"ADMIN\", \"specialty\":"
                                                + " \"Cardiology\"}"),
                        admin)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invalid-invitation"));
        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"email\": \""
                                                + uniqueEmail("a")
                                                + "\", \"fullName\":"
                                                + " \"A\", \"role\": \"PATIENT\"}"),
                        admin)
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptanceIsRefusedForAnExistingProfileOrATakenLicence() throws Exception {
        String admin = adminToken();
        String license = "LIC-" + UUID.randomUUID();
        String first = uniqueEmail("doctor");
        invite(admin, doctorInvite(first, "Hepatology"));
        TestTokens firstDoctor = TestTokens.token().email(first, true);
        perform(accept(tokenFrom(lastEmail()), license), firstDoctor.build())
                .andExpect(status().isCreated());

        String second = uniqueEmail("doctor");
        invite(admin, doctorInvite(second, "Hepatology"));
        String token = tokenFrom(lastEmail());
        TestTokens secondDoctor = TestTokens.token().email(second, true);
        perform(accept(token, license), secondDoctor.build())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "license-number-taken"));
        perform(accept(token, "  "), secondDoctor.build())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEM + "invalid-profile"));

        // An account that already has a profile cannot take an invitation.
        perform(accept(token, "LIC-" + UUID.randomUUID()), firstDoctor.build())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEM + "account-exists"));
    }

    @Test
    void onlyAdministratorsReachTheAdminApi() throws Exception {
        TestTokens patient = TestTokens.token();
        onboardPatient(patient);
        perform(get("/api/admin/invitations"), patient.build()).andExpect(status().isForbidden());
        perform(get("/api/admin/invitations"), TestTokens.token().build())
                .andExpect(status().isForbidden());
    }

    @Test
    void invitationEmailMustBeABareMailboxAddress() throws Exception {
        String admin = adminToken();
        Long invitationCount =
                jdbcTemplate.queryForObject("SELECT count(*) FROM user_invitations", Long.class);

        perform(
                        post("/api/admin/invitations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(adminInvite("Mara <" + uniqueEmail("admin") + ">")),
                        admin)
                .andExpect(status().isBadRequest());

        verify(emailSender, never()).send(any());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_invitations", Long.class))
                .isEqualTo(invitationCount);
    }

    @Test
    void aFailedEmailKeepsTheInvitationPending() throws Exception {
        doThrow(new EmailDeliveryException("down", null)).when(emailSender).send(any());
        String email = uniqueEmail("doctor");

        UUID id = invite(adminToken(), doctorInvite(email, "Pulmonology"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
    }

    @Test
    void invitationsAndAcceptanceAreAudited() throws Exception {
        TestTokens adminSession = TestTokens.token();
        UUID adminId = createAdmin(adminSession);
        String email = uniqueEmail("doctor");
        UUID id = invite(adminSession.build(), doctorInvite(email, "Cardiology"));
        TestTokens doctor = TestTokens.token().email(email, true);
        perform(accept(tokenFrom(lastEmail()), "LIC-" + UUID.randomUUID()), doctor.build())
                .andExpect(status().isCreated());

        assertThat(auditEvents.findByActorUserIdOrderByOccurredAtAsc(adminId))
                .extracting(
                        AccessAuditEvent::getAction,
                        AccessAuditEvent::getResourceType,
                        AccessAuditEvent::getResourceId,
                        AccessAuditEvent::getOutcome)
                .containsExactly(
                        tuple(
                                AccessAction.CREATE,
                                ResourceType.INVITATION,
                                id,
                                AccessOutcome.ALLOWED));
        UUID doctorId =
                userRepository.findByIdentityId(doctor.subjectValue()).orElseThrow().getId();
        assertThat(auditEvents.findByActorUserIdOrderByOccurredAtAsc(doctorId))
                .extracting(AccessAuditEvent::getAction, AccessAuditEvent::getResourceType)
                .containsExactly(tuple(AccessAction.UPDATE, ResourceType.INVITATION));
    }

    @Test
    void theFirstAdministratorIsInvitedFromConfigurationOnce() throws Exception {
        jdbcTemplate.update("DELETE FROM user_invitations");
        jdbcTemplate.update("DELETE FROM users WHERE role = 'ADMIN'");
        String email = uniqueEmail("first-admin");

        UUID id = invitationService.issueBootstrapInvitation(email).orElseThrow();
        String token = tokenFrom(lastEmail());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT invited_by IS NULL FROM user_invitations WHERE id = ?",
                                Boolean.class,
                                id))
                .isTrue();

        // A second start right after (another replica) sends nothing.
        assertThat(invitationService.issueBootstrapInvitation(email)).isEmpty();

        // An older bootstrap invitation is replaced, so a restart sends a working link again.
        jdbcTemplate.update(
                "UPDATE user_invitations SET created_at = now() - interval '1 hour' WHERE id = ?",
                id);
        UUID replacement = invitationService.issueBootstrapInvitation(email).orElseThrow();
        assertThat(statusOf(id)).isEqualTo("REVOKED");
        String newToken = tokenFrom(lastEmail());

        TestTokens firstAdmin = TestTokens.token().email(email, true);
        perform(acceptBody("{\"token\": \"" + token + "\"}"), firstAdmin.build())
                .andExpect(status().isBadRequest());
        perform(acceptBody("{\"token\": \"" + newToken + "\"}"), firstAdmin.build())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        assertThat(statusOf(replacement)).isEqualTo("ACCEPTED");

        // Once an active administrator exists, the setting does nothing.
        assertThat(invitationService.issueBootstrapInvitation(uniqueEmail("second"))).isEmpty();
    }

    @Test
    void theBootstrapSkipsAnAddressThatAlreadyHasAnAccount() throws Exception {
        jdbcTemplate.update("DELETE FROM user_invitations");
        jdbcTemplate.update("DELETE FROM users WHERE role = 'ADMIN'");
        TestTokens patient = TestTokens.token().email(uniqueEmail("patient"), true);
        onboardPatient(patient);

        assertThat(invitationService.issueBootstrapInvitation(emailOf(patient))).isEmpty();
        verify(emailSender, never()).send(any());
    }

    // --- helpers -------------------------------------------------------------------------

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

    private UUID invite(String adminToken, String body) throws Exception {
        MvcResult result =
                perform(
                                post("/api/admin/invitations")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(body),
                                adminToken)
                        .andExpect(status().isCreated())
                        .andReturn();
        return idOf(result);
    }

    private void onboardPatient(TestTokens session) throws Exception {
        perform(
                        post("/api/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"fullName\": \"Ana Pop\", \"consentGranted\": true}"),
                        session.build())
                .andExpect(status().isCreated());
    }

    private String emailOf(TestTokens patient) {
        return userRepository.findByIdentityId(patient.subjectValue()).orElseThrow().getEmail();
    }

    private EmailMessage lastEmail() {
        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender, atLeastOnce()).send(sent.capture());
        return sent.getValue();
    }

    private static String tokenFrom(EmailMessage message) {
        Matcher matcher = LINK.matcher(message.text());
        assertThat(matcher.find()).as("invitation link in the email").isTrue();
        assertThat(message.text()).contains("http://localhost:5173/invite/");
        return matcher.group(1);
    }

    private String statusOf(UUID invitationId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM user_invitations WHERE id = ?", String.class, invitationId);
    }

    private UUID idOf(MvcResult result) throws Exception {
        return UUID.fromString(
                json.readTree(result.getResponse().getContentAsString()).get("id").asString());
    }

    private static String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@example.com";
    }

    private static String doctorInvite(String email, String specialty) {
        return "{\"email\": \""
                + email
                + "\", \"fullName\": \"Dr Ana Ionescu\", \"role\":"
                + " \"DOCTOR\", \"specialty\": \""
                + specialty
                + "\"}";
    }

    private static String adminInvite(String email) {
        return "{\"email\": \"" + email + "\", \"fullName\": \"Mara\", \"role\": \"ADMIN\"}";
    }

    private static MockHttpServletRequestBuilder accept(String token, String license) {
        return acceptBody("{\"token\": \"" + token + "\", \"licenseNumber\": \"" + license + "\"}");
    }

    private static MockHttpServletRequestBuilder lookup(String token) {
        return post("/api/invitations/lookup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\": \"" + token + "\"}");
    }

    private static MockHttpServletRequestBuilder acceptBody(String body) {
        return post("/api/me/invitation").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }
}
