package com.diseaseprediction.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diseaseprediction.domain.Administrator;
import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.AuthenticatedApiTest;
import com.diseaseprediction.security.IdentityDirectory;
import com.diseaseprediction.security.TestTokens;

import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

/**
 * Bonus AOP component end to end: the identity cache behind the security chain, its eviction by the
 * admin operations, and the PostgreSQL notifications between backend instances. Real security chain
 * and PostgreSQL.
 */
class CacheIntegrationTest extends AuthenticatedApiTest {

    @Autowired private CacheRegistry registry;
    @Autowired private ClusterCacheInvalidation cluster;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;

    @Test
    void repeatedRequestsReadTheIdentityFromTheCache() throws Exception {
        TestTokens patient = TestTokens.token();
        String token = onboard(patient);
        CacheStatistics before = identities();

        for (int i = 0; i < 5; i++) {
            perform(get("/api/assessments"), token).andExpect(status().isOk());
        }

        CacheStatistics after = identities();
        assertThat(after.hits() - before.hits()).isGreaterThanOrEqualTo(4);
        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isPresent();
    }

    @Test
    void aUserWithoutAProfileIsNotCachedSoOnboardingTakesEffectAtOnce() throws Exception {
        TestTokens newcomer = TestTokens.token();
        String token = newcomer.build();
        perform(get("/api/me"), token).andExpect(status().isNotFound());
        assertThat(registry.lookup(IdentityDirectory.CACHE, newcomer.subjectValue())).isEmpty();

        perform(onboarding(), token).andExpect(status().isCreated());

        perform(get("/api/assessments"), token).andExpect(status().isOk());
    }

    @Test
    void aDeactivationIsEnforcedOnTheVeryNextRequest() throws Exception {
        TestTokens patient = TestTokens.token();
        String token = onboard(patient);
        perform(get("/api/assessments"), token).andExpect(status().isOk());
        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isPresent();
        UUID patientId = idOf(patient);

        perform(
                        post("/api/admin/users/" + patientId + "/deactivate")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"reason\": \"Abuse\"}"),
                        adminToken())
                .andExpect(status().isOk());

