package com.isc.edrak.channel;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.wire.WireAccess;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Access requests over HTTP, for the person who decides them (ADR-049 amendment 2, decision 7): a holder of
 * {@code edrak.admin}, or a Knowledge Office validator. Thin on purpose; every rule is {@link AccessRequests}'s.
 * While channels are switched off every route answers 404, as if it did not exist.
 *
 * <p>No answer here carries an activation link, except two: a person added in the console ({@code add}, ADR-085) has
 * no agent to fetch it, and when the session that asked has closed the agent can no longer fetch it either, so
 * {@code add} and {@code reissue} answer the link (the last one voided) to the person who acted, this once, to pass on
 * themselves.
 *
 * <p>A person let in may also be given the wire of named agents (ADR-092), here, by the same people: on adding them,
 * or later from their drawer in People.
 */
@RestController
@RequestMapping("/api/v1/access-requests")
public class AccessRequestController {

    private final AccessRequests requests;
    private final WireAccess wire;
    private final CallerIdentityResolver callerResolver;

    public AccessRequestController(AccessRequests requests, WireAccess wire, CallerIdentityResolver callerResolver) {
        this.requests = requests;
        this.wire = wire;
        this.callerResolver = callerResolver;
    }

    /** @param functionCode the function the person acts for; @param clearance at most the approver's own */
    public record ApproveRequest(String username, String functionCode, String clearance) {
    }

    public record DeclineRequest(String reason) {
    }

    /**
     * A person added in the console (ADR-085); {@code mayConfirm} gives them the validator role, and
     * {@code wireAccess}, when it names agents or every agent, the wire of those agents (ADR-092).
     */
    public record AddRequest(String username, String displayName, String email, String functionCode, String clearance,
                             Boolean mayConfirm, String reason, AccessRequests.WireAccessAsked wireAccess) {
    }

    /** Taking the wire back; the reason is optional and kept in the audit. */
    public record WireRevokeRequest(String reason) {
    }

    @GetMapping
    public List<AccessRequests.View> list(@RequestParam(required = false) String state) {
        enabled();
        return requests.list(callerResolver.current(), state);
    }

    /**
     * Adds a person with no agent asking first (ADR-085). The answer carries the single-use activation link, to the
     * person who added them, this once.
     */
    @PostMapping
    public AccessRequests.Granted add(@RequestBody(required = false) AddRequest body) {
        enabled();
        var b = body == null ? new AddRequest(null, null, null, null, null, null, null, null) : body;
        return requests.add(callerResolver.current(), b.username(), b.displayName(), b.email(), b.functionCode(),
                b.clearance(), Boolean.TRUE.equals(b.mayConfirm()), b.reason(), b.wireAccess());
    }

    /**
     * The agents a grant of the wire may name (ADR-092): every party the wire has heard, and every agent EdrakQi
     * registers, most heard first.
     */
    @GetMapping("/wire-agents")
    public List<WireAccess.WireParty> wireAgents() {
        enabled();
        return wire.parties(callerResolver.current());
    }

    /** What of the wire this person reads, if anything (ADR-092). */
    @GetMapping("/{id}/wire-access")
    public AccessRequests.PersonWireAccess wireAccess(@PathVariable String id) {
        enabled();
        return requests.wireAccess(callerResolver.current(), id);
    }

    /** Gives this person the wire of the agents named, or of every agent, or changes it; a reason is required. */
    @PostMapping("/{id}/wire-access")
    public AccessRequests.PersonWireAccess giveWire(@PathVariable String id,
                                                    @RequestBody(required = false) AccessRequests.WireAccessAsked body) {
        enabled();
        return requests.giveWire(callerResolver.current(), id, body);
    }

    /** Takes the wire back: their open streams of it close, and their next reading is refused. */
    @PostMapping("/{id}/wire-access/revoke")
    public AccessRequests.PersonWireAccess takeWireBack(@PathVariable String id,
                                                        @RequestBody(required = false) WireRevokeRequest body) {
        enabled();
        return requests.takeWireBack(callerResolver.current(), id, body == null ? null : body.reason());
    }

    @GetMapping("/{id}")
    public AccessRequests.View get(@PathVariable String id) {
        enabled();
        return requests.get(callerResolver.current(), id);
    }

    @PostMapping("/{id}/approve")
    public AccessRequests.Granted approve(@PathVariable String id, @RequestBody(required = false) ApproveRequest body) {
        enabled();
        var b = body == null ? new ApproveRequest(null, null, null) : body;
        return requests.approve(callerResolver.current(), id, b.username(), b.functionCode(), b.clearance());
    }

    @PostMapping("/{id}/decline")
    public AccessRequests.View decline(@PathVariable String id, @RequestBody(required = false) DeclineRequest body) {
        enabled();
        return requests.decline(callerResolver.current(), id, body == null ? null : body.reason());
    }

    /**
     * Voids the current activation link. While the session that asked is open, its agent is told to fetch a fresh one;
     * once it has closed, the new link is answered here, to the approver, this once.
     */
    @PostMapping("/{id}/reissue")
    public AccessRequests.Granted reissue(@PathVariable String id) {
        enabled();
        return requests.reissue(callerResolver.current(), id);
    }

    private void enabled() {
        if (!requests.enabled()) {
            throw notEnabled();
        }
    }

    static RefusedException notEnabled() {
        return new RefusedException("NOT_FOUND", 404, "Not found.", null);
    }
}
