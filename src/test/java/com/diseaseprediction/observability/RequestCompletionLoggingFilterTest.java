package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

import com.diseaseprediction.security.TraceActorInterceptor;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

class RequestCompletionLoggingFilterTest {
    private static final String SECRET = "private-canary";
    private static final String SUBJECT = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";
    private static final String ACTOR = "usr_0123456789abcdef0123456789abcdef";
    private static final String LOGGER_NAME =
            "com.diseaseprediction.observability.request_completion";
    private final RequestCompletionLoggingFilter filter = new RequestCompletionLoggingFilter();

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
                                                throw new IOException("exception-" + SECRET);
                                            }))
                    .hasMessage("exception-" + SECRET);

            assertThat(events.records)
                    .singleElement()
                    .satisfies(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                                assertThat(event.getFormattedMessage())
                                        .matches(
                                                "Request completed method=POST route=/api/assessments status=503 duration_ms=\\d+")
                                        .doesNotContain(SECRET);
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
                                                "Request completed method=unknown route=unknown status=401 duration_ms=\\d+")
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
                                        .doesNotContain("private@example.invalid");
                            });
        } finally {
            detach(logger, events);
        }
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

    private static final class Events extends AppenderBase<ILoggingEvent> {
        private final List<ILoggingEvent> records = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            records.add(event);
        }
    }
}
