package com.isc.edrak.api;

import com.isc.edrak.composition.KernelRequests;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ADR-107 B: what EdrakQi asked Nawaar for, because composition left it open. Newest first, paged and counted as the
 * console's other lists are; filtered by state (OPEN, ANSWERED, LAPSED, SETTLED), area and what is needed. Read only:
 * requests are opened by EdrakQi and answered through the propose tools.
 */
@RestController
@RequestMapping("/api/v1/kernel-requests")
public class KernelRequestController {

    static final int DEFAULT_LIMIT = 50;

    private final KernelRequests requests;
    private final CallerIdentityResolver callerResolver;

    public KernelRequestController(KernelRequests requests, CallerIdentityResolver callerResolver) {
        this.requests = requests;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public List<KernelRequests.Request> list(@RequestParam(name = "state", required = false) String state,
                                             @RequestParam(name = "area", required = false) String area,
                                             @RequestParam(name = "needed", required = false) String needed,
                                             @RequestParam(name = "limit", required = false) Integer limit,
                                             @RequestParam(name = "offset", required = false) Long offset) {
        var max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > KernelRequests.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and %d.".formatted(KernelRequests.MAX_LIMIT));
        }
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must be 0 or more.");
        }
        return requests.list(state, area, needed, max, offset == null ? 0 : offset, callerResolver.current());
    }

    @GetMapping("/count")
    public Map<String, Long> count(@RequestParam(name = "state", required = false) String state,
                                   @RequestParam(name = "area", required = false) String area,
                                   @RequestParam(name = "needed", required = false) String needed) {
        return Map.of("total", requests.count(state, area, needed, callerResolver.current()));
    }

    @GetMapping("/{ref}")
    public KernelRequests.Request get(@PathVariable String ref) {
        return requests.read(ref, callerResolver.current())
                .orElseThrow(() -> new KernelRequestNotFoundException(ref));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(KernelRequestNotFoundException.class)
    public org.springframework.http.ResponseEntity<com.isc.edrak.api.dto.ApiError> notFound(
            KernelRequestNotFoundException exception) {
        var status = org.springframework.http.HttpStatus.NOT_FOUND;
        return org.springframework.http.ResponseEntity.status(status)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(new com.isc.edrak.api.dto.ApiError(java.time.Instant.now(), status.value(),
                        status.getReasonPhrase(), exception.getMessage(),
                        com.isc.edrak.observability.CorrelationId.current()));
    }

    /** A request the caller cannot see is not found, as with every other record. */
    static class KernelRequestNotFoundException extends RuntimeException {
        KernelRequestNotFoundException(String ref) {
            super("No kernel request " + ref + ".");
        }
    }
}
