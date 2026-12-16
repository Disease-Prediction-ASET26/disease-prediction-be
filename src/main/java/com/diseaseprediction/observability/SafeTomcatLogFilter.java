package com.diseaseprediction.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.Marker;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Map;
import java.util.regex.Pattern;

/** Replaces request-bearing server and MVC records with bounded safe diagnostics. */
public final class SafeTomcatLogFilter extends TurboFilter {
    private static final org.slf4j.Logger SAFE =
            LoggerFactory.getLogger("com.diseaseprediction.observability.request_failure");
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");
    private static final Pattern PSEUDONYMOUS_ACTOR = Pattern.compile("usr_[0-9a-f]{32}");

    @Override
    public FilterReply decide(
            Marker marker,
            Logger logger,
            Level level,
            String message,
            Object[] arguments,
            Throwable failure) {
        String name = logger.getName();
        boolean serverLogger =
                name.startsWith("org.apache.catalina.")
                        || name.startsWith("org.apache.coyote.")
                        || name.startsWith("org.apache.tomcat.");
        boolean springWebLogger = name.startsWith("org.springframework.web.");
        // These loggers can emit raw request bytes or a URL without a Throwable at TRACE/DEBUG.
        if ((serverLogger || springWebLogger) && level.levelInt < Level.INFO_INT) {
            return FilterReply.DENY;
        }
        boolean requestFailureLogger =
                name.startsWith("org.apache.catalina.core.ContainerBase")
                        || name.equals("org.apache.catalina.core.AsyncContextImpl")
                        || name.equals("org.apache.catalina.connector.CoyoteAdapter")
                        || name.equals("org.apache.catalina.connector.Request")
                        || name.equals("org.apache.coyote.http11.Http11Processor");
        boolean mvcResolverLogger =
                name.equals(
                                "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver")
                        || name.equals(
                                "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver")
                        || name.equals("org.springframework.web.servlet.PageNotFound")
                        || name.equals(
                                "org.springframework.web.servlet.resource.ResourceHandlerUtils")
                        || name.equals(
                                "org.springframework.web.servlet.resource.PathResourceResolver");
        boolean expectedNotFoundLogger =
                name.equals("org.springframework.web.servlet.PageNotFound")
                        || name.equals(
                                "org.springframework.web.servlet.resource.ResourceHandlerUtils")
                        || name.equals(
                                "org.springframework.web.servlet.resource.PathResourceResolver");
        // Unlisted server/framework WARN and ERROR records can also embed a request target or
        // user-supplied value. Replace their message at the source; expected client outcomes below
        // are INFO because the request completion record already includes their route and status.
        boolean frameworkFailureLogger =
                (serverLogger || springWebLogger) && level.levelInt >= Level.WARN_INT;
        Throwable original = failure;
        if (original == null
                && arguments != null
                && arguments.length > 0
                && arguments[arguments.length - 1] instanceof Throwable trailing) {
            original = trailing;
        }
        // A null message and no Throwable is a logging-enabled check, not an actual record.
        // These categories may preformat private values even when no Throwable is passed.
        if ((!requestFailureLogger && !mvcResolverLogger && !frameworkFailureLogger)
                || (message == null && original == null)) {
            return FilterReply.NEUTRAL;
        }
        // TurboFilters run before Logback checks the logger level. Preserve OFF and other
        // configured thresholds while still denying the original record.
        if (!level.isGreaterOrEqual(logger.getEffectiveLevel())) {
            return FilterReply.DENY;
        }

        boolean expectedClientOutcome =
                level.levelInt == Level.WARN_INT
                        && (expectedNotFoundLogger
                                || (name.equals(
                                                "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver")
                                        && isClientErrorResponse()));
        SafeRequestContext requestContext = safeRequestContext(expectedNotFoundLogger);
        String family = safeLoggerFamily(name);

        String type = "unknown";
        String location = "unknown";
        try {
            type = SafeExceptionDetails.type(original);
            location = SafeExceptionDetails.location(original);
        } catch (RuntimeException ignored) {
            // Fail closed if a custom Throwable cannot provide safe details.
        }
        // Never reuse the original message: Tomcat may have already put the URL or exception
        // message inside it. Logging here must not change the result of the request.
        String replacement;
        Object[] replacementArguments;
        if (original == null) {
            replacement =
                    "Framework event family={} method={} route={} status={} "
                            + "category=message_suppressed";
            replacementArguments =
                    new Object[] {
                        family,
                        requestContext.method(),
                        requestContext.route(),
                        requestContext.status()
                    };
        } else {
            replacement =
                    "Request failed family={} method={} route={} status={} type={} location={}";
            replacementArguments =
                    new Object[] {
                        family,
                        requestContext.method(),
                        requestContext.route(),
                        requestContext.status(),
                        type,
                        location
                    };
        }
        Map<String, String> originalMdc = null;
        boolean mdcCaptured = false;
        try {
            originalMdc = MDC.getCopyOfContextMap();
            mdcCaptured = true;
            MDC.clear();
            if (originalMdc != null) {
                String traceId = originalMdc.get("traceId");
                if (validId(traceId, TRACE_ID)) {
                    MDC.put("traceId", traceId);
                    String spanId = originalMdc.get("spanId");
                    if (validId(spanId, SPAN_ID)) {
                        MDC.put("spanId", spanId);
                    }
                }
                String actor = originalMdc.get("enduser.pseudo.id");
                if (validId(actor, PSEUDONYMOUS_ACTOR)) {
                    MDC.put("enduser.pseudo.id", actor);
                }
            }
            if (level.isGreaterOrEqual(Level.ERROR)) {
                SAFE.error(replacement, replacementArguments);
            } else if (level.isGreaterOrEqual(Level.WARN) && !expectedClientOutcome) {
                SAFE.warn(replacement, replacementArguments);
            } else {
                SAFE.info(replacement, replacementArguments);
            }
        } catch (RuntimeException ignored) {
            // The original record is still suppressed if diagnostic logging fails.
        } finally {
            if (mdcCaptured) {
                try {
                    if (originalMdc == null) {
                        MDC.clear();
                    } else {
                        MDC.setContextMap(originalMdc);
                    }
                } catch (RuntimeException ignored) {
                    // A broken logging context must not alter HTTP error handling.
                }
            }
        }
        return FilterReply.DENY;
    }

