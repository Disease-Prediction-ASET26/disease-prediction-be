package com.diseaseprediction.observability;

import com.diseaseprediction.security.TraceActorInterceptor;

import io.micrometer.tracing.handler.TracingObservationHandler;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Logs only canonical request completion fields, with the authenticated actor pseudonym. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
final class RequestCompletionLoggingFilter extends OncePerRequestFilter {
    private static final TextMapGetter<HttpServletRequest> REQUEST_HEADERS =
            new TextMapGetter<>() {
                @Override
                public Iterable<String> keys(HttpServletRequest request) {
                    return List.of("traceparent", "tracestate");
                }

                @Override
                public String get(HttpServletRequest request, String key) {
                    if (request == null
                            || !("traceparent".equalsIgnoreCase(key)
                                    || "tracestate".equalsIgnoreCase(key))) {
                        return null;
                    }
                    return request.getHeader(key);
                }
            };
    private static final Logger LOG =
            LoggerFactory.getLogger("com.diseaseprediction.observability.request_completion");
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern PSEUDONYMOUS_ACTOR = Pattern.compile("usr_[0-9a-f]{32}");

    private final OpenTelemetry openTelemetry;

    @Autowired
    RequestCompletionLoggingFilter(ObjectProvider<OpenTelemetry> openTelemetry) {
        this.openTelemetry = openTelemetry.getIfAvailable(OpenTelemetry::noop);
    }

    RequestCompletionLoggingFilter(OpenTelemetry openTelemetry) {
        this.openTelemetry = openTelemetry;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        RequestSpan requestSpan = requestSpan(request);
        sampledTraceId(requestSpan).ifPresent(traceId -> response.setHeader("X-Trace-Id", traceId));
        RequestCompletion completion =
                new RequestCompletion(request, response, System.nanoTime(), requestSpan);
        Scope spanScope =
                requestSpan.owned() && requestSpan.openTelemetrySpan().getSpanContext().isValid()
                        ? requestSpan.openTelemetrySpan().makeCurrent()
                        : null;
        try {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error failure) {
            completion.markFailed(failure);
            throw failure;
        } finally {
            if (spanScope != null) {
                spanScope.close();
            }
            if (request.isAsyncStarted()) {
                try {
                    request.getAsyncContext().addListener(completion.asyncListener());
                } catch (IllegalStateException ignored) {
                    completion.log();
                }
            } else {
                completion.log();
            }
        }
    }

    private RequestSpan requestSpan(HttpServletRequest request) {
        Optional<ServerRequestObservationContext> observation =
                ServerHttpObservationFilter.findObservationContext(request);
        if (observation.isPresent()) {
            TracingObservationHandler.TracingContext tracingContext =
                    observation.get().get(TracingObservationHandler.TracingContext.class);
            if (tracingContext != null && tracingContext.getSpan() != null) {
                // Use the span attached to this request observation. The current span may be a
                // nested operation span and is not a reliable way to identify the SERVER span.
                return RequestSpan.observation(tracingContext.getSpan());
            }
        }

        Context parent =
                openTelemetry
                        .getPropagators()
                        .getTextMapPropagator()
                        .extract(Context.root(), request, REQUEST_HEADERS);
        Span span =
                openTelemetry
                        .getTracer("com.diseaseprediction.http.server")
                        .spanBuilder("HTTP " + RequestCompletion.safeMethod(request.getMethod()))
                        .setSpanKind(SpanKind.SERVER)
                        .setParent(parent)
                        .startSpan();
        return RequestSpan.openTelemetry(span, true);
    }

    private static Optional<String> sampledTraceId(RequestSpan requestSpan) {
        if (requestSpan.observationSpan() != null) {
            io.micrometer.tracing.TraceContext context = requestSpan.observationSpan().context();
            if (context == null || !Boolean.TRUE.equals(context.sampled())) {
                return Optional.empty();
            }
            return validatedTraceId(context.traceId());
        }

        SpanContext context = requestSpan.openTelemetrySpan().getSpanContext();
        if (!context.isValid() || !context.getTraceFlags().isSampled()) {
            return Optional.empty();
        }
        return validatedTraceId(context.getTraceId());
    }

    private static Optional<String> validatedTraceId(String traceId) {
        return traceId != null && TRACE_ID.matcher(traceId).matches() && !traceId.matches("0+")
                ? Optional.of(traceId)
                : Optional.empty();
    }

    private record RequestSpan(
            Span openTelemetrySpan, io.micrometer.tracing.Span observationSpan, boolean owned) {
        private static RequestSpan observation(io.micrometer.tracing.Span span) {
            return new RequestSpan(null, span, false);
        }

        private static RequestSpan openTelemetry(Span span, boolean owned) {
            return new RequestSpan(span, null, owned);
        }
    }

    private static final class RequestCompletion {
        private final HttpServletRequest request;
        private final HttpServletResponse response;
        private final long startedNanos;
        private final RequestSpan requestSpan;
        private final AtomicBoolean logged = new AtomicBoolean();
        private volatile boolean failed;
        private volatile Throwable failure;

        private RequestCompletion(
                HttpServletRequest request,
                HttpServletResponse response,
                long startedNanos,
                RequestSpan requestSpan) {
            this.request = request;
            this.response = response;
            this.startedNanos = startedNanos;
            this.requestSpan = requestSpan;
        }

        private void markFailed(Throwable failure) {
            failed = true;
            this.failure = failure;
        }

        private AsyncListener asyncListener() {
            return new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    log();
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    markFailed(event.getThrowable());
                }

