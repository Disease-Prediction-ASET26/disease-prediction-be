package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.TestcontainersConfiguration;
import com.diseaseprediction.security.FakeHanko;
import com.diseaseprediction.security.TestTokens;
import com.diseaseprediction.service.prediction.PredictionClient;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.sdk.trace.SdkTracerProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.tracing.enabled=true",
            "management.tracing.export.enabled=true",
            "management.tracing.sampling.probability=1.0",
            "management.server.port=0"
        })
@AutoConfigureTracing
@Import({
    TestcontainersConfiguration.class,
    TracePropagationIntegrationTest.TraceActorLogProbe.class,
    TracePropagationIntegrationTest.TraceFailureProbe.class,
    TracePropagationIntegrationTest.RequestSpanTestConfiguration.class
})
@ExtendWith(OutputCaptureExtension.class)
class TracePropagationIntegrationTest {
    private static final String CANARY = "private-canary";
    private static final AtomicReference<String> TRACEPARENT = new AtomicReference<>();
    private static final List<byte[]> EXPORTS = new ArrayList<>();
    private static final AtomicReference<CollectorGate> GATE = new AtomicReference<>();
    private static final java.util.concurrent.atomic.AtomicBoolean SERVER_OBSERVATION_SEEN =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final HttpServer PREDICTION_STUB = startPredictionStub();
    private static HttpServer collector = startCollector(0);
    private static final int COLLECTOR_PORT = collector.getAddress().getPort();

