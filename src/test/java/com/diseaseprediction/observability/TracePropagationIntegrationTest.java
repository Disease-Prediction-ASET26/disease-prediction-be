package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.TestcontainersConfiguration;
import com.diseaseprediction.service.prediction.PredictionClient;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.sdk.trace.SdkTracerProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@SpringBootTest(
        properties = {
            "app.tracing.enabled=true",
            "management.tracing.export.enabled=true",
            "management.tracing.sampling.probability=1.0"
        })
@AutoConfigureTracing
@Import(TestcontainersConfiguration.class)
class TracePropagationIntegrationTest {
    private static final AtomicReference<String> TRACEPARENT = new AtomicReference<>();
    private static final List<byte[]> EXPORTS = new ArrayList<>();
    private static final HttpServer STUB = startStub();

    @Autowired PredictionClient predictions;
    @Autowired Tracer tracer;
    @Autowired SdkTracerProvider provider;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("app.prediction.base-url", TracePropagationIntegrationTest::baseUrl);
        registry.add(
                "management.opentelemetry.tracing.export.otlp.endpoint",
                () -> baseUrl() + "/v1/traces");
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @Test
    void predictionClientPropagatesContextAndUsesTheSafeExporter() throws Exception {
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
            for (byte[] bytes : EXPORTS) {
                assertFalse(
                        new String(bytes, StandardCharsets.ISO_8859_1).contains("private-canary"));
            }
        }
    }

    private static String baseUrl() {
        return "http://127.0.0.1:" + STUB.getAddress().getPort();
    }

    private static HttpServer startStub() {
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
            server.createContext(
                    "/v1/traces",
                    exchange -> {
                        byte[] body = exchange.getRequestBody().readAllBytes();
                        synchronized (EXPORTS) {
                            EXPORTS.add(body);
                        }
                        exchange.sendResponseHeaders(200, 0);
                        exchange.close();
                    });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start test services", e);
        }
    }
}
