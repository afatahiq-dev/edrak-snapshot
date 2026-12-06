package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;

/**
 * Caches capability identities from the registry (specification section 15).
 *
 * <p>Registering a capability here does not create one: it records that Edrak
 * knows about a capability the registry owns, so that memory — what governs it,
 * where it was used, what was learned — can be attached to a stable identity.
 * Re-registering refreshes the cached metadata rather than creating a second
 * reference.
 */
@Service
public class CapabilityReferenceService {

    static final String ACTION_REGISTER = "CAPABILITY_REGISTERED";
    static final String OBJECT_CAPABILITY = "CAPABILITY_REFERENCE";

    private final CapabilityReferenceRepository repository;
    private final CapabilityAliasRepository aliases;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;
    private final com.isc.edrak.aspectauthority.CapabilityClassBindingService classBindings;

    public CapabilityReferenceService(CapabilityReferenceRepository repository,
                                      AuditService auditService,
                                      OutboxRecorder outboxRecorder,
                                      PublicIdSequence publicIdSequence,
                                      CapabilityAliasRepository aliases, Clock clock,
                                      com.isc.edrak.aspectauthority.CapabilityClassBindingService classBindings) {
        this.classBindings = classBindings;
        this.aliases = aliases;
        this.repository = repository;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Transactional
    public CapabilityReference register(RegisterCapabilityCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_REGISTER, OBJECT_CAPABILITY,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var claimedClass = com.isc.edrak.aspectauthority.CapabilityClassBindingService
                .normaliseClass(command.capabilityClass());
        var now = clock.instant();
        // The identity is ISC's (CAP-…); what the announcer said is an alias of
        // it. An alias already known names the capability it named before, so a
        // partner renaming its systems can no longer split one capability in two
        // (Architecture, 25 September, R3).
        var byAlias = aliases.findByAlias(command.registryId());
        var existing = byAlias.flatMap(a -> repository.findById(a.getCapabilityId()))
                .or(() -> repository.findByRegistryId(command.registryId()));
        // ADR-086: an announcement files builder blocks only. It never creates,
        // refreshes, re-points or confirms an ISC capability: those are a
        // person's, through /api/v1/isc-capabilities.
        if (existing.isPresent() && existing.get().isIsc()) {
            auditService.recordAllowed(caller, ACTION_REGISTER, OBJECT_CAPABILITY, existing.get().getId(),
                    existing.get().getPublicId(), null, Map.of("registryId", command.registryId(),
                            "iscCapabilityLeftAlone", "an announcement does not change an ISC capability"));
            return existing.get();
        }
        // ADR-068 (audit): only the capability itself speaks for its class and
        // its ceiling. An announcer (Labeeb, an MCP endpoint) or a person may
        // still file and refresh the reference, but the class they name is
        // ignored, so it neither opens a binding nor withdraws a confirmed one,
        // and they may lower the classification ceiling but never raise it.
        var registryId = existing.map(CapabilityReference::getRegistryId).orElse(command.registryId());
        var self = caller.isAgent() && caller.agentId() != null && caller.agentId().equals(registryId);
        var declaredClass = self ? claimedClass : null;
        var classification = existing
                .filter(e -> !self && (command.classification() == null
                        || !e.getClassification().isAtLeastAsSensitiveAs(command.classification())))
                .map(CapabilityReference::getClassification)
                .orElse(command.classification());
        // A re-registration that changes nothing the enterprise would notice is
        // bookkeeping: audited, but not announced to every open session again.
        // C-05: what the re-announcement would change is kept in the audit, from and to. A CONFIRMED capability is
        // not rewritten: the change is held for a person who may decide it (IscCapabilityService#acceptHeldChange),
        // and the capability keeps saying what was confirmed until then.
        var differences = existing.map(e -> e.differences(command.name(), command.description(),
                        command.ownerFunction(), classification, command.registrySource()))
                .orElse(Map.of());
        var held = existing.isPresent() && existing.get().getState() == CapabilityState.CONFIRMED
                && !differences.isEmpty();
        boolean announce;
        if (held) {
            var e = existing.get();
            e.hold(command.name(), command.description(), command.ownerFunction(), classification,
                    command.registrySource(), command.registryVersion(), caller.subject(), now);
            announce = declaredClass != null && !declaredClass.equals(e.getDeclaredClass());
            if (announce) {
                e.declareClass(declaredClass);
            }
        } else {
            announce = existing.map(e -> e.refresh(command.name(), command.description(),
                            command.ownerFunction(), classification,
                            command.registrySource(), command.registryVersion(), declaredClass, now))
                    .orElse(true);
        }
        var capability = existing.orElseGet(() -> repository.save(new CapabilityReference(
                publicIdSequence.nextCapabilityPublicId(),
                command.registryId(), command.name(), command.description(),
                command.ownerFunction(), command.classification(),
                command.registrySource(), command.registryVersion(),
                caller.subject(), now)));
        if (existing.isEmpty() && declaredClass != null) {
            capability.declareClass(declaredClass);
        }

        // Whatever it was called this time is remembered as an alias of it.
        byAlias.ifPresentOrElse(
                alias -> alias.seen(command.registrySource(), command.endpointName(), command.provider(), now),
                () -> aliases.save(new CapabilityAlias(capability.getId(), command.registryId(),
                        command.registrySource() == null ? "unknown" : command.registrySource(),
                        command.endpointName(), command.provider(), now)));

        // ADR-068: a declared class opens a PROPOSED binding a person decides; it confers nothing by itself.
        classBindings.declare(capability, declaredClass, caller);

        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("registryId", capability.getRegistryId());
        if (claimedClass != null && !self) {
            detail.put("capabilityClassIgnored", claimedClass);
        }
        if (classification != command.classification()) {
            detail.put("classificationNotRaised", String.valueOf(command.classification()));
        }
        if (!differences.isEmpty()) {
            detail.put(held ? "changeHeld" : "changed", differences);
        }
        auditService.recordAllowed(caller, ACTION_REGISTER, OBJECT_CAPABILITY,
                capability.getId(), capability.getPublicId(), null, detail);
        if (announce) {
            outboxRecorder.record(EventType.CAPABILITY_REGISTERED, OutboxRecorder.AGGREGATE_CAPABILITY,
                    capability.getId(), capability.getPublicId(), null,
                    Map.of("registryId", capability.getRegistryId()));
        }
        return capability;
    }

    /**
     * Two capabilities in ISC's register that look like one, announced under
     * different names.
     *
     * @param tool what both aliases call the tool itself
     * @param filed the capabilities' ISC identities, with the alias each was filed under
     */
    public record Twin(String tool, List<String> filed) {
    }

    /**
     * Capabilities that look like one thing filed twice.
     *
     * <p>This reports; it never merges. A heuristic that quietly rewrote ISC's
     * register would be the same mistake in a new place: two systems may
     * legitimately each have a tool called {@code health}, and only a person
     * can say whether two names are one capability. What engineering owes is
     * to notice and to say so.
     *
     * <p>Known today: Labeeb announced the same GINI tools before and after
     * renaming its systems, so {@code gini.*} and {@code gini_commerce_an.*}
     * each filed a capability.
     */
    @Transactional(readOnly = true)
    public List<Twin> likelyTwins() {
        var byTool = new java.util.LinkedHashMap<String, java.util.LinkedHashMap<String, String>>();
        for (var alias : aliases.findAll()) {
            var name = alias.getAlias();
            var at = name.lastIndexOf('.');
            var tool = at >= 0 && at < name.length() - 1 ? name.substring(at + 1) : name;
            repository.findById(alias.getCapabilityId()).ifPresent(capability ->
                    byTool.computeIfAbsent(tool, k -> new java.util.LinkedHashMap<>())
                            .putIfAbsent(capability.getPublicId(), name));
        }
        var out = new java.util.ArrayList<Twin>();
        byTool.forEach((tool, filed) -> {
            if (filed.size() > 1) {
                out.add(new Twin(tool, filed.entrySet().stream()
                        .map(e -> e.getKey() + " as \"" + e.getValue() + "\"").toList()));
            }
        });
        return List.copyOf(out);
    }

    /** Everything anyone has ever called this capability. */
    @Transactional(readOnly = true)
    public List<String> aliasesOf(CapabilityReference capability) {
        return aliases.findByCapabilityId(capability.getId()).stream().map(CapabilityAlias::getAlias).toList();
    }

    @Transactional(readOnly = true)
    public CapabilityReference require(String publicIdOrRegistryId) {
        // By ISC's identity first, then by anything anyone has ever called it.
        return repository.findByPublicId(publicIdOrRegistryId)
                .or(() -> repository.findByRegistryId(publicIdOrRegistryId))
                .or(() -> aliases.findByAlias(publicIdOrRegistryId).flatMap(a -> repository.findById(a.getCapabilityId())))
                .orElseThrow(() -> new CapabilityNotFoundException(publicIdOrRegistryId));
    }
}
