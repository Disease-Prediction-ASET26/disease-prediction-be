package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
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
