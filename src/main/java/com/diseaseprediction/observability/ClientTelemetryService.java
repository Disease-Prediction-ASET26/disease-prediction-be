package com.diseaseprediction.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Validates and records only the client's fixed, low-cardinality error categories. */
@Service
public class ClientTelemetryService {
    private static final Logger LOG =
            LoggerFactory.getLogger("com.diseaseprediction.observability.client_error");
    private static final Set<String> FIELDS = Set.of("kind", "error_type", "route_group");
    private static final Set<String> KINDS =
            Set.of(
                    "react_uncaught",
                    "react_caught",
                    "react_recoverable",
                    "browser_error",
                    "unhandled_rejection");
    private static final Set<String> ERROR_TYPES =
            Set.of(
                    "Error",
                    "TypeError",
                    "RangeError",
                    "ReferenceError",
                    "SyntaxError",
                    "URIError",
                    "EvalError",
                    "AggregateError",
                    "DOMException",
                    "UNKNOWN");
    private static final Set<String> ROUTE_GROUPS =
            Set.of("PUBLIC", "ONBOARDING", "ACCOUNT", "PATIENT", "DOCTOR", "ADMIN", "UNKNOWN");
    private static final Pattern SAFE_ACTOR = Pattern.compile("usr_[0-9a-f]{32}");

    private final MeterRegistry meterRegistry;

    public ClientTelemetryService(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** Returns false for every shape or value outside the exact three-field enum contract. */
    public boolean accept(JsonNode payload) {
        if (payload == null || !payload.isObject() || payload.size() != FIELDS.size()) {
            return false;
        }

        Set<String> fields = new HashSet<>(payload.propertyNames());
        if (!FIELDS.equals(fields)) {
            return false;
        }

        String kind = textValue(payload, "kind");
        String errorType = textValue(payload, "error_type");
        String routeGroup = textValue(payload, "route_group");
        if (!KINDS.contains(kind)
                || !ERROR_TYPES.contains(errorType)
                || !ROUTE_GROUPS.contains(routeGroup)) {
            return false;
        }

        Counter.builder("disease_prediction_client_errors")
                .description("Accepted browser error reports by fixed kind and route group")
                .tag("kind", kind)
                .tag("route_group", routeGroup)
                .register(meterRegistry)
                .increment();

        String actor = safeActor(MDC.get("enduser.pseudo.id"));
        logClientError(kind, errorType, routeGroup, actor == null ? "unknown" : actor);
        return true;
    }

    private static void logClientError(
            String kind, String errorType, String routeGroup, String actor) {
        String message = "Client error observed kind={} error_type={} route_group={} actor_id={}";
        switch (kind) {
            case "react_uncaught", "browser_error", "unhandled_rejection" ->
                    LOG.error(message, kind, errorType, routeGroup, actor);
            case "react_caught" -> LOG.warn(message, kind, errorType, routeGroup, actor);
            case "react_recoverable" -> LOG.info(message, kind, errorType, routeGroup, actor);
            default -> throw new IllegalArgumentException("Client error kind was not validated");
        }
    }

    private static String textValue(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private static String safeActor(String value) {
        return value != null && SAFE_ACTOR.matcher(value).matches() ? value : null;
    }
}
