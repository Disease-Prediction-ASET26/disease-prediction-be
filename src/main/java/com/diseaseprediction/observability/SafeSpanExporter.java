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

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Exports a strict allowlist, including when a framework captures an exception or URL. */
final class SafeSpanExporter implements SpanExporter {
    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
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

        @Override
        public String getName() {
            String method = getAttributes().get(REQUEST_METHOD);
            if (method == null) {
                method = getAttributes().get(METHOD);
            }
            return method == null ? "operation" : method + " request";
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
