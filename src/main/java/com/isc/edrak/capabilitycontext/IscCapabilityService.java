package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.PersistentAuthorityService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ISC's capability register (ADR-086): the capabilities the enterprise
 * provides, which everything is built on (owner, 17 October 2026).
 *
 * <p>Anyone who may propose files an ISC capability as PROPOSED, with the
 * function that answers for it. Only a person confirms or retires it: a person
 * of that owner function holding {@code edrak.validate}, or a person with root
 * authority (the Knowledge Office). An agent never does (ADR-004). Each act is
 * audited, with the person's reason. The same
 * person act confirms or retires a builder block (a Labeeb tool); a block names
 * no owner function, so only root authority decides it, unless it was given
 * one.
 *
 * <p>An announcement ({@link CapabilityReferenceService#register}) never
 * reaches here: it files builder blocks only.
 */
@Service
public class IscCapabilityService {

    public static final String OBJECT_CAPABILITY = CapabilityReferenceService.OBJECT_CAPABILITY;
    static final String ACTION_PROPOSE = "ISC_CAPABILITY_PROPOSED";
    static final String ACTION_CONFIRM = "CAPABILITY_CONFIRMED";
    static final String ACTION_RETIRE = "CAPABILITY_RETIRED";
    static final String ACTION_READ = "ISC_CAPABILITIES_READ";

    /** What a person files: a capability ISC provides, in their words. */
    public record ProposeIscCapabilityCommand(String name, String description, String provides,
                                              String ownerFunction, Classification classification) {
    }

    /** One line of a bulk import, and what became of it. */
    public record Imported(String name, String publicId, String state, String outcome) {
    }

    private final CapabilityReferenceRepository repository;
    private final PersistentAuthorityService authority;
    private final AuditService audit;
    private final OutboxRecorder outbox;
    private final PublicIdSequence publicIds;
    private final CapabilityStandings standings;
    private final Clock clock;

    public IscCapabilityService(CapabilityReferenceRepository repository, PersistentAuthorityService authority,
                                AuditService audit, OutboxRecorder outbox,
                                PublicIdSequence publicIds, CapabilityStandings standings, Clock clock) {
        this.repository = repository;
        this.authority = authority;
        this.audit = audit;
        this.outbox = outbox;
        this.publicIds = publicIds;
        this.standings = standings;
        this.clock = clock;
    }

    /** The registry id an ISC capability is filed under: {@code isc.} and its name in snake case. */
    public static String registryIdOf(String name) {
        var slug = name == null ? "" : name.strip().toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", "_").replaceAll("^_|_$", "");
        return "isc." + (slug.length() > 150 ? slug.substring(0, 150) : slug);
    }

    @Transactional
    public CapabilityReference propose(ProposeIscCapabilityCommand c, CallerIdentity caller) {
        return file(c, c.name() == null ? "isc." : registryIdOf(c.name()), null, null, caller);
    }

    /**
     * Files a tool a capability server offers as a PROPOSED Qi (ISC) capability (ADR-105), under the registry id the
     * caller derived from the server and the tool, with the server as its source. In its own transaction, so one
     * refused tool leaves the others filed. Confirming it is {@link #confirm}, the same person act as ever.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CapabilityReference proposeOffered(ProposeIscCapabilityCommand c, String registryId, String source,
                                              String version, CallerIdentity caller) {
        return file(c, registryId, source, version, caller);
    }

    private CapabilityReference file(ProposeIscCapabilityCommand c, String registryId, String source, String version,
                                     CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_PROPOSE, OBJECT_CAPABILITY, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        if (c.name() == null || c.name().isBlank()) {
            throw new IllegalArgumentException("An ISC capability needs its name.");
        }
        if (c.ownerFunction() == null || c.ownerFunction().isBlank()) {
            throw new RefusedException("ISC_CAPABILITY_OWNER_REQUIRED", 422,
                    "An ISC capability names the function of ISC that provides it and answers for it.",
                    "Send ownerFunction, e.g. PLATFORM or FINANCE; a person of that function confirms it.",
                    "ownerFunction");
        }
        var classification = c.classification() == null ? Classification.INTERNAL : c.classification();
        if (!caller.mayRead(classification)) {
            throw new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 422, "The classification "
                    + classification + " is above this credential's clearance (" + caller.clearance() + ").",
                    "Lower the classification, or have someone cleared to it propose the capability.");
        }
        if (registryId == null || registryId.equals("isc.")) {
            throw new IllegalArgumentException("An ISC capability needs a name with words in it.");
        }
        var existing = standings.find(registryId);
        if (existing.isPresent()) {
            var e = existing.get();
            throw new RefusedException("ISC_CAPABILITY_EXISTS", 409, "ISC's register already holds '" + c.name()
                    + "' as " + e.getPublicId() + " (" + e.getKind() + ", " + e.getState() + ").",
                    "Confirm or retire " + e.getPublicId() + " instead, or propose it under another name.", "name");
        }
        var owner = c.ownerFunction().strip().toUpperCase(Locale.ROOT);
        var now = clock.instant();
        var filed = CapabilityReference.proposedByIsc(publicIds.nextCapabilityPublicId(),
                registryId, c.name().strip(), blankToNull(c.description()), blankToNull(c.provides()), owner,
                classification, caller.subject(), now);
        if (source != null) {
            filed.offeredBy(source, version, now);
        }
        var capability = repository.save(filed);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("registryId", registryId);
        if (source != null) {
            detail.put("offeredBy", source);
        }
        detail.put("ownerFunction", owner);
        detail.put("actorType", caller.actorType().name());
        audit.recordAllowed(caller, ACTION_PROPOSE, OBJECT_CAPABILITY, capability.getId(), capability.getPublicId(),
                null, detail);
        outbox.record(EventType.CAPABILITY_REGISTERED, OutboxRecorder.AGGREGATE_CAPABILITY, capability.getId(),
                capability.getPublicId(), null, Map.of("registryId", registryId, "state", "PROPOSED"));
        return capability;
    }

    /**
     * Files a list as PROPOSED, for the owner to confirm: ISC's real register, loaded once the owner supplies it.
     * Each line stands alone, in its own transaction; one that names an existing capability is reported, not filed
     * twice.
     */
    public List<Imported> importAll(List<ProposeIscCapabilityCommand> lines, CallerIdentity caller) {
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("Send at least one capability.");
        }
        if (lines.size() > 500) {
            throw new IllegalArgumentException("At most 500 capabilities in one import.");
        }
        var out = new ArrayList<Imported>();
        for (var line : lines) {
            try {
                var filed = self().proposeAlone(line, caller);
                out.add(new Imported(line.name(), filed.getPublicId(), filed.getState().name(), "PROPOSED"));
            } catch (RefusedException refused) {
                out.add(new Imported(line.name(), null, null, refused.code() + ": " + refused.getMessage()));
            } catch (IllegalArgumentException invalid) {
                out.add(new Imported(line.name(), null, null, "INVALID: " + invalid.getMessage()));
            }
        }
        return out;
    }

    private IscCapabilityService self;

    @org.springframework.beans.factory.annotation.Autowired
    void setSelf(@org.springframework.context.annotation.Lazy IscCapabilityService self) {
        this.self = self;
    }

    private IscCapabilityService self() {
        return self == null ? this : self;
    }

    /** One import line in its own transaction, so a refused line leaves the others filed. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CapabilityReference proposeAlone(ProposeIscCapabilityCommand c, CallerIdentity caller) {
        return propose(c, caller);
    }

    /** PROPOSED (ISC) or ANNOUNCED (builder) → CONFIRMED, by a person who may decide it. */
    @Transactional
    public CapabilityReference confirm(String reference, String reason, CallerIdentity caller) {
        var capability = require(reference);
        requireDecider(caller, capability, ACTION_CONFIRM);
        if (capability.getState() == CapabilityState.CONFIRMED) {
            return capability;
        }
        if (capability.getState() == CapabilityState.RETIRED) {
            throw new RefusedException("CAPABILITY_RETIRED", 409, capability.getPublicId() + " was retired by "
                    + capability.getRetiredBy() + ".", "Propose it again if ISC provides it once more.");
        }
        var now = clock.instant();
        capability.confirm(caller.subject(), reason, now);
        repository.saveAndFlush(capability);
        audit.recordAllowed(caller, ACTION_CONFIRM, OBJECT_CAPABILITY, capability.getId(), capability.getPublicId(),
                null, Map.of("kind", capability.getKind().name(), "registryId", capability.getRegistryId(),
                        "reason", String.valueOf(reason)));
        outbox.record(EventType.CAPABILITY_REGISTERED, OutboxRecorder.AGGREGATE_CAPABILITY, capability.getId(),
                capability.getPublicId(), null, Map.of("registryId", capability.getRegistryId(), "state", "CONFIRMED"));
        return capability;
    }

    public static final String ACTION_CHANGE_ACCEPTED = "CAPABILITY_CHANGE_ACCEPTED";
    public static final String ACTION_CHANGE_DECLINED = "CAPABILITY_CHANGE_DECLINED";

    /**
     * C-05: a re-announcement of a CONFIRMED capability did not rewrite it; the change was held. The person who may
     * decide the capability accepts it here, and it becomes what the capability says, the audit keeping both.
     */
    @Transactional
    public CapabilityReference acceptHeldChange(String reference, String reason, CallerIdentity caller) {
        return decideHeldChange(reference, reason, caller, true);
    }

    /** C-05: the held change is declined; the capability keeps what was confirmed. */
    @Transactional
    public CapabilityReference declineHeldChange(String reference, String reason, CallerIdentity caller) {
        return decideHeldChange(reference, reason, caller, false);
    }

    private CapabilityReference decideHeldChange(String reference, String reason, CallerIdentity caller,
                                                 boolean accept) {
        var action = accept ? ACTION_CHANGE_ACCEPTED : ACTION_CHANGE_DECLINED;
        var capability = require(reference);
        requireDecider(caller, capability, action);
        if (!capability.holdsChange()) {
            throw new RefusedException("CAPABILITY_NO_HELD_CHANGE", 409, capability.getPublicId()
                    + " holds no announced change.", "Nothing to decide.");
        }
        var change = capability.heldChange();
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("kind", capability.getKind().name());
        detail.put("registryId", capability.getRegistryId());
        detail.put("change", change);
        detail.put("announcedBy", String.valueOf(capability.getHeldBy()));
        detail.put("announcedAt", String.valueOf(capability.getHeldAt()));
        detail.put("reason", String.valueOf(reason));
        var now = clock.instant();
        if (accept) {
            capability.acceptHeld(now);
        } else {
            capability.declineHeld(now);
        }
        repository.saveAndFlush(capability);
        audit.recordAllowed(caller, action, OBJECT_CAPABILITY, capability.getId(), capability.getPublicId(), null,
                detail);
        if (accept) {
            outbox.record(EventType.CAPABILITY_REGISTERED, OutboxRecorder.AGGREGATE_CAPABILITY, capability.getId(),
                    capability.getPublicId(), null, Map.of("registryId", capability.getRegistryId(),
                            "state", capability.getState().name()));
        }
        return capability;
    }

    /** Any live state → RETIRED, with a reason: nothing may rest on it from now on. */
    @Transactional
    public CapabilityReference retire(String reference, String reason, CallerIdentity caller) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Retiring a capability says why.");
        }
        var capability = require(reference);
        requireDecider(caller, capability, ACTION_RETIRE);
        if (capability.getState() == CapabilityState.RETIRED) {
            return capability;
        }
        var now = clock.instant();
        capability.retire(caller.subject(), reason, now);
        repository.saveAndFlush(capability);
        audit.recordAllowed(caller, ACTION_RETIRE, OBJECT_CAPABILITY, capability.getId(), capability.getPublicId(),
                null, Map.of("kind", capability.getKind().name(), "registryId", capability.getRegistryId(),
                        "reason", reason));
        outbox.record(EventType.CAPABILITY_REGISTERED, OutboxRecorder.AGGREGATE_CAPABILITY, capability.getId(),
                capability.getPublicId(), null, Map.of("registryId", capability.getRegistryId(), "state", "RETIRED"));
        return capability;
    }

    /** The register, narrowed by kind and state; what the caller may read. */
    @Transactional(readOnly = true)
    public List<CapabilityReference> list(CapabilityKind kind, CapabilityState state, CallerIdentity caller) {
        var rows = repository.findAll(org.springframework.data.domain.Sort.by("createdAt")).stream()
                .filter(c -> kind == null || c.getKind() == kind)
                .filter(c -> state == null || c.getState() == state)
                .filter(c -> caller.mayRead(c.getClassification()))
                .toList();
        audit.recordRead(caller, ACTION_READ, OBJECT_CAPABILITY, null, null, null,
                Map.of("kind", kind == null ? "ALL" : kind.name(), "state", state == null ? "ALL" : state.name(),
                        "count", rows.size()));
        return rows;
    }

    /** The Qi capabilities filed from one source (a capability server's {@code mcp:<id>}), oldest first. */
    @Transactional(readOnly = true)
    public List<CapabilityReference> offeredBy(String source) {
        return repository.findAll(org.springframework.data.domain.Sort.by("createdAt")).stream()
                .filter(c -> c.getKind() == CapabilityKind.ISC && source.equals(c.getRegistrySource()))
                .toList();
    }

    /** ISC capabilities waiting for a person: those this caller may decide ("What needs you"). */
    @Transactional(readOnly = true)
    public List<CapabilityReference> awaiting(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return List.of();
        }
        return repository.findAll(org.springframework.data.domain.Sort.by("createdAt")).stream()
                .filter(c -> c.getKind() == CapabilityKind.ISC && c.getState() == CapabilityState.PROPOSED)
                .filter(c -> caller.mayRead(c.getClassification()))
                .toList();
    }

    @Transactional(readOnly = true)
    public CapabilityReference require(String reference) {
        return standings.find(reference).orElseThrow(() -> new CapabilityNotFoundException(reference));
    }

    /**
     * Whether this caller may confirm or retire it: for an ISC capability, a person of its owner function or root
     * authority; for a builder block, root authority (the Knowledge Office) only (ADR-086 decision 3), whatever owner
     * function the row happens to carry.
     */
    @Transactional(readOnly = true)
    public boolean mayDecide(CallerIdentity caller, CapabilityReference capability) {
        if (caller.isAgent() || caller.actorType() != ActorType.HUMAN
                || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return false;
        }
        if (capability.getKind() != CapabilityKind.ISC) {
            return authority.holdsRootAuthority(caller);
        }
        var function = caller.function() == null ? null : caller.function().strip().toUpperCase(Locale.ROOT);
        return (capability.getOwnerFunction() != null && capability.getOwnerFunction().equalsIgnoreCase(function))
                || authority.holdsRootAuthority(caller);
    }

    private void requireDecider(CallerIdentity caller, CapabilityReference capability, String action) {
        if (mayDecide(caller, capability)) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_CAPABILITY, capability.getId(), capability.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "ownerFunction", String.valueOf(capability.getOwnerFunction())));
        if (caller.isAgent()) {
            throw new NotAuthorizedException("An agent never confirms or retires a capability (ADR-004, ADR-086): "
                    + "it may propose one, and a person decides.");
        }
        if (capability.getKind() != CapabilityKind.ISC) {
            throw new NotAuthorizedException(("%s is a builder block: only root authority (the Knowledge Office) "
                    + "confirms or retires one. Function %s does not hold it.").formatted(capability.getPublicId(),
                    caller.function()));
        }
        throw new NotAuthorizedException(("Deciding %s takes a person of %s holding edrak.validate, or root "
                + "authority (the Knowledge Office). Function %s holds neither.").formatted(capability.getPublicId(),
                capability.getOwnerFunction() == null ? "no owner function"
                        : capability.getOwnerFunction(), caller.function()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
