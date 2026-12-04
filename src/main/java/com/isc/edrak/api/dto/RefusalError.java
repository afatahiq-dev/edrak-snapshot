package com.isc.edrak.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * A coded refusal (EOC-001 art. 13): {@link ApiError}'s fields, plus the code
 * an agent branches on and the remedy a reader can act on, and the request
 * field refused when the refusal is about one ({@code serviceRefs}); left out
 * when it is about the request as a whole.
 */
public record RefusalError(
        Instant timestamp,
        int status,
        String error,
        String code,
        String message,
        String remedy,
        @JsonInclude(JsonInclude.Include.NON_NULL) String field,
        String correlationId) {
}
