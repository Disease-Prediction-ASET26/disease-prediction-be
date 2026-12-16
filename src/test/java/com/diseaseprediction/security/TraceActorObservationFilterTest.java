package com.diseaseprediction.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceActorObservationFilterTest {
    private final TraceActorObservationFilter filter = new TraceActorObservationFilter();

    @Test
    void addsOnlyTheValidatedActorAsHighCardinalityTraceData() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE,
                "usr_0123456789abcdef0123456789abcdef");
        ServerRequestObservationContext context = context(request);

        Observation.Context mapped = filter.map(context);

        assertThat(mapped.getHighCardinalityKeyValues().stream())
                .anySatisfy(
                        value -> {
                            assertThat(value.getKey()).isEqualTo(TraceActorInterceptor.ATTRIBUTE);
                            assertThat(value.getValue())
                                    .isEqualTo("usr_0123456789abcdef0123456789abcdef");
                        });
        assertThat(mapped.getLowCardinalityKeyValues().stream())
                .noneMatch(value -> value.getKey().equals(TraceActorInterceptor.ATTRIBUTE));
    }

    @Test
    void rejectsRawIdentityAndMalformedActorValues() {
        for (String invalid :
                new String[] {
                    "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8",
                    "private-canary@example.test",
                    "usr_0123456789ABCDEF0123456789abcdef",
                    "usr_0123456789abcdef0123456789abcdef?"
                }) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE, invalid);
            ServerRequestObservationContext context = context(request);

            filter.map(context);

            assertThat(context.getHighCardinalityKeyValues().stream())
                    .noneMatch(value -> value.getKey().equals(TraceActorInterceptor.ATTRIBUTE));
            assertThat(context.getLowCardinalityKeyValues().stream())
                    .noneMatch(value -> value.getKey().equals(TraceActorInterceptor.ATTRIBUTE));
        }
    }

    @Test
    void ignoresOtherObservationContexts() {
        Observation.Context context = new Observation.Context();

        assertThat(filter.map(context)).isSameAs(context);
        assertThat(context.getHighCardinalityKeyValues().stream()).isEmpty();
    }

    private static ServerRequestObservationContext context(MockHttpServletRequest request) {
        return new ServerRequestObservationContext(request, new MockHttpServletResponse());
    }
}
