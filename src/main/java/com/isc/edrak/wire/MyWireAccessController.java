package com.isc.edrak.wire;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * What of the wire the caller reads (ADR-092), so the console shows a person the Wire when they hold it, and says
 * which agents. Their own grant only, never anyone else's, and nothing of the wire itself: the wire's own endpoints
 * decide every reading again, from the record. A person only; an agent is refused here as at the wire.
 */
@RestController
public class MyWireAccessController {

    private final WireAccess access;
    private final CallerIdentityResolver callerResolver;

    public MyWireAccessController(WireAccess access, CallerIdentityResolver callerResolver) {
        this.access = access;
        this.callerResolver = callerResolver;
    }

    /**
     * @param validator  whether they read all of it as a validator, whatever a grant says
     * @param granted    whether they hold a live grant
     * @param everyAgent whether it gives every agent
     * @param agents     the agents it gives, lower-case; empty for every agent and for none
     */
    public record MyWireAccess(boolean validator, boolean granted, boolean everyAgent, List<String> agents,
                               Instant grantedAt) {
    }

    @GetMapping("/api/v1/me/wire-access")
    public MyWireAccess mine() {
        var caller = callerResolver.current();
        if (caller.isAgent()) {
            throw new NotAuthorizedException("The wire is read by people; an agent holds no grant of it.");
        }
        var grant = access.liveFor(caller.subject()).orElse(null);
        return new MyWireAccess(caller.hasScope(CallerIdentity.SCOPE_VALIDATE), grant != null,
                grant != null && grant.everyAgent(), grant == null ? List.of() : grant.agents(),
                grant == null ? null : grant.grantedAt());
    }
}
