package com.isc.edrak.transaction;

import com.isc.edrak.common.ExternalSuggestion;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.component.ComponentRepository;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.References;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.security.CallerIdentity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The rules the transaction pattern and service registers share (ADR-070):
 * who may propose and from which origin, that every reference names something
 * on the record, who decides, and the citation gate's two presses. One place,
 * so the two objects cannot drift apart in how they are governed.
 */
@Component
class TransactionGovernance {

    /** What an origin resolved to: the origin itself, and the confidence it fixes (null unless external). */
    record Provenance(TransactionOrigin origin, BigDecimal confidence) {
    }

    private final ExperienceRepository experiences;
    private final BusinessServiceRepository services;
    private final ComponentRepository components;
    private final AuthorityService authorityService;
    private final CitationService citations;
    private final AuditService auditService;

    @PersistenceContext
    private EntityManager entityManager;

    TransactionGovernance(ExperienceRepository experiences, BusinessServiceRepository services,
                          ComponentRepository components, AuthorityService authorityService,
                          CitationService citations, AuditService auditService) {
        this.experiences = experiences;
        this.services = services;
        this.components = components;
        this.authorityService = authorityService;
        this.citations = citations;
        this.auditService = auditService;
    }

    void requireProposeScope(CallerIdentity caller, String action, String objectType, String ref) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        auditService.recordDenied(caller, action, objectType, null, ref, null,
                Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }

    /**
     * The origin follows the caller unless the enrichment path names an outside
     * agent's suggestion: a person proposes as PERSON, an agent as AGENT, and
     * neither may claim the other's. EXTERNAL_AGENT names its {@code ENR-}
     * request and carries the fixed confidence; no other origin carries either.
     */
    Provenance resolveOrigin(TransactionOrigin requested, String externalRef, CallerIdentity caller, String action,
                             String objectType) {
        if (requested == TransactionOrigin.EXTERNAL_AGENT) {
            new ExternalSuggestion(externalRef);
            return new Provenance(TransactionOrigin.EXTERNAL_AGENT, ExternalSuggestion.CONFIDENCE);
        }
        if (externalRef != null) {
            throw new IllegalArgumentException(
                    "An ENR- reference belongs to an outside agent's suggestion (origin EXTERNAL_AGENT) only.");
        }
        var own = caller.isAgent() ? TransactionOrigin.AGENT : TransactionOrigin.PERSON;
        if (requested != null && requested != own) {
            auditService.recordDenied(caller, action, objectType, null, null, null,
                    Map.of("reason", "origin " + requested + " claimed by " + caller.actorType()));
            throw new NotAuthorizedException("A %s proposes as %s, not %s."
                    .formatted(caller.isAgent() ? "agent" : "person", own, requested));
        }
        return new Provenance(own, null);
    }

    /**
     * Every {@code EXP-} in {@code field} names an experience on the record, or
     * the proposal is refused before anything is written, naming the field
     * ({@link References}).
     */
    void requireExperiences(String field, List<String> refs) {
        References.requireKnown(field, "experience", PublicIds.EXPERIENCE_PREFIX, refs,
                r -> experiences.findByPublicId(r).isPresent(), "propose the experience first");
    }

    /** Every {@code SVC-} in {@code field} names a live service on the record. */
    void requireServices(String field, List<String> refs) {
        References.requireKnown(field, "service", PublicIds.SERVICE_PREFIX, refs,
                r -> services.findByPublicId(r).filter(s -> !s.isArchived()).isPresent(),
                "propose the service first");
    }

    /** The {@code COMP-} in {@code field}, when named, names a live component on the record. */
    void requireComponent(String field, String ref) {
        if (ref != null) {
            References.requireKnown(field, "component", PublicIds.COMPONENT_PREFIX, List.of(ref),
                    r -> components.findByPublicId(r).filter(c -> !c.isArchived()).isPresent(),
                    "propose the component first");
        }
    }

    /** A person, edrak.validate, and authority over every one of {@code areas}. */
    void requireDecider(CallerIdentity caller, String noun, String action, String objectType, UUID objectId,
                        String ref, Long version, List<String> areas) {
        String refusal = null;
        if (caller.isAgent()) {
            refusal = "An agent may propose a %s but never confirm or reject one.".formatted(noun);
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        } else if (!authorityService.canValidate(caller, areas)) {
            refusal = "Function %s holds no validation authority over %s.".formatted(caller.function(), areas);
        }
        if (refusal == null) {
            return;
        }
        auditService.recordDenied(caller, action, objectType, objectId, ref, version,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "areas", areas));
        throw new NotAuthorizedException(refusal);
    }

    /**
     * The citation gate's two presses (ADR-036), as a component's confirmation
     * has it: quotes no sealed statement holds yet refuse the act unless the
     * person presses again. Returns how many were crossed.
     */
    int requireResolvedEvidence(String objectType, UUID objectId, String ref, Long version, boolean accept,
                                CallerIdentity caller, String action, String reason) {
        var unresolved = citations.unresolvedFor(objectType, objectId).stream()
                .map(ObjectSourceRef::getQuote).filter(Objects::nonNull).toList();
        if (unresolved.isEmpty()) {
            return 0;
        }
        if (!accept) {
            auditService.recordDenied(caller, action, objectType, objectId, ref, version,
                    Map.of("reason", "evidence does not resolve", "unresolvedQuotes", unresolved.size()));
            throw new RefusedException("EVIDENCE_UNRESOLVED", 409, unresolved.size() + " quote(s) of " + ref
                    + " are not yet bound to a sealed statement (usually the session they came from is not sealed); "
                    + "confirming over them takes acceptUnresolvedEvidence, and the crossing is on the record.",
                    "Seal the session first, or confirm again with acceptUnresolvedEvidence if you know the words stand.");
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, unresolved.size(), auditService, caller,
                action, objectType, objectId, ref, version);
        return unresolved.size();
    }

    static void requireReason(String reason, String act) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(act + " needs a reason.");
        }
    }

    /** Concurrent proposals of one identity serialise here, so two agents naming it at once still make one. */
    void lockIdentity(String key) {
        entityManager.createNativeQuery("select count(*) from (select pg_advisory_xact_lock(hashtext(:key))) l")
                .setParameter("key", key).getSingleResult();
    }

    /** Locks the identity row and re-reads it, so racing deciders serialise and the loser is refused. */
    <T> T lock(T identity) {
        entityManager.refresh(identity, LockModeType.PESSIMISTIC_WRITE);
        return identity;
    }
}
