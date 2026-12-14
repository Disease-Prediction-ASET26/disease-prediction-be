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
        assertEquals(
                401,
                get(client, applicationPort, "/private-canary?query=private-canary").statusCode());
        HttpResponse<String> privateResponse = get(client, managementPort, "/actuator/prometheus");
        assertEquals(200, privateResponse.statusCode());
        assertTrue(privateResponse.body().contains("jvm_memory"));
        assertTrue(privateResponse.body().contains("http_server_requests_seconds_bucket"));
        assertFalse(privateResponse.body().contains("private-canary"));
        assertEquals(401, get(client, applicationPort, "/actuator/prometheus").statusCode());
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