    private static boolean validId(String value, Pattern pattern) {
        return value != null && pattern.matcher(value).matches() && !value.matches("0+");
    }

    private static String safeLoggerFamily(String name) {
        if (name.startsWith("org.apache.catalina.")) {
            return "tomcat-catalina";
        }
        if (name.startsWith("org.apache.coyote.")) {
            return "tomcat-coyote";
        }
        if (name.startsWith("org.apache.tomcat.")) {
            return "tomcat";
        }
        return "spring-web";
    }

    private static SafeRequestContext safeRequestContext(boolean expectedNotFound) {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes requestAttributes)) {
            return SafeRequestContext.unavailable();
        }
        try {
            HttpServletRequest request = requestAttributes.getRequest();
            String method = safeMethod(request == null ? null : request.getMethod());
            String route =
                    request == null
                            ? SafeHttpRoutes.UNMATCHED_ROUTE
                            : safeRoute(request.getRequestURI());
            String status = safeStatus(requestAttributes, expectedNotFound);
            return new SafeRequestContext(method, route, status);
        } catch (RuntimeException ignored) {
            return SafeRequestContext.unavailable();
        }
    }

    private static String safeMethod(String method) {
        return method != null && SafeHttpRoutes.METHODS.contains(method) ? method : "unknown";
    }

    private static String safeRoute(String requestUri) {
        String route = SafeHttpRoutes.canonicalServerRoute(requestUri);
        return route == null ? SafeHttpRoutes.UNMATCHED_ROUTE : route;
    }

    private static String safeStatus(
            ServletRequestAttributes requestAttributes, boolean expectedNotFound) {
        if (expectedNotFound) {
            return "404";
        }
        var response = requestAttributes.getResponse();
        if (response == null) {
            return "unknown";
        }
        int status = response.getStatus();
        return status >= 100 && status <= 599 ? Integer.toString(status) : "unknown";
    }

    private record SafeRequestContext(String method, String route, String status) {
        private static SafeRequestContext unavailable() {
            return new SafeRequestContext("unknown", SafeHttpRoutes.UNMATCHED_ROUTE, "unknown");
        }
    }

    private static boolean isClientErrorResponse() {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes requestAttributes)) {
            return false;
        }
        var response = requestAttributes.getResponse();
        if (response == null) {
            return false;
        }
        int status = response.getStatus();
        return status >= 400 && status < 500;
    }
}