        perform(get("/api/assessments"), token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("account-deactivated"));
    }

    @Test
    void aDeactivationIsAnnouncedToTheOtherInstancesOnCommit() throws Exception {
        TestTokens patient = TestTokens.token();
        onboard(patient);
        UUID patientId = idOf(patient);
        String admin = adminToken();

        try (Connection other = dataSource.getConnection()) {
            listen(other);

            perform(
                            post("/api/admin/users/" + patientId + "/deactivate")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"reason\": \"Abuse\"}"),
                            admin)
                    .andExpect(status().isOk());
            List<String> received = receive(other, 1);
            assertThat(received)
                    .anySatisfy(
                            payload ->
                                    assertThat(payload)
                                            .contains("\"cache\":\"identities\"")
                                            .contains(patient.subjectValue()));

            // A refused change announces nothing: the transaction never commits.
            perform(
                            post("/api/admin/users/" + patientId + "/deactivate")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"reason\": \"Again\"}"),
                            admin)
                    .andExpect(status().isConflict());
            assertThat(receive(other, 0)).isEmpty();
        }
    }

    @Test
    void anEvictionFromAnotherInstanceRemovesTheEntryHere() throws Exception {
        TestTokens patient = TestTokens.token();
        String token = onboard(patient);
        perform(get("/api/assessments"), token).andExpect(status().isOk());
        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isPresent();
        await().atMost(Duration.ofSeconds(10)).until(cluster::isListening);
        long remoteBefore = identities().remoteEvictions();

        jdbcTemplate.queryForList(
                "SELECT pg_notify(?, ?)",
                ClusterCacheInvalidation.CHANNEL,
                "{\"origin\":\"another-replica\",\"cache\":\"identities\",\"key\":\""
                        + patient.subjectValue()
                        + "\"}");

        await().atMost(Duration.ofSeconds(10))
                .until(
                        () ->
                                registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())
                                        .isEmpty());
        assertThat(identities().remoteEvictions()).isEqualTo(remoteBefore + 1);
    }

    @Test
    void afterALostConnectionTheListenerEmptiesTheCachesAndListensAgain() throws Exception {
        TestTokens patient = TestTokens.token();
        String token = onboard(patient);
        perform(get("/api/assessments"), token).andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(10)).until(cluster::isListening);
        long resetsBefore = identities().resets();

        // Like a database failover: announcements sent while the listener was down are lost.
        jdbcTemplate.queryForList(
                "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE query = ?",
                "LISTEN " + ClusterCacheInvalidation.CHANNEL);

        await().atMost(Duration.ofSeconds(30))
                .until(() -> identities().resets() > resetsBefore && cluster.isListening());
        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isEmpty();
    }

    @Test
    void administratorsSeeTheCacheCounters() throws Exception {
        perform(get("/api/admin/caches"), adminToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("identities"))
                .andExpect(jsonPath("$[0].ttlSeconds").value(30))
                .andExpect(jsonPath("$[0].hitRate").isNumber());

        TestTokens patient = TestTokens.token();
        perform(get("/api/admin/caches"), onboard(patient)).andExpect(status().isForbidden());
    }

    @Test
    void ownAnnouncementsAndMalformedOnesAreIgnored() throws Exception {
        TestTokens patient = TestTokens.token();
        String token = onboard(patient);
        perform(get("/api/assessments"), token).andExpect(status().isOk());

        cluster.apply("not json");
        cluster.apply("{\"origin\":\"x\",\"cache\":\"unknown\",\"key\":\"k\"}");
        cluster.apply("{\"origin\":\"x\"}");

        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isPresent();

        cluster.apply("{\"origin\":\"x\",\"cache\":\"identities\"}");
        assertThat(registry.lookup(IdentityDirectory.CACHE, patient.subjectValue())).isEmpty();
    }

    // --- helpers -------------------------------------------------------------------------

    private CacheStatistics identities() {
        return registry.statistics().stream()
                .filter(stats -> stats.name().equals(IdentityDirectory.CACHE))
                .findFirst()
                .orElseThrow();
    }

    private static void listen(Connection connection) throws Exception {
        connection.setAutoCommit(true);
        try (Statement statement = connection.createStatement()) {
            statement.execute("LISTEN " + ClusterCacheInvalidation.CHANNEL);
        }
    }

    /** Waits for at least {@code atLeast} notifications, or about one second when 0. */
    private static List<String> receive(Connection connection, int atLeast) throws Exception {
        PGConnection notifications = connection.unwrap(PGConnection.class);
        List<String> received = new ArrayList<>();
        long deadline = System.currentTimeMillis() + (atLeast == 0 ? 1000 : 10_000);
        while (System.currentTimeMillis() < deadline
                && (atLeast == 0 || received.size() < atLeast)) {
            PGNotification[] batch = notifications.getNotifications(200);
            if (batch != null) {
                for (PGNotification notification : batch) {
                    received.add(notification.getParameter());
                }
            }
        }
        return received;
    }

    private String adminToken() {
        TestTokens session = TestTokens.token();
        String identity = session.subjectValue();
        userRepository.saveAndFlush(
                new Administrator(identity, identity + "@example.com", "Admin"));
        return session.build();
    }

    private String onboard(TestTokens session) throws Exception {
        String token = session.build();
        perform(onboarding(), token).andExpect(status().isCreated());
        return token;
    }

    private UUID idOf(TestTokens session) {
        return userRepository.findByIdentityId(session.subjectValue()).orElseThrow().getId();
    }

    private static MockHttpServletRequestBuilder onboarding() {
        return post("/api/me")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\": \"Ana Pop\", \"consentGranted\": true}");
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }
}
