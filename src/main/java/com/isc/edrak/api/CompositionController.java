package com.isc.edrak.api;

import com.isc.edrak.composition.Compositions;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ADR-107: what EdrakQi composed from its kernels, around each core pain. Newest first, paged and counted as the
 * console's other lists are; filtered by state (COMPOSED, OPEN, FAILED) and by area. Read only: compositions are
 * written by EdrakQi.
 */
@RestController
@RequestMapping("/api/v1/compositions")
public class CompositionController {

    static final int DEFAULT_LIMIT = 50;

    private final Compositions compositions;
    private final CallerIdentityResolver callerResolver;

    public CompositionController(Compositions compositions, CallerIdentityResolver callerResolver) {
        this.compositions = compositions;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public List<Compositions.Composition> list(@RequestParam(name = "state", required = false) String state,
                                               @RequestParam(name = "area", required = false) String area,
                                               @RequestParam(name = "limit", required = false) Integer limit,
                                               @RequestParam(name = "offset", required = false) Long offset) {
        var max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > Compositions.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and %d.".formatted(Compositions.MAX_LIMIT));
        }
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must be 0 or more.");
        }
        return compositions.list(state, area, max, offset == null ? 0 : offset, callerResolver.current());
    }

    @GetMapping("/count")
    public Map<String, Long> count(@RequestParam(name = "state", required = false) String state,
                                   @RequestParam(name = "area", required = false) String area) {
        return Map.of("total", compositions.count(state, area, callerResolver.current()));
    }

    @GetMapping("/{ref}")
    public Compositions.Composition get(@PathVariable String ref) {
        return compositions.read(ref, callerResolver.current())
                .orElseThrow(() -> new CompositionNotFoundException(ref));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(CompositionNotFoundException.class)
    public org.springframework.http.ResponseEntity<com.isc.edrak.api.dto.ApiError> notFound(CompositionNotFoundException exception) {
        var status = org.springframework.http.HttpStatus.NOT_FOUND;
        return org.springframework.http.ResponseEntity.status(status)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(new com.isc.edrak.api.dto.ApiError(java.time.Instant.now(), status.value(), status.getReasonPhrase(),
                        exception.getMessage(), com.isc.edrak.observability.CorrelationId.current()));
    }

    /** A composition the caller cannot see is not found, as with every other record. */
    static class CompositionNotFoundException extends RuntimeException {
        CompositionNotFoundException(String ref) {
            super("No composition " + ref + ".");
        }
    }
}
