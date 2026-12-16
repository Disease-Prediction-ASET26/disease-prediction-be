package com.diseaseprediction.observability;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

/** Limits HTTP server observation routes to the reviewed route templates. */
@Component
final class SafeServerRouteObservationFilter implements ObservationFilter {
    @Override
    public Observation.Context map(Observation.Context context) {
        if (context instanceof ServerRequestObservationContext serverContext) {
            HttpServletRequest request = serverContext.getCarrier();
            String route =
                    request == null
                            ? SafeHttpRoutes.UNMATCHED_ROUTE
                            : SafeHttpRoutes.canonicalServerRoute(request.getRequestURI());
            if (route == null) {
                route = SafeHttpRoutes.UNMATCHED_ROUTE;
            }
            serverContext.setPathPattern(route);
            serverContext.addLowCardinalityKeyValue(KeyValue.of("uri", route));
        }
        return context;
    }
}
