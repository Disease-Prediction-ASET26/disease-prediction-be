package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SafeServerRouteObservationFilterTest {
    private final SafeServerRouteObservationFilter filter = new SafeServerRouteObservationFilter();

    @Test
    void canonicalizesKnownRoutesBeforeRecordingServerObservations() {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/assessments/private-canary");
        ServerRequestObservationContext context = context(request);
        context.setPathPattern("/unreviewed/{value}");

        Observation.Context mapped = filter.map(context);

        assertThat(mapped).isSameAs(context);
        assertThat(context.getPathPattern()).isEqualTo("/api/assessments/{assessmentId}");
        assertThat(context.getLowCardinalityKeyValues().stream())
                .anySatisfy(
                        value -> {
                            assertThat(value.getKey()).isEqualTo("uri");
                            assertThat(value.getValue())
                                    .isEqualTo("/api/assessments/{assessmentId}");
                        });
    }

    @Test
    void mapsUnapprovedRoutesToFixedTemplateInsteadOfExportingRequestSegments() {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/private-canary/person@example.invalid");
        ServerRequestObservationContext context = context(request);
        context.setPathPattern("/private-canary/{email}");

        filter.map(context);

        assertThat(context.getPathPattern()).isEqualTo(SafeHttpRoutes.UNMATCHED_ROUTE);
        assertThat(context.getLowCardinalityKeyValues().stream())
                .anySatisfy(
                        value -> {
                            assertThat(value.getKey()).isEqualTo("uri");
                            assertThat(value.getValue()).isEqualTo(SafeHttpRoutes.UNMATCHED_ROUTE);
                        });
    }

    @Test
    void leavesNonHttpObservationsUnchanged() {
        Observation.Context context = new Observation.Context();

        assertThat(filter.map(context)).isSameAs(context);
        assertThat(context.getLowCardinalityKeyValues().stream()).isEmpty();
    }

    private static ServerRequestObservationContext context(MockHttpServletRequest request) {
        return new ServerRequestObservationContext(request, new MockHttpServletResponse());
    }
}
