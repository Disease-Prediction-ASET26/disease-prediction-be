package com.diseaseprediction.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diseaseprediction.cache.CacheRegistry;
import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.domain.Doctor;
import com.diseaseprediction.domain.User;
import com.diseaseprediction.repository.DoctorRepository;
import com.diseaseprediction.repository.UserRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * MDD Iteration 12c: a deactivated account is refused on every endpoint except {@code GET /api/me},
 * through the real security chain and PostgreSQL. The status is changed through the domain because
 * the admin endpoints come in a later step.
 */
class AccountStatusIntegrationTest extends AuthenticatedApiTest {

    private static final String DEACTIVATED = "urn:pocket-doc:problem:account-deactivated";

    @Autowired private UserRepository userRepository;
    @Autowired private CacheRegistry caches;
    @Autowired private DoctorRepository doctorRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;

    @Test
    void anActivePatientSeesTheirStatusInTheProfile() throws Exception {
        TestTokens session = TestTokens.token();
        String token = onboardPatient(session);

        perform(get("/api/me"), token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.doctorVerified").doesNotExist());
    }

    @Test
    void aDeactivatedPatientCanOnlyReadTheirProfile() throws Exception {
        TestTokens session = TestTokens.token();
        String token = onboardPatient(session);

        deactivate(session);

        perform(get("/api/me"), token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEACTIVATED"));
        perform(get("/api/assessments"), token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(DEACTIVATED));
        perform(
                        post("/api/assessments")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"freeText\": \"I have a bad cough\"}"),
                        token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(DEACTIVATED));
        perform(
                        post("/api/me/consents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"granted\": false}"),
                        token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(DEACTIVATED));
        perform(get("/api/assessments/" + UUID.randomUUID()), token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(DEACTIVATED));
    }

    @Test
    void aReactivatedPatientCanUseTheAppAgain() throws Exception {
        TestTokens session = TestTokens.token();
        String token = onboardPatient(session);
        Administrator admin = deactivate(session);

        reactivate(session, admin);

        perform(get("/api/me"), token).andExpect(jsonPath("$.status").value("ACTIVE"));
        perform(get("/api/assessments"), token).andExpect(status().isOk());
    }

    @Test
    void aDoctorSeesWhetherTheyAreVerified() throws Exception {
        TestTokens session = TestTokens.token();
        createDoctor(session, false);

        perform(get("/api/me"), session.build())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("DOCTOR"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.doctorVerified").value(false));
    }

    @Test
    void aDeactivatedDoctorCannotReachTheInbox() throws Exception {
        TestTokens session = TestTokens.token();
        createDoctor(session, true);
        String token = session.build();
        perform(get("/api/doctor/reports"), token).andExpect(status().isOk());

        deactivate(session);

        perform(get("/api/doctor/reports"), token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(DEACTIVATED));
        perform(get("/api/me"), token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEACTIVATED"))
                .andExpect(jsonPath("$.doctorVerified").value(true));
    }

    @Test
    void aSignedInUserWithoutAProfileIsNotAffected() throws Exception {
        perform(get("/api/me"), TestTokens.token().build())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("profile-not-found"));
    }

    // --- helpers -------------------------------------------------------------------------

    private String onboardPatient(TestTokens session) throws Exception {
        String token = session.build();
        perform(
                        post("/api/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"fullName\": \"Ana Pop\", \"consentGranted\": true}"),
                        token)
                .andExpect(status().isCreated());
        return token;
    }

    private void createDoctor(TestTokens session, boolean verified) {
        transactionTemplate.executeWithoutResult(
                ignored -> {
                    Doctor doctor =
                            doctorRepository.saveAndFlush(
                                    new Doctor(
                                            session.subjectValue(),
                                            session.subjectValue() + "@example.com",
                                            "Dr Status",
                                            "Cardiology",
                                            "LIC-" + UUID.randomUUID()));
                    if (verified) {
                        jdbcTemplate.update(
                                "UPDATE doctors SET is_verified = TRUE WHERE user_id = ?",
                                doctor.getId());
                    }
                });
    }

    private Administrator deactivate(TestTokens session) {
        return transactionTemplate.execute(
                ignored -> {
                    Administrator admin = newAdmin();
                    User user =
                            userRepository.findByIdentityId(session.subjectValue()).orElseThrow();
                    user.deactivate("Abusive messages", admin);
                    userRepository.save(user);
                    // Status changes in the app go through AccountAdminService, which evicts
                    // the cached identity; this helper bypasses it, so it evicts itself.
                    caches.evictAll(IdentityDirectory.CACHE, CacheRegistry.EvictionSource.LOCAL);
                    return admin;
                });
    }

    private void reactivate(TestTokens session, Administrator admin) {
        transactionTemplate.executeWithoutResult(
                ignored -> {
                    User user =
                            userRepository.findByIdentityId(session.subjectValue()).orElseThrow();
                    user.reactivate(admin);
                    userRepository.save(user);
                    // Status changes in the app go through AccountAdminService, which evicts
                    // the cached identity; this helper bypasses it, so it evicts itself.
                    caches.evictAll(IdentityDirectory.CACHE, CacheRegistry.EvictionSource.LOCAL);
                });
    }

    private Administrator newAdmin() {
        String identity = UUID.randomUUID().toString();
        return userRepository.saveAndFlush(
                new Administrator(identity, identity + "@example.com", "Admin"));
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }
}
