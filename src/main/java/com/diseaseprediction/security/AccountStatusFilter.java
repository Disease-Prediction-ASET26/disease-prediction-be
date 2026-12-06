package com.diseaseprediction.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Refuses every request from a deactivated account (MDD Iteration 12c), so no endpoint has to check
 * the status itself. {@code GET /api/me} stays open: it returns the profile with {@code status
 * DEACTIVATED}, so the app can tell the user why nothing else works.
 *
 * <p>The status comes from {@link RoleAuthoritiesConverter}, which already loaded the user for the
 * role, so this filter makes no database call.
 */
public final class AccountStatusFilter extends OncePerRequestFilter {

    static final String PROFILE_PATH = "/api/me";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isDeactivated(SecurityContextHolder.getContext().getAuthentication())
                && !isOwnProfileRead(request)) {
            SecurityContextHolder.clearContext();
            ProblemResponseWriter.write(
                    response,
                    HttpStatus.FORBIDDEN,
                    "account-deactivated",
                    "This account has been deactivated. Contact an administrator.");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isDeactivated(Authentication authentication) {
        return authentication != null
                && authentication.getAuthorities().stream()
                        .anyMatch(
                                authority ->
                                        RoleAuthoritiesConverter.DEACTIVATED_AUTHORITY.equals(
                                                authority.getAuthority()));
    }

    private static boolean isOwnProfileRead(HttpServletRequest request) {
        return HttpMethod.GET.matches(request.getMethod())
                && PROFILE_PATH.equals(request.getRequestURI());
    }
}
