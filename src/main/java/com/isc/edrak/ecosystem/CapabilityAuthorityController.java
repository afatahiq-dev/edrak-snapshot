package com.isc.edrak.ecosystem;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The capability authority (Labeeb): which endpoint and tool answer for ISC's capabilities, and a sync on demand.
 *
 * <p>Served at {@code /api/v1/capability-authority}, not under
 * {@code /api/v1/capabilities}: that prefix is the capability register's, whose
 * {@code /{ref}} would read {@code authority} and {@code sync} as references.
 * The console's route is kept as an alias on the same handler.
 */
@RestController
@RequestMapping({"/api/v1/capability-authority", "/api/v1/console/capabilities"})
@ConditionalOnProperty(prefix = "edrak.console", name = "enabled", havingValue = "true")
public class CapabilityAuthorityController {

    public record Configure(UUID endpoint, String tool, String queryField, List<String> queries) {
    }

    public record Sync(List<String> queries) {
    }

    private final CapabilityAuthorityService authority;
    private final CallerIdentityResolver callerResolver;

    public CapabilityAuthorityController(CapabilityAuthorityService authority, CallerIdentityResolver callerResolver) {
        this.authority = authority;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/authority")
    public Map<String, Object> authority() {
        return authority.authority().<Map<String, Object>>map(a -> Map.of("configured", true, "authority", a)).orElse(Map.of("configured", false));
    }

    @PutMapping("/authority")
    public CapabilityAuthorityService.Authority configure(@RequestBody Configure request) {
        var caller = callerResolver.current();
        if (caller.isAgent() || !caller.mayReadProposals()) {
            throw new NotAuthorizedException("Naming the capability authority is a validator's act on the console.");
        }
        return authority.configure(request.endpoint(), request.tool(), request.queryField(), request.queries(), caller);
    }

    @PostMapping("/sync")
    public CapabilityAuthorityService.SyncReport sync(@RequestBody(required = false) Sync request) {
        var caller = callerResolver.current();
        if (caller.isAgent()) {
            throw new NotAuthorizedException("The sync is asked from the console by a person; an agent registers capabilities itself over POST /api/v1/capabilities.");
        }
        return authority.sync(request == null ? null : request.queries(), caller);
    }
}
