package com.isc.edrak.domain;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityAssignment;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The governed domain vocabulary.
 *
 * <p>Deliberately a registry and not an ontology. A domain here is a governed
 * institutional word with authority implications — nothing states that one
 * domain contains, specialises or sits beside another, because that taxonomy
 * needs evidence from how agents actually navigate rather than from what the
 * model would allow. The navigation traces are being collected; the hierarchy
 * is not being guessed in the meantime.
 *
 * <p><strong>Domain does not follow the persona lifecycle rule, and the
 * difference is the point.</strong> A proposed persona may safely appear in an
 * unfinished experience because confirmation can still reject it: the worst
 * case is a draft that never ships. A proposed domain cannot, because the
 * domain is what decides who is allowed to do the confirming. Letting an
 * unconfirmed domain route authority would mean the answer to "who may approve
 * this" came from something nobody had approved.
 */
@Service
public class DomainRegistryService {

    static final String ACTION_CONFIRM = "DOMAIN_CONFIRMED";
    static final String ACTION_REJECT = "DOMAIN_REJECTED";
    /** The basis a confirmation on Helix's judgement is recorded with (V184), never a person's function. */
    public static final String HELIX_BASIS = "HELIX_DOMAIN";
    /** The subject such a confirmation is recorded under: EdrakQi, acting on the owner's ruling. */
    public static final String HELIX_CONFIRMER = "edrakqi";
    /** The ruling such a confirmation cites. */
    public static final String OWNER_RULING = "owner, 28 November 2026: a business domain an agent proposed that "
            + "Helix judges a real area of business somewhere in the world is confirmed; no further approval";
    static final String OBJECT_DOMAIN_VERSION = "DOMAIN_VERSION";

    private final KnowledgeDomainRepository domainRepository;
    private final KnowledgeDomainVersionRepository versionRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final java.time.Clock clock;

