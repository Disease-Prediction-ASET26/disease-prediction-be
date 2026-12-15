package com.diseaseprediction.observability;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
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

/** Exports a strict allowlist, including when a framework captures an exception or URL. */
final class SafeSpanExporter implements SpanExporter {
    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Set<String> HTTP_ROUTES =
            Set.of(
                    "/api/me",
                    "/api/me/consents",
                    "/api/invitations/lookup",
                    "/api/me/invitation",
                    "/api/doctor/reports",
                    "/api/doctor/reports/{reportId}",
                    "/api/doctor/reports/{reportId}/review",
                    "/api/admin/invitations",
                    "/api/admin/invitations/{invitationId}/resend",
                    "/api/admin/invitations/{invitationId}/revoke",
                    "/api/admin/users",
                    "/api/admin/users/{userId}/deactivate",
                    "/api/admin/users/{userId}/reactivate",
                    "/api/admin/doctors/{userId}/verify",
                    "/api/admin/audit-events",
                    "/api/admin/overview",
                    "/api/assessments",
                    "/api/assessments/followup",
                    "/api/assessments/{assessmentId}/report/send",
                    "/api/assessments/{assessmentId}");
    private static final Set<String> HTTP_CLIENT_PATHS =
            Set.of("/predict", "/predict/followup", "/sessions/validate");
    private static final Set<String> ENVIRONMENTS = Set.of("development", "production", "local");
    private final SpanExporter delegate;
    private final Resource resource;

    SafeSpanExporter(SpanExporter delegate, String environment) {
        this.delegate = delegate;
        this.resource =
                Resource.create(
                        Attributes.of(
                                AttributeKey.stringKey("service.name"),
                                "disease-prediction-be",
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
        private static final AttributeKey<String> METHOD = AttributeKey.stringKey("http.method");
        private static final AttributeKey<String> REQUEST_METHOD =
                AttributeKey.stringKey("http.request.method");
        private static final AttributeKey<String> STATUS =
                AttributeKey.stringKey("http.status_code");
        private static final AttributeKey<Long> RESPONSE_STATUS =
                AttributeKey.longKey("http.response.status_code");
        private static final AttributeKey<String> ROUTE = AttributeKey.stringKey("http.route");
        private static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");
        private static final AttributeKey<String> HTTP_TARGET =
                AttributeKey.stringKey("http.target");
        private static final AttributeKey<String> URL_FULL = AttributeKey.stringKey("url.full");
        private static final AttributeKey<String> HTTP_URL = AttributeKey.stringKey("http.url");

        @Override
        public String getName() {
            String method = safeMethod();
            if (method == null && hasMethodAttribute()) {
                return "operation";
            }

            String route = source.getAttributes().get(ROUTE);
            if (source.getKind() == SpanKind.CLIENT) {
                if (route != null && HTTP_CLIENT_PATHS.contains(route)) {
                    return routeName(method, route);
                }
                String path = clientPath();
                if (path != null && HTTP_CLIENT_PATHS.contains(path)) {
                    return routeName(method, path);
                }
            }

            if (route != null && HTTP_ROUTES.contains(route)) {
                return routeName(method, route);
            }

            return method == null ? "operation" : method + " request";
        }

        private boolean hasMethodAttribute() {
            Attributes attributes = source.getAttributes();
            return attributes.get(REQUEST_METHOD) != null || attributes.get(METHOD) != null;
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
            String method = source.getAttributes().get(REQUEST_METHOD);
            if (method == null) {
                method = source.getAttributes().get(METHOD);
            }
            return method != null && METHODS.contains(method) ? method : null;
        }

        @Override
        public Attributes getAttributes() {
            Attributes attributes = source.getAttributes();
            AttributesBuilder safe = Attributes.builder();
            for (AttributeKey<String> key : List.of(METHOD, REQUEST_METHOD)) {
                String value = attributes.get(key);
                if (value != null && METHODS.contains(value)) {
                    safe.put(key, value);
                }
            }
            String route = attributes.get(ROUTE);
            if (route != null
                    && (HTTP_ROUTES.contains(route)
                            || (source.getKind() == SpanKind.CLIENT
                                    && HTTP_CLIENT_PATHS.contains(route)))) {
                safe.put(ROUTE, route);
            }
            String status = attributes.get(STATUS);
            if (status != null && status.matches("[1-5][0-9][0-9]")) {
                safe.put(STATUS, status);
            }
            Long responseStatus = attributes.get(RESPONSE_STATUS);
            if (responseStatus != null && responseStatus >= 100 && responseStatus <= 599) {
                safe.put(RESPONSE_STATUS, responseStatus);
            }
            return safe.build();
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
            return StatusData.create(source.getStatus().getStatusCode(), "");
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
