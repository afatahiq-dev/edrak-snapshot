package com.isc.edrak.api;

import com.isc.edrak.api.dto.AssertRelationshipRequest;
import com.isc.edrak.api.dto.RelationshipResponse;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Typed relationships between canonical objects (specification sections 6.1
 * and 10.2).
 *
 * <p>Asserting is proposing. The edge is drawn in the graph when an authority
 * confirms it, and not before — a relationship is a claim about the enterprise
 * and is governed exactly like the knowledge that states it (ADR-009).
 */
@RestController
@RequestMapping("/api/v1/relationships")
public class RelationshipController {

    private final RelationshipService relationshipService;
    private final CallerIdentityResolver callerResolver;

    public RelationshipController(RelationshipService relationshipService,
                                  CallerIdentityResolver callerResolver) {
        this.relationshipService = relationshipService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RelationshipResponse assertRelationship(
            @Valid @RequestBody AssertRelationshipRequest request) {
        var relationship = relationshipService.propose(
                request.relationshipType(), request.sourcePublicId(), request.targetPublicId(),
                request.domainCodes(), request.confidence(), request.rationale(),
                request.sourceFragmentIds() == null ? java.util.List.of() : request.sourceFragmentIds(),
                request.sourceQuotes() == null ? java.util.List.of() : request.sourceQuotes(),
                callerResolver.current());
        return RelationshipResponse.from(relationship);
    }

    /**
     * Relationships by state: CONFIRMED is the memory; PROPOSED is the review
     * list, visible to callers entitled to proposals. Endpoints are named by
     * their public ids so a person reads "KN-00000001 governs cap.verify-identity"
     * rather than two UUIDs. Either way, only the edges whose two ends the
     * caller may read: an edge says something about both of its objects.
     */
    @GetMapping
    public java.util.List<RelationshipResponse> list(
            @org.springframework.web.bind.annotation.RequestParam(required = false, defaultValue = "CONFIRMED")
            com.isc.edrak.graph.RelationshipState state) {
        var caller = callerResolver.current();
        if (state != com.isc.edrak.graph.RelationshipState.CONFIRMED && !caller.mayReadProposals()) {
            throw new com.isc.edrak.governance.NotAuthorizedException(
                    "Reading proposed relationships needs the propose or validate scope.");
        }
        return relationshipService.inState(state, caller).stream().map(this::named).toList();
    }

    /** Every confirmed relationship touching one object, by its public id, that the caller may see. */
    @GetMapping("/of/{publicId}")
    public java.util.List<RelationshipResponse> of(@PathVariable String publicId) {
        var id = relationshipService.resolveAny(publicId);
        return relationshipService.confirmedOf(id, callerResolver.current()).stream().map(this::named).toList();
    }

    private RelationshipResponse named(com.isc.edrak.graph.KnowledgeRelationship r) {
        return RelationshipResponse.from(r,
                relationshipService.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId()),
                relationshipService.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId()));
    }

    @GetMapping("/{publicId}")
    public RelationshipResponse get(@PathVariable String publicId) {
        return RelationshipResponse.from(relationshipService.requireReadable(publicId, callerResolver.current()));
    }

    /** Confirming is what puts the edge in the graph. */
    @PostMapping("/{publicId}/confirm")
    public RelationshipResponse confirm(@PathVariable String publicId,
                                        @Valid @RequestBody ValidationRequest request) {
        return RelationshipResponse.from(relationshipService.confirm(
                publicId, request.reason(), callerResolver.current()));
    }

    /** Closes a relationship with its resolution on the record — for a contradiction, what settled it. */
    @PostMapping("/{publicId}/resolve")
    public RelationshipResponse resolve(@PathVariable String publicId,
                                        @Valid @RequestBody ResolveRequest request) {
        return named(relationshipService.resolve(publicId, request.reason(), request.survivor(),
                callerResolver.current()));
    }

    /** @param survivor the public id of the side that stands, when the resolution has one */
    public record ResolveRequest(@jakarta.validation.constraints.NotBlank String reason, String survivor) {
    }

    @PostMapping("/{publicId}/reject")
    public RelationshipResponse reject(@PathVariable String publicId,
                                       @Valid @RequestBody ValidationRequest request) {
        return RelationshipResponse.from(relationshipService.reject(
                publicId, request.reason(), callerResolver.current()));
    }
}
