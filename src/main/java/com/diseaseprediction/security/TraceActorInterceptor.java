package com.diseaseprediction.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

/** Adds a keyed actor pseudonym to an authorized MVC request's server span and log context. */
public final class TraceActorInterceptor implements AsyncHandlerInterceptor {
    public static final String ATTRIBUTE = "enduser.pseudo.id";
    public static final String REQUEST_ACTOR_ATTRIBUTE =
            TraceActorInterceptor.class.getName() + ".pseudonymousActor";
    private static final String MDC_STATE_ATTRIBUTE =
            TraceActorInterceptor.class.getName() + ".originalMdcActor";

    private final TraceActorIdGenerator actorIds;

    TraceActorInterceptor(TraceActorIdGenerator actorIds) {
        this.actorIds = actorIds;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        String currentActor = MDC.get(ATTRIBUTE);
        request.setAttribute(
                MDC_STATE_ATTRIBUTE, new MdcState(isPseudonym(currentActor) ? currentActor : null));
        MDC.remove(ATTRIBUTE);

        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication instanceof JwtAuthenticationToken jwtAuthentication
                    && !isDeactivated(jwtAuthentication)) {
                actorIds.forSubject(jwtAuthentication.getToken().getSubject())
                        .ifPresent(
                                pseudonym -> {
                                    request.setAttribute(REQUEST_ACTOR_ATTRIBUTE, pseudonym);
                                    MDC.put(ATTRIBUTE, pseudonym);
                                });
            }
            return true;
        } catch (RuntimeException | Error failure) {
            restoreMdc(request);
            throw failure;
        }
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception exception) {
        restoreMdc(request);
    }

    @Override
    public void afterConcurrentHandlingStarted(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        restoreMdc(request);
    }

    private static void restoreMdc(HttpServletRequest request) {
        Object state = request.getAttribute(MDC_STATE_ATTRIBUTE);
        request.removeAttribute(MDC_STATE_ATTRIBUTE);
        if (state instanceof MdcState mdcState && mdcState.previousActor() != null) {
            MDC.put(ATTRIBUTE, mdcState.previousActor());
        } else {
            MDC.remove(ATTRIBUTE);
        }
    }

    private static boolean isPseudonym(String value) {
        return value != null && value.matches("usr_[0-9a-f]{32}");
    }

    private static boolean isDeactivated(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(RoleAuthoritiesConverter.DEACTIVATED_AUTHORITY::equals);
    }

    private record MdcState(String previousActor) {}
}
