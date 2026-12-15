package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.diseaseprediction.TestcontainersConfiguration;
import com.diseaseprediction.service.prediction.PredictionClient;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.sdk.trace.SdkTracerProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
@ExtendWith(OutputCaptureExtension.class)
class TracePropagationIntegrationTest {
    private static final String CANARY = "private-canary";
    private static final AtomicReference<String> TRACEPARENT = new AtomicReference<>();
    private static final List<byte[]> EXPORTS = new ArrayList<>();
    private static final AtomicReference<CollectorGate> GATE = new AtomicReference<>();
    private static final HttpServer PREDICTION_STUB = startPredictionStub();
    private static HttpServer collector = startCollector(0);
    private static final int COLLECTOR_PORT = collector.getAddress().getPort();

    @Autowired PredictionClient predictions;
    @Autowired Tracer tracer;
    @Autowired SdkTracerProvider provider;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("app.prediction.base-url", TracePropagationIntegrationTest::predictionBaseUrl);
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
            for (byte[] bytes : EXPORTS) {
                assertFalse(
                        new String(bytes, StandardCharsets.ISO_8859_1).contains("private-canary"));
            }
        }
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
}
