package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void removesSensitiveNamesAttributesEventsAndErrorMessages() {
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
        original.setAttribute("url.full", "https://example.test/?private-canary");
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
        assertEquals("POST request", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                500L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("", span.getStatus().getDescription());
        assertTrue(span.getEvents().isEmpty());
        assertTrue(span.getLinks().isEmpty());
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
