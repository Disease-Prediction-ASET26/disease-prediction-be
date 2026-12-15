package com.diseaseprediction.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Base64;
import java.util.List;

class TraceActorInterceptorTest {
    private static final String SUBJECT = "e7862492-d056-4ac7-8dc6-7dfb3a5bb5d8";

    @AfterEach
    void clearThreadContext() {
        SecurityContextHolder.clearContext();
        MDC.remove(TraceActorInterceptor.ATTRIBUTE);
    }

    @Test
    void storesThePseudonymForTheServerObservationAndClearsRequestScopedMdc() throws Exception {
        TraceActorInterceptor interceptor = new TraceActorInterceptor(generator());
        SecurityContextHolder.getContext().setAuthentication(authentication(SUBJECT, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();

        String pseudonym = MDC.get(TraceActorInterceptor.ATTRIBUTE);
        assertThat(pseudonym).matches("usr_[0-9a-f]{32}").doesNotContain(SUBJECT);
        assertThat(request.getAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE))
                .isEqualTo(pseudonym);

        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isNull();
        assertThat(
                        request.getAttribute(
                                "com.diseaseprediction.security.TraceActorInterceptor.originalMdcActor"))
                .isNull();
    }

    @Test
    void restoresOnlyAStrictPriorPseudonymAfterSynchronousCompletion() throws Exception {
        TraceActorInterceptor interceptor = new TraceActorInterceptor(generator());
        String previousActor = "usr_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        MDC.put(TraceActorInterceptor.ATTRIBUTE, previousActor);
        SecurityContextHolder.getContext().setAuthentication(authentication(SUBJECT, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isNotEqualTo(previousActor);

        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isEqualTo(previousActor);
    }

    @Test
    void clearsMalformedPreviousValuesOnDeactivatedAsyncRequests() throws Exception {
        TraceActorInterceptor interceptor = new TraceActorInterceptor(generator());
        MDC.put(TraceActorInterceptor.ATTRIBUTE, SUBJECT);
        SecurityContextHolder.getContext()
                .setAuthentication(
                        authentication(
                                SUBJECT,
                                List.of(
                                        new SimpleGrantedAuthority(
                                                RoleAuthoritiesConverter.DEACTIVATED_AUTHORITY))));
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isNull();

        interceptor.afterConcurrentHandlingStarted(request, response, new Object());

        assertThat(MDC.get(TraceActorInterceptor.ATTRIBUTE)).isNull();
        assertThat(request.getAttribute(TraceActorInterceptor.REQUEST_ACTOR_ATTRIBUTE)).isNull();
    }

    private static TraceActorIdGenerator generator() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (i * 3);
        }
        return new TraceActorIdGenerator(Base64.getEncoder().encodeToString(key));
    }

    private static JwtAuthenticationToken authentication(
            String subject, List<SimpleGrantedAuthority> authorities) {
        Jwt jwt =
                Jwt.withTokenValue("private-token-canary")
                        .header("alg", "none")
                        .subject(subject)
                        .claim("email", "private-email-canary@example.test")
                        .build();
        return new JwtAuthenticationToken(jwt, authorities, subject);
    }
}
