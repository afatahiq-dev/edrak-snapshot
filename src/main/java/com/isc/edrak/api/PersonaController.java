package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposePersonaRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.persona.PersonaService;
import com.isc.edrak.persona.PersonaVersion;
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

import java.util.List;

/**
 * The audiences the enterprise recognises (CC-2, section 12).
 *
 * <p>{@code GET /api/v1/personas} is the route that would have prevented the
 * problem this aggregate fixes: before it, the only way to find out which
 * persona codes were real was to read every experience and hope none of them
 * had a typo.
 */
@RestController
@RequestMapping("/api/v1/personas")
public class PersonaController {

    private final PersonaService personaService;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.persona.HeldPains heldPains;

    public PersonaController(PersonaService personaService,
                             CallerIdentityResolver callerResolver,
                             com.isc.edrak.persona.HeldPains heldPains) {
        this.personaService = personaService;
        this.callerResolver = callerResolver;
        this.heldPains = heldPains;
    }

    /** Every audience with a confirmed definition. */
    @GetMapping
    public List<PersonaResponse> confirmed() {
        return personaService.confirmedPersonas().stream().map(PersonaResponse::from).toList();
    }

    /**
     * Audiences awaiting a decision. Only a caller entitled to proposals sees
     * them: a draft of who the enterprise serves is not who it serves.
     *
     * <p>Mapped above {@code /{reference}} so it reads as the literal route it
     * is; Spring would prefer the literal either way.
     */
    @GetMapping("/proposed")
    public List<PersonaResponse> proposed() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new com.isc.edrak.governance.NotAuthorizedException(
                    "Reading proposed personas needs the propose or validate scope.");
        }
        var proposed = personaService.proposedPersonas();
        // ADR-103 amendment 1a: what each waiting audience holds back, so a person sees what deciding it releases.
        var held = heldPains.byCode(proposed.stream().map(v -> v.getPersona().getCode()).toList());
        return proposed.stream().map(v -> PersonaResponse.from(v, held.get(v.getPersona().getCode()))).toList();
    }

    @GetMapping("/{reference}")
    public PersonaResponse current(@PathVariable String reference) {
        return PersonaResponse.from(personaService.requireConfirmed(reference));
    }

    /** Every version, newest first, so a redefinition is readable as history. */
    @GetMapping("/{reference}/versions")
    public List<PersonaResponse> history(@PathVariable String reference) {
        return personaService.history(reference).stream().map(PersonaResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PersonaResponse propose(
            @Valid @RequestBody ProposePersonaRequest request) {
        var version = personaService.propose(request.toCommand(), callerResolver.current());
        return PersonaResponse.from(version);
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public PersonaResponse confirm(@PathVariable String reference,
                                   @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return PersonaResponse.from(personaService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public PersonaResponse reject(@PathVariable String reference,
                                  @PathVariable long version,
                                  @Valid @RequestBody ValidationRequest request) {
        return PersonaResponse.from(personaService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    public record PersonaResponse(String canonicalPublicId, String code, long version, String name,
                                  String actorType, String description, List<String> goals,
                                  List<String> constraints, List<String> preferredLanguages,
                                  List<String> domainCodes, String state, int authorityLevel,
                                  String ownerFunction, String classification, String contentHash,
                                  boolean contentIntact, String createdBy, String validatedBy,
                                  String origin, String originRef, java.math.BigDecimal confidence,
                                  Integer heldPains, List<String> heldPainRefs,
                                  java.util.Map<String, Object> helixChanges) {

        /**
         * A proposed version, with the pains it holds back (ADR-103 amendment 1a): how many pains, still PROPOSED,
         * name its code, and the oldest few by reference.
         */
        static PersonaResponse from(PersonaVersion version, com.isc.edrak.persona.HeldPains.Held held) {
            var base = from(version);
            var h = held == null ? com.isc.edrak.persona.HeldPains.Held.NONE : held;
            return new PersonaResponse(base.canonicalPublicId(), base.code(), base.version(), base.name(),
                    base.actorType(), base.description(), base.goals(), base.constraints(), base.preferredLanguages(),
                    base.domainCodes(), base.state(), base.authorityLevel(), base.ownerFunction(),
                    base.classification(), base.contentHash(), base.contentIntact(), base.createdBy(),
                    base.validatedBy(), base.origin(), base.originRef(), base.confidence(), h.count(), h.refs(),
                    base.helixChanges());
        }

        /**
         * One version. {@code origin} EXTERNAL_AGENT, with its {@code originRef} (ENR-) and {@code confidence} 0.5,
         * when Helix suggested it; {@code heldPains} only on the proposed list. {@code helixChanges}: what Helix kept,
         * corrected, added and left out of the definition it was asked about (ADR-103 amendment 2, P3), on its
         * suggestions since revision 3; null otherwise.
         */
        static PersonaResponse from(PersonaVersion version) {
            return new PersonaResponse(
                    version.getPersona().getPublicId(),
                    version.getPersona().getCode(),
                    version.getVersion(),
                    version.getName(),
                    version.getActorType().name(),
                    version.getDescription(),
                    version.getGoals(),
                    version.getConstraints(),
                    version.getPreferredLanguages(),
                    version.getDomainCodes(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getOwnerFunction(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getCreatedBy(),
                    version.getValidatedBy(),
                    version.getOrigin(),
                    version.getOriginRef(),
                    version.getConfidence(),
                    null,
                    null,
                    version.getSuggestedChanges());
        }
    }
}
