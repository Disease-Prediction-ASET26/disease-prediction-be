package com.diseaseprediction.security;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

/** Adds a validated actor pseudonym to HTTP server traces, never to metrics. */
@Component
final class TraceActorObservationFilter implements ObservationFilter {
    @Override
    public Observation.Context map(Observation.Context context) {
        if (context instanceof ServerRequestObservationContext serverContext) {
            HttpServletRequest request = serverContext.getCarrier();
            Object value = request.getAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE);
            if (value instanceof String actor && actor.matches("usr_[0-9a-f]{32}")) {
                context.addHighCardinalityKeyValue(
                        KeyValue.of(TraceActorInterceptor.ATTRIBUTE, actor));
            }
        }
        return context;
    }
}
