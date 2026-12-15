package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

class SafeSpanExporterTest {
    @Test
    void preservesReviewedHttpRouteWhileRemovingSensitiveData() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("private-canary-name")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("http.request.method", "POST");
        original.setAttribute("http.route", "/api/assessments/{assessmentId}");
        original.setAttribute("url.path", "/api/assessments/private-canary-id");
        original.setAttribute("url.full", "https://example.test/?private-canary");
        original.setAttribute("http.target", "/api/assessments/private-canary-id?private=canary");
        original.setAttribute("db.statement", "SELECT private-canary");
        original.setAttribute("private.attribute", "private-canary");
        original.setAttribute("http.response.status_code", 500L);
        original.recordException(new RuntimeException("private-canary-exception"));
        original.setStatus(StatusCode.ERROR, "private-canary-error");
        String traceId = original.getSpanContext().getTraceId();
        original.end();

        assertEquals(1, destination.spans.size());
        SpanData span = destination.spans.getFirst();
        assertEquals(traceId, span.getTraceId());
        assertEquals(
                "development",
                span.getResource()
                        .getAttribute(AttributeKey.stringKey("deployment.environment.name")));
        assertEquals("POST /api/assessments/{assessmentId}", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                500L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.path")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.target")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("db.statement")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("private.attribute")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("", span.getStatus().getDescription());
        assertTrue(span.getEvents().isEmpty());
        assertTrue(span.getLinks().isEmpty());
        provider.close();
    }

    @Test
    void preservesReviewedHttpRouteWhenMethodIsMissing() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("POST /api/assessments/private-canary-id")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("http.route", "/api/assessments/{assessmentId}");
        original.setAttribute("url.path", "/api/assessments/private-canary-id");
        original.setAttribute("url.full", "https://example.test/api/assessments/private-canary-id");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("/api/assessments/{assessmentId}", span.getName());
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.path")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void namesKnownPredictionClientOperationsWithoutExportingTheirPathsOrUrls() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("POST https://private-host/predict/followup?private=canary")
                        .setSpanKind(SpanKind.CLIENT)
                        .startSpan();
        original.setAttribute("http.request.method", "POST");
        original.setAttribute("url.full", "http://private-host/predict/followup?private=canary");
        original.setAttribute("http.response.status_code", 200L);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST /predict/followup", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.path")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void preservesReviewedPredictionClientRoute() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("prediction.client")
                        .setSpanKind(SpanKind.CLIENT)
                        .startSpan();
        original.setAttribute("http.request.method", "POST");
        original.setAttribute("http.route", "/predict/followup");
        original.setAttribute("url.full", "http://private-host/predict/followup?private=canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST /predict/followup", span.getName());
        assertEquals(
                "/predict/followup",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void namesKnownPredictionClientPathWhenMethodIsMissing() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("private-canary-name")
                        .setSpanKind(SpanKind.CLIENT)
                        .startSpan();
        original.setAttribute("url.full", "https://private-host/predict/followup?private=canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("/predict/followup", span.getName());
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void usesGenericNameForUnknownRoutes() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("POST /api/users/private-canary?private=canary")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("http.request.method", "POST");
        original.setAttribute("http.route", "/api/users/private-canary");
        original.setAttribute("http.response.status_code", 404L);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST request", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertEquals(
                404L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void rejectsMethodsOutsideTheAllowlist() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("POST /api/assessments")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("http.request.method", "OTHER");
        original.setAttribute("http.route", "/api/assessments");
        original.setAttribute("http.response.status_code", 404L);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                "/api/assessments", span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertEquals(
                404L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertEquals("operation", span.getName());
        provider.close();
    }

    @Test
    void replacesUnrecognizedEnvironmentNames() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "private-canary")))
                        .build();
        provider.get("test").spanBuilder("test").startSpan().end();
        assertEquals(
                "unknown",
                destination
                        .spans
                        .getFirst()
                        .getResource()
                        .getAttribute(AttributeKey.stringKey("deployment.environment.name")));
        provider.close();
    }

    private static class CapturingExporter implements SpanExporter {
        final List<SpanData> spans = new ArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> data) {
            spans.addAll(data);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }
}
