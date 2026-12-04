package com.isc.edrak.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * A console account whose password was reset by an admin may do nothing but
 * find out who it is and change that password (ADR-051 §5). Runs after the
 * bearer filter, so the token has been verified before its claim is believed.
 *
 * <p>Not a bean on purpose: a {@code Filter} bean is registered by Boot for
 * every request, outside the chains. Each chain constructs its own.
 */
final class MustChangePasswordFilter extends OncePerRequestFilter {

    static final String CLAIM = "must_change_password";
    static final String MESSAGE = "Change your password first.";

    /** What such a token may still do on the API: method and exact path. */
    static final Set<String> API_ALLOWED = Set.of(
            "GET /api/v1/identity",
            "GET /api/v1/console/identity",
            "POST /api/v1/console/session/change-password");

    @FunctionalInterface
    interface Refusal {
        void write(HttpServletResponse response) throws IOException;
    }

    private final Set<String> allowed;
    private final Refusal refusal;

    MustChangePasswordFilter(Set<String> allowed, Refusal refusal) {
        this.allowed = allowed;
        this.refusal = refusal;
    }

    /** The API's refusal: {@code 403 {"message":"Change your password first."}}. */
    static MustChangePasswordFilter forApi() {
        return new MustChangePasswordFilter(API_ALLOWED, response -> {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"message\":\"" + MESSAGE + "\"}");
        });
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (mustChange() && !allowed.contains(request.getMethod() + " " + pathOf(request))) {
            refusal.write(response);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean mustChange() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken jwt
                && Boolean.TRUE.equals(jwt.getToken().getClaimAsBoolean(CLAIM));
    }

    private static String pathOf(HttpServletRequest request) {
        var uri = request.getRequestURI();
        var context = request.getContextPath();
        var path = context != null && !context.isEmpty() && uri.startsWith(context) ? uri.substring(context.length()) : uri;
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
