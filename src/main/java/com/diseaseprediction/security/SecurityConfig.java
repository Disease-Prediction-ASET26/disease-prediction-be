package com.diseaseprediction.security;

import com.diseaseprediction.repository.UserRepository;
import com.diseaseprediction.security.hanko.HankoProperties;
import com.diseaseprediction.security.hanko.HankoSessionCheckFilter;
import com.diseaseprediction.security.hanko.HankoSessionClient;
import com.diseaseprediction.security.hanko.IdentityQuarantineFilter;
import com.diseaseprediction.security.hanko.IdentityQuarantineProperties;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

import java.time.Clock;

/**
 * API security (MDD Iteration 6). Every request needs a Hanko session JWT in {@code Authorization:
 * Bearer}. Spring's resource server checks the signature (RS256 against Hanko's JWKS), expiry,
 * issuer and audience from the {@code spring.security.oauth2.resourceserver.jwt.*} properties;
 * {@link HankoSessionCheckFilter} then checks with Hanko that the session is still active.
 *
 * <p>Stateless: no HTTP session and no cookies, so CSRF protection is not needed.
 */
@Configuration
@EnableConfigurationProperties({HankoProperties.class, IdentityQuarantineProperties.class})
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            UserRepository userRepository,
            HankoSessionClient hankoSessionClient,
            HankoProperties hankoProperties,
            IdentityQuarantineProperties quarantineProperties,
            @Value("${management.server.port:-1}") int managementPort,
            @Value("${server.port:8080}") int serverPort)
            throws Exception {
        RoleAuthoritiesConverter roleAuthoritiesConverter =
                new RoleAuthoritiesConverter(userRepository);
        ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint();
        ProblemAccessDeniedHandler accessDeniedHandler = new ProblemAccessDeniedHandler();
        HankoSessionCheckFilter sessionCheckFilter =
                new HankoSessionCheckFilter(
                        hankoSessionClient,
                        entryPoint,
                        hankoProperties.sessionCheckTtl(),
                        Clock.systemUTC());

        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(
                        requests ->
                                requests
                                        // Error pages for already-checked requests (e.g. a 502).
                                        .dispatcherTypeMatchers(DispatcherType.ERROR)
                                        .permitAll()
                                        // Exposed only on the separate, private management port.
                                        .requestMatchers(
                                                request ->
                                                        isPrivatePrometheusRequest(
                                                                request,
                                                                managementPort,
                                                                serverPort))
                                        .permitAll()
                                        // MDD Iteration 12c: the sign-in page asks what an
                                        // invitation is for before the invitee has a session.
                                        .requestMatchers(HttpMethod.POST, "/api/invitations/lookup")
                                        .permitAll()
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/api/me/consents",
                                                "/api/assessments",
                                                "/api/assessments/{assessmentId}/report/send")
                                        .hasRole("PATIENT")
                                        .requestMatchers("/api/appointments", "/api/availability")
                                        .hasRole("PATIENT")
                                        .requestMatchers("/api/doctor/**")
                                        .hasRole("DOCTOR")
                                        .requestMatchers("/api/admin/**")
                                        .hasRole("ADMIN")
                                        .requestMatchers("/api/me")
                                        .authenticated()
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        resourceServer ->
                                resourceServer
                                        .jwt(
                                                jwt ->
                                                        jwt.jwtAuthenticationConverter(
                                                                roleAuthoritiesConverter))
                                        .authenticationEntryPoint(entryPoint)
                                        .accessDeniedHandler(accessDeniedHandler))
                .exceptionHandling(
                        exceptions ->
                                exceptions
                                        .authenticationEntryPoint(entryPoint)
                                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterAfter(sessionCheckFilter, BearerTokenAuthenticationFilter.class)
                .addFilterAfter(
                        new IdentityQuarantineFilter(quarantineProperties),
                        BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new AccountStatusFilter(), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    static boolean isPrivatePrometheusRequest(
            HttpServletRequest request, int managementPort, int serverPort) {
        return managementPort > 0
                && managementPort != serverPort
                && request.getLocalPort() == managementPort
                && HttpMethod.GET.matches(request.getMethod())
                && "/actuator/prometheus".equals(request.getRequestURI());
    }
}
