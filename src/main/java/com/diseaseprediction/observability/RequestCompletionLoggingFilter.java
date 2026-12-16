package com.diseaseprediction.observability;

import com.diseaseprediction.security.TraceActorInterceptor;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Logs only canonical request completion fields, with the authenticated actor pseudonym. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
final class RequestCompletionLoggingFilter extends OncePerRequestFilter {
    private static final Logger LOG =
            LoggerFactory.getLogger("com.diseaseprediction.observability.request_completion");
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern PSEUDONYMOUS_ACTOR = Pattern.compile("usr_[0-9a-f]{32}");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        RequestCompletion completion = new RequestCompletion(request, response, System.nanoTime());
        try {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error failure) {
            completion.markFailed();
            throw failure;
        } finally {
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

    private static final class RequestCompletion {
        private final HttpServletRequest request;
        private final HttpServletResponse response;
        private final long startedNanos;
        private final AtomicBoolean logged = new AtomicBoolean();
        private volatile boolean failed;

        private RequestCompletion(
                HttpServletRequest request, HttpServletResponse response, long startedNanos) {
            this.request = request;
            this.response = response;
            this.startedNanos = startedNanos;
        }

        private void markFailed() {
            failed = true;
        }

        private AsyncListener asyncListener() {
            return new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    log();
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    markFailed();
                }

                @Override
                public void onError(AsyncEvent event) {
                    markFailed();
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
            annotateCurrentSpan(method, route, status, actor);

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
                    LOG.error(
                            "Request completed method={} route={} status={} duration_ms={}",
                            method,
                            route,
                            status,
                            durationMillis);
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

        private static void annotateCurrentSpan(
                String method, String route, int status, String actor) {
            Span span = Span.current();
            if (!span.getSpanContext().isValid() || !span.isRecording()) {
                return;
            }

            boolean knownMethod = SafeHttpRoutes.METHODS.contains(method);
            boolean knownRoute = SafeHttpRoutes.SERVER_ROUTES.contains(route);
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

            String spanName =
                    knownRoute
                            ? (knownMethod ? method + " " + route : route)
                            : (knownMethod ? method + " request" : "operation");
            span.updateName(spanName);
            if (status >= 500) {
                span.setStatus(StatusCode.ERROR);
            } else if (status >= 400) {
                span.setStatus(StatusCode.UNSET);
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
            return canonicalRoute == null ? "unknown" : canonicalRoute;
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
