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
    private static final Set<String> BASE_FIELDS = Set.of("kind", "error_type", "route_group");
    private static final Set<String> LINKED_API_SERVER_ERROR_FIELDS =
            Set.of("kind", "error_type", "route_group", "failed_trace_id");
    private static final Set<String> LEGACY_KINDS =
            Set.of(
                    "react_uncaught",
                    "react_caught",
                    "react_recoverable",
                    "browser_error",
                    "unhandled_rejection");
    private static final String API_SERVER_ERROR_KIND = "api_server_error";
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
    private static final Pattern SAFE_FAILED_TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final String ZERO_TRACE_ID = "00000000000000000000000000000000";

    private final MeterRegistry meterRegistry;

    public ClientTelemetryService(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** Returns false for every shape or value outside the fixed client telemetry contract. */
    public boolean accept(JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            return false;
        }

        Set<String> fields = new HashSet<>(payload.propertyNames());
        String kind = textValue(payload, "kind");
        String errorType = textValue(payload, "error_type");
        String routeGroup = textValue(payload, "route_group");
        // Missing, null and non-text values are null here, and Set.of(...).contains(null) throws.
        if (kind == null || errorType == null || routeGroup == null) {
            return false;
        }
        boolean apiServerError = API_SERVER_ERROR_KIND.equals(kind);
        String failedTraceId = textValue(payload, "failed_trace_id");
        if (apiServerError) {
            // Unsampled requests and gateway failures have no trace ID, so the field may be absent.
            boolean validFields =
                    BASE_FIELDS.equals(fields)
                            || (LINKED_API_SERVER_ERROR_FIELDS.equals(fields)
                                    && isSafeFailedTraceId(failedTraceId));
            if (!validFields || !"UNKNOWN".equals(errorType)) {
                return false;
            }
        } else if (!BASE_FIELDS.equals(fields) || !LEGACY_KINDS.contains(kind)) {
            return false;
        }
        if (!ERROR_TYPES.contains(errorType) || !ROUTE_GROUPS.contains(routeGroup)) {
            return false;
        }

        Counter.builder("disease_prediction_client_errors")
                .description("Accepted client error reports by fixed kind and route group")
                .tag("kind", kind)
                .tag("route_group", routeGroup)
                .register(meterRegistry)
                .increment();

        String actor = safeActor(MDC.get("enduser.pseudo.id"));
        logClientError(
                kind, errorType, routeGroup, actor == null ? "unknown" : actor, failedTraceId);
        return true;
    }

    private static void logClientError(
            String kind, String errorType, String routeGroup, String actor, String failedTraceId) {
        String message = "Client error observed kind={} error_type={} route_group={} actor_id={}";
        if (failedTraceId != null) {
            message += " failed_trace_id={}";
        }
        Object[] arguments =
                failedTraceId == null
                        ? new Object[] {kind, errorType, routeGroup, actor}
                        : new Object[] {kind, errorType, routeGroup, actor, failedTraceId};
        switch (kind) {
            case "react_uncaught", "browser_error", "unhandled_rejection", API_SERVER_ERROR_KIND ->
                    LOG.error(message, arguments);
            case "react_caught" -> LOG.warn(message, arguments);
            case "react_recoverable" -> LOG.info(message, arguments);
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

    private static boolean isSafeFailedTraceId(String value) {
        return value != null
                && SAFE_FAILED_TRACE_ID.matcher(value).matches()
                && !ZERO_TRACE_ID.equals(value);
    }
}
