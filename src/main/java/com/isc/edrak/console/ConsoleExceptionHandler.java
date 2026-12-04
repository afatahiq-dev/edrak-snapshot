package com.isc.edrak.console;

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
 * The console's own refusals, in the API's one error shape.
 *
 * <p>Mapped here rather than in the API's handler because the API's handler
 * is the core's, and the core does not know the console's exceptions. Ordered
 * first so that the first advice Spring asks about a console exception is
 * this one, whatever a broader handler elsewhere might also match.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ConsoleExceptionHandler {

    /** No such chat for this caller: 404, the same body whether it never existed or is someone else's. */
    @ExceptionHandler(ConsoleChatNotFoundException.class)
    public ResponseEntity<ApiError> handleChatNotFound(ConsoleChatNotFoundException exception) {
        var status = HttpStatus.NOT_FOUND;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), status.value(), status.getReasonPhrase(), exception.getMessage(),
                CorrelationId.current()));
    }

    /** One's own chat asked for through the surface for reading other people's: 409, naming the ordinary route. */
    @ExceptionHandler(PersonConversationIsYoursException.class)
    public ResponseEntity<ApiError> handleOwnConversation(PersonConversationIsYoursException exception) {
        var status = HttpStatus.CONFLICT;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), status.value(), status.getReasonPhrase(), exception.getMessage(),
                CorrelationId.current()));
    }
}
