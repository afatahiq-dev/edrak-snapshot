package com.isc.edrak.aspectauthority;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.PersistentAuthorityService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The authority map as governed memory (ADR-068, V086).
 *
 * <p>Who approves money-flow is itself a decision, and an important one: the map decides which capability's word
 * counts for each readiness aspect, and which function holds the authority when none is bound. So it is held the way
 * the Constitution is. Anyone who may propose proposes a version (a person or an agent); a person holding root
 * authority, the {@code KNOWLEDGE_OFFICE} wildcard, confirms or rejects it; an agent never decides it. Confirming a
 * version supersedes the one before it, so exactly one is confirmed at a time, and only that one is ever read.
 */
@Service
public class AspectAuthorityMapService {

    public static final String OBJECT_MAP_VERSION = "ASPECT_AUTHORITY_MAP_VERSION";
    static final String ACTION_PROPOSE = "ASPECT_AUTHORITY_MAP_PROPOSED";
    static final String ACTION_CONFIRM = "ASPECT_AUTHORITY_MAP_CONFIRMED";
    static final String ACTION_REJECT = "ASPECT_AUTHORITY_MAP_REJECTED";
    static final String ACTION_SUPERSEDE = "ASPECT_AUTHORITY_MAP_SUPERSEDED";

    /** The facet that may be mapped although it is structural: what an experience is made of. */
    static final String CAPABILITIES_FACET = "capabilities";

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

    /** One entry as proposed. {@code capabilityClass} may be null: people only. */
    public record EntryCommand(String facetCode, String capabilityClass, String fallbackFunction) {
    }

    private final AspectAuthorityMapIdentityRepository maps;
    private final AspectAuthorityMapVersionRepository versions;
    private final ValidationRecordRepository validations;
    private final PersistentAuthorityService authority;
    private final AuditService audit;
    private final PublicIdSequence publicIds;
    private final Clock clock;

    public AspectAuthorityMapService(AspectAuthorityMapIdentityRepository maps,
                                     AspectAuthorityMapVersionRepository versions,
                                     ValidationRecordRepository validations,
                                     PersistentAuthorityService authority,
                                     AuditService audit,
                                     PublicIdSequence publicIds,
                                     Clock clock) {
        this.maps = maps;
        this.versions = versions;
        this.validations = validations;
        this.authority = authority;
        this.audit = audit;
        this.publicIds = publicIds;
        this.clock = clock;
    }

    @Transactional
    public AspectAuthorityMapVersion propose(List<EntryCommand> entries, String note, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_PROPOSE, OBJECT_MAP_VERSION, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var normalised = validate(entries);
        var now = clock.instant();
        // One map: every proposal is a version of it. The seed (V086) creates it; a database without it gets it here.
        var map = maps.findFirstByOrderByCreatedAtAsc().orElseGet(() -> maps.save(
                new AspectAuthorityMapIdentity(publicIds.nextAspectAuthorityMapPublicId(), caller.subject(), now)));
        var next = versions.highestVersion(map.getId()) + 1;
        var saved = versions.save(new AspectAuthorityMapVersion(map, next, normalised,
                note == null || note.isBlank() ? null : note.trim(), caller.subject(), now));
        audit.recordAllowed(caller, ACTION_PROPOSE, OBJECT_MAP_VERSION, saved.getId(), map.getPublicId(), next,
                Map.of("entries", normalised.size(), "ref", saved.ref()));
        return saved;
    }

