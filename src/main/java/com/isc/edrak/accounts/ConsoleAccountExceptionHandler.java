package com.isc.edrak.accounts;

import com.isc.edrak.api.dto.ApiError;
import com.isc.edrak.observability.CorrelationId;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * The console accounts' own refusals (ADR-051), in the same {@link ApiError}
 * body as {@code GlobalExceptionHandler}: an unknown id is {@code 404}; a
 * username or email taken, the last super admin, or the caller's own account
 * is {@code 409}. {@code 403} ({@code NotAuthorizedException}) and {@code 400}
 * ({@code IllegalArgumentException}, validation, unreadable body) stay with the
 * global handler.
 */
@RestControllerAdvice(basePackageClasses = ConsoleAccountExceptionHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ConsoleAccountExceptionHandler {

    @ExceptionHandler(ConsoleAccountNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ConsoleAccountNotFoundException exception) {
        return build(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(ConsoleAccountConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConsoleAccountConflictException exception) {
        return build(HttpStatus.CONFLICT, exception.getMessage());
    }

    private ResponseEntity<ApiError> build(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), status.value(), status.getReasonPhrase(), message, CorrelationId.current()));
    }
}