                @Override
                public void onError(AsyncEvent event) {
                    markFailed(event.getThrowable());
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                    event.getAsyncContext().addListener(this);
                }
            };
        }

        private void log() {
            if (!logged.compareAndSet(false, true)) {
                return;
            }

            String method = safeMethod(request.getMethod());
            String route =
                    safeRoute(
                            request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                            request.getRequestURI());
            int status = safeStatus(response.getStatus());
            if (failed && status < 500) {
                status = 500;
            }
            long durationMillis = Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000L);
            String actor =
                    safeActor(request.getAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE));
            annotateSpan(requestSpan, method, route, status, actor, failure);

            Map<String, String> originalMdc = MDC.getCopyOfContextMap();
            try {
                MDC.clear();
                if (originalMdc != null) {
                    copyValid(originalMdc.get("traceId"), TRACE_ID, "traceId");
                    copyValid(originalMdc.get("spanId"), SPAN_ID, "spanId");
                }
                if (actor != null) {
                    MDC.put(TraceActorInterceptor.ATTRIBUTE, actor);
                }
                if (status >= 500) {
                    if (failure == null) {
                        LOG.error(
                                "Request completed method={} route={} status={} duration_ms={} "
                                        + "error_category=handled_server_error",
                                method,
                                route,
                                status,
                                durationMillis);
                    } else {
                        Throwable diagnostic = rootCause(failure);
                        LOG.error(
                                "Request completed method={} route={} status={} duration_ms={} "
                                        + "error_category=request_exception error_type={} "
                                        + "error_location={}",
                                method,
                                route,
                                status,
                                durationMillis,
                                SafeExceptionDetails.type(diagnostic),
                                SafeExceptionDetails.location(failure));
                    }
                } else {
                    LOG.info(
                            "Request completed method={} route={} status={} duration_ms={}",
                            method,
                            route,
                            status,
                            durationMillis);
                }
            } finally {
                if (originalMdc == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(originalMdc);
                }
            }
        }

        private static void annotateSpan(
                RequestSpan requestSpan,
                String method,
                String route,
                int status,
                String actor,
                Throwable failure) {
            boolean knownMethod = SafeHttpRoutes.METHODS.contains(method);
            boolean knownRoute = SafeHttpRoutes.SERVER_ROUTES.contains(route);
            String spanName =
                    knownRoute
                            ? (knownMethod ? method + " " + route : route)
                            : (knownMethod ? method + " request" : "operation");

            if (requestSpan.observationSpan() != null) {
                annotateObservationSpan(
                        requestSpan.observationSpan(),
                        method,
                        route,
                        status,
                        actor,
                        failure,
                        spanName,
                        knownMethod,
                        knownRoute);
                return;
            }

            Span span = requestSpan.openTelemetrySpan();
            if (!span.getSpanContext().isValid() || !span.isRecording()) {
                if (requestSpan.owned()) {
                    span.end();
                }
                return;
            }

            if (knownMethod) {
                span.setAttribute("http.request.method", method);
            }
            if (knownRoute) {
                span.setAttribute("http.route", route);
            }
            span.setAttribute("http.response.status_code", (long) status);
            if (actor != null) {
                span.setAttribute("enduser.pseudo.id", actor);
            }

            span.updateName(spanName);
            if (status >= 500) {
                span.setStatus(StatusCode.ERROR);
            } else if (status >= 400) {
                span.setStatus(StatusCode.UNSET);
            }
            if (requestSpan.owned() && failure != null) {
                if (status >= 500) {
                    String location = SafeExceptionDetails.location(failure);
                    if (!"unknown".equals(location)) {
                        span.setAttribute("exception.location", location);
                    }
                }
                span.recordException(rootCause(failure));
            }
            if (requestSpan.owned()) {
                span.end();
            }
        }

        private static Throwable rootCause(Throwable failure) {
            Throwable root = failure;
            for (int depth = 0; root != null && depth < 16; depth++) {
                Throwable cause = root.getCause();
                if (cause == null || cause == root) {
                    break;
                }
                root = cause;
            }
            return root;
        }

        private static void annotateObservationSpan(
                io.micrometer.tracing.Span span,
                String method,
                String route,
                int status,
                String actor,
                Throwable failure,
                String spanName,
                boolean knownMethod,
                boolean knownRoute) {
            if (span.isNoop()) {
                return;
            }
            if (knownMethod) {
                span.tag("method", method);
            }
            if (knownRoute) {
                span.tag("uri", route);
            }
            span.tag("status", status);
            if (actor != null) {
                span.tag("enduser.pseudo.id", actor);
            }
            span.name(spanName);
            if (failure != null) {
                span.error(rootCause(failure));
                if (status >= 500) {
                    String location = SafeExceptionDetails.location(failure);
                    if (!"unknown".equals(location)) {
                        span.tag("exception.location", location);
                    }
                }
            }
        }

        private static void copyValid(String value, Pattern pattern, String key) {
            if (value != null && pattern.matcher(value).matches() && !value.matches("0+")) {
                MDC.put(key, value);
            }
        }

        private static String safeMethod(String method) {
            return method != null && SafeHttpRoutes.METHODS.contains(method) ? method : "unknown";
        }

        private static String safeRoute(Object route, String requestUri) {
            if (route instanceof String value && SafeHttpRoutes.SERVER_ROUTES.contains(value)) {
                return value;
            }
            String canonicalRoute = SafeHttpRoutes.canonicalServerRoute(requestUri);
            return canonicalRoute == null ? SafeHttpRoutes.UNMATCHED_ROUTE : canonicalRoute;
        }

        private static int safeStatus(int status) {
            return status >= 100 && status <= 599 ? status : 500;
        }

        private static String safeActor(Object actor) {
            return actor instanceof String value && PSEUDONYMOUS_ACTOR.matcher(value).matches()
                    ? value
                    : null;
        }
    }
}