    @Autowired PredictionClient predictions;
    @Autowired Tracer tracer;
    @Autowired SdkTracerProvider provider;
    @Autowired MeterRegistry meterRegistry;
    @LocalServerPort int applicationPort;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("app.prediction.base-url", TracePropagationIntegrationTest::predictionBaseUrl);
        FakeHanko hanko = FakeHanko.get();
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> FakeHanko.ISSUER);
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> hanko.baseUrl() + "/.well-known/jwks.json");
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.audiences", () -> FakeHanko.AUDIENCE);
        registry.add("app.auth.hanko.api-url", hanko::baseUrl);
        registry.add(
                "management.opentelemetry.tracing.export.otlp.endpoint",
                () -> "http://127.0.0.1:" + COLLECTOR_PORT + "/v1/traces");
    }

    @AfterAll
    static void stopStubs() {
        PREDICTION_STUB.stop(0);
        if (collector != null) {
            collector.stop(0);
        }
    }

    @Test
    void predictionClientPropagatesContextAndUsesTheSafeExporter() throws Exception {
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        Span parent = tracer.nextSpan().name("private-canary-parent").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(parent)) {
            predictions.predict("private-canary-symptoms", List.of());
        } finally {
            parent.end();
        }
        String header = TRACEPARENT.get();
        assertNotNull(header);
        String[] parts = header.split("-");
        assertEquals(parent.context().traceId(), parts[1]);
        assertFalse(parent.context().spanId().equals(parts[2]));
        assertEquals(1, Integer.parseInt(parts[3], 16) & 1);
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            assertFalse(EXPORTS.isEmpty());
            assertTrue(
                    EXPORTS.stream().anyMatch(bytes -> containsSpanName(bytes, "POST /predict")),
                    "the sanitized AI client span should retain its fixed operation name; "
                            + "exported spans="
                            + exportedSpanNames(EXPORTS));
            assertEquals(
                    1,
                    allSpans(EXPORTS).stream()
                            .filter(span -> span.getName().equals("POST /predict"))
                            .count(),
                    "one HTTP request should produce one AI client span; exported spans="
                            + exportedSpanNames(EXPORTS));
            for (byte[] bytes : EXPORTS) {
                assertFalse(
                        new String(bytes, StandardCharsets.ISO_8859_1).contains("private-canary"));
            }
        }
    }

    @Test
    void realMvcRequestUsesItsReviewedRouteInTheExportedTrace(CapturedOutput output)
            throws Exception {
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        SERVER_OBSERVATION_SEEN.set(false);

        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + applicationPort
                                                + "/api/invitations/lookup"))
                        .header(
                                "traceparent",
                                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build();
        HttpResponse<Void> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

        assertEquals(400, response.statusCode());
        assertEquals(
                "0123456789abcdef0123456789abcdef",
                response.headers().firstValue("X-Trace-Id").orElseThrow());
        assertTrue(SERVER_OBSERVATION_SEEN.get(), "Boot's servlet observation filter was active");
        var requestTimer =
                meterRegistry
                        .find("http.server.requests")
                        .tags("method", "POST", "uri", "/api/invitations/lookup", "status", "400")
                        .timer();
        assertNotNull(requestTimer, "the servlet observation must retain endpoint metrics");
        assertTrue(requestTimer.count() > 0);
        assertTrue(
                output.getAll()
                        .contains(
                                "Request completed method=POST route=/api/invitations/lookup status=400 duration_ms="));
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            io.opentelemetry.proto.trace.v1.Span span =
                    findSpan(EXPORTS, "POST /api/invitations/lookup");
            assertEquals("POST /api/invitations/lookup", span.getName());
            assertEquals(
                    io.opentelemetry.proto.trace.v1.Span.SpanKind.SPAN_KIND_SERVER, span.getKind());
            assertEquals(
                    "0123456789abcdef0123456789abcdef",
                    HexFormat.of().formatHex(span.getTraceId().toByteArray()));
            assertEquals(
                    "0123456789abcdef",
                    HexFormat.of().formatHex(span.getParentSpanId().toByteArray()));
            assertEquals(
                    1,
                    allSpans(EXPORTS).stream()
                            .filter(candidate -> candidate.getTraceId().equals(span.getTraceId()))
                            .filter(
                                    candidate ->
                                            candidate.getKind()
                                                    == io.opentelemetry.proto.trace.v1.Span.SpanKind
                                                            .SPAN_KIND_SERVER)
                            .count());
            assertTrue(span.getEndTimeUnixNano() > span.getStartTimeUnixNano());
            assertTrue(
                    span.getEndTimeUnixNano() - span.getStartTimeUnixNano() >= 100_000_000L,
                    "the SERVER span should include the test-only downstream delay");
            assertEquals(
                    Set.of("http.request.method", "http.route", "http.response.status_code"),
                    span.getAttributesList().stream()
                            .map(KeyValue::getKey)
                            .collect(java.util.stream.Collectors.toSet()));
            assertEquals("POST", stringAttribute(span, "http.request.method"));
            assertEquals("/api/invitations/lookup", stringAttribute(span, "http.route"));
            assertEquals(400L, longAttribute(span, "http.response.status_code"));
            for (byte[] bytes : EXPORTS) {
                assertFalse(
                        new String(bytes, StandardCharsets.ISO_8859_1).contains("request.body"));
            }
        }
    }

    @Test
    void realServerErrorExportsOnlyTheExceptionSimpleName(CapturedOutput output) throws Exception {
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        FakeHanko.get().reset();
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        String email = "private-canary@example.test";
        String token = TestTokens.token().subject(subject).email(email, true).build();

        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + applicationPort
                                                + "/test/observability/failure"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .GET()
                        .build();
        HttpResponse<Void> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

        assertEquals(500, response.statusCode());
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            var span = findSpan(EXPORTS, "GET /unmatched");
            assertEquals(
                    Set.of(
                            "http.request.method",
                            "http.route",
                            "http.response.status_code",
                            "enduser.pseudo.id",
                            "error.type",
                            "exception.type",
                            "exception.location"),
                    span.getAttributesList().stream()
                            .map(KeyValue::getKey)
                            .collect(java.util.stream.Collectors.toSet()));
            assertEquals("GET", stringAttribute(span, "http.request.method"));
            assertEquals("/unmatched", stringAttribute(span, "http.route"));
            assertEquals(500L, longAttribute(span, "http.response.status_code"));
            assertEquals("500", stringAttribute(span, "error.type"));
            assertEquals("SyntheticFailure", stringAttribute(span, "exception.type"));
            assertTrue(
                    stringAttribute(span, "exception.location")
                            .matches(
                                    "com\\.diseaseprediction\\.observability\\.TracePropagationIntegrationTest"
                                            + "\\$TraceFailureProbe:[1-9][0-9]*"));
            assertTrue(stringAttribute(span, "enduser.pseudo.id").matches("usr_[0-9a-f]{32}"));
            for (byte[] bytes : EXPORTS) {
                String exported = new String(bytes, StandardCharsets.ISO_8859_1);
                assertFalse(exported.contains(CANARY));
                assertFalse(exported.contains(subject));
                assertFalse(exported.contains(email));
                assertFalse(exported.contains(token));
            }
        }
        assertFalse(output.getAll().contains(CANARY));
        assertFalse(output.getAll().contains(subject));
        assertFalse(output.getAll().contains(email));
        assertFalse(output.getAll().contains(token));
    }

    @Test
    void authenticatedMvcTraceContainsOnlyTheKeyedPseudonymousActor(CapturedOutput output)
            throws Exception {
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        FakeHanko.get().reset();
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        String email = "private-canary@example.test";
        String token = TestTokens.token().subject(subject).email(email, true).build();

        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + applicationPort + "/api/me"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .GET()
                        .build();
        HttpResponse<Void> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

        assertEquals(404, response.statusCode());
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            var span = findSpan(EXPORTS, "GET /api/me");
            String pseudonym = stringAttribute(span, "enduser.pseudo.id");
            assertTrue(pseudonym.matches("usr_[0-9a-f]{32}"));
            assertFalse(pseudonym.contains(subject));
            assertTrue(
                    output.getAll()
                            .contains(
                                    "Request completed method=GET route=/api/me status=404 duration_ms="));
            assertTrue(output.getAll().contains("actor_id=" + pseudonym));
            assertEquals(
                    Set.of(
                            "http.request.method",
                            "http.route",
                            "http.response.status_code",
                            "enduser.pseudo.id"),
                    span.getAttributesList().stream()
                            .map(KeyValue::getKey)
                            .collect(java.util.stream.Collectors.toSet()));
            for (byte[] bytes : EXPORTS) {
                String exported = new String(bytes, StandardCharsets.ISO_8859_1);
                assertFalse(exported.contains(subject));
                assertFalse(exported.contains(email));
                assertFalse(exported.contains(token));
            }
        }
        assertFalse(output.getAll().contains(subject));
        assertFalse(output.getAll().contains(email));
        assertFalse(output.getAll().contains(token));
    }

    @Test
    void requestLogCorrelationContainsOnlyThePseudonymousActor(CapturedOutput output)
            throws Exception {
        TraceActorLogProbe.OBSERVED_ACTOR.set(null);
        FakeHanko.get().reset();
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        String email = "private-canary@example.test";
        String token = TestTokens.token().subject(subject).email(email, true).build();

        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + applicationPort
                                                + "/test/observability/actor"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .GET()
                        .build();
        HttpResponse<Void> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

        assertEquals(200, response.statusCode());
        String pseudonym = TraceActorLogProbe.OBSERVED_ACTOR.get();
        assertNotNull(pseudonym);
        assertTrue(pseudonym.matches("usr_[0-9a-f]{32}"));
        assertTrue(output.getAll().contains("actor_id=" + pseudonym));
        assertFalse(output.getAll().contains(subject));
        assertFalse(output.getAll().contains(email));
        assertFalse(output.getAll().contains(token));
    }

    @Test
    void anonymousRequestDoesNotEmitAnEmptyActorCorrelation(CapturedOutput output)
            throws Exception {
        FakeHanko.get().reset();

        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + applicationPort + "/api/me"))
                        .GET()
                        .build();
        HttpResponse<Void> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

        assertTrue(response.statusCode() >= 400 && response.statusCode() < 500);
        assertTrue(output.getAll().contains("route=/api/me"));
        assertFalse(output.getAll().contains("actor_id="));
    }

    @Test
    void clientTelemetryIsStrictAuthenticatedAndExportsItsSuccessfulStatus(CapturedOutput output)
            throws Exception {
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        FakeHanko.get().reset();
        String subject = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
        String email = "private-canary@example.test";
        String token = TestTokens.token().subject(subject).email(email, true).build();
        String route = "/api/telemetry/client-errors";

        HttpResponse<Void> unauthenticatedProfile =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + "/api/me"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.discarding());
        assertEquals(401, unauthenticatedProfile.statusCode());
        var unauthorizedProfileTimer =
                meterRegistry
                        .find("http.server.requests")
                        .tags("method", "GET", "uri", "/api/me", "status", "401")
                        .timer();
        assertNotNull(
                unauthorizedProfileTimer,
                "the unauthenticated profile route metric must keep its reviewed route");
        assertTrue(unauthorizedProfileTimer.count() > 0);

        HttpResponse<String> unauthenticated =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, unauthenticated.statusCode());

        HttpResponse<String> extraField =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"react_uncaught\","
                                                                + "\"error_type\":\"TypeError\","
                                                                + "\"route_group\":\"PATIENT\","
                                                                + "\"diagnostic\":\""
                                                                + CANARY
                                                                + "\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, extraField.statusCode());
        assertTrue(extraField.body().isEmpty());
        assertFalse(output.getAll().contains(CANARY));

        HttpResponse<String> unknownEnum =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"unknown_kind\","
                                                                + "\"error_type\":\"TypeError\","
                                                                + "\"route_group\":\"PATIENT\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, unknownEnum.statusCode());
        assertTrue(unknownEnum.body().isEmpty());

        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        HttpResponse<String> accepted =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"react_uncaught\","
                                                                + "\"error_type\":\"TypeError\","
                                                                + "\"route_group\":\"PATIENT\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, accepted.statusCode());
        assertTrue(accepted.body().isEmpty());
        var clientErrorCounter =
                meterRegistry
                        .find("disease_prediction_client_errors")
                        .tags("kind", "react_uncaught", "route_group", "PATIENT")
                        .counter();
        assertNotNull(clientErrorCounter);
        assertEquals(1.0, clientErrorCounter.count());
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());

        String pseudonym;
        synchronized (EXPORTS) {
            var span = findSpan(EXPORTS, "POST " + route);
            assertEquals(204L, longAttribute(span, "http.response.status_code"));
            assertEquals(route, stringAttribute(span, "http.route"));
            pseudonym = stringAttribute(span, "enduser.pseudo.id");
            assertTrue(pseudonym.matches("usr_[0-9a-f]{32}"));
            assertEquals(
                    Set.of(
                            "http.request.method",
                            "http.route",
                            "http.response.status_code",
                            "enduser.pseudo.id"),
                    span.getAttributesList().stream()
                            .map(KeyValue::getKey)
                            .collect(java.util.stream.Collectors.toSet()));
            for (byte[] bytes : EXPORTS) {
                String exported = new String(bytes, StandardCharsets.ISO_8859_1);
                assertFalse(exported.contains(CANARY));
                assertFalse(exported.contains(subject));
                assertFalse(exported.contains(email));
                assertFalse(exported.contains(token));
            }
            assertTrue(
                    output.getAll()
                            .contains(
                                    "Client error observed kind=react_uncaught error_type=TypeError "
                                            + "route_group=PATIENT actor_id="
                                            + pseudonym));
        }

        // The exact payload the frontend sends when the failed response had no valid trace ID.
        HttpResponse<String> unlinkedApiError =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"api_server_error\","
                                                                + "\"error_type\":\"UNKNOWN\","
                                                                + "\"route_group\":\"PATIENT\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, unlinkedApiError.statusCode());
        assertTrue(unlinkedApiError.body().isEmpty());
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());

        String failedTraceId = "a123456789abcdef0123456789abcdef";
        synchronized (EXPORTS) {
            EXPORTS.clear();
        }
        HttpResponse<String> linkedApiError =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"api_server_error\","
                                                                + "\"error_type\":\"UNKNOWN\","
                                                                + "\"route_group\":\"PATIENT\","
                                                                + "\"failed_trace_id\":\""
                                                                + failedTraceId
                                                                + "\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, linkedApiError.statusCode());
        assertTrue(linkedApiError.body().isEmpty());
        var apiErrorCounter =
                meterRegistry
                        .find("disease_prediction_client_errors")
                        .tags("kind", "api_server_error", "route_group", "PATIENT")
                        .counter();
        assertNotNull(apiErrorCounter);
        assertEquals(2.0, apiErrorCounter.count());
        assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
        synchronized (EXPORTS) {
            var linkedTelemetrySpan = findSpan(EXPORTS, "POST " + route);
            assertNotEquals(failedTraceId, linkedTelemetrySpan.getTraceId());
            assertEquals(
                    Set.of(
                            "http.request.method",
                            "http.route",
                            "http.response.status_code",
                            "enduser.pseudo.id"),
                    linkedTelemetrySpan.getAttributesList().stream()
                            .map(KeyValue::getKey)
                            .collect(java.util.stream.Collectors.toSet()));
            for (byte[] bytes : EXPORTS) {
                String exported = new String(bytes, StandardCharsets.ISO_8859_1);
                assertFalse(exported.contains(failedTraceId));
                assertFalse(exported.contains(CANARY));
                assertFalse(exported.contains(subject));
                assertFalse(exported.contains(email));
                assertFalse(exported.contains(token));
            }
        }
        assertTrue(
                output.getAll()
                        .contains(
                                "Client error observed kind=api_server_error "
                                        + "error_type=UNKNOWN route_group=PATIENT actor_id="
                                        + pseudonym
                                        + " failed_trace_id="
                                        + failedTraceId));

        HttpResponse<String> invalidTraceId =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + applicationPort
                                                                + route))
                                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"kind\":\"api_server_error\","
                                                                + "\"error_type\":\"UNKNOWN\","
                                                                + "\"route_group\":\"PATIENT\","
                                                                + "\"failed_trace_id\":\""
                                                                + CANARY
                                                                + "\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, invalidTraceId.statusCode());
        assertFalse(output.getAll().contains(CANARY));

        assertFalse(output.getAll().contains(CANARY));
        assertFalse(output.getAll().contains(subject));
        assertFalse(output.getAll().contains(email));
        assertFalse(output.getAll().contains(token));
    }

    /** Exercises the prediction client directly, not authentication or assessment persistence. */
    @Test
    void predictionContinuesWhenCollectorIsUnavailableOrStalledAndExportRecovers(
            CapturedOutput output) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CollectorGate gate = new CollectorGate(new CountDownLatch(1), new CountDownLatch(1));
        try {
            assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isDone());
            synchronized (EXPORTS) {
                EXPORTS.clear();
            }

            collector.stop(0);
            collector = null;
            assertThrows(
                    IOException.class,
                    () -> {
                        try (Socket socket = new Socket()) {
                            socket.connect(new InetSocketAddress("127.0.0.1", COLLECTOR_PORT), 500);
                        }
                    });
            executor.submit(this::syntheticPrediction).get(2, TimeUnit.SECONDS);
            // Wait for the background exporter to process the stopped collector, not on the
            // prediction thread. The exporter is allowed to discard this span.
            assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isDone());

            collector = startCollector(COLLECTOR_PORT);
            GATE.set(gate);
            syntheticPrediction();
            Future<Boolean> flush =
                    executor.submit(
                            () -> provider.forceFlush().join(10, TimeUnit.SECONDS).isDone());
            assertTrue(gate.entered().await(5, TimeUnit.SECONDS), "export did not reach collector");
            // The collector remains blocked while a second prediction completes.
            executor.submit(this::syntheticPrediction).get(2, TimeUnit.SECONDS);
            assertFalse(flush.isDone(), "export stopped before prediction completed");
            GATE.set(null);
            gate.release().countDown();
            assertTrue(flush.get(10, TimeUnit.SECONDS));

            String recoveredTrace =
                    executor.submit(this::syntheticPrediction).get(2, TimeUnit.SECONDS);
            assertTrue(provider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess());
            ByteString expectedTrace = ByteString.copyFrom(HexFormat.of().parseHex(recoveredTrace));
            synchronized (EXPORTS) {
                assertTrue(EXPORTS.stream().anyMatch(bytes -> containsTrace(bytes, expectedTrace)));
                for (byte[] bytes : EXPORTS) {
                    assertFalse(new String(bytes, StandardCharsets.ISO_8859_1).contains(CANARY));
                }
            }
            assertFalse(
                    output.getAll().contains(CANARY), "synthetic input appeared in source logs");
        } finally {
            GATE.set(null);
            gate.release().countDown();
            if (collector == null) {
                collector = startCollector(COLLECTOR_PORT);
            }
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private String syntheticPrediction() {
        Span parent = tracer.nextSpan().name(CANARY + "-parent").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(parent)) {
            assertNotNull(predictions.predict(CANARY + "-symptoms", List.of()));
            return parent.context().traceId();
        } finally {
            parent.end();
        }
    }

    private static boolean containsTrace(byte[] data, ByteString expectedTrace) {
        try {
            ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(data);
            return request.getResourceSpansList().stream()
                    .flatMap(resource -> resource.getScopeSpansList().stream())
                    .flatMap(scope -> scope.getSpansList().stream())
                    .anyMatch(span -> span.getTraceId().equals(expectedTrace));
        } catch (InvalidProtocolBufferException e) {
            throw new AssertionError("Collector received invalid OTLP protobuf", e);
        }
    }

    private static boolean containsSpanName(byte[] data, String expectedName) {
        try {
            ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(data);
            return request.getResourceSpansList().stream()
                    .flatMap(resource -> resource.getScopeSpansList().stream())
                    .flatMap(scope -> scope.getSpansList().stream())
                    .anyMatch(span -> span.getName().equals(expectedName));
        } catch (InvalidProtocolBufferException e) {
            throw new AssertionError("Collector received invalid OTLP protobuf", e);
        }
    }

    private static io.opentelemetry.proto.trace.v1.Span findSpan(
            List<byte[]> exports, String expectedName) {
        for (byte[] data : exports) {
            try {
                for (var resource :
                        ExportTraceServiceRequest.parseFrom(data).getResourceSpansList()) {
                    for (var scope : resource.getScopeSpansList()) {
                        for (var span : scope.getSpansList()) {
                            if (span.getName().equals(expectedName)) {
                                return span;
                            }
                        }
                    }
                }
            } catch (InvalidProtocolBufferException e) {
                throw new AssertionError("Collector received invalid OTLP protobuf", e);
            }
        }
        throw new AssertionError(
                "Could not find span "
                        + expectedName
                        + "; exported spans="
                        + exportedSpanNames(exports));
    }

    private static List<io.opentelemetry.proto.trace.v1.Span> allSpans(List<byte[]> exports) {
        List<io.opentelemetry.proto.trace.v1.Span> spans = new ArrayList<>();
        for (byte[] data : exports) {
            try {
                for (var resource :
                        ExportTraceServiceRequest.parseFrom(data).getResourceSpansList()) {
                    for (var scope : resource.getScopeSpansList()) {
                        spans.addAll(scope.getSpansList());
                    }
                }
            } catch (InvalidProtocolBufferException e) {
                throw new AssertionError("Collector received invalid OTLP protobuf", e);
            }
        }
        return spans;
    }

    private static String stringAttribute(io.opentelemetry.proto.trace.v1.Span span, String name) {
        return span.getAttributesList().stream()
                .filter(attribute -> attribute.getKey().equals(name))
                .map(attribute -> attribute.getValue().getStringValue())
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing span attribute " + name));
    }

    private static long longAttribute(io.opentelemetry.proto.trace.v1.Span span, String name) {
        return span.getAttributesList().stream()
                .filter(attribute -> attribute.getKey().equals(name))
                .mapToLong(attribute -> attribute.getValue().getIntValue())
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing span attribute " + name));
    }

    private static List<String> exportedSpanNames(List<byte[]> exports) {
        return exports.stream()
                .flatMap(
                        data -> {
                            try {
                                return ExportTraceServiceRequest.parseFrom(data)
                                        .getResourceSpansList()
                                        .stream()
                                        .flatMap(resource -> resource.getScopeSpansList().stream())
                                        .flatMap(scope -> scope.getSpansList().stream())
                                        .map(span -> span.getName() + span.getAttributesList());
                            } catch (InvalidProtocolBufferException e) {
                                throw new AssertionError(
                                        "Collector received invalid OTLP protobuf", e);
                            }
                        })
                .toList();
    }

    private static String predictionBaseUrl() {
        return "http://127.0.0.1:" + PREDICTION_STUB.getAddress().getPort();
    }

    private static HttpServer startPredictionStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/predict",
                    exchange -> {
                        TRACEPARENT.set(exchange.getRequestHeaders().getFirst("traceparent"));
                        exchange.getRequestBody().readAllBytes();
                        byte[] response =
                                "{\"predictions\":[],\"active_symptoms\":[]}"
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, response.length);
                        exchange.getResponseBody().write(response);
                        exchange.close();
                    });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start test prediction service", e);
        }
    }

    private static HttpServer startCollector(int port) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            server.createContext(
                    "/v1/traces",
                    exchange -> {
                        byte[] body = exchange.getRequestBody().readAllBytes();
                        CollectorGate gate = GATE.get();
                        if (gate != null) {
                            gate.entered().countDown();
                            try {
                                gate.release().await(8, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        synchronized (EXPORTS) {
                            EXPORTS.add(body);
                        }
                        exchange.sendResponseHeaders(200, 0);
                        exchange.close();
                    });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start test collector", e);
        }
    }

    private record CollectorGate(CountDownLatch entered, CountDownLatch release) {}

    @org.springframework.web.bind.annotation.RestController
    static class TraceActorLogProbe {
        private static final org.slf4j.Logger LOG =
                org.slf4j.LoggerFactory.getLogger(TraceActorLogProbe.class);
        private static final AtomicReference<String> OBSERVED_ACTOR = new AtomicReference<>();

        @org.springframework.web.bind.annotation.GetMapping("/test/observability/actor")
        String logActor() {
            OBSERVED_ACTOR.set(org.slf4j.MDC.get("enduser.pseudo.id"));
            LOG.info("Trace actor correlation probe");
            return "ok";
        }
    }

    @org.springframework.web.bind.annotation.RestController
    static class TraceFailureProbe {
        @org.springframework.web.bind.annotation.GetMapping("/test/observability/failure")
        String fail() {
            throw new SyntheticFailure(CANARY + "-exception-message");
        }
    }

    private static final class SyntheticFailure extends RuntimeException {
        private SyntheticFailure(String message) {
            super(message);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RequestSpanTestConfiguration {
        @Bean
        FilterRegistrationBean<org.springframework.web.filter.OncePerRequestFilter>
                requestSpanDelayFilter() {
            org.springframework.web.filter.OncePerRequestFilter filter =
                    new org.springframework.web.filter.OncePerRequestFilter() {
                        @Override
                        protected void doFilterInternal(
                                jakarta.servlet.http.HttpServletRequest request,
                                jakarta.servlet.http.HttpServletResponse response,
                                jakarta.servlet.FilterChain chain)
                                throws jakarta.servlet.ServletException, IOException {
                            if ("/api/invitations/lookup".equals(request.getRequestURI())) {
                                SERVER_OBSERVATION_SEEN.set(
                                        org.springframework.web.filter.ServerHttpObservationFilter
                                                .findObservationContext(request)
                                                .isPresent());
                                try {
                                    Thread.sleep(200);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new jakarta.servlet.ServletException(interrupted);
                                }
                            }
                            chain.doFilter(request, response);
                        }
                    };
            var registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 3);
            return registration;
        }
    }
}