    @Transactional
    public AspectAuthorityMapVersion confirm(String reference, long version, String reason, CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireDecider(caller, candidate, ACTION_CONFIRM);
        var now = clock.instant();

        versions.findFirstByState(AspectAuthorityMapState.CONFIRMED).ifPresent(previous -> {
            previous.supersede(now);
            // Flushed before the candidate is confirmed: V086 allows one confirmed version, and the
            // order Hibernate writes two updates in is not the order they were made in.
            versions.saveAndFlush(previous);
            audit.recordAllowed(caller, ACTION_SUPERSEDE, OBJECT_MAP_VERSION, previous.getId(),
                    previous.getMap().getPublicId(), previous.getVersion(), Map.of("supersededBy", candidate.ref()));
        });

        candidate.confirm(caller.subject(), reason, now);
        versions.saveAndFlush(candidate);
        validations.save(new ValidationRecord(candidate.getId(), OBJECT_MAP_VERSION, ValidationDecision.APPROVE,
                reason, caller.subject(), caller.function(), authority.authorityLevelOf(caller), now,
                CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_CONFIRM, OBJECT_MAP_VERSION, candidate.getId(),
                candidate.getMap().getPublicId(), version,
                Map.of("reason", String.valueOf(reason), "ref", candidate.ref()));
        return candidate;
    }

    @Transactional
    public AspectAuthorityMapVersion reject(String reference, long version, String reason, CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireDecider(caller, candidate, ACTION_REJECT);
        var now = clock.instant();
        candidate.reject(caller.subject(), reason, now);
        versions.saveAndFlush(candidate);
        validations.save(new ValidationRecord(candidate.getId(), OBJECT_MAP_VERSION, ValidationDecision.REJECT,
                reason, caller.subject(), caller.function(), authority.authorityLevelOf(caller), now,
                CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_REJECT, OBJECT_MAP_VERSION, candidate.getId(),
                candidate.getMap().getPublicId(), version,
                Map.of("reason", String.valueOf(reason), "ref", candidate.ref()));
        return candidate;
    }

    /** The confirmed version, or empty: a draft map names no authority. */
    @Transactional(readOnly = true)
    public Optional<AspectAuthorityMapVersion> confirmed() {
        return versions.findFirstByState(AspectAuthorityMapState.CONFIRMED);
    }

    /** Versions awaiting a decision, oldest first. */
    @Transactional(readOnly = true)
    public List<AspectAuthorityMapVersion> proposed() {
        return versions.findByStateOrderByProposedAtAsc(AspectAuthorityMapState.PROPOSED);
    }

    private AspectAuthorityMapVersion requireVersion(String reference, long version) {
        var map = maps.findByPublicId(reference == null ? "" : reference.trim())
                .orElseThrow(() -> notFound(reference + " version " + version));
        return versions.findByMapIdAndVersion(map.getId(), version)
                .orElseThrow(() -> notFound(reference + " version " + version));
    }

    private static RefusedException notFound(String what) {
        return new RefusedException("ASPECT_AUTHORITY_MAP_NOT_FOUND", 404, "No authority map " + what + ".",
                "GET /api/v1/aspect-authority lists the confirmed and proposed versions.");
    }

    /**
     * A person with root authority. Not "a validator": the map decides whose word counts for every readiness aspect
     * of every experience, so the authority to change it is the authority to grant authority.
     */
    private void requireDecider(CallerIdentity caller, AspectAuthorityMapVersion candidate, String action) {
        if (caller.actorType() == ActorType.HUMAN && authority.holdsRootAuthority(caller)) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_MAP_VERSION, candidate.getId(), candidate.getMap().getPublicId(),
                candidate.getVersion(), Map.of("function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException("Agent callers may propose the authority map but never confirm or "
                    + "reject it (ADR-068): who approves an aspect is a person's decision.");
        }
        throw new NotAuthorizedException(("Deciding the authority map takes a person with authority over every "
                + "domain (the Knowledge Office's wildcard). Function %s does not hold it.")
                .formatted(caller.function()));
    }

    /**
     * Entries are ECD-001 facet codes, each once. The structural facets (pain, outcome, personas, journey,
     * principles) stay as they are, read from the record's own fields; {@code capabilities} may be mapped.
     */
    static List<AspectAuthorityEntry> validate(List<EntryCommand> entries) {
        if (entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("An authority map version names at least one facet.");
        }
        var seen = new HashSet<String>();
        var out = new ArrayList<AspectAuthorityEntry>();
        for (var entry : entries) {
            if (entry == null || entry.facetCode() == null || entry.facetCode().isBlank()) {
                throw new IllegalArgumentException("Every entry names a facet code.");
            }
            var facetCode = entry.facetCode().trim().toLowerCase(Locale.ROOT);
            var facet = ExperienceFacets.byCode(facetCode);
            if (facet == null) {
                throw new IllegalArgumentException("'%s' is not an ECD-001 facet code.".formatted(facetCode));
            }
            if (facet.structural() && !CAPABILITIES_FACET.equals(facetCode)) {
                throw new IllegalArgumentException(("'%s' is a structural facet, read from the experience's own "
                        + "record; it is not approved by a capability and cannot be mapped.").formatted(facetCode));
            }
            if (!seen.add(facetCode)) {
                throw new IllegalArgumentException("Facet '%s' is named twice.".formatted(facetCode));
            }
            var capabilityClass = entry.capabilityClass() == null || entry.capabilityClass().isBlank()
                    ? null : entry.capabilityClass().trim().toUpperCase(Locale.ROOT);
            if (capabilityClass != null && !CODE.matcher(capabilityClass).matches()) {
                throw new IllegalArgumentException(
                        "Capability class '%s' is not a class code (A-Z, 0-9, _).".formatted(capabilityClass));
            }
            if (entry.fallbackFunction() == null || entry.fallbackFunction().isBlank()) {
                throw new IllegalArgumentException(("Facet '%s' needs a fallback function: a function code, or "
                        + "AREA for whoever confirms the experience's area.").formatted(facetCode));
            }
            var fallback = entry.fallbackFunction().trim().toUpperCase(Locale.ROOT);
            if (!CODE.matcher(fallback).matches()) {
                throw new IllegalArgumentException(
                        "Fallback '%s' is not a function code or AREA.".formatted(fallback));
            }
            out.add(new AspectAuthorityEntry(facetCode, capabilityClass, fallback));
        }
        return List.copyOf(out);
    }
}
