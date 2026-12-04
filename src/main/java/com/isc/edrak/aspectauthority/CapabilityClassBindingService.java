package com.isc.edrak.aspectauthority;

import com.isc.edrak.capabilitycontext.CapabilityAliasRepository;
import com.isc.edrak.capabilitycontext.CapabilityNotFoundException;
import com.isc.edrak.capabilitycontext.CapabilityReference;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.PersistentAuthorityService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Capability class bindings as governed memory (ADR-068, V086).
 *
 * <p>A capability says which class it speaks for when it registers. That is a claim about itself, so it is evidence
 * and never authority: it opens a PROPOSED binding and nothing reads it. A person decides it. The person is one whose
 * function is the class's fallback in the confirmed authority map (FINANCE confirms that a capability speaks for
 * FINANCE, because FINANCE is who approves money-flow when no capability does), or one with root authority. Where the
 * map's fallback for a class is {@code AREA}, no single function owns the class and only root authority confirms.
 */
@Service
public class CapabilityClassBindingService {

    public static final String OBJECT_BINDING = "CAPABILITY_CLASS_BINDING";
    static final String ACTION_PROPOSE = "CAPABILITY_CLASS_BINDING_PROPOSED";
    static final String ACTION_CONFIRM = "CAPABILITY_CLASS_BINDING_CONFIRMED";
    static final String ACTION_REVOKE = "CAPABILITY_CLASS_BINDING_REVOKED";

    private static final Pattern CLASS = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

    /** What a person reviewing a capability's class sees. */
    public record View(CapabilityReference capability, String declaredClass, Optional<CapabilityClassBinding> live,
                       List<CapabilityClassBinding> history) {
    }

    private final CapabilityClassBindingRepository bindings;
    private final CapabilityReferenceRepository capabilities;
    private final CapabilityAliasRepository aliases;
    private final AspectAuthorityMap authorityMap;
    private final PersistentAuthorityService authority;
    private final ValidationRecordRepository validations;
    private final AuditService audit;
    private final Clock clock;

    public CapabilityClassBindingService(CapabilityClassBindingRepository bindings,
                                         CapabilityReferenceRepository capabilities,
                                         CapabilityAliasRepository aliases,
                                         AspectAuthorityMap authorityMap,
                                         PersistentAuthorityService authority,
                                         ValidationRecordRepository validations,
                                         AuditService audit,
                                         Clock clock) {
        this.bindings = bindings;
        this.capabilities = capabilities;
        this.aliases = aliases;
        this.authorityMap = authorityMap;
        this.authority = authority;
        this.validations = validations;
        this.audit = audit;
        this.clock = clock;
    }

    /** A declared class, normalised; null when none was declared. Refuses what is not a class code. */
    public static String normaliseClass(String declared) {
        if (declared == null || declared.isBlank()) {
            return null;
        }
        var normalised = declared.trim().toUpperCase(Locale.ROOT);
        if (!CLASS.matcher(normalised).matches()) {
            throw new IllegalArgumentException(
                    "Capability class '%s' is not a class code (A-Z, 0-9, _).".formatted(declared));
        }
        return normalised;
    }

