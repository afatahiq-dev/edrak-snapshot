package com.isc.edrak.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Accepts the Hub's correlation ID, or mints one, and makes it available to
 * logging, the audit trail and downstream calls for the life of the request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class CorrelationIdFilter extends OncePerRequestFilter {

    private static final int MAX_LENGTH = 64;

    private final ObservabilityProperties properties;

    public CorrelationIdFilter(ObservabilityProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        var correlationId = sanitise(request.getHeader(properties.correlationHeader()));
        MDC.put(CorrelationId.MDC_KEY, correlationId);
        response.setHeader(properties.correlationHeader(), correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    /**
     * An inbound header is caller-supplied text that lands in logs and audit
     * rows, so it is length-capped and restricted to identifier characters.
     */
    private String sanitise(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return UUID.randomUUID().toString();
        }
        var trimmed = candidate.trim();
        if (trimmed.length() > MAX_LENGTH) {
            trimmed = trimmed.substring(0, MAX_LENGTH);
        }
        return trimmed.replaceAll("[^A-Za-z0-9._:-]", "_");
    }
}
