package com.diseaseprediction.observability;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.handler.TracingObservationHandler;
import io.micrometer.tracing.propagation.Propagator;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

/** Makes the servlet request observation the explicit owner of its inbound server span. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
final class SafeServerTracingObservationHandler
        implements TracingObservationHandler<ServerRequestObservationContext> {
    private final Tracer tracer;
    private final PropagatingReceiverTracingObservationHandler<ServerRequestObservationContext>
            delegate;

    SafeServerTracingObservationHandler(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.delegate = new PropagatingReceiverTracingObservationHandler<>(tracer, propagator);
    }

    @Override
    public boolean supportsContext(io.micrometer.observation.Observation.Context context) {
        return context instanceof ServerRequestObservationContext;
    }

    @Override
    public void onStart(ServerRequestObservationContext context) {
        delegate.onStart(context);
    }

    @Override
    public void onStop(ServerRequestObservationContext context) {
        delegate.onStop(context);
    }

    @Override
    public Tracer getTracer() {
        return tracer;
    }
}
