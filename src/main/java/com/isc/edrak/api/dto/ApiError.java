package com.isc.edrak.api.dto;

import java.time.Instant;

/**
 * @param correlationId echoed so a caller can quote it when asking why a
 *                      governed action was refused
 */
public record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        String correlationId) {
}
