package com.diseaseprediction.observability;

import io.micrometer.common.KeyValue;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

/** Supplies a bounded route tag before the HTTP server observation starts. */
@Component
final class SafeServerRequestObservationConvention
        extends DefaultServerRequestObservationConvention {
    @Override
    protected KeyValue uri(ServerRequestObservationContext context) {
        HttpServletRequest request = context.getCarrier();
        String route =
                request == null
                        ? null
                        : SafeHttpRoutes.canonicalServerRoute(request.getRequestURI());
        return KeyValue.of("uri", route == null ? SafeHttpRoutes.UNMATCHED_ROUTE : route);
    }
}
