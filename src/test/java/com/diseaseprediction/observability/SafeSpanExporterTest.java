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
import java.util.Set;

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
        original.setAttribute("error.type", "private-canary-error-type");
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
        assertEquals(
                "backend", span.getResource().getAttribute(AttributeKey.stringKey("service.name")));
        assertEquals("POST /api/assessments/{assessmentId}", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                500L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertEquals("500", span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.path")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.target")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("db.statement")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("private.attribute")));
        assertEquals(
                "RuntimeException",
                span.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("", span.getStatus().getDescription());
        assertTrue(span.getEvents().isEmpty());
        assertTrue(span.getLinks().isEmpty());
        provider.close();
    }

    @Test
    void canonicalizesServerPathWhenRouteIsMissingAndDropsSensitiveQuery() {
        String assessmentId = "123e4567-e89b-12d3-a456-426614174000";
        String sensitiveQuery = "email=private-canary@example.test";
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("GET /api/assessments/" + assessmentId)
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("http.request.method", "GET");
        original.setAttribute(
                "http.target", "/api/assessments/" + assessmentId + "?" + sensitiveQuery);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("GET /api/assessments/{assessmentId}", span.getName());
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertFalse(span.getName().contains(assessmentId));
        assertFalse(span.toString().contains(assessmentId));
        assertFalse(span.toString().contains(sensitiveQuery));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void canonicalizesRequestContextOnInternalSpringSpan() {
        String assessmentId = "123e4567-e89b-12d3-a456-426614174000";
        String sensitiveQuery = "symptom=private-canary";
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original = provider.get("test").spanBuilder("operation").startSpan();
        original.setAttribute("http.request.method", "POST");
        original.setAttribute(
                "url.path", "/api/assessments/" + assessmentId + "?" + sensitiveQuery);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST /api/assessments/{assessmentId}", span.getName());
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertFalse(span.toString().contains(assessmentId));
        assertFalse(span.toString().contains(sensitiveQuery));
        provider.close();
    }

    @Test
    void doesNotInferAnInternalRouteWithoutAReviewedHttpMethod() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original = provider.get("test").spanBuilder("operation").startSpan();
        original.setAttribute("url.path", "/api/assessments/private-canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("operation", span.getName());
        assertTrue(span.getAttributes().isEmpty());
        assertFalse(span.toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void retainsOnlySimpleExceptionTypeOnErrorSpans() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original = provider.get("test").spanBuilder("operation").startSpan();
        original.addEvent(
                "exception",
                io.opentelemetry.api.common.Attributes.of(
                        AttributeKey.stringKey("exception.type"),
                        "com.example.Outer$SyntheticFailure",
                        AttributeKey.stringKey("exception.message"),
                        "private-canary-message",
                        AttributeKey.stringKey("exception.stacktrace"),
                        "private-canary-stack",
                        AttributeKey.stringKey("cause"),
                        "private-canary-cause"));
        original.setStatus(StatusCode.ERROR, "private-canary-status-description");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals(
                Set.of("error.type", "exception.type"),
                span.getAttributes().asMap().keySet().stream()
                        .map(AttributeKey::getKey)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(
                "SyntheticFailure",
                span.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertEquals(
                "SyntheticFailure", span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertTrue(span.getEvents().isEmpty());
        assertEquals("", span.getStatus().getDescription());
        provider.close();
    }

    @Test
    void retainsApplicationExceptionLocationButDropsStackTraceContent() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original = provider.get("test").spanBuilder("operation").startSpan();
        original.addEvent(
                "exception",
                io.opentelemetry.api.common.Attributes.of(
                        AttributeKey.stringKey("exception.type"),
                        "com.diseaseprediction.service.AssessmentApiService$SyntheticFailure",
                        AttributeKey.stringKey("exception.message"),
                        "private-canary-name-and-diagnosis",
                        AttributeKey.stringKey("exception.stacktrace"),
                        "java.lang.RuntimeException: private-canary-diagnosis\n"
                                + "\tat org.springframework.web.Filter.doFilter(Filter.java:91)\n"
                                + "\tat com.diseaseprediction.service.AssessmentApiService.complete(AssessmentApiService.java:157)\n"
                                + "\tat com.diseaseprediction.web.AssessmentController.submit(AssessmentController.java:42)"));
        original.setStatus(StatusCode.ERROR, "private-canary-status-description");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals(
                Set.of("error.type", "exception.type", "exception.location"),
                span.getAttributes().asMap().keySet().stream()
                        .map(AttributeKey::getKey)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(
                "SyntheticFailure",
                span.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertEquals(
                "SyntheticFailure", span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertEquals(
                "com.diseaseprediction.service.AssessmentApiService:157",
                span.getAttributes().get(AttributeKey.stringKey("exception.location")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertFalse(span.getAttributes().toString().contains("AssessmentApiService.java"));
        assertTrue(span.getEvents().isEmpty());
        provider.close();
    }

    @Test
    void dropsExceptionTypeFromNonErrorSpansAndRejectsMalformedTypes() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span nonError = provider.get("test").spanBuilder("operation").startSpan();
        nonError.addEvent(
                "exception",
                io.opentelemetry.api.common.Attributes.of(
                        AttributeKey.stringKey("exception.type"), "RuntimeException"));
        nonError.end();

        Span malformed = provider.get("test").spanBuilder("operation").startSpan();
        malformed.addEvent(
                "exception",
                io.opentelemetry.api.common.Attributes.of(
                        AttributeKey.stringKey("exception.type"), "RuntimeException private"));
        malformed.setAttribute("error.type", "private-canary-error-type");
        malformed.setStatus(StatusCode.ERROR);
        malformed.end();

        assertTrue(destination.spans.get(0).getAttributes().isEmpty());
        assertTrue(destination.spans.get(1).getAttributes().isEmpty());
        assertFalse(destination.spans.get(1).getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void mapsMicrometerHttpTagsToCanonicalSafeAttributes() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("operation")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("method", "POST");
        original.setAttribute("uri", "/api/invitations/lookup");
        original.setAttribute("status", "400");
        original.setAttribute("request.body", "private-canary");
        original.setAttribute("url.full", "https://example.test/?private-canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST /api/invitations/lookup", span.getName());
        assertEquals(
                "POST", span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                "/api/invitations/lookup",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertEquals(
                400L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertEquals(
                Set.of("http.request.method", "http.route", "http.response.status_code"),
                span.getAttributes().asMap().keySet().stream()
                        .map(AttributeKey::getKey)
                        .collect(java.util.stream.Collectors.toSet()));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("method")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("uri")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("status")));
        provider.close();
    }

    @Test
    void mapsNumericMicrometerStatusToCanonicalSafeAttribute() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("operation")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("method", "GET");
        original.setAttribute("uri", "/api/me");
        original.setAttribute(AttributeKey.longKey("status"), 200L);
        original.setAttribute("request.body", "private-canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("GET /api/me", span.getName());
        assertEquals(
                200L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertEquals(
                Set.of("http.request.method", "http.route", "http.response.status_code"),
                span.getAttributes().asMap().keySet().stream()
                        .map(AttributeKey::getKey)
                        .collect(java.util.stream.Collectors.toSet()));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void rejectsUnreviewedMicrometerRouteAndMalformedMethodOrStatus() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span original =
                provider.get("test")
                        .spanBuilder("POST /api/invitations/private-canary")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        original.setAttribute("method", "post");
        original.setAttribute("uri", "/api/invitations/private-canary");
        original.setAttribute("status", "400 private-canary");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("operation", span.getName());
        assertTrue(span.getAttributes().isEmpty());
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void preservesOnlyStrictPseudonymousActorAttributes() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span valid = provider.get("test").spanBuilder("operation").startSpan();
        valid.setAttribute("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcdef");
        valid.setAttribute("enduser.id", "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8");
        valid.setAttribute("enduser.email", "private-canary@example.test");
        valid.end();

        Span malformed = provider.get("test").spanBuilder("operation").startSpan();
        malformed.setAttribute("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcde!");
        malformed.end();

        SpanData safeSpan = destination.spans.get(0);
        assertEquals(
                Set.of("enduser.pseudo.id"),
                safeSpan.getAttributes().asMap().keySet().stream()
                        .map(AttributeKey::getKey)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(
                "usr_0123456789abcdef0123456789abcdef",
                safeSpan.getAttributes().get(AttributeKey.stringKey("enduser.pseudo.id")));
        assertFalse(
                safeSpan.getAttributes()
                        .toString()
                        .contains("e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8"));
        assertFalse(safeSpan.getAttributes().toString().contains("private-canary@example.test"));
        assertTrue(destination.spans.get(1).getAttributes().isEmpty());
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
    void preservesReviewedHttpRouteWhenMethodIsInvalid() {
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
        original.setAttribute("http.request.method", "POST private-canary");
        original.setAttribute("http.route", "/api/assessments/{assessmentId}");
        original.setAttribute("url.path", "/api/assessments/private-canary-id");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("/api/assessments/{assessmentId}", span.getName());
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.request.method")));
        assertEquals(
                "/api/assessments/{assessmentId}",
                span.getAttributes().get(AttributeKey.stringKey("http.route")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void preservesOnlyExplicitlyApprovedBackendStageNames() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();
        Span approved =
                provider.get("test").spanBuilder("assessment.persistence.create").startSpan();
        approved.end();
        Span unapproved =
                provider.get("test")
                        .spanBuilder("assessment.persistence.private-canary")
                        .startSpan();
        unapproved.end();

        assertEquals("assessment.persistence.create", destination.spans.get(0).getName());
        assertEquals("operation", destination.spans.get(1).getName());
        assertTrue(destination.spans.stream().allMatch(span -> span.getAttributes().isEmpty()));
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
    void retainsOnlyTheMappedUpstreamStatusOnPredictionClientErrors() {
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
        original.setAttribute("http.route", "/predict");
        original.setAttribute("http.status_code", "422");
        original.setAttribute("url.full", "https://private-host/predict?private=canary");
        original.setStatus(StatusCode.ERROR);
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals("POST /predict", span.getName());
        assertEquals(
                422L, span.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertEquals("422", span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("http.status_code")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("url.full")));
        assertFalse(span.getAttributes().toString().contains("private-canary"));
        provider.close();
    }

    @Test
    void emitsOnlyServerErrorsAndUsesTheResponseStatusAsErrorType() {
        CapturingExporter destination = new CapturingExporter();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(destination, "development")))
                        .build();

        Span serverClientResponse =
                provider.get("test").spanBuilder("client").setSpanKind(SpanKind.SERVER).startSpan();
        serverClientResponse.setAttribute("http.response.status_code", 400L);
        serverClientResponse.setStatus(StatusCode.UNSET);
        serverClientResponse.end();

        Span serverError =
                provider.get("test").spanBuilder("server").setSpanKind(SpanKind.SERVER).startSpan();
        serverError.setAttribute("http.response.status_code", 503L);
        serverError.setStatus(StatusCode.ERROR);
        serverError.end();

        Span serverResponseFailure =
                provider.get("test")
                        .spanBuilder("server response failure")
                        .setSpanKind(SpanKind.SERVER)
                        .startSpan();
        serverResponseFailure.setAttribute("status", "502");
        serverResponseFailure.setStatus(StatusCode.UNSET);
        serverResponseFailure.end();
        assertNull(
                destination.spans.get(0).getAttributes().get(AttributeKey.stringKey("error.type")));
        assertEquals(
                "503",
                destination.spans.get(1).getAttributes().get(AttributeKey.stringKey("error.type")));
        assertEquals(StatusCode.ERROR, destination.spans.get(2).getStatus().getStatusCode());
        assertEquals(
                502L,
                destination
                        .spans
                        .get(2)
                        .getAttributes()
                        .get(AttributeKey.longKey("http.response.status_code")));
        assertEquals(
                "502",
                destination.spans.get(2).getAttributes().get(AttributeKey.stringKey("error.type")));
        provider.close();
    }

    @Test
    void usesOnlyTheSafeExceptionClassForTransportFailuresWithoutAnHttpStatus() {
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
        original.addEvent(
                "exception",
                io.opentelemetry.api.common.Attributes.of(
                        AttributeKey.stringKey("exception.type"),
                        "java.net.ConnectException",
                        AttributeKey.stringKey("exception.message"),
                        "private-canary-host refused connection"));
        original.setStatus(StatusCode.ERROR, "private-canary-status-description");
        original.end();

        SpanData span = destination.spans.getFirst();
        assertEquals(
                "ConnectException", span.getAttributes().get(AttributeKey.stringKey("error.type")));
        assertEquals(
                "ConnectException",
                span.getAttributes().get(AttributeKey.stringKey("exception.type")));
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
        assertEquals("/api/assessments", span.getName());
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