    /**
     * The capability declared {@code declaredClass} when it registered: opens a PROPOSED binding, or re-points the
     * one still proposed. A confirmed binding to another class is revoked: a capability that no longer claims to
     * speak for FINANCE must not go on approving money-flow on the strength of what it used to say.
     */
    @Transactional
    public void declare(CapabilityReference capability, String declaredClass, CallerIdentity caller) {
        if (declaredClass == null) {
            return;
        }
        var now = clock.instant();
        var live = bindings.findLive(capability.getId());
        if (live.isPresent() && live.get().getCapabilityClass().equals(declaredClass)) {
            return;
        }
        if (live.isPresent() && live.get().getState() == CapabilityClassBinding.State.PROPOSED) {
            var binding = live.get();
            var previous = binding.getCapabilityClass();
            binding.redeclare(declaredClass, caller.subject(), now);
            bindings.saveAndFlush(binding);
            audit.recordAllowed(caller, ACTION_PROPOSE, OBJECT_BINDING, binding.getId(), capability.getPublicId(),
                    null, Map.of("registryId", capability.getRegistryId(), "capabilityClass", declaredClass,
                            "previouslyDeclared", previous));
            return;
        }
        live.ifPresent(confirmed -> {
            confirmed.revoke(caller.subject(), "The capability now declares " + declaredClass + ".", now);
            bindings.saveAndFlush(confirmed);
            audit.recordAllowed(caller, ACTION_REVOKE, OBJECT_BINDING, confirmed.getId(), capability.getPublicId(),
                    null, Map.of("registryId", capability.getRegistryId(),
                            "capabilityClass", confirmed.getCapabilityClass(),
                            "reason", "re-declared as " + declaredClass));
        });
        var binding = bindings.saveAndFlush(new CapabilityClassBinding(capability.getId(),
                capability.getRegistryId(), declaredClass, caller.subject(), now));
        audit.recordAllowed(caller, ACTION_PROPOSE, OBJECT_BINDING, binding.getId(), capability.getPublicId(), null,
                Map.of("registryId", capability.getRegistryId(), "capabilityClass", declaredClass));
    }

    @Transactional
    public CapabilityClassBinding confirm(String reference, String reason, CallerIdentity caller) {
        return confirm(reference, null, reason, caller);
    }

