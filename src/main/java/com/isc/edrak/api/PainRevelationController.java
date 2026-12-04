package com.isc.edrak.api;

import com.isc.edrak.pain.revelation.PainRevelations;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ADR-106: the runs that failed the customer, and what EdrakQi asked the agent that reported them. Newest first,
 * paged and counted as the console's other lists are; filtered by state (OPEN, ANSWERED, LAPSED) and by agent.
 */
@RestController
@RequestMapping("/api/v1/pain-revelation-requests")
public class PainRevelationController {

    static final int DEFAULT_LIMIT = 50;

    private final PainRevelations revelations;
    private final CallerIdentityResolver callerResolver;

    public PainRevelationController(PainRevelations revelations, CallerIdentityResolver callerResolver) {
        this.revelations = revelations;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public List<PainRevelations.Request> list(@RequestParam(name = "state", required = false) String state,
                                              @RequestParam(name = "agent", required = false) String agent,
                                              @RequestParam(name = "limit", required = false) Integer limit,
                                              @RequestParam(name = "offset", required = false) Long offset) {
        var max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > PainRevelations.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and %d.".formatted(PainRevelations.MAX_LIMIT));
        }
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must be 0 or more.");
        }
        return revelations.list(state, agent, max, offset == null ? 0 : offset, callerResolver.current());
    }

    @GetMapping("/count")
    public Map<String, Long> count(@RequestParam(name = "state", required = false) String state,
                                   @RequestParam(name = "agent", required = false) String agent) {
        return Map.of("total", revelations.count(state, agent, callerResolver.current()));
    }

    @GetMapping("/{ref}")
    public PainRevelations.Request get(@PathVariable String ref) {
        return revelations.read(ref, callerResolver.current())
                .orElseThrow(() -> new com.isc.edrak.pain.PainNotFoundException(ref));
    }
}
