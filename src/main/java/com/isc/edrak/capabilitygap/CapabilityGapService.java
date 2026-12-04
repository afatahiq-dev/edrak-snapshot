package com.isc.edrak.capabilitygap;

import com.isc.edrak.capabilitycontext.CapabilityKind;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.capabilitycontext.CapabilityState;
import com.isc.edrak.capabilitycontext.CapabilityStandings;
import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.PersistentAuthorityService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Capability gaps as ISC's demand, with an owner (ADR-086).
 *
 * <p>When a journey that declares gaps is proposed, EdrakQi files each one,
 * once per experience and step: OPEN, waiting under "What needs you" for the
 * experience's owner function and the Knowledge Office. A person accepts it
 * with a route (ISC builds it, ISC acquires it, or the builder builds it), the
 * function that owns it and, if they like, a date; resolves it by naming the
 * confirmed capability that now serves the step; or declines it, and the
 * experience has to change. An agent never decides a gap.
 *
 * <p>A journey proposed again carries its gaps over. A gap the new journey no
 * longer declares is WITHDRAWN, whatever a person made of it (audited with what
 * it was), except a RESOLVED one: what the builder is handed is the journey, and
 * a gap of a step it no longer has is owed by nobody.
 */
@Service
public class CapabilityGapService {

    public static final String PREFIX = "GAP";
    public static final String OBJECT_GAP = "CAPABILITY_GAP";
    static final String ACTION_OPENED = "CAPABILITY_GAP_OPENED";
    static final String ACTION_CARRIED = "CAPABILITY_GAP_CARRIED_OVER";
    static final String ACTION_REOPENED = "CAPABILITY_GAP_REOPENED";
    static final String ACTION_WITHDRAWN = "CAPABILITY_GAP_WITHDRAWN";
    static final String ACTION_ACCEPTED = "CAPABILITY_GAP_ACCEPTED";
    static final String ACTION_RESOLVED = "CAPABILITY_GAP_RESOLVED";
    static final String ACTION_DECLINED = "CAPABILITY_GAP_DECLINED";
    static final String ACTION_READ = "CAPABILITY_GAPS_READ";

    /** Who files a gap: EdrakQi, from the journey. */
    public static final String RAISED_BY = "edrakqi";

    /** A gap step of a journey, in its own words. */
    public record GapStep(String stepKey, String capabilityRef, String missing) {
    }