    /**
     * Confirms the proposed binding, provided it is still to {@code expectedClass}: a person confirms the class they
     * reviewed. A proposed binding is re-pointed in place when the capability re-declares, so without this a
     * re-declaration between review and confirmation would be confirmed under a class nobody looked at. Null skips
     * the check (in-process callers that read the binding in the same transaction).
     */
    @Transactional
    public CapabilityClassBinding confirm(String reference, String expectedClass, String reason, CallerIdentity caller) {
        var capability = requireCapability(reference);
        var binding = bindings.findFirstByCapabilityIdAndState(capability.getId(), CapabilityClassBinding.State.PROPOSED)
                .orElseThrow(() -> new RefusedException("NO_PROPOSED_CLASS_BINDING", 409,
                        "Capability %s has no class binding awaiting a decision.".formatted(capability.getPublicId()),
                        "A capability declares its class when it registers (capabilityClass on POST "
                                + "/api/v1/capabilities); that opens the binding a person confirms."));
        requireDecider(caller, capability, binding, ACTION_CONFIRM);
        var expected = normaliseClass(expectedClass);
        if (expected != null && !expected.equals(binding.getCapabilityClass())) {
            audit.recordDenied(caller, ACTION_CONFIRM, OBJECT_BINDING, binding.getId(), capability.getPublicId(), null,
                    Map.of("reason", "class changed since review", "expected", expected,
                            "capabilityClass", binding.getCapabilityClass()));
            throw new RefusedException("CLASS_BINDING_CHANGED", 409,
                    "Capability %s's proposed binding is now to %s, not %s.".formatted(capability.getPublicId(),
                            binding.getCapabilityClass(), expected),
                    "Read the binding as it stands (GET /api/v1/capabilities/%s/class-binding) and confirm the "
                            .formatted(capability.getPublicId()) + "class it names.");
        }
        var now = clock.instant();
        binding.confirm(caller.subject(), reason, now);
        bindings.saveAndFlush(binding);
        validations.save(new ValidationRecord(binding.getId(), OBJECT_BINDING, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authority.authorityLevelOf(caller), now,
                CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_CONFIRM, OBJECT_BINDING, binding.getId(), capability.getPublicId(), null,
                Map.of("registryId", capability.getRegistryId(), "capabilityClass", binding.getCapabilityClass(),
                        "reason", String.valueOf(reason)));
        return binding;
    }

    @Transactional
    public CapabilityClassBinding revoke(String reference, String reason, CallerIdentity caller) {
        var capability = requireCapability(reference);
        var binding = bindings.findLive(capability.getId())
                .orElseThrow(() -> new RefusedException("NO_LIVE_CLASS_BINDING", 409,
                        "Capability %s has no class binding to revoke.".formatted(capability.getPublicId()),
                        "GET /api/v1/capabilities/%s/class-binding shows its history."
                                .formatted(capability.getPublicId())));
        requireDecider(caller, capability, binding, ACTION_REVOKE);
        var now = clock.instant();
        binding.revoke(caller.subject(), reason, now);
        bindings.saveAndFlush(binding);
        validations.save(new ValidationRecord(binding.getId(), OBJECT_BINDING, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authority.authorityLevelOf(caller), now,
                CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_REVOKE, OBJECT_BINDING, binding.getId(), capability.getPublicId(), null,
                Map.of("registryId", capability.getRegistryId(), "capabilityClass", binding.getCapabilityClass(),
                        "reason", String.valueOf(reason)));
        return binding;
    }

    @Transactional(readOnly = true)
    public View view(String reference) {
        var capability = requireCapability(reference);
        return new View(capability, capability.getDeclaredClass(), bindings.findLive(capability.getId()),
                bindings.findByCapabilityIdOrderByProposedAtDesc(capability.getId()));
    }

    /** The functions whose people confirm a binding to this class: its non-AREA fallbacks in the confirmed map. */
    @Transactional(readOnly = true)
    public Set<String> confirmersOf(String capabilityClass) {
        return authorityMap.entries().stream()
                .filter(entry -> capabilityClass.equals(entry.capabilityClass()))
                .map(AspectAuthorityMap.AspectAuthority::fallbackFunction)
                .filter(function -> !AspectAuthorityMap.AspectAuthority.AREA.equals(function))
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    @Transactional(readOnly = true)
    public Optional<CapabilityReference> resolve(String reference) {
        if (reference == null || reference.isBlank()) {
            return Optional.empty();
        }
        var ref = reference.trim();
        return capabilities.findByPublicId(ref)
                .or(() -> capabilities.findByRegistryId(ref))
                .or(() -> aliases.findByAlias(ref).flatMap(alias -> capabilities.findById(alias.getCapabilityId())));
    }

    /** As {@link #resolve}, but an exact registry id wins over a {@code CAP-} id or alias spelled the same. */
    @Transactional(readOnly = true)
    public Optional<CapabilityReference> resolveRegistryIdFirst(String reference) {
        if (reference == null || reference.isBlank()) {
            return Optional.empty();
        }
        var ref = reference.trim();
        return capabilities.findByRegistryId(ref).or(() -> resolve(ref));
    }

    private CapabilityReference requireCapability(String reference) {
        return resolve(reference).orElseThrow(() -> new CapabilityNotFoundException(reference));
    }

    private void requireDecider(CallerIdentity caller, CapabilityReference capability, CapabilityClassBinding binding,
                                String action) {
        var person = caller.actorType() == ActorType.HUMAN && caller.hasScope(CallerIdentity.SCOPE_VALIDATE);
        var function = caller.function() == null ? null : caller.function().trim().toUpperCase(Locale.ROOT);
        var confirmers = confirmersOf(binding.getCapabilityClass());
        if (person && (confirmers.contains(function) || authority.holdsRootAuthority(caller))) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_BINDING, binding.getId(), capability.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "capabilityClass", binding.getCapabilityClass()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException("An agent never decides which class a capability speaks for (ADR-068); "
                    + "its declaration is evidence a person weighs.");
        }
        throw new NotAuthorizedException(("Deciding that a capability speaks for %s takes a person of %s, the class's "
                + "fallback authority in the confirmed map, or root authority. Function %s holds neither.")
                .formatted(binding.getCapabilityClass(),
                        confirmers.isEmpty() ? "no single function (none in the confirmed map)" : String.join(" or ", confirmers),
                        caller.function()));
    }
}