    public DomainRegistryService(KnowledgeDomainRepository domainRepository,
                                 KnowledgeDomainVersionRepository versionRepository,
                                 AuthorityService authorityService,
                                 AuditService auditService,
                                 java.time.Clock clock) {
        this.domainRepository = domainRepository;
        this.versionRepository = versionRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * Proposes a domain definition, or a new version of one.
     *
     * <p>Proposing is not governing. The result is PROPOSED and establishes no
     * confirmation authority at all — which is the whole distinction between
     * this object and a persona, and the reason a write naming a merely
     * proposed domain is still refused.
     */
    @Transactional
    public KnowledgeDomainVersion propose(String code, String name, String description,
                                          java.util.List<String> aliases,
                                          java.util.List<String> confirmationAuthorities,
                                          com.isc.edrak.common.Classification classification,
                                          String ownerFunction, java.time.LocalDate effectiveFrom,
                                          com.isc.edrak.security.CallerIdentity caller) {
        return propose(code, name, description, aliases, confirmationAuthorities,
                DomainKind.BUSINESS, classification, ownerFunction, effectiveFrom, caller);
    }

    /** The same, naming the kind of knowledge the domain holds (ADR-029). */
    @Transactional
    public KnowledgeDomainVersion propose(String code, String name, String description,
                                          java.util.List<String> aliases,
                                          java.util.List<String> confirmationAuthorities,
                                          DomainKind kind,
                                          com.isc.edrak.common.Classification classification,
                                          String ownerFunction, java.time.LocalDate effectiveFrom,
                                          com.isc.edrak.security.CallerIdentity caller) {
        if (code == null || !code.matches("[a-z0-9][a-z0-9-]{1,63}")) {
            throw new IllegalArgumentException(
                    "A domain code is a lower-case identifier of letters, digits and hyphens.");
        }
        // A cross-domain scope exists to answer "whose signature confirms
        // this?" for an experience that belongs to no business area. Proposed
        // without named confirmers it answers nothing, and would be a place
        // to file things that can never be confirmed — which is the state it
        // was created to end (Architecture Direction v1.0, decision 1).
        if (kind == DomainKind.CROSS_DOMAIN
                && (confirmationAuthorities == null || confirmationAuthorities.isEmpty())) {
            throw new IllegalArgumentException(
                    "A cross-domain authority scope must name its confirmers. It exists to say who may confirm an "
                            + "experience that belongs to no business area; without them it says nothing and nothing "
                            + "filed under it could ever be confirmed.");
        }
        var domain = domainRepository.findByCode(code).orElseGet(() -> domainRepository.save(
                new KnowledgeDomain(nextPublicId(), code, caller.subject(), clock.instant())));
        var next = versionRepository.highestVersion(domain.getId()) + 1;
        return versionRepository.save(new KnowledgeDomainVersion(
                domain, next, name, description, aliases, confirmationAuthorities, kind,
                classification, ownerFunction, effectiveFrom, null,
                caller.subject(), clock.instant()));
    }

    /**
     * Confirms a domain definition, which is the act that gives it authority to
     * route by.
     *
     * <p>Requires authority over every domain — the wildcard grant, held today
     * by the knowledge office — and not merely the edrak.validate scope.
     * Confirming a domain fixes its confirmation authorities, so it decides who
     * may confirm everything filed under it. That is the same power as granting
     * authority, and it is gated the same way: a function holding authority
     * over one domain could otherwise redefine that domain to widen, or narrow,
     * who confirms its own claims. Until 10 October any human with the scope
     * could do it, and every confirmer was stamped as level 80.
     */
    @Transactional
    public KnowledgeDomainVersion confirm(String code, long version,
                                          com.isc.edrak.security.CallerIdentity caller) {
        requireRegistryAuthority(caller, code, version);
        var domain = domainRepository.findByCode(code)
                .orElseThrow(() -> new UngovernedDomainException(java.util.List.of(code)));
        var versions = versionRepository.findAll().stream()
                .filter(v -> v.getDomain().getId().equals(domain.getId())).toList();
        var candidate = versions.stream().filter(v -> v.getVersion() == version).findFirst()
                .orElseThrow(() -> new UngovernedDomainException(java.util.List.of(code)));
        if (candidate.getState() == LifecycleState.CONFIRMED) {
            return candidate; // already the definition in force: confirming twice is not an error
        }
        var now = clock.instant();
        if (candidate.getState() != LifecycleState.PROPOSED) {
            var inForce = versions.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).map(v -> v.getVersion()).findFirst();
            throw new IllegalStateException("Version " + version + " of the area '" + code + "' is " + candidate.getState().name().toLowerCase()
                    + (inForce.isPresent() && inForce.get() > version ? " — overtaken by version " + inForce.get() + ", which is confirmed" : "")
                    + "; only a proposed version can be confirmed.");
        }
        // A newer confirmed definition exists: this older proposal is moot, and says so instead of failing on the unique index.
        var newerConfirmed = versions.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED && v.getVersion() > version).findFirst();
        if (newerConfirmed.isPresent()) {
            candidate.reject(caller.subject(), now);
            versionRepository.save(candidate);
            throw new IllegalStateException("Version " + version + " of the area '" + code + "' was overtaken: version " + newerConfirmed.get().getVersion()
                    + " is already confirmed. The older proposal is now closed; nothing else changed.");
        }
        // The confirmed incumbent stands down; older proposals are overtaken - a person decides the latest, not each draft.
        for (var v : versions) {
            if (v.getVersion() == version) continue;
            if (v.getState() == LifecycleState.CONFIRMED) {
                v.supersede(now);
                versionRepository.saveAndFlush(v);
            } else if (v.getState() == LifecycleState.PROPOSED && v.getVersion() < version) {
                v.reject(caller.subject(), now);
                versionRepository.save(v);
            }
        }
        // The level the confirmer actually holds, so the record says how much
        // authority stood behind this definition rather than a constant that
        // made every confirmer look alike.
        var authorityLevel = authorityService.authorityLevelOf(caller);
        candidate.confirm(caller.subject(), now, authorityLevel);
        var saved = versionRepository.save(candidate);
        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_DOMAIN_VERSION,
                saved.getId(), domain.getPublicId(), saved.getVersion(),
                Map.of("code", code,
                        "function", String.valueOf(caller.function()),
                        "authorityLevel", authorityLevel,
                        "confirmationAuthorities", List.copyOf(saved.getConfirmationAuthorities())));
        return saved;
    }

    /**
     * The owner's ruling of 28 November 2026: "implement the process the same as approving pains — if Helix confirms
     * it is a domain anywhere, approve it with no further approval". A business domain proposed by anyone, which Helix
     * judged a real area of business recognised somewhere in the world, is confirmed on that judgement in EdrakQi's
     * name ({@link #HELIX_CONFIRMER}, basis {@link #HELIX_BASIS}, the {@code ENR-} kept on the version), distinct from a
     * person's confirmation. Older proposals of the same domain are closed as overtaken.
     *
     * <p>Only a <em>new</em> domain: its newest version, still PROPOSED, of kind BUSINESS, with no confirmed version.
     * Redefining a confirmed domain changes who is asked to confirm in it, and a SYSTEM domain or a cross-domain scope
     * is about authority rather than business; those stay with the Knowledge Office.
     *
     * @return the version confirmed; empty when it is not one Helix's judgement confirms (the reason is in the log)
     */
    @Transactional
    public Optional<KnowledgeDomainVersion> confirmOnHelix(String code, long version, String enrichmentRef) {
        var domain = code == null ? null : domainRepository.findByCode(code).orElse(null);
        var versions = domain == null ? List.<KnowledgeDomainVersion>of() : versionsOf(domain);
        var candidate = versions.stream().filter(v -> v.getVersion() == version).findFirst().orElse(null);
        String skip = helixMayNotConfirm(candidate, versions);
        if (skip == null && (enrichmentRef == null || !enrichmentRef.matches("ENR-[0-9]{8}"))) {
            skip = "no enrichment request is cited";
        }
        if (skip != null) {
            org.slf4j.LoggerFactory.getLogger(DomainRegistryService.class)
                    .info("Domain {} v{}: Helix's judgement {} confirms nothing: {}.", code, version, enrichmentRef,
                            skip);
            return Optional.empty();
        }
        var now = clock.instant();
        var system = com.isc.edrak.security.CallerIdentity.system(HELIX_CONFIRMER);
        var overtaken = new java.util.ArrayList<Long>();
        for (var v : versions) {
            if (v.getState() == LifecycleState.PROPOSED && v.getVersion() < version) {
                // Closed by Helix's judgement of the newer version: recorded as that judgement (C-03), with its ENR-.
                v.overtakenOnHelix(HELIX_CONFIRMER, now, enrichmentRef);
                var closed = versionRepository.save(v);
                overtaken.add(closed.getVersion());
                var why = new java.util.LinkedHashMap<String, Object>();
                why.put("code", code);
                why.put("basis", HELIX_BASIS);
                why.put("enrichmentRef", enrichmentRef);
                why.put("ownerRuling", OWNER_RULING);
                why.put("overtakenBy", version);
                why.put("reason", "Overtaken: version " + version + " of " + code + " was confirmed on Helix's "
                        + "judgement (" + enrichmentRef + ").");
                why.put("proposedBy", String.valueOf(closed.getCreatedBy()));
                auditService.recordAllowed(system, ACTION_REJECT, OBJECT_DOMAIN_VERSION, closed.getId(),
                        domain.getPublicId(), closed.getVersion(), why);
            }
        }
        candidate.confirmOnHelix(HELIX_CONFIRMER, now, enrichmentRef);
        var saved = versionRepository.save(candidate);
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("code", code);
        detail.put("basis", HELIX_BASIS);
        detail.put("enrichmentRef", enrichmentRef);
        detail.put("ownerRuling", OWNER_RULING);
        detail.put("proposedBy", String.valueOf(saved.getCreatedBy()));
        detail.put("confirmationAuthorities", List.copyOf(saved.getConfirmationAuthorities()));
        if (!overtaken.isEmpty()) {
            detail.put("overtaken", List.copyOf(overtaken));
        }
        auditService.recordAllowed(system, ACTION_CONFIRM,
                OBJECT_DOMAIN_VERSION, saved.getId(), domain.getPublicId(), saved.getVersion(), detail);
        return Optional.of(saved);
    }

    /**
     * Why Helix's judgement may not confirm {@code candidate} (null when it may): see {@link #confirmOnHelix}. Also
     * what decides whether Helix is asked at all.
     */
    static String helixMayNotConfirm(KnowledgeDomainVersion candidate, List<KnowledgeDomainVersion> versions) {
        if (candidate == null) {
            return "no such version";
        }
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return "the version is " + candidate.getState();
        }
        if (candidate.getKind() != DomainKind.BUSINESS) {
            return "it is a " + candidate.getKind() + " domain, which the Knowledge Office confirms";
        }
        if (versions.stream().anyMatch(v -> v.getVersion() > candidate.getVersion())) {
            return "a newer version stands";
        }
        if (versions.stream().anyMatch(v -> v.getState() == LifecycleState.CONFIRMED)) {
            return "the domain is already confirmed; redefining it is the Knowledge Office's";
        }
        return null;
    }

    /** Every version of one domain, newest first. */
    List<KnowledgeDomainVersion> versionsOf(KnowledgeDomain domain) {
        return versionRepository.findAll().stream()
                .filter(v -> v.getDomain().getId().equals(domain.getId()))
                .sorted(java.util.Comparator.comparingLong(KnowledgeDomainVersion::getVersion).reversed())
                .toList();
    }

    /**
     * The newest version of each domain that waits for a decision (PROPOSED), newest proposal first: what the console
     * lists for a person to confirm or reject, and what Helix is asked about.
     */
    @Transactional(readOnly = true)
    public List<KnowledgeDomainVersion> awaitingDecision() {
        var newest = new java.util.LinkedHashMap<UUID, KnowledgeDomainVersion>();
        for (var v : versionRepository.findAllWithDomain()) {
            var held = newest.get(v.getDomain().getId());
            if (held == null || v.getVersion() > held.getVersion()) {
                newest.put(v.getDomain().getId(), v);
            }
        }
        return newest.values().stream().filter(v -> v.getState() == LifecycleState.PROPOSED)
                .sorted(java.util.Comparator.comparing(KnowledgeDomainVersion::getCreatedAt).reversed())
                .toList();
    }

    /** A proposal left PROPOSED behind a newer confirmed version of its domain, and that version's number. */
    public record Overtaken(KnowledgeDomainVersion proposal, long confirmedVersion) {
    }

    /**
     * Proposals left PROPOSED although a newer version of the same domain is confirmed (the owner, 29 November 2026:
     * "reject telemedicine v1, it's already confirmed as v2", "make the console change"). Confirming has closed older
     * proposals since; these are from before. {@link #awaitingDecision} lists only each domain's newest version, so
     * they were nowhere a person could reach. Never asked of Helix: only a person rejects them. Newest first.
     */
    @Transactional(readOnly = true)
    public List<Overtaken> overtakenProposals() {
        var confirmed = new java.util.HashMap<UUID, Long>();
        var all = versionRepository.findAllWithDomain();
        for (var v : all) {
            if (v.getState() == LifecycleState.CONFIRMED) {
                confirmed.merge(v.getDomain().getId(), (long) v.getVersion(), Math::max);
            }
        }
        return all.stream()
                .filter(v -> v.getState() == LifecycleState.PROPOSED)
                .filter(v -> confirmed.getOrDefault(v.getDomain().getId(), -1L) > v.getVersion())
                .sorted(java.util.Comparator.comparing(KnowledgeDomainVersion::getCreatedAt).reversed())
                .map(v -> new Overtaken(v, confirmed.get(v.getDomain().getId())))
                .toList();
    }

    /** Whether Helix's judgement could confirm this version now ({@link #confirmOnHelix}'s rules). */
    @Transactional(readOnly = true)
    public boolean helixMayConfirm(String code, long version) {
        var domain = domainRepository.findByCode(code).orElse(null);
        if (domain == null) {
            return false;
        }
        var versions = versionsOf(domain);
        return helixMayNotConfirm(versions.stream().filter(v -> v.getVersion() == version).findFirst()
                .orElse(null), versions) == null;
    }

    /**
     * A person rejects a proposed domain version, with a reason. The same authority as confirming: deciding what the
     * vocabulary is not is as much the Knowledge Office's as deciding what it is.
     */
    @Transactional
    public KnowledgeDomainVersion reject(String code, long version, String reason,
                                         com.isc.edrak.security.CallerIdentity caller) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Say why the domain is rejected: the agent that proposed it reads it.");
        }
        requireRegistryAuthority(caller, code, version);
        var domain = domainRepository.findByCode(code)
                .orElseThrow(() -> new UngovernedDomainException(java.util.List.of(code)));
        var candidate = versionsOf(domain).stream().filter(v -> v.getVersion() == version).findFirst()
                .orElseThrow(() -> new UngovernedDomainException(java.util.List.of(code)));
        if (candidate.getState() == LifecycleState.REJECTED) {
            return candidate;
        }
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("Version " + version + " of the area '" + code + "' is "
                    + candidate.getState().name().toLowerCase() + "; only a proposed version can be rejected.");
        }
        candidate.reject(caller.subject(), clock.instant());
        var saved = versionRepository.save(candidate);
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_DOMAIN_VERSION, saved.getId(), domain.getPublicId(),
                saved.getVersion(), Map.of("code", code, "reason", reason.strip(),
                        "function", String.valueOf(caller.function())));
        return saved;
    }

    /**
     * Refuses, and records the refusal, unless the caller holds authority over
     * every domain. Asked as "may this caller validate the wildcard" so the
     * scope, agent and as-of-date rules stay the authority service's own rather
     * than a second copy here: only a wildcard grant covers the code {@code *},
     * so a grant naming a single domain does not pass.
     */
    private void requireRegistryAuthority(com.isc.edrak.security.CallerIdentity caller,
                                          String code, long version) {
        if (!caller.isAgent()
                && authorityService.canValidate(caller, List.of(AuthorityAssignment.WILDCARD))) {
            return;
        }
        auditService.recordDenied(caller, ACTION_CONFIRM, OBJECT_DOMAIN_VERSION, null, code, version,
                Map.of("code", String.valueOf(code),
                        "function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Confirming a domain decides who may confirm everything in it. An agent may "
                            + "propose a domain but never confirm one.");
        }
        throw new NotAuthorizedException(
                ("Confirming a domain decides who may confirm everything in it, and takes authority "
                        + "over every domain. Function %s does not hold it; the Knowledge Office does.")
                        .formatted(caller.function()));
    }

    private String nextPublicId() {
        return "DOM-%08d".formatted(domainRepository.count() + 1);
    }

    /** Every domain the enterprise has agreed to, for discovery. */
    @Transactional(readOnly = true)
    /** Codes of domains that exist only as proposals - what a refused writer should know is already in motion. */
    public List<String> proposedDomainCodes() {
        return versionRepository.findByState(LifecycleState.PROPOSED).stream()
                .map(v -> v.getDomain().getCode()).distinct().sorted().toList();
    }

    public List<KnowledgeDomainVersion> confirmedDomains() {
        return versionRepository.findAllConfirmed();
    }

    /**
     * The confirmed domains that hold system knowledge (ADR-029), by code and
     * alias — what a business question's recall leaves out unless it names
     * one of them.
     */
    @Transactional(readOnly = true)
    public java.util.Set<String> systemDomainCodes() {
        return codesOfKind(DomainKind.SYSTEM);
    }

    /**
     * The confirmed cross-domain authority scopes, by code and alias.
     *
     * <p>Left out of a business question's recall for the same reason a
     * system domain is, and for one more: the ruling of 1 October forbids
     * query expansion. A cross-domain experience is reused because a composer
     * names the scope and looks there, never because the index silently
     * widened a merchant question into one.
     */
    @Transactional(readOnly = true)
    public java.util.Set<String> crossDomainCodes() {
        return codesOfKind(DomainKind.CROSS_DOMAIN);
    }

    /** What a question that names no such domain does not reach: system knowledge and cross-domain scopes alike. */
    @Transactional(readOnly = true)
    public java.util.Set<String> onlyWhenNamedCodes() {
        var codes = new LinkedHashSet<>(systemDomainCodes());
        codes.addAll(crossDomainCodes());
        return codes;
    }

    private java.util.Set<String> codesOfKind(DomainKind kind) {
        var codes = new LinkedHashSet<String>();
        for (var version : versionRepository.findAllConfirmed()) {
            if (version.getKind() == kind) {
                codes.add(version.getDomain().getCode());
                codes.addAll(version.getAliases());
            }
        }
        return codes;
    }

    /**
     * Codes, among those given, that name a confirmed system domain. Empty
     * when the object or question is entirely about the business.
     */
    @Transactional(readOnly = true)
    public List<String> systemCodesAmong(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var system = systemDomainCodes();
        return codes.stream().filter(system::contains).toList();
    }

    /** Codes, among those given, that name a confirmed cross-domain authority scope. */
    @Transactional(readOnly = true)
    public List<String> crossDomainCodesAmong(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var cross = crossDomainCodes();
        return codes.stream().filter(cross::contains).toList();
    }

    /**
     * Codes that no governed domain answers to, in any lifecycle state.
     *
     * <p>Matched against aliases as well as codes, so a variant a migration
     * deliberately mapped onto a domain resolves rather than being refused a
     * second time. An alias is a decision somebody recorded; refusing it would
     * throw that decision away.
     */
    @Transactional(readOnly = true)
    public List<String> unknownCodes(List<String> codes) {
        return missing(codes, versionRepository.findAll());
    }

    /**
     * Codes that no <em>confirmed</em> domain answers to.
     *
     * <p>The stricter question, and the one that matters when authority is
     * about to be routed. Separate from {@link #unknownCodes} because a domain
     * somebody is still defining is a real thing with an unfinished definition,
     * and the two call for different refusals.
     */
    @Transactional(readOnly = true)
    public List<String> ungovernedCodes(List<String> codes) {
        return missing(codes, versionRepository.findAllConfirmed());
    }

    private List<String> missing(List<String> codes, List<KnowledgeDomainVersion> against) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var known = new LinkedHashSet<String>();
        for (var version : against) {
            known.add(version.getDomain().getCode());
            known.addAll(version.getAliases());
        }
        var requested = new LinkedHashSet<>(codes);
        var missing = new ArrayList<String>();
        requested.stream().filter(code -> !known.contains(code)).forEach(missing::add);
        return List.copyOf(missing);
    }

    /** The confirmed definition behind a code, if the enterprise has agreed one. */
    @Transactional(readOnly = true)
    public Optional<KnowledgeDomainVersion> confirmed(String code) {
        return domainRepository.findByCode(code)
                .flatMap(domain -> versionRepository.findByDomainIdAndState(
                        domain.getId(), LifecycleState.CONFIRMED));
    }

}