    private final CapabilityGapRepository gaps;
    private final CapabilityReferenceRepository capabilities;
    private final CapabilityStandings standings;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository versions;
    private final PersistentAuthorityService authority;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public CapabilityGapService(CapabilityGapRepository gaps, CapabilityReferenceRepository capabilities,
                                CapabilityStandings standings, ExperienceRepository experiences,
                                ExperienceVersionRepository versions, PersistentAuthorityService authority,
                                AuditService audit, JdbcTemplate jdbc, Clock clock) {
        this.gaps = gaps;
        this.capabilities = capabilities;
        this.standings = standings;
        this.experiences = experiences;
        this.versions = versions;
        this.authority = authority;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // =========================================================================
    // filed by EdrakQi from the journey
    // =========================================================================

    /**
     * Files the journey's declared gaps: a new one OPEN, one already filed carried over (at the journey's
     * classification), a withdrawn one reopened. A gap this journey no longer declares is WITHDRAWN whatever a person
     * made of it, except one RESOLVED (a capability serves it now, and that stays on the record): the journey is what
     * the builder is handed, and a gap of a step it no longer has is owed by nobody. Idempotent per experience and
     * step, and safe against a concurrent proposal of the same journey (the unique step constraint decides who files).
     */
    @Transactional
    public List<CapabilityGap> fileForJourney(Experience experience, String assemblyPublicId, long assemblyVersion,
                                              Classification classification, List<GapStep> gapSteps,
                                              CallerIdentity proposer) {
        var now = clock.instant();
        var level = classification == null ? Classification.INTERNAL : classification;
        var declared = new HashSet<String>();
        var out = new ArrayList<CapabilityGap>();
        for (var step : gapSteps) {
            declared.add(step.stepKey());
            var existing = gaps.findByExperienceIdAndStepKey(experience.getId(), step.stepKey());
            if (existing.isEmpty()) {
                var filed = insertIfAbsent(experience, step, assemblyPublicId, assemblyVersion, level, now);
                if (filed.isPresent()) {
                    var gap = filed.get();
                    audit(proposer, ACTION_OPENED, gap, Map.of("assembly", assemblyPublicId + " v" + assemblyVersion,
                            "step", step.stepKey()));
                    out.add(gap);
                    continue;
                }
                // Filed meanwhile by a concurrent proposal of a journey declaring the same step: carry it over.
                existing = gaps.findByExperienceIdAndStepKey(experience.getId(), step.stepKey());
                if (existing.isEmpty()) {
                    throw new IllegalStateException("The gap of " + experience.getPublicId() + " step "
                            + step.stepKey() + " was neither filed nor found.");
                }
            }
            var gap = existing.get();
            if (gap.getState() == CapabilityGap.State.WITHDRAWN) {
                gap.reopen(now);
                audit(proposer, ACTION_REOPENED, gap, Map.of("assembly", assemblyPublicId + " v" + assemblyVersion));
            } else {
                audit(proposer, ACTION_CARRIED, gap, Map.of("assembly", assemblyPublicId + " v" + assemblyVersion,
                        "state", gap.getState().name()));
            }
            gap.carriedBy(step.capabilityRef(), assemblyPublicId, assemblyVersion, step.missing(), level, now);
            out.add(gaps.save(gap));
        }
        for (var gap : gaps.findByExperienceIdOrderByCreatedAtAsc(experience.getId())) {
            var state = gap.getState();
            // A design's gap (C-11) is no step of this journey: the journey proposed does not take it back.
            if (declared.contains(gap.getStepKey()) || state == CapabilityGap.State.WITHDRAWN
                    || state == CapabilityGap.State.RESOLVED || isDesignStep(gap.getStepKey())) {
                continue;
            }
            gap.withdraw("The journey proposed as " + assemblyPublicId + " v" + assemblyVersion
                    + " no longer declares it" + (state == CapabilityGap.State.OPEN ? "."
                    : "; it was " + state + (gap.getRoute() == null ? "" : " (" + gap.getRoute() + ", owner "
                    + gap.getOwnerFunction() + ")") + "."), now);
            gaps.save(gap);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("assembly", assemblyPublicId + " v" + assemblyVersion);
            detail.put("was", state.name());
            if (gap.getRoute() != null) {
                detail.put("route", gap.getRoute().name());
                detail.put("ownerFunction", String.valueOf(gap.getOwnerFunction()));
            }
            audit(proposer, ACTION_WITHDRAWN, gap, detail);
        }
        return out;
    }

    /** The step key of a gap a design needs and no journey step declares (C-11): {@code design:<capability>}. */
    public static final String DESIGN_STEP_PREFIX = "design:";

    public static boolean isDesignStep(String stepKey) {
        return stepKey != null && stepKey.startsWith(DESIGN_STEP_PREFIX);
    }

    /** The step key a design's gap for {@code capabilityRef} is filed under; within the column's 128 characters. */
    public static String designStep(String capabilityRef) {
        var key = DESIGN_STEP_PREFIX + capabilityRef.strip();
        return key.length() <= 128 ? key : key.substring(0, 128);
    }

    /**
     * Audit C-11 (ADR-103 K): a capability only a design needs — a solution or a person's design names it, and no
     * journey step declares it — is filed as a gap of the experience, OPEN, for ISC to own, exactly as a journey's gap
     * is, so a person can accept, resolve or decline it. Under the step key {@code design:<capability>}; idempotent
     * (one already filed is returned, a withdrawn one reopened). Refused for a capability ISC holds confirmed: that is
     * no gap. Filed by EdrakQi, an agent or a person with the propose scope; deciding it stays a person's.
     *
     * @param design the DAL- that needs it, recorded in the audit; may be null
     */
    @Transactional
    public CapabilityGap fileForDesign(String experienceRef, String capabilityRef, String missing, String design,
                                       CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_OPENED, OBJECT_GAP, null, experienceRef, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        if (capabilityRef == null || capabilityRef.isBlank()) {
            throw new IllegalArgumentException("Name the capability the design needs (capabilityRef).");
        }
        if (missing == null || missing.isBlank()) {
            throw new IllegalArgumentException("Say what is missing (missing): what the design needs it to do.");
        }
        var experience = experiences.findByPublicId(experienceRef == null ? "" : experienceRef.strip())
                .or(() -> experiences.findByCode(experienceRef == null ? "" : experienceRef.strip()))
                .orElseThrow(() -> new ExperienceNotFoundException(experienceRef));
        var ref = capabilityRef.strip();
        if (standings.of(ref).status().guaranteed()) {
            throw new RefusedException("GAP_NOT_A_GAP", 409, "'" + ref + "' is " + standings.of(ref).words() + ".",
                    "A capability ISC holds confirmed is no gap; the design rests on it as it is.", "capabilityRef");
        }
        var version = latest(experience.getId()).orElseThrow(() -> new ExperienceNotFoundException(experienceRef));
        var step = new GapStep(designStep(ref), ref, missing.strip());
        var existing = gaps.findByExperienceIdAndStepKey(experience.getId(), step.stepKey());
        var now = clock.instant();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("design", String.valueOf(design));
        detail.put("capability", ref);
        if (existing.isPresent()) {
            var gap = existing.get();
            if (gap.getState() == CapabilityGap.State.WITHDRAWN) {
                gap.reopen(now);
                gaps.save(gap);
                audit(caller, ACTION_REOPENED, gap, detail);
            }
            return gap;
        }
        var filed = insertIfAbsent(experience, step, null, null, version.getClassification() == null
                ? Classification.INTERNAL : version.getClassification(), now)
                .or(() -> gaps.findByExperienceIdAndStepKey(experience.getId(), step.stepKey()))
                .orElseThrow(() -> new IllegalStateException("The gap of " + experience.getPublicId() + " for "
                        + ref + " was neither filed nor found."));
        audit(caller, ACTION_OPENED, filed, detail);
        return filed;
    }

    /**
     * Inserts the gap unless the step already has one (ux_capability_gap_step): INSERT … ON CONFLICT DO NOTHING, so
     * a concurrent filing never fails the surrounding transaction. Empty when another transaction filed it first.
     */
    private Optional<CapabilityGap> insertIfAbsent(Experience experience, GapStep step, String assemblyPublicId,
                                                   Long assemblyVersion, Classification classification,
                                                   java.time.Instant now) {
        var publicId = nextPublicId();
        var at = java.sql.Timestamp.from(now);
        var inserted = jdbc.update("""
                INSERT INTO capability_gap (id, public_id, experience_id, experience_public_id, step_key,
                    capability_ref, assembly_public_id, assembly_version, missing, classification, state, raised_by,
                    created_at, updated_at, record_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, 0)
                ON CONFLICT ON CONSTRAINT ux_capability_gap_step DO NOTHING""",
                UUID.randomUUID(), publicId, experience.getId(), experience.getPublicId(), step.stepKey(),
                step.capabilityRef(), assemblyPublicId, assemblyVersion, step.missing(), classification.name(),
                RAISED_BY, at, at);
        return inserted == 1 ? gaps.findByPublicId(publicId) : Optional.empty();
    }

    /**
     * ADR-093, amendment of 31 October 2026: EdrakQi takes back the gaps it filed for a journey it drafted itself and
     * is drafting again. Only EdrakQi (the system subject {@link #RAISED_BY}) may, and only a gap still OPEN, filed by
     * EdrakQi for that very draft, that nobody decided, and whose step the new draft no longer has. Anything a person
     * accepted, resolved or declined is never touched. Each is WITHDRAWN with the reason, audited.
     *
     * @param keep the step ids of the new draft: a gap of one of them is carried over by the new proposal instead
     */
    @Transactional
    public List<CapabilityGap> withdrawForRedraft(UUID experienceId, String assemblyPublicId, java.util.Set<String> keep,
                                                  String reason, CallerIdentity caller) {
        if (caller.actorType() != ActorType.SYSTEM || !RAISED_BY.equals(caller.subject())) {
            audit.recordDenied(caller, ACTION_WITHDRAWN, OBJECT_GAP, null, assemblyPublicId, null,
                    Map.of("reason", "only EdrakQi takes back the gaps of its own draft"));
            throw new NotAuthorizedException("Only EdrakQi takes back the gaps it filed for its own draft.");
        }
        var now = clock.instant();
        var out = new ArrayList<CapabilityGap>();
        for (var gap : gaps.findByExperienceIdOrderByCreatedAtAsc(experienceId)) {
            if (gap.getState() != CapabilityGap.State.OPEN || gap.getDecidedBy() != null
                    || !RAISED_BY.equals(gap.getRaisedBy()) || !assemblyPublicId.equals(gap.getAssemblyPublicId())
                    || keep.contains(gap.getStepKey())) {
                continue;
            }
            gap.withdraw(reason, now);
            out.add(gaps.save(gap));
            audit(caller, ACTION_WITHDRAWN, gap, Map.of("assembly", assemblyPublicId, "was", "OPEN",
                    "reason", reason));
        }
        return out;
    }

    /** The journey's own words for what is missing, once the steps are known by their action (ADR-083). */
    @Transactional
    public void describe(UUID experienceId, Map<String, String> missingByStep) {
        var now = clock.instant();
        for (var e : missingByStep.entrySet()) {
            gaps.findByExperienceIdAndStepKey(experienceId, e.getKey())
                    .filter(g -> g.getState() == CapabilityGap.State.OPEN)
                    .ifPresent(g -> {
                        g.describe(e.getValue(), now);
                        gaps.save(g);
                    });
        }
    }

    // =========================================================================
    // a person's acts
    // =========================================================================

    /** OPEN (or DECLINED, reconsidered) → ACCEPTED: a person names the route and the function that owns it. */
    @Transactional
    public CapabilityGap accept(String reference, CapabilityGap.Route route, String ownerFunction, LocalDate dueOn,
                                String reason, CallerIdentity caller) {
        var gap = require(reference, caller);
        if (route == null) {
            throw new RefusedException("GAP_ROUTE_REQUIRED", 422, "Accepting " + gap.getPublicId()
                    + " says who closes it.", "Send route: ISC_BUILDS, ISC_ACQUIRES or BUILDER_BUILDS.", "route");
        }
        if (ownerFunction == null || ownerFunction.isBlank()) {
            throw new RefusedException("GAP_OWNER_REQUIRED", 422, "Accepting " + gap.getPublicId()
                    + " names the function of ISC that owns it.", "Send ownerFunction, e.g. PLATFORM.",
                    "ownerFunction");
        }
        var owner = ownerFunction.strip().toUpperCase(Locale.ROOT);
        requirePerson(caller, gap, ACTION_ACCEPTED);
        if (!sameFunction(caller, owner) && !authority.holdsRootAuthority(caller)) {
            denied(caller, gap, ACTION_ACCEPTED, "not the owner function");
            throw new NotAuthorizedException(("Accepting %s for %s is a person of %s taking it on, or root "
                    + "authority (the Knowledge Office) assigning it. Function %s is neither.")
                    .formatted(gap.getPublicId(), owner, owner, caller.function()));
        }
        if (gap.getState() != CapabilityGap.State.OPEN && gap.getState() != CapabilityGap.State.DECLINED) {
            throw new RefusedException("GAP_NOT_OPEN", 409, gap.getPublicId() + " is " + gap.getState() + ".",
                    gap.getState() == CapabilityGap.State.WITHDRAWN
                            ? "The journey no longer declares it; nothing is owed."
                            : "It is owned already; resolve it with the capability that now serves the step.");
        }
        gap.accept(route, owner, dueOn, caller.subject(), reason, clock.instant());
        gaps.saveAndFlush(gap);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("route", route.name());
        detail.put("ownerFunction", owner);
        detail.put("dueOn", String.valueOf(dueOn));
        detail.put("reason", String.valueOf(reason));
        audit(caller, ACTION_ACCEPTED, gap, detail);
        return gap;
    }

    /** ACCEPTED → RESOLVED: the confirmed capability that now serves the step. */
    @Transactional
    public CapabilityGap resolve(String reference, String capabilityRef, String reason, CallerIdentity caller) {
        var gap = require(reference, caller);
        requirePerson(caller, gap, ACTION_RESOLVED);
        if (gap.getState() != CapabilityGap.State.ACCEPTED) {
            throw new RefusedException("GAP_NOT_ACCEPTED", 409, gap.getPublicId() + " is " + gap.getState()
                    + "; only an accepted gap is resolved.", "Accept it first, naming its route and owner.");
        }
        if (!sameFunction(caller, gap.getOwnerFunction()) && !authority.holdsRootAuthority(caller)) {
            denied(caller, gap, ACTION_RESOLVED, "not the owner function");
            throw new NotAuthorizedException("Resolving %s is for a person of %s, its owner, or root authority."
                    .formatted(gap.getPublicId(), gap.getOwnerFunction()));
        }
        var capability = standings.find(capabilityRef).orElseThrow(() -> new RefusedException(
                "GAP_CAPABILITY_NOT_CONFIRMED", 409, "'" + capabilityRef + "' is not in ISC's register.",
                "Propose it (POST /api/v1/isc-capabilities) and have a person of its function confirm it first.",
                "capabilityRef"));
        if (capability.getState() != CapabilityState.CONFIRMED) {
            throw new RefusedException("GAP_CAPABILITY_NOT_CONFIRMED", 409, capability.getPublicId() + " is "
                    + capability.getState() + ", not confirmed.",
                    "A person of " + (capability.getOwnerFunction() == null ? "the Knowledge Office"
                            : capability.getOwnerFunction()) + " confirms it first.", "capabilityRef");
        }
        if (gap.getRoute() != CapabilityGap.Route.BUILDER_BUILDS && capability.getKind() != CapabilityKind.ISC) {
            throw new RefusedException("GAP_CAPABILITY_KIND_MISMATCH", 409, gap.getPublicId() + " is routed "
                    + gap.getRoute() + ": ISC closes it with a capability of its own, and "
                    + capability.getPublicId() + " is a builder block.",
                    "Name the ISC capability, or accept it again as BUILDER_BUILDS.", "capabilityRef");
        }
        gap.resolve(capability.getId(), caller.subject(), reason, clock.instant());
        gaps.saveAndFlush(gap);
        audit(caller, ACTION_RESOLVED, gap, Map.of("capability", capability.getPublicId(),
                "reason", String.valueOf(reason)));
        return gap;
    }

    /** OPEN or ACCEPTED → DECLINED: ISC will not provide it, and the experience has to change. */
    @Transactional
    public CapabilityGap decline(String reference, String reason, CallerIdentity caller) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Declining a gap says why: the experience has to change around it.");
        }
        var gap = require(reference, caller);
        requirePerson(caller, gap, ACTION_DECLINED);
        var areas = latest(gap.getExperienceId()).map(ExperienceVersion::getDomainCodes).orElse(List.of());
        var mayDecline = authority.holdsRootAuthority(caller)
                || (!areas.isEmpty() && authority.canValidate(caller, areas))
                || (gap.getOwnerFunction() != null && sameFunction(caller, gap.getOwnerFunction()));
        if (!mayDecline) {
            denied(caller, gap, ACTION_DECLINED, "no authority over the experience or the gap");
            throw new NotAuthorizedException(("Declining %s takes authority over %s's areas (%s), being its owner, "
                    + "or root authority.").formatted(gap.getPublicId(), gap.getExperiencePublicId(),
                    String.join(", ", areas)));
        }
        if (gap.getState() != CapabilityGap.State.OPEN && gap.getState() != CapabilityGap.State.ACCEPTED) {
            throw new RefusedException("GAP_NOT_OPEN", 409, gap.getPublicId() + " is " + gap.getState() + ".",
                    "Only an open or accepted gap is declined.");
        }
        gap.decline(caller.subject(), reason, clock.instant());
        gaps.saveAndFlush(gap);
        audit(caller, ACTION_DECLINED, gap, Map.of("reason", reason));
        return gap;
    }

    // =========================================================================
    // reads
    // =========================================================================

    @Transactional(readOnly = true)
    public List<CapabilityGap> list(String experienceRef, CapabilityGap.State state, CallerIdentity caller) {
        List<CapabilityGap> rows;
        if (experienceRef != null && !experienceRef.isBlank()) {
            var experience = experiences.findByPublicId(experienceRef.strip())
                    .or(() -> experiences.findByCode(experienceRef.strip()))
                    .orElseThrow(() -> new ExperienceNotFoundException(experienceRef));
            rows = gaps.findByExperienceIdOrderByCreatedAtAsc(experience.getId());
        } else {
            rows = state == null ? gaps.findAllByOrderByCreatedAtAsc() : gaps.findByStateOrderByCreatedAtAsc(state);
        }
        var out = rows.stream().filter(g -> state == null || g.getState() == state)
                .filter(g -> caller.mayRead(g.getClassification())).toList();
        audit.recordRead(caller, ACTION_READ, OBJECT_GAP, null, null, null,
                Map.of("experience", String.valueOf(experienceRef), "state", state == null ? "ALL" : state.name(),
                        "count", out.size()));
        return out;
    }

    @Transactional(readOnly = true)
    public CapabilityGap require(String reference, CallerIdentity caller) {
        var gap = gaps.findByPublicId(reference == null ? "" : reference.strip())
                .orElseThrow(() -> new RefusedException("GAP_NOT_FOUND", 404, "No capability gap " + reference + ".",
                        "GET /api/v1/capability-gaps?experience=EXP-… lists an experience's gaps."));
        if (!caller.mayRead(gap.getClassification())) {
            throw new RefusedException("GAP_NOT_FOUND", 404, "No capability gap " + reference + ".",
                    "GET /api/v1/capability-gaps?experience=EXP-… lists an experience's gaps.");
        }
        return gap;
    }

    /** The experience's gaps by step, for the readiness review. */
    @Transactional(readOnly = true)
    public Map<String, CapabilityGap> byStep(UUID experienceId) {
        var out = new LinkedHashMap<String, CapabilityGap>();
        for (var g : gaps.findByExperienceIdOrderByCreatedAtAsc(experienceId)) {
            out.put(g.getStepKey(), g);
        }
        return out;
    }

    /** OPEN gaps waiting for a person, for "What needs you": none for an agent or a caller who may not decide. */
    @Transactional(readOnly = true)
    public List<CapabilityGap> awaiting(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return List.of();
        }
        return gaps.findByStateOrderByCreatedAtAsc(CapabilityGap.State.OPEN).stream()
                .filter(g -> caller.mayRead(g.getClassification())).toList();
    }

    /** Who an OPEN gap waits for: the experience's owner function, and the Knowledge Office. */
    @Transactional(readOnly = true)
    public List<String> waitsFor(CapabilityGap gap) {
        var out = new ArrayList<String>();
        if (gap.getOwnerFunction() != null) {
            out.add(gap.getOwnerFunction());
        } else {
            latest(gap.getExperienceId()).map(ExperienceVersion::getOwnerFunction)
                    .filter(f -> f != null && !f.isBlank()).ifPresent(out::add);
        }
        if (!out.contains("KNOWLEDGE_OFFICE")) {
            out.add("KNOWLEDGE_OFFICE");
        }
        return out;
    }

    /** The public id of the capability a resolved gap names. */
    @Transactional(readOnly = true)
    public Optional<String> resolvedBy(CapabilityGap gap) {
        return gap.getResolvedCapabilityId() == null ? Optional.empty()
                : capabilities.findById(gap.getResolvedCapabilityId()).map(c -> c.getPublicId());
    }

    /** Whether a resolved gap's capability has since been retired: then nobody serves the step again. */
    @Transactional(readOnly = true)
    public boolean resolvedOnRetired(CapabilityGap gap) {
        return gap.getResolvedCapabilityId() != null && capabilities.findById(gap.getResolvedCapabilityId())
                .map(c -> c.getState() == CapabilityState.RETIRED).orElse(true);
    }

    // =========================================================================

    private Optional<ExperienceVersion> latest(UUID experienceId) {
        var all = versions.findByExperienceIdOrderByVersionAsc(experienceId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
    }

    private void requirePerson(CallerIdentity caller, CapabilityGap gap, String action) {
        if (!caller.isAgent() && caller.actorType() == ActorType.HUMAN
                && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return;
        }
        denied(caller, gap, action, "not a person holding edrak.validate");
        throw new NotAuthorizedException(caller.isAgent()
                ? "An agent never decides a capability gap (ADR-004, ADR-086): a person of ISC owns it or declines it."
                : "Deciding a capability gap takes a person holding edrak.validate.");
    }

    private static boolean sameFunction(CallerIdentity caller, String function) {
        return caller.function() != null && function != null && caller.function().strip().equalsIgnoreCase(function);
    }

    private void denied(CallerIdentity caller, CapabilityGap gap, String action, String why) {
        audit.recordDenied(caller, action, OBJECT_GAP, gap.getId(), gap.getPublicId(), null,
                Map.of("reason", why, "function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name()));
    }

    private void audit(CallerIdentity caller, String action, CapabilityGap gap, Map<String, ?> extra) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("experience", gap.getExperiencePublicId());
        detail.put("step", gap.getStepKey());
        detail.put("state", gap.getState().name());
        detail.putAll(extra);
        audit.recordAllowed(caller, action, OBJECT_GAP, gap.getId(), gap.getPublicId(), null, detail);
    }

    private String nextPublicId() {
        var n = jdbc.queryForObject("select nextval('capability_gap_public_id_seq')", Long.class);
        return PublicIds.format(PREFIX, n == null ? 0 : n);
    }
}
