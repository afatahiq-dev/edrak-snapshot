package com.isc.edrak.buildercallback;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.review.BuildDeliveryService;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * What EdrakQi told the builder's callback endpoint, and whether it was heard (ADR-101). Read by people with
 * {@code edrak.read} — for one build request only when their clearance covers it, as the request itself is read —
 * and never by agents; a PARKED event is put back in the queue by an administrator ({@code edrak.admin}).
 */
@RestController
@RequestMapping("/api/v1/builder-callbacks")
public class BuilderCallbackController {

    private final BuilderCallbacks callbacks;
    private final BuildDeliveryService builds;
    private final com.isc.edrak.review.BuildRequestStore requests;
    private final CallerIdentityResolver callerResolver;

    public BuilderCallbackController(BuilderCallbacks callbacks, BuildDeliveryService builds,
                                     com.isc.edrak.review.BuildRequestStore requests,
                                     CallerIdentityResolver callerResolver) {
        this.requests = requests;
        this.callbacks = callbacks;
        this.builds = builds;
        this.callerResolver = callerResolver;
    }

    /**
     * @param build a BLD- reference: that request's events, oldest first; without it the latest 100, newest first
     * @param state PENDING, DELIVERED or PARKED, to narrow the latest (ignored with {@code build})
     */
    @GetMapping
    public Listing list(@RequestParam(required = false) String build, @RequestParam(required = false) String state) {
        var caller = callerResolver.current();
        BuilderCallbacks.refuseAgents(caller); // before anything about the request is said
        String ref = null;
        if (build != null && !build.isBlank()) {
            ref = builds.require(build.strip(), caller).publicId(); // 404 unless the caller may read the request
        }
        var items = callbacks.list(ref, state, caller);
        if (ref == null) { // across requests: only those the caller's clearance covers
            var readable = new java.util.HashMap<String, Boolean>();
            items = items.stream().filter(c -> readable.computeIfAbsent(c.buildRef(), b -> requests.find(b)
                    .map(r -> builds.mayRead(r, caller)).orElse(false))).toList();
        }
        return new Listing(callbacks.enabled(), items);
    }

    /** Whether the callback is on here, and the events. */
    public record Listing(boolean enabled, List<BuilderCallbackStore.Callback> items) {
    }

    @PostMapping("/{eventId}/retry")
    public BuilderCallbackStore.Callback retry(@PathVariable String eventId) {
        UUID id;
        try {
            id = UUID.fromString(eventId);
        } catch (IllegalArgumentException e) {
            throw new RefusedException("CALLBACK_NOT_FOUND", 404, "No builder callback " + eventId + ".",
                    "List them with GET /api/v1/builder-callbacks.");
        }
        return callbacks.retry(id, callerResolver.current());
    }
}
