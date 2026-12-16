package com.diseaseprediction.observability;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationLibraryInfo;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Exports a strict allowlist, including when a framework captures an exception or URL. */
final class SafeSpanExporter implements SpanExporter {
    private static final Set<String> ENVIRONMENTS = Set.of("development", "production", "local");
    private final SpanExporter delegate;
    private final Resource resource;

    SafeSpanExporter(SpanExporter delegate, String environment) {
        this.delegate = delegate;
        this.resource =
                Resource.create(
                        Attributes.of(
                                AttributeKey.stringKey("service.name"),
                                "backend",
                                AttributeKey.stringKey("deployment.environment.name"),
                                ENVIRONMENTS.contains(environment) ? environment : "unknown"));
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return delegate.export(
                spans.stream().map(span -> (SpanData) new SafeSpan(span, resource)).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    private record SafeSpan(SpanData source, Resource resource) implements SpanData {
        private static final AttributeKey<String> REQUEST_METHOD =
                AttributeKey.stringKey("http.request.method");
        private static final AttributeKey<String> LEGACY_METHOD =
                AttributeKey.stringKey("http.method");
        private static final AttributeKey<String> MICROMETER_METHOD =
                AttributeKey.stringKey("method");
        private static final AttributeKey<String> MICROMETER_ROUTE = AttributeKey.stringKey("uri");
        private static final AttributeKey<String> LEGACY_STATUS =
                AttributeKey.stringKey("http.status_code");
        private static final AttributeKey<String> MICROMETER_STATUS =
                AttributeKey.stringKey("status");
        private static final AttributeKey<Long> MICROMETER_NUMERIC_STATUS =
                AttributeKey.longKey("status");
        private static final AttributeKey<Long> RESPONSE_STATUS =
                AttributeKey.longKey("http.response.status_code");
        private static final AttributeKey<String> ROUTE = AttributeKey.stringKey("http.route");
        private static final AttributeKey<String> SAFE_METHOD =
                AttributeKey.stringKey("http.request.method");
        private static final AttributeKey<String> SAFE_ROUTE = AttributeKey.stringKey("http.route");
        private static final AttributeKey<Long> SAFE_STATUS =
                AttributeKey.longKey("http.response.status_code");
        private static final AttributeKey<String> PSEUDONYMOUS_ACTOR =
                AttributeKey.stringKey("enduser.pseudo.id");
        private static final AttributeKey<String> SAFE_PSEUDONYMOUS_ACTOR =
                AttributeKey.stringKey("enduser.pseudo.id");
        private static final AttributeKey<String> SAFE_EXCEPTION_TYPE =
                AttributeKey.stringKey("exception.type");
        private static final AttributeKey<String> SAFE_ERROR_TYPE =
                AttributeKey.stringKey("error.type");
        private static final AttributeKey<String> EXCEPTION_TYPE =
                AttributeKey.stringKey("exception.type");
        private static final AttributeKey<String> SAFE_EXCEPTION_LOCATION =
                AttributeKey.stringKey("exception.location");
        private static final AttributeKey<String> EXCEPTION_STACKTRACE =
                AttributeKey.stringKey("exception.stacktrace");
        private static final Pattern SAFE_EXCEPTION_CLASS_NAME =
                Pattern.compile(
                        "(?=.{1,256}$)(?:[A-Za-z_$][A-Za-z0-9_$]*\\.)*"
                                + "[A-Za-z_$][A-Za-z0-9_$]*(?:\\$[A-Za-z_$][A-Za-z0-9_$]*)*");
        private static final Pattern SAFE_EXCEPTION_SIMPLE_NAME =
                Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]{0,127}");
        private static final Pattern SAFE_APPLICATION_STACK_FRAME =
                Pattern.compile(
                        "^at\\s+(com\\.diseaseprediction\\.[A-Za-z0-9_$.]+)"
                                + "\\.[A-Za-z_$][A-Za-z0-9_$]*"
                                + "\\([^\\r\\n)]{0,512}\\.java:([1-9][0-9]{0,7})\\)$");
        private static final int MAX_STACKTRACE_CHARS = 32_768;
        private static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");
        private static final AttributeKey<String> HTTP_TARGET =
                AttributeKey.stringKey("http.target");
        private static final AttributeKey<String> URL_FULL = AttributeKey.stringKey("url.full");
        private static final AttributeKey<String> HTTP_URL = AttributeKey.stringKey("http.url");

        @Override
        public String toString() {
            // A record's generated toString would include the raw source span,
            // including request URLs and attributes removed by this exporter.
            return "SafeSpan[traceId="
                    + getTraceId()
                    + ", spanId="
                    + getSpanId()
                    + ", name="
                    + getName()
                    + ", kind="
                    + getKind()
                    + ", attributes="
                    + getAttributes()
                    + "]";
        }

        @Override
        public String getName() {
            String method = safeMethod();
            String route = safeRoute();
            if (method == null && hasMethodAttribute()) {
                return route == null ? "operation" : route;
            }

            if (source.getKind() == SpanKind.INTERNAL
                    && SafeHttpRoutes.INTERNAL_SPANS.contains(source.getName())) {
                return source.getName();
            }
            if (source.getKind() == SpanKind.CLIENT) {
                if (route != null && SafeHttpRoutes.CLIENT_PATHS.contains(route)) {
                    return routeName(method, route);
                }
                String path = clientPath();
                if (path != null && SafeHttpRoutes.CLIENT_PATHS.contains(path)) {
                    return routeName(method, path);
                }
            }

            if (route != null && SafeHttpRoutes.SERVER_ROUTES.contains(route)) {
                return routeName(method, route);
            }

            return method == null ? "operation" : method + " request";
        }

        private boolean hasMethodAttribute() {
            Attributes attributes = source.getAttributes();
            return attributes.get(REQUEST_METHOD) != null
                    || attributes.get(LEGACY_METHOD) != null
                    || attributes.get(MICROMETER_METHOD) != null;
        }

        private static String routeName(String method, String route) {
            return method == null ? route : method + " " + route;
        }

        private String clientPath() {
            Attributes attributes = source.getAttributes();
            String path = attributes.get(URL_PATH);
            if (path == null) {
                path = attributes.get(HTTP_TARGET);
            }
            if (path != null) {
                return path;
            }

            String url = attributes.get(URL_FULL);
            if (url == null) {
                url = attributes.get(HTTP_URL);
            }
            if (url == null) {
                return null;
            }
            try {
                return URI.create(url).getRawPath();
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }

        private String safeMethod() {
            Attributes attributes = source.getAttributes();
            for (AttributeKey<String> key :
                    List.of(REQUEST_METHOD, LEGACY_METHOD, MICROMETER_METHOD)) {
                String method = attributes.get(key);
                if (method != null && SafeHttpRoutes.METHODS.contains(method)) {
                    return method;
                }
            }
            return null;
        }

        private String safeRoute() {
            Attributes attributes = source.getAttributes();
            for (AttributeKey<String> key : List.of(ROUTE, MICROMETER_ROUTE)) {
                String route = attributes.get(key);
                if (isAllowedRoute(route)) {
                    return route;
                }
            }
            // Some Spring/Micrometer versions attach request attributes to an
            // INTERNAL span instead of a SERVER span. A raw path is useful
            // only when the same span also carries a reviewed HTTP method;
            // canonicalServerRoute then reduces it to a fixed route template.
            if (source.getKind() == SpanKind.SERVER
                    || (source.getKind() == SpanKind.INTERNAL && safeMethod() != null)) {
                for (AttributeKey<String> key :
                        List.of(URL_PATH, HTTP_TARGET, URL_FULL, HTTP_URL)) {
                    String requestUri = attributes.get(key);
                    if (requestUri == null) {
                        continue;
                    }
                    try {
                        String path = URI.create(requestUri).getRawPath();
                        String route = SafeHttpRoutes.canonicalServerRoute(path);
                        if (route != null) {
                            return route;
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Malformed or unsafe URL data is not exported as a route.
                    }
                }
            }
            return null;
        }

        private boolean isAllowedRoute(String route) {
            return route != null
                    && (SafeHttpRoutes.SERVER_ROUTES.contains(route)
                            || (source.getKind() == SpanKind.CLIENT
                                    && SafeHttpRoutes.CLIENT_PATHS.contains(route)));
        }

        private Long safeStatus() {
            Attributes attributes = source.getAttributes();
            Long responseStatus = attributes.get(RESPONSE_STATUS);
            if (isValidStatus(responseStatus)) {
                return responseStatus;
            }
            for (AttributeKey<String> key : List.of(LEGACY_STATUS, MICROMETER_STATUS)) {
                String value = attributes.get(key);
                if (value != null && value.matches("[1-5][0-9][0-9]")) {
                    return Long.valueOf(value);
                }
            }
            Long micrometerStatus = attributes.get(MICROMETER_NUMERIC_STATUS);
            if (isValidStatus(micrometerStatus)) {
                return micrometerStatus;
            }
            return null;
        }

        private static boolean isValidStatus(Long status) {
            return status != null && status >= 100 && status <= 599;
        }

        @Override
        public Attributes getAttributes() {
            AttributesBuilder safe = Attributes.builder();
            String method = safeMethod();
            if (method != null) {
                safe.put(SAFE_METHOD, method);
            }
            String route = safeRoute();
            if (route != null) {
                safe.put(SAFE_ROUTE, route);
            }
            Long status = safeStatus();
            if (status != null) {
                safe.put(SAFE_STATUS, status);
            }
            String actor = source.getAttributes().get(PSEUDONYMOUS_ACTOR);
            if (actor != null && actor.matches("usr_[0-9a-f]{32}")) {
                safe.put(SAFE_PSEUDONYMOUS_ACTOR, actor);
            }
            String exceptionType = safeExceptionType();
            if (exceptionType != null) {
                safe.put(SAFE_EXCEPTION_TYPE, exceptionType);
            }
            String errorType = safeErrorType();
            if (errorType != null) {
                safe.put(SAFE_ERROR_TYPE, errorType);
            }
            String exceptionLocation = safeExceptionLocation();
            if (exceptionLocation != null) {
                safe.put(SAFE_EXCEPTION_LOCATION, exceptionLocation);
            }
            return safe.build();
        }

        private String safeErrorType() {
            Long status = safeStatus();
            if (status != null) {
                if (source.getKind() == SpanKind.CLIENT && status >= 400) {
                    return Long.toString(status);
                }
                if (source.getKind() == SpanKind.SERVER && status >= 500) {
                    return Long.toString(status);
                }
                if (source.getKind() == SpanKind.SERVER && status >= 400) {
                    return null;
                }
            }
            if (source.getStatus().getStatusCode() == StatusCode.ERROR) {
                return safeExceptionType();
            }
            return null;
        }

        private String safeExceptionType() {
            Long status = safeStatus();
            if (source.getStatus().getStatusCode() != StatusCode.ERROR
                    && (status == null || status < 500)) {
                return null;
            }
            for (EventData event : source.getEvents()) {
                if (!"exception".equals(event.getName())) {
                    continue;
                }
                String type = event.getAttributes().get(EXCEPTION_TYPE);
                if (type == null || !SAFE_EXCEPTION_CLASS_NAME.matcher(type).matches()) {
                    continue;
                }
                int packageSeparator = Math.max(type.lastIndexOf('.'), type.lastIndexOf('$'));
                String simpleName = type.substring(packageSeparator + 1);
                if (SAFE_EXCEPTION_SIMPLE_NAME.matcher(simpleName).matches()) {
                    return simpleName;
                }
            }
            return null;
        }

        private String safeExceptionLocation() {
            Long status = safeStatus();
            if (source.getStatus().getStatusCode() != StatusCode.ERROR
                    && (status == null || status < 500)) {
                return null;
            }
            String recordedLocation = source.getAttributes().get(SAFE_EXCEPTION_LOCATION);
            if (SafeExceptionDetails.isSafeLocation(recordedLocation)) {
                return recordedLocation;
            }
            for (EventData event : source.getEvents()) {
                if (!"exception".equals(event.getName())) {
                    continue;
                }
                String stackTrace = event.getAttributes().get(EXCEPTION_STACKTRACE);
                if (stackTrace == null) {
                    continue;
                }
                String boundedStackTrace =
                        stackTrace.substring(
                                0, Math.min(stackTrace.length(), MAX_STACKTRACE_CHARS));
                for (String line : boundedStackTrace.split("\\R")) {
                    var frame = SAFE_APPLICATION_STACK_FRAME.matcher(line.strip());
                    if (!frame.matches()) {
                        continue;
                    }
                    String className = frame.group(1);
                    if (!SAFE_EXCEPTION_CLASS_NAME.matcher(className).matches()) {
                        continue;
                    }
                    return className + ":" + frame.group(2);
                }
            }
            return null;
        }

        private static SpanContext withoutTraceState(SpanContext context) {
            if (!context.isValid()) {
                return SpanContext.getInvalid();
            }
            return context.isRemote()
                    ? SpanContext.createFromRemoteParent(
                            context.getTraceId(),
                            context.getSpanId(),
                            context.getTraceFlags(),
                            TraceState.getDefault())
                    : SpanContext.create(
                            context.getTraceId(),
                            context.getSpanId(),
                            context.getTraceFlags(),
                            TraceState.getDefault());
        }

        @Override
        public SpanKind getKind() {
            return source.getKind();
        }

        @Override
        public SpanContext getSpanContext() {
            return withoutTraceState(source.getSpanContext());
        }

        @Override
        public SpanContext getParentSpanContext() {
            return withoutTraceState(source.getParentSpanContext());
        }

        @Override
        public StatusData getStatus() {
            StatusCode status = source.getStatus().getStatusCode();
            Long httpStatus = safeStatus();
            if (status != StatusCode.ERROR
                    && source.getKind() == SpanKind.SERVER
                    && httpStatus != null
                    && httpStatus >= 500) {
                status = StatusCode.ERROR;
            }
            return StatusData.create(status, "");
        }

        @Override
        public long getStartEpochNanos() {
            return source.getStartEpochNanos();
        }

        @Override
        public long getEndEpochNanos() {
            return source.getEndEpochNanos();
        }

        @Override
        public boolean hasEnded() {
            return source.hasEnded();
        }

        @Override
        public List<EventData> getEvents() {
            return List.of();
        }

        @Override
        public List<LinkData> getLinks() {
            return List.of();
        }

        @Override
        public int getTotalRecordedEvents() {
            return 0;
        }

        @Override
        public int getTotalRecordedLinks() {
            return 0;
        }

        @Override
        public int getTotalAttributeCount() {
            return getAttributes().size();
        }

        @Override
        public InstrumentationLibraryInfo getInstrumentationLibraryInfo() {
            return InstrumentationLibraryInfo.create("backend", "1");
        }

        @Override
        public InstrumentationScopeInfo getInstrumentationScopeInfo() {
            return InstrumentationScopeInfo.create("backend");
        }

        @Override
        public Resource getResource() {
            return resource;
        }
    }
}
