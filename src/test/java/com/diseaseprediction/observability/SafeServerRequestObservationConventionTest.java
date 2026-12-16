package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SafeServerRequestObservationConventionTest {
    private final SafeServerRequestObservationConvention convention =
            new SafeServerRequestObservationConvention();

    @Test
    void emitsReviewedRouteBeforeMvcHasMatchedTheRequest() {
        ServerRequestObservationContext context = context("/api/me");

        assertThat(convention.getLowCardinalityKeyValues(context).stream())
                .anySatisfy(
                        value -> {
                            assertThat(value.getKey()).isEqualTo("uri");
                            assertThat(value.getValue()).isEqualTo("/api/me");
                        });
    }

    @Test
    void mapsUnapprovedPathSegmentsToUnmatchedBeforeObservationStarts() {
        ServerRequestObservationContext context = context("/private-canary/route-segment-canary");

        assertThat(convention.getLowCardinalityKeyValues(context).stream())
                .anySatisfy(
                        value -> {
                            assertThat(value.getKey()).isEqualTo("uri");
                            assertThat(value.getValue()).isEqualTo(SafeHttpRoutes.UNMATCHED_ROUTE);
                        });
    }

    private static ServerRequestObservationContext context(String requestUri) {
        return new ServerRequestObservationContext(
                new MockHttpServletRequest("GET", requestUri), new MockHttpServletResponse());
    }
}
