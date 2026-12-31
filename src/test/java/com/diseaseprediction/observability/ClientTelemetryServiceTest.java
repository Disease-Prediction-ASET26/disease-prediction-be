package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

class ClientTelemetryServiceTest {

    @Test
    void acceptsNewBoundedRouteGroups() throws Exception {
        ClientTelemetryService service = new ClientTelemetryService(new SimpleMeterRegistry());
        JsonMapper json = JsonMapper.builder().build();

        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"react_uncaught\",\"error_type\":\"TypeError\","
                                                + "\"route_group\":\"ONBOARDING\"}")))
                .isTrue();
        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"browser_error\",\"error_type\":\"Error\","
                                                + "\"route_group\":\"ACCOUNT\"}")))
                .isTrue();
    }

    @Test
    void acceptsApiServerErrorsWithOneValidatedFailedTraceIdAndKeepsItOutOfMetrics()
            throws Exception {
        Logger logger =
                (Logger)
                        LoggerFactory.getLogger("com.diseaseprediction.observability.client_error");
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(events);
        MeterRegistry registry = new SimpleMeterRegistry();
        ClientTelemetryService service = new ClientTelemetryService(registry);
        JsonMapper json = JsonMapper.builder().build();
        String failedTraceId = "a123456789abcdef0123456789abcdef";

        try {
            assertThat(
                            service.accept(
                                    json.readTree(
                                            "{\"kind\":\"api_server_error\","
                                                    + "\"error_type\":\"UNKNOWN\","
                                                    + "\"route_group\":\"PATIENT\","
                                                    + "\"failed_trace_id\":\""
                                                    + failedTraceId
                                                    + "\"}")))
                    .isTrue();
            assertThat(events.list).hasSize(1);
            assertThat(events.list.getFirst().getLevel()).isEqualTo(Level.ERROR);
            assertThat(events.list.getFirst().getFormattedMessage())
                    .isEqualTo(
                            "Client error observed kind=api_server_error error_type=UNKNOWN "
                                    + "route_group=PATIENT actor_id=unknown failed_trace_id="
                                    + failedTraceId);
            var counter =
                    registry.find("disease_prediction_client_errors")
                            .tags("kind", "api_server_error", "route_group", "PATIENT")
                            .counter();
            assertThat(counter).isNotNull();
            assertThat(counter.count()).isEqualTo(1.0);
            assertThat(counter.getId().getTags())
                    .extracting("key")
                    .containsExactlyInAnyOrder("kind", "route_group");
            assertThat(registry.getMeters())
                    .flatExtracting(meter -> meter.getId().getTags())
                    .extracting(tag -> tag.getKey() + "=" + tag.getValue())
                    .doesNotContain("failed_trace_id=" + failedTraceId);
        } finally {
            logger.detachAppender(events);
            events.stop();
            logger.setLevel(previousLevel);
        }
    }

    @Test
    void acceptsApiServerErrorsWithoutAFailedTraceId() throws Exception {
        Logger logger =
                (Logger)
                        LoggerFactory.getLogger("com.diseaseprediction.observability.client_error");
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(events);
        MeterRegistry registry = new SimpleMeterRegistry();
        ClientTelemetryService service = new ClientTelemetryService(registry);
        JsonMapper json = JsonMapper.builder().build();

        try {
            assertThat(
                            service.accept(
                                    json.readTree(
                                            "{\"kind\":\"api_server_error\","
                                                    + "\"error_type\":\"UNKNOWN\","
                                                    + "\"route_group\":\"PATIENT\"}")))
                    .isTrue();
            assertThat(events.list).hasSize(1);
            assertThat(events.list.getFirst().getLevel()).isEqualTo(Level.ERROR);
            assertThat(events.list.getFirst().getFormattedMessage())
                    .isEqualTo(
                            "Client error observed kind=api_server_error error_type=UNKNOWN "
                                    + "route_group=PATIENT actor_id=unknown");
            var counter =
                    registry.find("disease_prediction_client_errors")
                            .tags("kind", "api_server_error", "route_group", "PATIENT")
                            .counter();
            assertThat(counter).isNotNull();
            assertThat(counter.count()).isEqualTo(1.0);
        } finally {
            logger.detachAppender(events);
            events.stop();
            logger.setLevel(previousLevel);
        }
    }

    @Test
    void rejectsMalformedOrMisplacedFailedTraceIds() throws Exception {
        ClientTelemetryService service = new ClientTelemetryService(new SimpleMeterRegistry());
        JsonMapper json = JsonMapper.builder().build();
        String prefix =
                "{\"kind\":\"api_server_error\",\"error_type\":\"UNKNOWN\","
                        + "\"route_group\":\"PATIENT\",\"failed_trace_id\":\"";
        String suffix = "\"}";

        for (String invalidTraceId :
                new String[] {
                    "00000000000000000000000000000000",
                    "A123456789abcdef0123456789abcdef",
                    "a123456789abcdef0123456789abcde",
                    "a123456789abcdef0123456789abcdef!"
                }) {
            assertThat(service.accept(json.readTree(prefix + invalidTraceId + suffix))).isFalse();
        }

        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"api_server_error\","
                                                + "\"error_type\":\"UNKNOWN\","
                                                + "\"route_group\":\"PATIENT\","
                                                + "\"failed_trace_id\":null}")))
                .isFalse();
        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"api_server_error\","
                                                + "\"error_type\":\"Error\","
                                                + "\"route_group\":\"PATIENT\"}")))
                .isFalse();
        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"react_uncaught\","
                                                + "\"error_type\":\"TypeError\","
                                                + "\"route_group\":\"PATIENT\","
                                                + "\"failed_trace_id\":\""
                                                + "a123456789abcdef0123456789abcdef\"}")))
                .isFalse();
        assertThat(
                        service.accept(
                                json.readTree(
                                        "{\"kind\":\"api_server_error\","
                                                + "\"error_type\":\"Error\","
                                                + "\"route_group\":\"PATIENT\","
                                                + "\"failed_trace_id\":\""
                                                + "a123456789abcdef0123456789abcdef\"}")))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"kind\":null,\"error_type\":\"Error\",\"route_group\":\"PATIENT\"}",
                "{\"kind\":1,\"error_type\":\"Error\",\"route_group\":\"PATIENT\"}",
                "{\"kind\":\"browser_error\",\"error_type\":null,\"route_group\":\"PATIENT\"}",
                "{\"kind\":\"browser_error\",\"error_type\":1,\"route_group\":\"PATIENT\"}",
                "{\"kind\":\"browser_error\",\"error_type\":\"Error\",\"route_group\":null}",
                "{\"kind\":\"browser_error\",\"error_type\":\"Error\",\"route_group\":1}",
                "{\"kind\":\"api_server_error\",\"error_type\":\"UNKNOWN\",\"route_group\":null}"
            })
    void rejectsNullAndNonTextValues(String payload) throws Exception {
        MeterRegistry registry = new SimpleMeterRegistry();
        ClientTelemetryService service = new ClientTelemetryService(registry);

        assertThat(service.accept(JsonMapper.builder().build().readTree(payload))).isFalse();
        assertThat(registry.getMeters()).isEmpty();
    }

    @Test
    void assignsFixedSeverityToEachClientErrorKind() throws Exception {
        Logger logger =
                (Logger)
                        LoggerFactory.getLogger("com.diseaseprediction.observability.client_error");
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(events);
        ClientTelemetryService service = new ClientTelemetryService(new SimpleMeterRegistry());
        JsonMapper json = JsonMapper.builder().build();

        try {
            MDC.put("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcdef");
            Map<String, Level> expectedLevels =
                    Map.of(
                            "react_uncaught", Level.ERROR,
                            "browser_error", Level.ERROR,
                            "unhandled_rejection", Level.ERROR,
                            "react_caught", Level.WARN,
                            "react_recoverable", Level.INFO);

            for (var entry : expectedLevels.entrySet()) {
                assertThat(
                                service.accept(
                                        json.readTree(
                                                "{\"kind\":\""
                                                        + entry.getKey()
                                                        + "\",\"error_type\":\"TypeError\","
                                                        + "\"route_group\":\"PATIENT\"}")))
                        .isTrue();
                ILoggingEvent event = events.list.get(events.list.size() - 1);
                assertThat(event.getLevel()).isEqualTo(entry.getValue());
                assertThat(event.getFormattedMessage())
                        .isEqualTo(
                                "Client error observed kind="
                                        + entry.getKey()
                                        + " error_type=TypeError route_group=PATIENT "
                                        + "actor_id=usr_0123456789abcdef0123456789abcdef");
            }
            assertThat(events.list).hasSize(expectedLevels.size());
        } finally {
            MDC.remove("enduser.pseudo.id");
            logger.detachAppender(events);
            events.stop();
            logger.setLevel(previousLevel);
        }
    }
}
