package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

import com.diseaseprediction.security.TraceActorInterceptor;

import io.micrometer.tracing.handler.TracingObservationHandler;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

class RequestCompletionLoggingFilterTest {
    private static final String SECRET = "private-canary";
    private static final String SUBJECT = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
    private static final String ACTOR = "usr_0123456789abcdef0123456789abcdef";
    private static final String LOGGER_NAME =
            "com.diseaseprediction.observability.request_completion";
    private final RequestCompletionLoggingFilter filter =
            new RequestCompletionLoggingFilter(OpenTelemetry.noop());

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void logsCanonicalFourHundredCompletionAndOnlySafeCorrelation() throws Exception {
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request =
                request("GET", "/api/assessments/" + SUBJECT + "?q=" + SECRET);
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments/{assessmentId}");
        request.setAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE, ACTOR);
        request.addHeader("Authorization", "Bearer " + SECRET);
        request.setParameter("email", "person@" + SECRET + ".test");
        request.setContent(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        MDC.put("traceId", "0123456789abcdef0123456789abcdef");
        MDC.put("spanId", "0123456789abcdef");
        MDC.put("untrusted", SECRET);
        MDC.put(TraceActorInterceptor.ATTRIBUTE, SUBJECT);
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            filter.doFilter(
                    request,
                    response,
                    (servletRequest, servletResponse) ->
                            ((HttpServletResponse) servletResponse).setStatus(404));

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=GET route=/api/assessments/\\{assessmentId} status=404 duration_ms=\\d+");
                                assertThat(event.getMDCPropertyMap())
                                        .containsEntry(
                                                "traceId", "0123456789abcdef0123456789abcdef")
                                        .containsEntry("spanId", "0123456789abcdef")
                                        .containsEntry(TraceActorInterceptor.ATTRIBUTE, ACTOR)
                                        .doesNotContainKey("untrusted");
                                assertThat(event.getThrowableProxy()).isNull();
                                assertThat(event.getFormattedMessage())
                                        .doesNotContain(SECRET)
                                        .doesNotContain(SUBJECT)
                                        .doesNotContain("person@");
                            });
            assertThat(MDC.get("untrusted")).isEqualTo(SECRET);
            assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isEqualTo(SUBJECT);
        } finally {
            detach(logger, events);
        }
    }

    @Test
    void logsServerFailuresAtErrorWithoutExceptionTextOrRequestData() throws Exception {
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request = request("POST", "/api/assessments?token=" + SECRET);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments");
        request.setContent(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            assertThatThrownBy(
                            () ->
                                    filter.doFilter(
                                            request,
                                            response,
                                            (servletRequest, servletResponse) -> {
                                                ((HttpServletResponse) servletResponse)
                                                        .setStatus(503);
                                                throw new jakarta.servlet.ServletException(
                                                        "wrapper-" + SECRET,
                                                        new IOException("exception-" + SECRET));
                                            }))
                    .hasMessage("wrapper-" + SECRET);

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=POST route=/api/assessments "
                                                        + "status=503 duration_ms=\\d+ "
                                                        + "error_category=request_exception "
                                                        + "error_type=java\\.io\\.IOException "
                                                        + "error_location=com\\.diseaseprediction\\.observability\\."
                                                        + "RequestCompletionLoggingFilterTest:[1-9][0-9]{0,5}")
                                        .doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });
        } finally {
            detach(logger, events);
        }
    }

    @Test
    void logsHandledServerResponseCategoryWhenNoThrowableWasCaptured() throws Exception {
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request = request("GET", "/api/assessments?token=" + SECRET);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(503);

        try {
            filter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=GET route=/api/assessments "
                                                        + "status=503 duration_ms=\\d+ "
                                                        + "error_category=handled_server_error")
                                        .doesNotContain(SECRET)
                                        .doesNotContain("actor_id=")
                                        .doesNotContain("error_type=")
                                        .doesNotContain("error_location=");
                                assertThat(event.getThrowableProxy()).isNull();
                            });
        } finally {
            detach(logger, events);
        }
    }

    @Test
    void replacesUnknownMethodAndRouteAndRejectsUnvalidatedActor() throws Exception {
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request = request("TRACE", "/api/users/" + SUBJECT + "?" + SECRET);
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/users/" + SUBJECT);
        request.setAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE, SUBJECT);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(401);

        try {
            filter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=unknown route=/unmatched status=401 duration_ms=\\d+")
                                        .doesNotContain(SECRET)
                                        .doesNotContain(SUBJECT);
                                assertThat(event.getMDCPropertyMap())
                                        .doesNotContainKey(TraceActorInterceptor.ATTRIBUTE);
                            });
        } finally {
            detach(logger, events);
        }
    }

    @Test
    void retainsCanonicalEndpointWhenSecurityRejectsBeforeMvcMapping() throws Exception {
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request =
                request("GET", "/api/assessments/" + SUBJECT + "?email=private@example.invalid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(401);

        try {
            filter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=GET route=/api/assessments/\\{assessmentId} status=401 duration_ms=\\d+")
                                        .doesNotContain(SUBJECT)
                                        .doesNotContain("actor_id=")
                                        .doesNotContain("private@example.invalid");
                            });
        } finally {
            detach(logger, events);
        }
    }

    @Test
    void createsSafeSampledServerSpanWithW3cParentWhenSpringObservationIsAbsent() throws Exception {
        List<SpanData> exported = new CopyOnWriteArrayList<>();
        SpanExporter capture = new CapturingExporter(exported);
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .setSampler(Sampler.alwaysOn())
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(capture, "development")))
                        .build();
        OpenTelemetry openTelemetry =
                OpenTelemetrySdk.builder()
                        .setTracerProvider(provider)
                        .setPropagators(
                                ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                        .build();
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(openTelemetry);
        String traceId = "0123456789abcdef0123456789abcdef";
        String parentSpanId = "0123456789abcdef";
        MockHttpServletRequest request =
                request("POST", "/api/assessments/" + SUBJECT + "?secret=" + SECRET);
        request.addHeader("traceparent", "00-" + traceId + "-" + parentSpanId + "-01");
        request.addHeader("Authorization", "Bearer " + SECRET);
        request.setContent(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments/{assessmentId}");
        request.setAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE, ACTOR);
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            assertThatThrownBy(
                            () ->
                                    tracedFilter.doFilter(
                                            request,
                                            response,
                                            (servletRequest, servletResponse) -> {
                                                java.util.concurrent.locks.LockSupport.parkNanos(
                                                        20_000_000L);
                                                ((HttpServletResponse) servletResponse)
                                                        .setStatus(503);
                                                throw new jakarta.servlet.ServletException(
                                                        "private exception " + SECRET,
                                                        new IOException("private cause " + SECRET));
                                            }))
                    .hasMessage("private exception " + SECRET);

            assertThat(exported).hasSize(1);
            SpanData span = exported.getFirst();
            assertThat(response.getHeader("X-Trace-Id")).isEqualTo(traceId);
            assertThat(span.getKind()).isEqualTo(SpanKind.SERVER);
            assertThat(span.getTraceId()).isEqualTo(traceId);
            assertThat(span.getParentSpanContext().getSpanId()).isEqualTo(parentSpanId);
            assertThat(span.getName()).isEqualTo("POST /api/assessments/{assessmentId}");
            assertThat(span.getEndEpochNanos()).isGreaterThan(span.getStartEpochNanos());
            assertThat(span.getStatus().getStatusCode())
                    .isEqualTo(io.opentelemetry.api.trace.StatusCode.ERROR);
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "http.request.method")))
                    .isEqualTo("POST");
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "http.route")))
                    .isEqualTo("/api/assessments/{assessmentId}");
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.longKey(
                                                    "http.response.status_code")))
                    .isEqualTo(503L);
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "enduser.pseudo.id")))
                    .isEqualTo(ACTOR);
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "exception.type")))
                    .isEqualTo("IOException");
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "exception.location")))
                    .startsWith(
                            "com.diseaseprediction.observability.RequestCompletionLoggingFilterTest:");
            assertThat(span.getEvents()).isEmpty();
            assertThat(span.toString())
                    .doesNotContain(SECRET)
                    .doesNotContain(SUBJECT)
                    .doesNotContain("Authorization")
                    .doesNotContain("private exception");
        } finally {
            provider.close();
        }
    }

    @Test
    void doesNotReturnAnUnsampledInboundTraceId() throws Exception {
        SdkTracerProvider provider =
                SdkTracerProvider.builder().setSampler(Sampler.alwaysOff()).build();
        OpenTelemetry openTelemetry =
                OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(openTelemetry);
        String inboundTraceId = "0123456789abcdef0123456789abcdef";
        MockHttpServletRequest request = request("GET", "/api/assessments");
        request.addHeader("traceparent", "00-" + inboundTraceId + "-0123456789abcdef-01");
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            tracedFilter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(response.getHeader("X-Trace-Id")).isNull();
        } finally {
            provider.close();
        }
    }

    @Test
    void returnsTheSampledServerSpanIdInsteadOfAnArbitraryRequestHeader() throws Exception {
        List<SpanData> exported = new CopyOnWriteArrayList<>();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .setSampler(Sampler.alwaysOn())
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(
                                                new CapturingExporter(exported), "development")))
                        .build();
        OpenTelemetry openTelemetry =
                OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(openTelemetry);
        MockHttpServletRequest request = request("GET", "/api/assessments");
        request.addHeader("X-Trace-Id", SECRET);
        request.addHeader("traceparent", "malformed-parent");
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            tracedFilter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(exported).hasSize(1);
            assertThat(response.getHeader("X-Trace-Id"))
                    .matches("[0-9a-f]{32}")
                    .isEqualTo(exported.getFirst().getTraceId())
                    .isNotEqualTo(SECRET);
        } finally {
            provider.close();
        }
    }

    @Test
    void usesFixedUnmatchedRouteForUnknownRequestsInLogsAndSpans() throws Exception {
        List<SpanData> exported = new CopyOnWriteArrayList<>();
        SpanExporter capture = new CapturingExporter(exported);
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .setSampler(Sampler.alwaysOn())
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(capture, "development")))
                        .build();
        OpenTelemetry openTelemetry =
                OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(openTelemetry);
        Logger logger = logger();
        Events events = attach(logger);
        MockHttpServletRequest request =
                request("GET", "/private-canary/person@example.invalid?query=" + SECRET);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(404);

        try {
            tracedFilter.doFilter(request, response, (servletRequest, servletResponse) -> {});

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event ->
                                    assertThat(event.getFormattedMessage())
                                            .matches(
                                                    "Request completed method=GET route=/unmatched "
                                                            + "status=404 duration_ms=\\d+")
                                            .doesNotContain("private-canary")
                                            .doesNotContain("person@example.invalid")
                                            .doesNotContain(SECRET));
            assertThat(exported).hasSize(1);
            SpanData span = exported.getFirst();
            assertThat(span.getName()).isEqualTo("GET /unmatched");
            assertThat(
                            span.getAttributes()
                                    .get(
                                            io.opentelemetry.api.common.AttributeKey.stringKey(
                                                    "http.route")))
                    .isEqualTo(SafeHttpRoutes.UNMATCHED_ROUTE);
            assertThat(span.getAttributes().toString())
                    .doesNotContain("private-canary")
                    .doesNotContain("person@example.invalid")
                    .doesNotContain(SECRET);
        } finally {
            detach(logger, events);
            provider.close();
        }
    }

    @Test
    void annotatesTheServerSpanStoredOnItsObservationInsteadOfTheCurrentNestedSpan()
            throws Exception {
        List<SpanData> exported = new CopyOnWriteArrayList<>();
        SdkTracerProvider provider =
                SdkTracerProvider.builder()
                        .setSampler(Sampler.alwaysOn())
                        .addSpanProcessor(
                                SimpleSpanProcessor.create(
                                        new SafeSpanExporter(
                                                new CapturingExporter(exported), "local")))
                        .build();
        OpenTelemetry openTelemetry =
                OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        var nestedSpan =
                openTelemetry
                        .getTracer("test")
                        .spanBuilder("nested operation")
                        .setSpanKind(SpanKind.INTERNAL)
                        .startSpan();
        io.micrometer.tracing.Span observationSpan = mock(io.micrometer.tracing.Span.class);
        when(observationSpan.isNoop()).thenReturn(false);
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(openTelemetry);
        MockHttpServletRequest request = request("GET", "/api/assessments/" + SUBJECT);
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments/{assessmentId}");
        MockHttpServletResponse response = new MockHttpServletResponse();
        var observation =
                new org.springframework.http.server.observation.ServerRequestObservationContext(
                        request, response);
        var tracingContext =
                observation.computeIfAbsent(
                        TracingObservationHandler.TracingContext.class,
                        ignored -> new TracingObservationHandler.TracingContext());
        tracingContext.setSpan(observationSpan);
        request.setAttribute(
                org.springframework.web.filter.ServerHttpObservationFilter
                        .CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE,
                observation);

        try (var ignored = nestedSpan.makeCurrent()) {
            tracedFilter.doFilter(
                    request,
                    response,
                    (servletRequest, servletResponse) ->
                            ((HttpServletResponse) servletResponse).setStatus(400));
        } finally {
            nestedSpan.end();
            provider.close();
        }

        verify(observationSpan).tag("method", "GET");
        verify(observationSpan).tag("uri", "/api/assessments/{assessmentId}");
        verify(observationSpan).tag("status", 400L);
        verify(observationSpan).name("GET /api/assessments/{assessmentId}");
        verify(observationSpan, never()).end();
        assertThat(exported).hasSize(1);
        assertThat(exported.getFirst().getKind()).isEqualTo(SpanKind.INTERNAL);
        assertThat(exported.getFirst().getName()).isEqualTo("operation");
    }

    @Test
    void annotatesWithTheRootCauseAndRethrowsTheServletWrapper() throws Exception {
        io.micrometer.tracing.Span observationSpan = mock(io.micrometer.tracing.Span.class);
        when(observationSpan.isNoop()).thenReturn(false);
        RequestCompletionLoggingFilter tracedFilter =
                new RequestCompletionLoggingFilter(OpenTelemetry.noop());
        MockHttpServletRequest request = request("GET", "/api/assessments");
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/assessments");
        var observation =
                new org.springframework.http.server.observation.ServerRequestObservationContext(
                        request, response);
        var tracingContext =
                observation.computeIfAbsent(
                        TracingObservationHandler.TracingContext.class,
                        ignored -> new TracingObservationHandler.TracingContext());
        tracingContext.setSpan(observationSpan);
        request.setAttribute(
                org.springframework.web.filter.ServerHttpObservationFilter
                        .CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE,
                observation);
        RuntimeException cause = new IllegalStateException("private failure detail");
        ServletException wrapper = new ServletException("private wrapper detail", cause);

        assertThatThrownBy(
                        () ->
                                tracedFilter.doFilter(
                                        request,
                                        response,
                                        (servletRequest, servletResponse) -> {
                                            throw wrapper;
                                        }))
                .isSameAs(wrapper);

        verify(observationSpan).error(cause);
        org.mockito.ArgumentCaptor<String> location =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(observationSpan)
                .tag(org.mockito.ArgumentMatchers.eq("exception.location"), location.capture());
        assertThat(location.getValue())
                .matches(
                        "com\\.diseaseprediction\\.observability\\.RequestCompletionLoggingFilterTest:[1-9][0-9]*");
        verify(observationSpan).tag("status", 500L);
    }

    private static MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    private static Logger logger() {
        return (Logger) LoggerFactory.getLogger(LOGGER_NAME);
    }

    private static Events attach(Logger logger) {
        Events events = new Events();
        events.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
        events.start();
        logger.addAppender(events);
        return events;
    }

    private static void detach(Logger logger, Events events) {
        logger.detachAppender(events);
        events.stop();
    }

    private static final class CapturingExporter implements SpanExporter {
        private final List<SpanData> spans;

        private CapturingExporter(List<SpanData> spans) {
            this.spans = spans;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            this.spans.addAll(new ArrayList<>(spans));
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

    private static final class Events extends AppenderBase<ILoggingEvent> {
        private final List<ILoggingEvent> records = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            records.add(event);
        }
    }
}
