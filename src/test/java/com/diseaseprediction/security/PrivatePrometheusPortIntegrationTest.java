package com.diseaseprediction.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.TestcontainersConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class PrivatePrometheusPortIntegrationTest {
    private static final int MANAGEMENT_PORT = availablePort();

    @LocalServerPort int applicationPort;

    @Value("${management.server.port}")
    int managementPort;

    @DynamicPropertySource
    static void managementPort(DynamicPropertyRegistry registry) {
        registry.add("management.server.port", () -> MANAGEMENT_PORT);
    }

    @Test
    void scrapeRequiresTheSeparateManagementListener() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> mappedResponse =
                postJson(client, applicationPort, "/api/invitations/lookup", "{}");
        assertEquals(400, mappedResponse.statusCode());
        assertEquals(401, get(client, applicationPort, "/api/me").statusCode());
        assertEquals(
                401,
                get(client, applicationPort, "/private-canary?query=private-canary").statusCode());
        HttpResponse<String> privateResponse = get(client, managementPort, "/actuator/prometheus");
        assertEquals(200, privateResponse.statusCode());
        assertTrue(privateResponse.body().contains("jvm_memory"));
        assertTrue(privateResponse.body().contains("http_server_requests_seconds_bucket"));
        assertTrue(
                privateResponse
                        .body()
                        .lines()
                        .filter(line -> line.startsWith("http_server_requests_seconds_"))
                        .anyMatch(
                                line ->
                                        line.contains("method=\"POST\"")
                                                && line.contains("status=\"400\"")
                                                && line.contains(
                                                        "uri=\"/api/invitations/lookup\"")),
                "the mapped MVC request should have safe route labels in Prometheus; body="
                        + privateResponse.body());
        assertTrue(
                privateResponse
                        .body()
                        .lines()
                        .filter(line -> line.startsWith("http_server_requests_seconds_"))
                        .anyMatch(
                                line ->
                                        line.contains("method=\"GET\"")
                                                && line.contains("status=\"401\"")
                                                && line.contains("uri=\"/api/me\"")),
                "the route rejected before MVC mapping should retain its reviewed route; body="
                        + privateResponse.body());
        assertTrue(
                privateResponse
                        .body()
                        .lines()
                        .filter(line -> line.startsWith("http_server_requests_seconds_"))
                        .anyMatch(
                                line ->
                                        line.contains("method=\"GET\"")
                                                && line.contains("status=\"401\"")
                                                && line.contains("uri=\"/unmatched\"")),
                "an unapproved route should not expose request path segments; body="
                        + privateResponse.body());
        assertFalse(
                privateResponse
                        .body()
                        .lines()
                        .filter(line -> line.startsWith("http_server_requests_seconds_"))
                        .anyMatch(
                                line ->
                                        line.contains("method=\"GET\"")
                                                && line.contains("status=\"401\"")
                                                && line.contains("uri=\"UNKNOWN\"")),
                "security short-circuits should have a bounded URI tag; body="
                        + privateResponse.body());
        assertFalse(privateResponse.body().contains("private-canary"));
        assertEquals(401, get(client, applicationPort, "/actuator/prometheus").statusCode());
    }

    private static HttpResponse<String> postJson(
            HttpClient client, int port, String path, String body) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path)
            throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static int availablePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("No test port is available", e);
        }
    }
}
