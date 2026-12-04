package com.isc.edrak.observability;

import org.slf4j.MDC;

/**
 * Section 19: the correlation ID issued by the MCP Hub must propagate through
 * Edrak, model calls, database queries and projection events.
 */
public final class CorrelationId {

    public static final String MDC_KEY = "correlationId";

    private CorrelationId() {
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
