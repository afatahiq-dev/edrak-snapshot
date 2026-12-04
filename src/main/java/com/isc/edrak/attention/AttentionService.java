package com.isc.edrak.attention;

import com.isc.edrak.consolidation.ConsolidationService;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.graph.RelationshipState;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.standing.StandingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Salience (ADR-041): what the Factory brings to the front unasked.
 *
 * <p>A person walking in is told what needs them before they ask: the
 * belief that is contested, the rule about to lapse, the decision waiting
 * longest, the run nobody learned from. This service reads the record and
 * ranks those by a stated order — truth at risk, then decisions blocked,
 * then hygiene, then opportunity — and routes each to the function that can
 * act. Nothing here changes what recall returns or how; it changes what a
 * person sees first.
 */
@Service
public class AttentionService {

    static final int EXPIRY_WINDOW_DAYS = 90;
    static final int WAITING_LONG_DAYS = 14;

    /**
     * @param severity  TRUTH_AT_RISK · BLOCKED · HYGIENE · OPPORTUNITY
     * @param kind      what it is, for the console to route to a tab
     * @param owner     the functions that can act, from the domains; empty when anyone with validate may
     * @param age       days since it began needing attention
     * @param action    where to act, as a console tab
     */
    /**
     * @param blockers  what stops a confirmation today, in words — the person sees it before they press, not as an error after
     * @param state     the state of the version the item is about, where it names one (PROPOSED for what waits); else null
     * @param sessionId the conversation the item comes from, where it is one's (ADR-081: a point that kept changing); else null
     * @param quotes    the person's words from that conversation, verbatim, with their turns (ADR-081); else null
     */
    public record Item(String severity, String kind, String subject, String title, String why,
                       List<String> owner, long age, String action, Long version, List<String> blockers,
                       String state, String sessionId, List<com.isc.edrak.withdrawal.Withdrawal.Quote> quotes) {
        public Item(String severity, String kind, String subject, String title, String why,
                    List<String> owner, long age, String action, Long version, List<String> blockers) {
            this(severity, kind, subject, title, why, owner, age, action, version, blockers, null, null, null);
        }

        public Item(String severity, String kind, String subject, String title, String why,
                    List<String> owner, long age, String action) {
            this(severity, kind, subject, title, why, owner, age, action, null, List.of());
        }

        public Item(String severity, String kind, String subject, String title, String why,
                    List<String> owner, long age, String action, Long version) {
            this(severity, kind, subject, title, why, owner, age, action, version, List.of());
        }

        Item withBlockers(List<String> blockers) {
            return new Item(severity, kind, subject, title, why, owner, age, action, version, blockers, state,
                    sessionId, quotes);
        }

        Item because(String note) {
            return new Item(severity, kind, subject, title, why + " — " + note, owner, age, action, version, blockers,
                    state, sessionId, quotes);
        }

        Item inState(String state) {
            return new Item(severity, kind, subject, title, why, owner, age, action, version, blockers, state,
                    sessionId, quotes);
        }
    }

    /**
     * @param helixSuggestions one count line for Helix's open suggestions (owner, 18 October 2026): never items,
     *                         because a suggestion is nobody's decision; null when there are none the caller may read
     * @param standingRules    one count line for what the standing rules did today (owner, 18 October 2026): never
     *                         items, because what a rule confirmed is decided, and undone from its own page; null when
     *                         there is nothing to tell
     */
    public record Attention(List<Item> items, Map<String, Integer> bySeverity, Map<String, Integer> byOwner,
                            String order, String asOf, SuggestionsLine helixSuggestions, StandingRulesLine standingRules) {

        /** A board with no standing-rules line. */
        public Attention(List<Item> items, Map<String, Integer> bySeverity, Map<String, Integer> byOwner,
                         String order, String asOf, SuggestionsLine helixSuggestions) {
            this(items, bySeverity, byOwner, order, asOf, helixSuggestions, null);
        }

        /** A board with no suggestions line. */
        public Attention(List<Item> items, Map<String, Integer> bySeverity, Map<String, Integer> byOwner,
                         String order, String asOf) {
            this(items, bySeverity, byOwner, order, asOf, null, null);
        }
    }

    /**
     * How many of Helix's suggestions are open, and where. Labeeb and Nawaar put them to people; one reaches the
     * owner only as a person's own words, proposed citing it. {@code action} is the console tab that lists them.
     */
    public record SuggestionsLine(int open, Map<String, Integer> byArea, String action) {
    }

    /**
     * "N confirmed under standing rules today; M would confirm (dry run)": how many knowledge versions EdrakQi
     * confirmed today under a rule a person confirmed, and how many a rule would have confirmed while dry run is on.
     * {@code action} is the console tab where each is read, and where a person with authority undoes one.
     */
    public record StandingRulesLine(int confirmedToday, int wouldConfirmToday, String action) {
    }

    /** Who proposed Helix's automatic suggestions before 18 October 2026 ({@code EnrichmentWorker.AUTOMATIC_AGENT}). */
    static final String AUTOMATIC_ENRICHMENT = com.isc.edrak.enrichment.EnrichmentWorker.AUTOMATIC_AGENT;

    private final KnowledgeVersionRepository knowledge;
    private final ExperienceVersionRepository experiences;
    private final DecisionRecordRepository decisions;
    private final LearningVersionRepository learnings;
    private final RelationshipService relationships;
    private final StandingService standing;
    private final ConsolidationService consolidation;
    private final DomainRegistryService domains;
    private final JdbcTemplate jdbc;
    private final com.isc.edrak.persona.PersonaService personaService;
    private final com.isc.edrak.assembly.AssemblyVersionRepository assemblyVersions;
    private final Clock clock;
    private final com.isc.edrak.session.governance.ReviewDispositionRepository dispositions;
    private final com.isc.edrak.domain.KnowledgeDomainVersionRepository domainVersions;
    private final com.isc.edrak.constitution.ConstitutionService constitution;
    private final org.springframework.beans.factory.ObjectProvider<StatementsOffTheRecord> statementsOffTheRecord;
    private final com.isc.edrak.objective.ObjectiveService objectives;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityService> opportunities;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.directed.DirectedSessionService> directed;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.certification.CertificationService> certifications;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.component.ComponentRegister> components;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.transaction.TransactionPatternRegister> transactionPatterns;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.transaction.ServiceRegister> services;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.solution.SolutionRegister> solutions;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainRegister> pains;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.AspectAuthorityService> aspects;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.HelixSuggestionRegister> helixSuggestions;
    private final org.springframework.beans.factory.ObjectProvider<StandingRulesToday> standingRulesToday;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.channel.AccessRequests> accessRequests;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.WithdrawalAsks> withdrawalAsks;

    public AttentionService(com.isc.edrak.session.governance.ReviewDispositionRepository dispositions, KnowledgeVersionRepository knowledge, ExperienceVersionRepository experiences,
                            DecisionRecordRepository decisions, LearningVersionRepository learnings,
                            RelationshipService relationships, StandingService standing,
                            ConsolidationService consolidation, DomainRegistryService domains,
                            JdbcTemplate jdbc, Clock clock,
                            com.isc.edrak.domain.KnowledgeDomainVersionRepository domainVersions,
                            com.isc.edrak.constitution.ConstitutionService constitution,
                            com.isc.edrak.persona.PersonaService personaService,
                            com.isc.edrak.assembly.AssemblyVersionRepository assemblyVersions,
                            org.springframework.beans.factory.ObjectProvider<StatementsOffTheRecord> statementsOffTheRecord,
                            com.isc.edrak.objective.ObjectiveService objectives,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityService> opportunities,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.directed.DirectedSessionService> directed,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.certification.CertificationService> certifications,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.component.ComponentRegister> components,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.AspectAuthorityService> aspects,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.transaction.TransactionPatternRegister> transactionPatterns,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.transaction.ServiceRegister> services,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.solution.SolutionRegister> solutions,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainRegister> pains,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.HelixSuggestionRegister> helixSuggestions,
                            org.springframework.beans.factory.ObjectProvider<StandingRulesToday> standingRulesToday,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.channel.AccessRequests> accessRequests,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.WithdrawalAsks> withdrawalAsks) {
        this.accessRequests = accessRequests;
        this.withdrawalAsks = withdrawalAsks;
        this.pains = pains;
        this.standingRulesToday = standingRulesToday;
        this.helixSuggestions = helixSuggestions;
        this.components = components;
        this.transactionPatterns = transactionPatterns;
        this.services = services;
        this.solutions = solutions;
        this.aspects = aspects;
        this.gateVerdicts = gateVerdicts;
        this.directed = directed;
        this.certifications = certifications;
        this.opportunities = opportunities;
        this.statementsOffTheRecord = statementsOffTheRecord;
        this.objectives = objectives;
        this.personaService = personaService;
        this.assemblyVersions = assemblyVersions;
        this.dispositions = dispositions;
        this.domainVersions = domainVersions;
        this.constitution = constitution;
        this.knowledge = knowledge;
        this.experiences = experiences;
        this.decisions = decisions;
        this.learnings = learnings;
        this.relationships = relationships;
        this.standing = standing;
        this.consolidation = consolidation;
        this.domains = domains;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.IscCapabilityService> iscCapabilities;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps;

    /** ADR-086: optional, so the board stands without the register. */
    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityRegister(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.IscCapabilityService> iscCapabilities,
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps) {
        this.iscCapabilities = iscCapabilities;
        this.capabilityGaps = capabilityGaps;
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.manufacturing.ManufacturingDesk> manufacturing;

    /** ADR-093: optional, so the board stands without the engine. */
    @org.springframework.beans.factory.annotation.Autowired
    void setManufacturing(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.manufacturing.ManufacturingDesk> manufacturing) {
        this.manufacturing = manufacturing;
    }

    /**
     * ADR-093: what the manufacturing engine says waits on this caller. A draft for the area's expert — a facet, the
     * outcome metric, the principles — is EXPERT_TASK ("Needs you as expert"); anything else the engine names on them
     * (a journey to confirm, a gap to own, a decision) is MANUFACTURING_TASK. A task raised again after waiting too
     * long says so.
     */
    private void manufacturingItems(CallerIdentity caller, List<Item> items) {
        var desk = manufacturing == null ? null : manufacturing.getIfAvailable();
        if (desk == null) {
            return;
        }
        for (var t : desk.mine(caller)) {
            var expert = "REVIEW".equals(t.action());
            var why = t.next() + (t.nudges() > 0 ? " — raised again: waiting " + t.daysWaiting() + " day(s)" : "");
            var owner = t.assignees().stream().filter(a -> a.startsWith("function:"))
                    .map(a -> a.substring("function:".length())).toList();
            items.add(new Item("BLOCKED", expert ? "EXPERT_TASK" : "MANUFACTURING_TASK", t.publicId(),
                    clip(t.experienceRef() + " — " + t.blocker() + ": " + t.detail(), 240), why, owner,
                    t.daysWaiting(), "mfgdesk"));
        }
    }

    private void capabilityItems(CallerIdentity caller, List<Item> items, Instant now) {
        var register = iscCapabilities == null ? null : iscCapabilities.getIfAvailable();
        if (register != null) {
            for (var c : register.awaiting(caller)) {
                var owner = new ArrayList<String>(List.of(c.getOwnerFunction()));
                if (!owner.contains("KNOWLEDGE_OFFICE")) {
                    owner.add("KNOWLEDGE_OFFICE");
                }
                items.add(new Item("BLOCKED", "PROPOSED_ISC_CAPABILITY", c.getPublicId(), clip(c.getName(), 240),
                        "a capability ISC would provide, proposed by " + c.getCreatedBy() + "; nothing may be built on "
                                + "it until a person of " + c.getOwnerFunction() + " confirms that ISC provides it",
                        owner, ChronoUnit.DAYS.between(c.getCreatedAt(), now), "attention", null, List.of())
                        .inState("PROPOSED"));
            }
        }
        var gapService = capabilityGaps == null ? null : capabilityGaps.getIfAvailable();
        if (gapService != null) {
            for (var g : gapService.awaiting(caller)) {
                items.add(new Item("BLOCKED", "OPEN_CAPABILITY_GAP", g.getPublicId(),
                        clip(g.getMissing(), 240),
                        g.getExperiencePublicId() + " needs it at step " + g.getStepKey() + " and nothing ISC provides "
                                + "serves it; the experience cannot be built until a person names who builds or "
                                + "acquires it, and who owns it, or declines it",
                        gapService.waitsFor(g), ChronoUnit.DAYS.between(g.getCreatedAt(), now), "attention"));
            }
        }
    }

    @Transactional(readOnly = true)
    public Attention forCaller(CallerIdentity caller) {
        // Every open deferral, once. A board of forty proposals was forty
        // queries, so the slower ISC got the slower it was to see what was
        // waiting — the opposite of what an attention board is for.
        var deferrals = new java.util.LinkedHashMap<String, com.isc.edrak.session.governance.ReviewDisposition>();
        for (var disposition : dispositions.findByClearedAtIsNullOrderByDecidedAtDesc()) {
            deferrals.putIfAbsent(disposition.getPublicId(), disposition);
        }
        var now = clock.instant();
        var items = new ArrayList<Item>();
        var confirmers = confirmers();

        // ── truth at risk: what the enterprise holds that is contested or lapsing.
        // Asked of the whole shelf at once. Belief by belief this was a full
        // standing read each — nine queries, one of them a count over an audit
        // log that grows with every turn — so the board that opens a
        // conversation grew slower the more the enterprise was used.
        var confirmedKnowledge = knowledge.findByStateWithEntry(LifecycleState.CONFIRMED).stream()
                .filter(v -> caller.mayRead(v.getClassification()))
                .toList();
        var byPublicId = new HashMap<String, com.isc.edrak.knowledge.KnowledgeVersion>();
        confirmedKnowledge.forEach(v -> byPublicId.put(v.getEntry().getPublicId(), v));
        for (var risk : standing.atRiskAmong(confirmedKnowledge, caller)) {
            var v = byPublicId.get(risk.publicId());
            switch (risk.verdict()) {
                case "CONTESTED" -> items.add(new Item("TRUTH_AT_RISK", "CONTESTED_KNOWLEDGE",
                        risk.publicId(), v.getTitle(), risk.reason(),
                        owners(v.getDomainCodes(), confirmers), 0, "relationships"));
                case "EXPIRED", "EXPIRING" -> items.add(new Item("TRUTH_AT_RISK", risk.verdict() + "_KNOWLEDGE",
                        risk.publicId(), v.getTitle(), risk.reason(),
                        owners(v.getDomainCodes(), confirmers), 0, "knowledge"));
                case "VOLATILE" -> items.add(new Item("HYGIENE", "VOLATILE_KNOWLEDGE",
                        risk.publicId(), v.getTitle(), risk.reason(),
                        owners(v.getDomainCodes(), confirmers), 0, "knowledge"));
                default -> { }
            }
        }

        // ── blocked: what waits for a decision, oldest first. Drafts are for
        // those who take part in proposing and validating (ADR-033's rule).
        var drafts = caller.mayReadProposals();
        var proposedKnowledge = drafts
                ? knowledge.findByStateWithEntry(LifecycleState.PROPOSED).stream().filter(v -> caller.mayRead(v.getClassification())).toList()
                : List.<com.isc.edrak.knowledge.KnowledgeVersion>of();
        for (var v : proposedKnowledge) {
            items.add(waiting("KNOWLEDGE", v.getEntry().getPublicId(), v.getTitle(), v.getCreatedAt(), v.getDomainCodes(), confirmers, now, "knowledge", v.getVersion(), deferrals));
        }
        // ADR-068: evidence for a mapped aspect of an experience, waiting on the
        // authority the confirmed map names for it — the capability class bound
        // to it, or the fallback function where none is. Computed on read, and
        // only while the switch is on.
        var aspectAuthority = aspects.getIfAvailable();
        if (aspectAuthority != null && aspectAuthority.enabled()) {
            for (var a : aspectAuthority.awaiting(proposedKnowledge)) {
                // The board's rule: what the caller is not cleared for is omitted, so an experience above it is not
                // named, and evidence owed only to such experiences is not listed.
                var readable = a.experienceRefs().stream().filter(ref -> experienceReadable(caller, ref)).toList();
                if (readable.isEmpty()) {
                    continue;
                }
                var age = ChronoUnit.DAYS.between(a.since(), now);
                items.add(new Item("BLOCKED", "ASPECT_AWAITING_AUTHORITY", a.knowledgePublicId(),
                        "The " + a.facet() + " aspect of " + String.join(", ", readable) + ": " + a.title(),
                        "evidence for the " + a.facet() + " aspect, proposed " + age + " day(s) ago, is owed a decision by "
                                + a.owedBy() + (a.capabilityClass() != null && a.owners().stream().noneMatch(o -> o.startsWith("CAPABILITY:"))
                                ? " (no capability of the class " + a.capabilityClass() + " is bound)" : ""),
                        a.owners().isEmpty() ? owners(a.domainCodes(), confirmers) : a.owners(),
                        age, "knowledge", a.version()));
            }
        }
        var proposedExperiences = drafts ? experiences.findByState(LifecycleState.PROPOSED)
                : List.<com.isc.edrak.experience.ExperienceVersion>of();
        var experienceEvidence = evidenceOf(com.isc.edrak.provenance.ObjectSourceRef.EXPERIENCE_VERSION,
                proposedExperiences.stream().filter(v -> caller.mayRead(v.getClassification()))
                        .map(com.isc.edrak.experience.ExperienceVersion::getId).toList());
        for (var v : proposedExperiences) {
            if (helixAutomatic(v)) {
                // Owner, 18 October 2026: Helix's ideas are suggestions, not the owner's decisions. What automatic
                // enrichment proposed before then is moved to the suggestion register; one left behind is not listed.
                continue;
            }
            if (caller.mayRead(v.getClassification())) {
                var item = decidable(waiting("EXPERIENCE", v.getExperience().getPublicId(), v.getName(), v.getCreatedAt(), v.getDomainCodes(), confirmers, now, "experiences", v.getVersion(), deferrals),
                        "for: " + clip(v.getIntent(), 200), v.getCreatedBy(),
                        v.getOrigin() == null ? null : v.getOrigin().name(), v.getOriginRef(), experienceEvidence.get(v.getId()));
                if (v.getOrigin() == com.isc.edrak.experience.ExperienceOrigin.SYSTEM) {
                    // Fix 4 (ADR-074): EdrakQi's own composition, agreed by the agents; still a person's to decide.
                    // A party no session heard did not take part (V107): said here, where the person decides.
                    var absent = negotiationAbsent(v.getOriginRef());
                    item = item.because(absent.isEmpty()
                            ? "EdrakQi composed it and Labeeb and Nawaar agreed it in " + v.getOriginRef()
                                    + "; the agents' agreement confirms nothing"
                            : "EdrakQi composed it and the parties present agreed it in " + v.getOriginRef()
                                    + "; " + String.join(" and ", absent) + " did not take part"
                                    + "; the agents' agreement confirms nothing");
                }
                // What would refuse a confirmation today: an experience must name whom it serves, and each persona must be confirmed.
                var blockers = new java.util.ArrayList<String>();
                var personas = v.getPersonaCodes() == null ? List.<String>of() : v.getPersonaCodes();
                if (personas.isEmpty()) {
                    blockers.add("It names nobody it serves: a persona must be added before it can be confirmed - continue the conversation and add the personas.");
                } else {
                    // Why it does not resolve, not merely that it does not. Saying
                    // "confirm them first" about a REJECTED definition asks for a
                    // transition the lifecycle forbids: rejection is terminal.
                    var unresolved = personaService.unresolvedDetail(personas);
                    var unknown = unresolved.stream().filter(u -> u.unknown())
                            .map(u -> u.code()).toList();
                    var undecided = unresolved.stream().filter(u -> u.undecided())
                            .map(u -> u.code()).toList();
                    var refused = unresolved.stream().filter(u -> u.refused())
                            .map(u -> u.code()).toList();
                    var withdrawn = unresolved.stream()
                            .filter(u -> !u.unknown() && !u.undecided() && !u.refused())
                            .map(u -> u.code()).toList();
                    if (!unknown.isEmpty()) {
                        blockers.add("It names an audience nothing answers to: " + String.join(", ", unknown)
                                + " - correct the code, or define that audience.");
                    }
                    if (!undecided.isEmpty()) {
                        blockers.add("Persona(s) not yet confirmed: " + String.join(", ", undecided)
                                + " - confirm them first.");
                    }
                    if (!refused.isEmpty()) {
                        blockers.add("The audience it names was rejected: " + String.join(", ", refused)
                                + " - a rejected definition is final, so this cannot be confirmed as it stands. "
                                + "Propose a new definition of that audience and confirm it, or reject this experience.");
                    }
                    if (!withdrawn.isEmpty()) {
                        blockers.add("No definition of this audience stands: " + String.join(", ", withdrawn)
                                + " - the versions it had are superseded or archived; propose a current one and confirm it.");
                    }
                }
                items.add(blockers.isEmpty() ? item : item.withBlockers(blockers));
            }
        }
        for (var av : drafts ? assemblyVersions.findByState(LifecycleState.PROPOSED) : List.<com.isc.edrak.assembly.AssemblyVersion>of()) {
            if (caller.mayRead(av.getClassification())) {
                var exp = experiences.findByExperienceIdOrderByVersionAsc(av.getAssembly().getExperienceId());
                // The name is the experience's latest version's, which carries
                // its own classification; an assembly the caller may read does
                // not make the experience's newest draft readable too.
                var named = !exp.isEmpty() && caller.mayRead(exp.get(exp.size() - 1).getClassification());
                var name = named ? exp.get(exp.size() - 1).getName() : av.getAssembly().getPublicId();
                var domainCodes = exp.isEmpty() ? List.<String>of() : exp.get(exp.size() - 1).getDomainCodes();
                items.add(waiting("ASSEMBLY", av.getAssembly().getPublicId(), name + " — " + av.getNodes().size() + " interaction points", av.getCreatedAt(), domainCodes, confirmers, now, "journey", av.getVersion(), deferrals));
            }
        }
        for (var d : drafts ? decisions.findByState(LifecycleState.PROPOSED) : List.<com.isc.edrak.decision.DecisionRecord>of()) {
            if (caller.mayRead(d.getClassification())) {
                items.add(waiting("DECISION", d.getPublicId(), d.getTitle(), d.getCreatedAt(), d.getDomainCodes(), confirmers, now, "experiences", deferrals));
            }
        }
        for (var l : drafts ? learnings.findByState(LifecycleState.PROPOSED) : List.<com.isc.edrak.learning.LearningVersion>of()) {
            if (caller.mayRead(l.getClassification())) {
                items.add(waiting("LEARNING", l.getLearning().getPublicId(), l.getStatement(), l.getCreatedAt(), l.getDomainCodes(), confirmers, now, "experiences", l.getVersion(), deferrals));
            }
        }
        // The registry and the Constitution wait for the Knowledge Office like everything else —
        // a fresh memory's first items (staging, 2026-09-16).
        var confirmedDomainVersion = new java.util.HashMap<String, Long>();
        for (var cv : domainVersions.findAllConfirmed()) {
            confirmedDomainVersion.merge(cv.getDomain().getCode(), cv.getVersion(), Math::max);
        }
        for (var dv : drafts ? domainVersions.findByState(LifecycleState.PROPOSED) : List.<com.isc.edrak.domain.KnowledgeDomainVersion>of()) {
            // A draft older than the definition in force is moot: not a decision anyone has to make.
            if (confirmedDomainVersion.getOrDefault(dv.getDomain().getCode(), 0L) > dv.getVersion()) {
                continue;
            }
            // A proposed domain carries a classification like any other draft,
            // and its name and code are what it says.
            if (!caller.mayRead(dv.getClassification())) {
                continue;
            }
            // The registry is the Knowledge Office's (the root grant, V011) as well as the
            // domain's own confirmation authority's.
            var who = new java.util.ArrayList<String>(List.of("KNOWLEDGE_OFFICE"));
            if (dv.getConfirmationAuthorities() != null) {
                dv.getConfirmationAuthorities().stream().filter(f -> !who.contains(f)).forEach(who::add);
            }
            var age = ChronoUnit.DAYS.between(dv.getCreatedAt(), now);
            items.add(new Item("BLOCKED", "PROPOSED_DOMAIN", dv.getDomain().getCode(), dv.getName(),
                    "a domain proposed " + age + " day(s) ago; until it is confirmed nothing can be filed under it",
                    who, age, "domains", dv.getVersion()));
        }
        // The service applies the clearance gate itself; until 10 October 2026 this
        // loop was the one draft list here that named a principle's title to a
        // caller not cleared for it.
        for (var pv : drafts ? constitution.proposedPrinciples(caller) : List.<com.isc.edrak.constitution.ConstitutionVersion>of()) {
            var age = ChronoUnit.DAYS.between(pv.getCreatedAt(), now);
            var scope = pv.getPrinciple().getScope();
            var which = com.isc.edrak.constitution.ConstitutionService.SCOPE_OPERATING.equals(scope)
                    ? "an article of the Operating Constitution (EOC-001)"
                    : com.isc.edrak.constitution.ConstitutionService.SCOPE_VISION.equals(scope)
                    ? "a vision statement of higher management" : "a principle of the Constitution";
            items.add(new Item("BLOCKED", "PROPOSED_PRINCIPLE", pv.getPrinciple().getPublicId(), pv.getTitle(),
                    which + " proposed " + age + " day(s) ago; it binds nothing until confirmed",
                    List.of("KNOWLEDGE_OFFICE"), age, "constitution", pv.getVersion()));
        }
        // An Interaction Objective waiting for its owner (BAIP-001 §6.3, D-3).
        // No directed session opens without an approved objective, so a draft
        // nobody approves holds up every interview it was drafted for. The
        // service applies the proposal and clearance gates itself.
        var certificationRegister = certifications.getIfAvailable();
        for (var o : drafts ? objectives.waitingForApproval(caller) : List.<com.isc.edrak.objective.InteractionObjective>of()) {
            // A certification run's planted draft is never to be approved (ADR-058, B-02): it is not waiting on anyone.
            if (certificationRegister != null && certificationRegister.isCertificationObjective(o.getPublicId())) {
                continue;
            }
            var item = waiting("OBJECTIVE", o.getPublicId(), o.getStatement(), o.getDraftedAt(),
                    List.of(o.getDomainCode()), confirmers, now, "objectives", (long) o.getVersion(), deferrals);
            items.add(new Item(item.severity(), item.kind(), item.subject(), item.title(),
                    item.why() + "; drafted by " + o.getDraftedBy() + " (" + o.getDraftedByActor().toLowerCase()
                            + "); no session with an expert opens under it until a person with authority over "
                            + o.getDomainCode() + " approves it",
                    item.owner(), item.age(), item.action(), item.version(), item.blockers(), null, null, null));
        }
        // A demanded experience the candidate rule marked (BAIP-001 §12A.2,
        // ADR-057): nothing reaches Labeeb until a person with authority over
        // the area qualifies it as real and worth offering.
        // Directed sessions waiting on a person (ADR-058): an agent whose right to drive is suspended (EOC-001
        // art. 14 (4)), a consent-withdrawal flag nobody reviewed (D-6), and a certification whose every check
        // passed, waiting for a signature (BAIP-001 §17). None of them is decided by an agent.
        var directedSessions = directed.getIfAvailable();
        if (drafts && directedSessions != null && !caller.isAgent() && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            for (var s : directedSessions.suspensions(caller)) {
                items.add(new Item("BLOCKED", "AGENT_SUSPENDED", s.agentId(),
                        "Agent " + s.agentId() + " may not drive directed sessions",
                        s.breaches() + " adherence breaches in " + s.sessionPublicId() + " suspended its right to drive "
                                + "(EOC-001 art. 14); every open is refused until a person reviews them and restores it",
                        List.of("KNOWLEDGE_OFFICE"), ChronoUnit.DAYS.between(s.suspendedAt(), now), "directed"));
            }
            for (var f : directedSessions.flagsAwaitingReview(caller)) {
                var since = f.get("flaggedAt") instanceof java.sql.Timestamp ts ? ts.toInstant() : now;
                items.add(new Item("TRUTH_AT_RISK", "CONSENT_FLAG_REVIEW", String.valueOf(f.get("objectPublicId")),
                        "Consent withdrawn in " + f.get("session") + ": review " + f.get("objectPublicId"),
                        "REVIEW".equals(f.get("disposition"))
                                ? "the expert withdrew consent after the seal; the object stands as it is and a validator "
                                + "reviews it (D-6: flagged, never reopened)"
                                : "the expert withdrew consent; the proposal quoting only that session is noted "
                                + "withdrawn and a validator is told (BAIP-001 §12.4)",
                        List.of("VALIDATOR"), ChronoUnit.DAYS.between(since, now), "directed"));
            }
        }
        var certifying = certifications.getIfAvailable();
        for (var c : drafts && certifying != null ? certifying.awaitingSignature(caller)
                : List.<com.isc.edrak.certification.CertificationStore.Row>of()) {
            var since = c.evaluatedAt() == null ? c.startedAt() : c.evaluatedAt();
            items.add(new Item("BLOCKED", "CERTIFICATION_AWAITING_SIGNATURE", c.publicId(),
                    c.agentId() + " " + c.agentVersion() + " passed BAIP-001 §17",
                    "every check B-01 to B-14 passed against " + c.eocRef() + "; the agent drives directed sessions only "
                            + "once a person with authority over " + c.domainCode() + " signs it",
                    List.of(c.domainCode()), ChronoUnit.DAYS.between(since, now), "certification"));
        }
        var opportunityRegister = opportunities.getIfAvailable();
        for (var o : drafts && opportunityRegister != null ? opportunityRegister.waitingToBeQualified(caller)
                : List.<com.isc.edrak.opportunity.OpportunityStore.Row>of()) {
            var since = Instant.parse(o.createdAt());
            var age = ChronoUnit.DAYS.between(since, now);
            var areas = o.crossDomain() ? o.areas() : List.of(o.domainCode());
            items.add(new Item("BLOCKED", "OPPORTUNITY_CANDIDATE", o.publicId(),
                    "Demand for " + o.experiencePublicId() + " in " + String.join(", ", o.areas()),
                    o.demand().getOrDefault("experts", 0) + " expert(s) in " + o.demand().getOrDefault("sessions", 0)
                            + " sealed session(s) named it, with a confirmed pain and a challenge; it reaches Labeeb "
                            + "only when a person with authority over " + String.join(", ", areas) + " qualifies it"
                            + (o.crossDomain() ? " under a CROSS_DOMAIN scope" : ""),
                    owners(areas, confirmers), age, "opportunities"));
        }
        // EdrakQi's constitutional gate held or failed an experience that was
        // ready to build (ADR-068): a person reads why. A HOLD is a concern the
        // model raised or advice that could not be had; a FAIL is a rule.
        var gate = gateVerdicts.getIfAvailable();
        for (var g : drafts && gate != null ? gate.heldOrFailed()
                : List.<com.isc.edrak.aspectauthority.gate.GateVerdict>of()) {
            if (!experienceReadable(caller, g.experienceRef())) {
                continue;
            }
            // ADR-089: in dry run every confirmed experience carries a verdict; one that is not ready to build fails
            // on readiness, which the journey already says. Only a verdict past readiness needs a person here.
            if (g.checks().stream().anyMatch(c -> "readiness".equals(c.key()) && !c.ok())) {
                continue;
            }
            var since = Instant.parse(g.evaluatedAt());
            var why = new ArrayList<String>();
            g.checks().stream().filter(c -> !c.ok()).forEach(c -> why.add(c.label() + " — " + c.detail()));
            g.concerns().stream().filter(c -> c.severity() == com.isc.edrak.aspectauthority.gate.GateVerdict.Severity.BLOCKING)
                    .forEach(c -> why.add("concern" + (c.cites() == null ? "" : " (" + c.cites() + ")") + ": "
                            + com.isc.edrak.common.QuotedData.json(c.statement(), 300)));
            if (g.reasons().contains(com.isc.edrak.aspectauthority.gate.GateVerdict.ADVICE_UNAVAILABLE)) {
                why.add("the model's advice could not be had; it is asked again at the next evaluation");
            }
            items.add(new Item("BLOCKED", "CONSTITUTIONAL_GATE_HELD", g.experienceRef(),
                    "EdrakQi's constitutional gate: " + g.verdict() + " on " + g.experienceRef() + " v" + g.experienceVersion()
                            + " (" + String.join(", ", g.reasons()) + ")",
                    String.join("; ", why), List.of(), ChronoUnit.DAYS.between(since, now), "journey",
                    g.experienceVersion()));
        }
        // ADR-089: a delivered build waits for a person to accept it into
        // service, and an outcome an agent proposed waits for a person to say
        // whether the live build relieved the pain.
        if (drafts) {
            for (var b : jdbc.queryForList("SELECT public_id, experience_public_id, experience_version, built_by, built_at, "
                    + "delivery ->> 'where' AS where_runs FROM build_request WHERE state = 'BUILT' ORDER BY built_at")) {
                var exp = String.valueOf(b.get("experience_public_id"));
                if (!experienceReadable(caller, exp)) {
                    continue;
                }
                var since = ((java.sql.Timestamp) b.get("built_at")).toInstant();
                items.add(new Item("BLOCKED", "BUILD_DELIVERED", String.valueOf(b.get("public_id")),
                        b.get("built_by") + " delivered " + exp + " v" + b.get("experience_version"),
                        "it runs at " + com.isc.edrak.common.QuotedData.json(String.valueOf(b.get("where_runs")), 200)
                                + "; a person with authority over the area reads the evidence and accepts it into "
                                + "service (POST …/build-requests/" + b.get("public_id") + "/live)",
                        List.of(), ChronoUnit.DAYS.between(since, now), "journey"));
            }
            for (var o : jdbc.queryForList("SELECT public_id, build_request, experience_public_id, pain_public_id, relief, "
                    + "said_by, proposed_by, proposed_at FROM build_outcome WHERE state = 'PROPOSED' ORDER BY proposed_at")) {
                if (!experienceReadable(caller, String.valueOf(o.get("experience_public_id")))) {
                    continue;
                }
                var since = ((java.sql.Timestamp) o.get("proposed_at")).toInstant();
                items.add(new Item("BLOCKED", "BUILD_OUTCOME_PROPOSED", String.valueOf(o.get("public_id")),
                        "Did " + o.get("build_request") + " relieve " + o.get("pain_public_id") + "? " + o.get("relief"),
                        o.get("proposed_by") + " proposes it from what "
                                + com.isc.edrak.common.QuotedData.json(String.valueOf(o.get("said_by")), 80)
                                + " said; a person with authority over the area confirms or rejects it",
                        List.of(), ChronoUnit.DAYS.between(since, now), "journey"));
            }
        }
        // A component EdrakQi proposed on the record of a directed session
        // (D-2, ADR-059), and an experience placed in a confirmed component.
        // Neither is in the graph, or reachable as the enterprise's
        // decomposition of its domain, until a person decides it.
        var componentRegister = components.getIfAvailable();
        if (drafts && componentRegister != null) {
            for (var v : componentRegister.listForReview(caller)) {
                var c = v.getComponent();
                items.add(waiting("COMPONENT", c.getPublicId(), v.getName() + " (" + c.getDomainCode() + ")",
                        v.getProposedAt(), List.of(c.getDomainCode()), confirmers, now, "components", v.getVersion(),
                        deferrals));
            }
            for (var x : componentRegister.compositionsForReview(caller)) {
                items.add(new Item("BLOCKED", "PROPOSED_COMPOSITION", x.getComponent().getPublicId(),
                        x.getExperiencePublicId() + " lived in " + x.getComponent().getPublicId(),
                        "an expert placed this experience in a confirmed component; it is drawn as COMPOSES only "
                                + "when a person with authority over " + String.join(", ", x.getAffectedAreaCodes())
                                + " confirms it",
                        owners(x.getAffectedAreaCodes(), confirmers),
                        ChronoUnit.DAYS.between(x.getProposedAt(), now), "components"));
            }
        }
        // A transaction pattern or a service proposed by an agent breaking a
        // domain down, by a person, or suggested by an outside agent (ADR-070).
        // Not ISC's until a person with authority over its domains decides it.
        // Each with what a person needs to decide it from the board (fix 5, the
        // board decides every proposal): the summary, the refs it names, who
        // proposed it and from where, an outside agent's confidence, and the
        // first words it rests on. Until 17 October 2026 these three listed only
        // a name, and the console had no confirm or reject for any of them.
        var patternRegister = transactionPatterns.getIfAvailable();
        if (drafts && patternRegister != null) {
            for (var v : patternRegister.listForReview(caller)) {
                var p = v.getPattern();
                items.add(decidable(waiting("TRANSACTION_PATTERN", p.getPublicId(), v.getName() + " ("
                                + String.join(", ", v.getDomainCodes()) + ", "
                                + v.getOrigin().name().toLowerCase(java.util.Locale.ROOT) + ")",
                        v.getProposedAt(), v.getDomainCodes(), confirmers, now, "transaction-patterns", v.getVersion(),
                        deferrals),
                        essentials(v.getSummary(), v.getConfidence(), refs(v.getExperienceRefs(), v.getServiceRefs())),
                        v.getProposedBy(), v.getOrigin().name(), firstNonBlank(v.getOriginRef(), v.getExternalRef()),
                        quoted(v.getEvidence() == null ? null : v.getEvidence().quotes(),
                                v.getEvidence() == null ? null : v.getEvidence().turns())));
            }
        }
        var serviceRegister = services.getIfAvailable();
        if (drafts && serviceRegister != null) {
            for (var v : serviceRegister.listForReview(caller)) {
                var svc = v.getService();
                items.add(decidable(waiting("SERVICE", svc.getPublicId(), v.getName() + " (" + svc.getDomainCode() + ", "
                                + v.getOrigin().name().toLowerCase(java.util.Locale.ROOT) + ")",
                        v.getProposedAt(), List.of(svc.getDomainCode()), confirmers, now, "services", v.getVersion(),
                        deferrals),
                        essentials(v.getDescription(), v.getConfidence(), refs(
                                v.getComponentRef() == null ? List.of() : List.of(v.getComponentRef()),
                                v.getExperienceRefs(), v.getCapabilityRefs())),
                        v.getProposedBy(), v.getOrigin().name(), firstNonBlank(v.getOriginRef(), v.getExternalRef()),
                        quoted(v.getEvidence() == null ? null : v.getEvidence().quotes(),
                                v.getEvidence() == null ? null : v.getEvidence().turns())));
            }
        }
        // A solution proposed against a pain, by Labeeb with the person who met
        // it or by a person (ADR-071). The pain's area's authority decides it.
        var solutionRegister = solutions.getIfAvailable();
        if (drafts && solutionRegister != null) {
            for (var v : solutionRegister.listForReview(caller)) {
                items.add(decidable(waiting("SOLUTION", v.getSolution().getPublicId(), v.getTitle() + " (" + v.getPainRef()
                                + ", " + v.getKind().name().toLowerCase(java.util.Locale.ROOT) + ", "
                                + v.getOrigin().name().toLowerCase(java.util.Locale.ROOT) + ")",
                        v.getProposedAt(), List.of(v.getDomainCode()), confirmers, now, "solutions", v.getVersion(),
                        deferrals),
                        essentials(v.getSummary(), v.getConfidence(), refs(List.of(v.getPainRef()),
                                v.getExperienceRef() == null ? List.of() : List.of(v.getExperienceRef()),
                                v.getServiceRefs(), v.getTransactionPatternRefs(), v.getCapabilityRefs())),
                        v.getProposedBy(), v.getOrigin().name(), firstNonBlank(v.getSessionRef(), v.getExternalRef()),
                        quoted(v.getEvidence() == null ? null : v.getEvidence().quotes(),
                                v.getEvidence() == null ? null : v.getEvidence().turns())));
            }
        }
        // A pain someone met, proposed and waiting for its area's authority (fix 5).
        // Missing from this board until 17 October 2026: twenty stood PROPOSED on
        // production and the page that exists to say what needs you named none of
        // them — the pains page listed them, and only somebody who knew to look
        // found them. The statement is the title; who proposed it, from where, and
        // the words it rests on are in the line under it, so a person can decide
        // from the board or open it.
        var painRegister = pains.getIfAvailable();
        if (drafts && painRegister != null) {
            var proposedPains = painRegister.listForReview(caller);
            var painEvidence = evidenceOf(com.isc.edrak.provenance.ObjectSourceRef.PAIN_VERSION,
                    proposedPains.stream().map(com.isc.edrak.pain.PainVersion::getId).toList());
            for (var v : proposedPains) {
                if (helixAutomatic(v)) {
                    continue; // as above: a Helix suggestion, not a person's pain
                }
                items.add(decidable(waiting("PAIN", v.getPain().getPublicId(), clip(v.getStatement(), 240),
                                v.getProposedAt(), List.of(v.getAreaCode()), confirmers, now, "pains", v.getVersion(),
                                deferrals),
                        v.getFeltBy() == null || v.getFeltBy().isBlank() ? null : "felt by " + clip(v.getFeltBy(), 80),
                        v.getProposedBy(), v.getOrigin() == null ? null : v.getOrigin().name(), v.getOriginRef(),
                        painEvidence.get(v.getId())));
            }
        }
        // A point that kept changing in one conversation (ADR-081, decision 6): its agent withdrew or superseded it
        // three times there, on the person's words, and the fourth was refused ASK_A_PERSON. A person reads the
        // session's quotes and decides the version still waiting. A withdrawn version itself is never listed: every
        // list above reads PROPOSED, and WITHDRAWN leaves them at once.
        var asking = withdrawalAsks.getIfAvailable();
        if (drafts && asking != null) {
            for (var a : asking.open(caller)) {
                var age = ChronoUnit.DAYS.between(a.askedAt(), now);
                items.add(new Item("BLOCKED", "WITHDRAWAL_ASKS_A_PERSON", a.ref(), clip(a.title(), 240),
                        "the person's words on it kept changing in " + a.sessionId() + ": " + a.agentId()
                                + " withdrew or corrected it " + com.isc.edrak.withdrawal.Withdrawals.LIMIT_PER_SESSION
                                + " times and a fourth was refused; version " + a.version() + " waits for a person who "
                                + "reads what they said — " + a.quotes().stream()
                                .map(q -> com.isc.edrak.common.QuotedData.json(q.text(), 200))
                                .collect(java.util.stream.Collectors.joining(", ")),
                        owners(a.domainCodes(), confirmers), age, actionOf(a.kind()), a.version(), List.of(),
                        "PROPOSED", a.sessionId(), a.quotes()));
            }
        }
        // An audience waiting on somebody. Missing until 3 October 2026, which is
        // why a validator could not find the decision: the console gained a
        // Personas tab the same day, but the page that exists to say what needs
        // you listed proposed domains and proposed principles and not this - so
        // the one persona standing on staging was reachable only by somebody
        // who already knew to go and look under "For engineers".
        //
        // It blocks more than itself. An experience cannot be confirmed until
        // every audience it names is confirmed, so a persona nobody decides
        // holds up every experience naming it, silently.
        for (var pv : drafts ? personaService.proposedPersonas() : List.<com.isc.edrak.persona.PersonaVersion>of()) {
            // Until 10 October 2026 every proposed audience was named here
            // whatever its classification; the definition is a draft like the
            // others above and is gated the same way.
            if (!caller.mayRead(pv.getClassification())) {
                continue;
            }
            items.add(waiting("PERSONA", pv.getPersona().getCode(), pv.getName(),
                    pv.getCreatedAt(), pv.getDomainCodes(), confirmers, now, "personas",
                    pv.getVersion(), deferrals));
        }
        // "A relates to B" names both ends, so the edge is shown only to a
        // caller who may read both, under the relationship service's own rule.
        // Until 10 October 2026 this listed every proposed edge, and a caller
        // cleared for INTERNAL was told the ids of RESTRICTED objects at its
        // ends - here, and in the turn context the console builds from this.
        for (var r : drafts ? relationships.inState(RelationshipState.PROPOSED, caller) : List.<com.isc.edrak.graph.KnowledgeRelationship>of()) {
            items.add(waiting("RELATIONSHIP", r.getPublicId(),
                    relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId()) + " "
                            + r.getRelationshipType().name().toLowerCase().replace('_', ' ') + " "
                            + relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId()),
                    r.getCreatedAt(), r.getDomainCodes(), confirmers, now, "relationships", deferrals));
        }
        // Extraction proposals, as one item per owning function rather than one per claim.
        // Counted only among the claims the caller is cleared for: the number is
        // all this item says, and a count of what one may not read is a
        // statement about it.
        var readable = java.util.Arrays.stream(com.isc.edrak.common.Classification.values())
                .filter(caller::mayRead).map(Enum::name).toArray(String[]::new);
        for (var row : drafts && readable.length > 0 ? jdbc.queryForList("select coalesce(assigned_owner_function, 'unrouted') as owner, count(*) as n, min(created_at) as oldest "
                + "from extraction_proposal where state = 'ROUTED' and classification = any(?) group by 1",
                (Object) readable) : List.<Map<String, Object>>of()) {
            var owner = String.valueOf(row.get("owner"));
            var n = ((Number) row.get("n")).longValue();
            var oldest = row.get("oldest") instanceof java.sql.Timestamp ts ? ts.toInstant() : now;
            items.add(new Item("BLOCKED", "REVIEW_QUEUE", owner, n + " extraction proposal(s) awaiting " + owner,
                    "the oldest has waited " + ChronoUnit.DAYS.between(oldest, now) + " day(s)",
                    owner.equals("unrouted") ? List.of() : List.of(owner), ChronoUnit.DAYS.between(oldest, now), "queue"));
        }

        // Conversations held and never sealed. A transcript becomes evidence
        // the enterprise can recall only when a human validator seals it
        // (ADR-036) — and until then nothing said in it is findable. On 28
        // September staging held 480 turns across 373 sessions, not one
        // sealed and nobody told: people had talked to EdrakQi through
        // Labeeb for a week and the console could find none of it. The act
        // is still a person's; the silence about it was the defect.
        // A session still open is counted only once it has gone quiet: a
        // validator may close and seal in one act, and a live conversation is
        // not waiting on anybody.
        // A seal that lapsed (fix 5: CLOSED by the wind-down after the closing
        // expiry, its transcript kept) is still owed, so it is still counted —
        // a lapse that silenced this item would be the defect come back. A
        // discarded one (V111) is owed nothing and is not counted, nor is a test
        // run (ADR-082): sealed, a test transcript counted as expert demand.
        for (var row : jdbc.queryForList("select agent_id, state, count(*) as n, min(last_said) as oldest, "
                + "sum(turns) as turns from (select s.agent_id, "
                + "case when s.state = 'CLOSED' then 'LAPSED' else s.state end as state, "
                + "(select count(*) from agent_session_turn t where t.session_id = s.id) as turns, "
                + "(select max(t.spoken_at) from agent_session_turn t where t.session_id = s.id) as last_said "
                + "from agent_session s where s.test_run_at is null "
                + "and (s.state in ('CLOSING', 'ACTIVE', 'SUSPENDED') "
                + "or (s.state = 'CLOSED' and s.sealed_artifact_id is null and s.discarded_at is null "
                + "and s.close_reason like ?))) x "
                + "where turns > 0 and (state <> 'ACTIVE' or last_said < now() - interval '1 day') "
                + "group by agent_id, state", com.isc.edrak.session.AgentSession.SEAL_LAPSED + "%")) {
            var who = String.valueOf(row.get("agent_id"));
            var state = String.valueOf(row.get("state"));
            var n = ((Number) row.get("n")).longValue();
            var said = row.get("turns") == null ? 0 : ((Number) row.get("turns")).longValue();
            var oldest = row.get("oldest") instanceof java.sql.Timestamp ts ? ts.toInstant() : now;
            var age = ChronoUnit.DAYS.between(oldest, now);
            var waiting = "CLOSING".equals(state)
                    ? "closed and waiting to be sealed"
                    : "LAPSED".equals(state)
                    ? "closed after nobody sealed them in time, and still waiting to be sealed"
                    : "still open and gone quiet; a validator may close and seal in one act";
            items.add(new Item("BLOCKED", "UNSEALED_CONVERSATION", who + ":" + state,
                    n + " conversation(s) with " + who + " nobody has sealed",
                    said + " turn(s) already said and not yet evidence: until a validator seals a "
                            + "transcript nothing said in it can be recalled. They are " + waiting
                            + ", and the last word was " + age + " day(s) ago",
                    List.of("KNOWLEDGE_OFFICE"), age, "sessions"));
        }

        // An agent that keeps resuming without acknowledging (ADR-066). The
        // loop breaker stops replaying an event after five copies; one that
        // still asks for an acknowledgement is then named on every resume
        // instead of replayed, and is said here, where a person reads it —
        // SES-00000660 replayed the same seventeen events 240 times for five
        // days and nobody was told.
        for (var row : jdbc.queryForList("select s.agent_id, count(*) as n, count(distinct s.id) as sessions, "
                + "min(e.created_at) as oldest, max(e.replay_count) as replays "
                + "from agent_session_event e join agent_session s on s.id = e.session_id "
                + "where e.requires_ack and e.acknowledged_at is null and e.replay_count >= " + com.isc.edrak.session.AgentSessionService.LOOP_LIMIT + " "
                + "and s.state not in ('CLOSING', 'CLOSED') group by s.agent_id")) {
            var who = String.valueOf(row.get("agent_id"));
            var n = ((Number) row.get("n")).longValue();
            var held = ((Number) row.get("sessions")).longValue();
            var replays = row.get("replays") == null ? 0 : ((Number) row.get("replays")).longValue();
            var oldest = row.get("oldest") instanceof java.sql.Timestamp ts ? ts.toInstant() : now;
            var age = ChronoUnit.DAYS.between(oldest, now);
            items.add(new Item("BLOCKED", "UNACKNOWLEDGED_LOOP", who,
                    n + " intervention(s) " + who + " was sent again and again and never acknowledged",
                    "Resumed in " + held + " conversation(s) without acknowledging; the same events were replayed up to "
                            + replays + " time(s) until EdrakQi stopped replaying them (ADR-066). They still ask for "
                            + "an acknowledgement — the agent's operator should check that it advances lastAckSequence "
                            + "or calls edrak.intervention_acknowledge",
                    List.of(), age, "sessions"));
        }

        // ── a conversation whose words are not on its record.
        //
        // The transcript is what was said; the relationship's turns are what
        // may be cited. When they disagree, the statements in between are
        // evidence of nothing: a proposal quoting them resolves against no
        // statement, so it stays pending and every confirmation refuses it —
        // the words were said, and the record cannot show it. That gap ran for
        // twelve days unseen, because a failed sync is a warning and the chat
        // carries on by design — so it is said here, where a person reads it,
        // rather than only in a log.
        //
        // The transcripts are the console's, so the console counts them; where
        // there is no console there is no transcript to disagree with its record.
        var offTheRecord = statementsOffTheRecord.getIfAvailable();
        var gap = offTheRecord == null ? java.util.Optional.<StatementsOffTheRecord.Gap>empty() : offTheRecord.gap();
        if (gap.isPresent()) {
            var chats = gap.get().conversations();
            var missing = gap.get().statements();
            var oldest = gap.get().oldest() == null ? now : gap.get().oldest();
            var age = ChronoUnit.DAYS.between(oldest, now);
            items.add(new Item("TRUTH_AT_RISK", "STATEMENTS_OFF_THE_RECORD", "console",
                    missing + " statement(s) said in a conversation and not on its record",
                    "Across " + chats + " conversation(s) the transcript holds words the relationship does not, "
                            + "so a proposal quoting them cites nothing a seal can find: it stays pending, and "
                            + "every confirmation refuses it — the words were said and the record cannot show "
                            + "it. A chat closing now reconciles its own words; one already closed needs them "
                            + "put back. The oldest has been off the record for " + age + " day(s)",
                    List.of("KNOWLEDGE_OFFICE"), age, "sessions"));
        }

        // ── hygiene and opportunity, from the consolidation review (which reads proposals too),
        // as this caller may see it: it names learnings and runs by id and statement.
        var review = drafts ? consolidation.review(caller)
                : new ConsolidationService.Report(List.of(), List.of(), List.of(), List.of(), "");
        for (var g : review.duplicates()) {
            items.add(new Item("HYGIENE", "DUPLICATE_LEARNINGS", String.join(", ", g.publicIds()),
                    "The same lesson filed " + g.publicIds().size() + " times", g.statement(), List.of(), 0, "consolidation"));
        }
        for (var u : review.runsWithoutLearning()) {
            items.add(new Item("HYGIENE", "UNLEARNED_RUN", u.publicId(),
                    "A run nobody learned from (" + u.status() + ", " + u.environment() + ")",
                    "an episode with no learning resting on it", List.of(), 0, "experiences"));
        }
        for (var c : review.learnings()) {
            if (c.ready()) {
                items.add(new Item("OPPORTUNITY", "READY_TO_CONSOLIDATE", c.publicId(), c.statement(),
                        "confirmed, " + c.episodes() + " run(s), held " + c.daysHeld() + " day(s), uncontested — could become knowledge",
                        owners(c.domains(), confirmers), c.daysHeld(), "consolidation"));
            }
        }

        // Access an agent asked for the person it talks to (ADR-049 amendment 2, decision 7): only for those who may
        // grant it, edrak.admin or a Knowledge Office validator. The agent's identifier is never shown, only a four-character reference.
        var access = accessRequests.getIfAvailable();
        for (var r : access == null ? List.<com.isc.edrak.channel.AccessRequests.View>of() : access.awaiting(caller)) {
            items.add(new Item("BLOCKED", "PROPOSED_ACCESS_REQUEST", r.requestId(),
                    r.displayName() + " (ref " + r.handleHint() + ")",
                    r.requestedByAgent() + " asks access to EdrakQi for the person it talks to on "
                            + r.channel().toLowerCase(java.util.Locale.ROOT)
                            + (r.reason() == null ? "" : ": " + r.reason())
                            + "; an account is created only when a person grants it",
                    List.of("KNOWLEDGE_OFFICE"), ChronoUnit.DAYS.between(r.createdAt(), now), "attention"));
        }

        // ADR-086: what ISC's capability register waits on. An ISC capability proposed waits for a person of its
        // owner function (or the Knowledge Office) to confirm it; a capability gap a journey declared waits for a
        // person to name who closes it and who owns it. Neither is ever an agent's to decide.
        capabilityItems(caller, items, now);
        manufacturingItems(caller, items);

        // ── one item per object: several open proposals of the same thing are one decision - the
        // latest version, with the earlier drafts named; confirming the latest closes them.
        var byObject = new java.util.LinkedHashMap<String, Item>();
        var earlier = new java.util.LinkedHashMap<String, List<Long>>();
        for (var it : items) {
            if (it.version() == null || it.subject() == null) {
                byObject.put(it.kind() + "#" + System.identityHashCode(it), it);
                continue;
            }
            var key = it.kind() + "#" + it.subject();
            var kept = byObject.get(key);
            if (kept == null) {
                byObject.put(key, it);
            } else if (it.version() > kept.version()) {
                earlier.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(kept.version());
                byObject.put(key, it);
            } else {
                earlier.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(it.version());
            }
        }
        items.clear();
        for (var e : byObject.entrySet()) {
            var it = e.getValue();
            var olds = earlier.get(e.getKey());
            if (olds != null && !olds.isEmpty()) {
                var note = "earlier draft(s) v" + olds.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(", v"))
                        + " wait too; deciding v" + it.version() + " closes them";
                it = new Item(it.severity(), it.kind(), it.subject(), it.title(), it.why() + " — " + note, it.owner(), it.age(), it.action(), it.version(), it.blockers());
            }
            items.add(it);
        }

        // ── order: the stated priority, then the caller's own function first, then age
        var rank = Map.of("TRUTH_AT_RISK", 0, "BLOCKED", 1, "HYGIENE", 2, "OPPORTUNITY", 3);
        items.sort(Comparator.<Item>comparingInt(i -> rank.getOrDefault(i.severity(), 9))
                .thenComparing(i -> i.owner().contains(caller.function()) ? 0 : 1)
                .thenComparing(Comparator.comparingLong(Item::age).reversed()));

        var bySeverity = new HashMap<String, Integer>();
        var byOwner = new HashMap<String, Integer>();
        for (var i : items) {
            bySeverity.merge(i.severity(), 1, Integer::sum);
            (i.owner().isEmpty() ? List.of("anyone with validate") : i.owner()).forEach(o -> byOwner.merge(o, 1, Integer::sum));
        }
        return new Attention(List.copyOf(items), bySeverity, byOwner,
                "truth at risk → blocked decisions (oldest first) → hygiene → opportunity; your own function's items first within each",
                now.toString(), drafts ? suggestionsLine(caller) : null, drafts ? standingRulesLine(caller) : null);
    }

    /** The count line for today's standing-rule verdicts the caller may read; null when there are none. */
    private StandingRulesLine standingRulesLine(CallerIdentity caller) {
        var today = standingRulesToday.getIfAvailable();
        if (today == null) {
            return null;
        }
        var tally = today.today(caller);
        return tally.none() ? null : new StandingRulesLine(tally.confirmed(), tally.wouldConfirm(), "standingrules");
    }

    /** Proposed by automatic enrichment as an outside agent: a Helix suggestion that predates the register. */
    static boolean helixAutomatic(com.isc.edrak.experience.ExperienceVersion v) {
        return v.getOrigin() == com.isc.edrak.experience.ExperienceOrigin.EXTERNAL_AGENT
                && AUTOMATIC_ENRICHMENT.equals(v.getCreatedBy());
    }

    static boolean helixAutomatic(com.isc.edrak.pain.PainVersion v) {
        return v.getOrigin() == com.isc.edrak.pain.PainOrigin.EXTERNAL_AGENT
                && AUTOMATIC_ENRICHMENT.equals(v.getProposedBy());
    }

    /** The count line: open suggestions the caller may read, by area; null when there are none. */
    private SuggestionsLine suggestionsLine(CallerIdentity caller) {
        var register = helixSuggestions.getIfAvailable();
        if (register == null) {
            return null;
        }
        var byArea = register.openCountByArea(caller);
        var counted = new java.util.TreeMap<String, Integer>();
        if (byArea != null) {
            byArea.forEach((area, n) -> {
                if (n != null && n > 0) {
                    counted.put(area == null ? "" : area, n);
                }
            });
        }
        var open = counted.values().stream().mapToInt(Integer::intValue).sum();
        return open == 0 ? null : new SuggestionsLine(open, java.util.Collections.unmodifiableMap(counted), "pains");
    }

    private Item waiting(String kind, String id, String title, Instant since, List<String> domainCodes,
                         Map<String, List<String>> confirmers, Instant now, String action,
                         Map<String, com.isc.edrak.session.governance.ReviewDisposition> deferrals) {
        return waiting(kind, id, title, since, domainCodes, confirmers, now, action, null, deferrals);
    }

    private Item waiting(String kind, String id, String title, Instant since, List<String> domainCodes,
                         Map<String, List<String>> confirmers, Instant now, String action, Long version,
                         Map<String, com.isc.edrak.session.governance.ReviewDisposition> deferrals) {
        var age = ChronoUnit.DAYS.between(since, now);
        // WP4: a deferred proposal is not "nobody has decided" — somebody chose to wait, and said until when.
        // Read for the whole board at once: this was one query per waiting item,
        // so the board slowed down exactly as the enterprise filled it.
        var deferred = deferrals.get(id);
        if (deferred != null) {
            var due = deferred.getNextReviewAt() != null && !deferred.getNextReviewAt().isAfter(now);
            return new Item("BLOCKED", (due ? "DEFERRAL_DUE_" : "DEFERRED_") + kind, id, title,
                    (due ? "deferral due since " + deferred.getNextReviewAt() : "deferred by " + deferred.getDecidedByFunction()
                            + (deferred.getNextReviewAt() == null ? "" : " until " + deferred.getNextReviewAt()))
                            + " — " + deferred.getReason(),
                    owners(domainCodes, confirmers), age, action, version).inState(version == null ? null : "PROPOSED");
        }
        return new Item("BLOCKED", "PROPOSED_" + kind, id, title,
                "proposed " + age + " day(s) ago" + (age >= WAITING_LONG_DAYS ? " — waiting long" : "") + "; nobody has decided",
                owners(domainCodes, confirmers), age, action, version).inState(version == null ? null : "PROPOSED");
    }

    /** The console tab a kind of proposal is decided on. */
    private static String actionOf(com.isc.edrak.withdrawal.ProposalKind kind) {
        return switch (kind) {
            case SERVICE -> "services";
            case TRANSACTION_PATTERN -> "transaction-patterns";
            case SOLUTION -> "solutions";
            case PAIN -> "pains";
            case EXPERIENCE -> "experiences";
            case KNOWLEDGE -> "knowledge";
        };
    }

    /** What a proposal rests on: how many citations, and the first quoted words. */
    record Evidence(int citations, String firstQuote) {
    }

    /** The citations of these versions, read for the whole board at once (one query, not one per item). */
    private Map<java.util.UUID, Evidence> evidenceOf(String objectType, List<java.util.UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var out = new HashMap<java.util.UUID, Evidence>();
        var args = new java.util.ArrayList<Object>();
        args.add(objectType);
        args.addAll(ids);
        jdbc.query("select object_id, count(*) as n, "
                        + "(array_agg(quote order by created_at) filter (where quote is not null))[1] as first_quote "
                        + "from object_source_ref where object_type = ? and object_id in ("
                        + String.join(",", java.util.Collections.nCopies(ids.size(), "?")) + ") group by object_id",
                rs -> {
                    out.put(rs.getObject("object_id", java.util.UUID.class),
                            new Evidence(rs.getInt("n"), rs.getString("first_quote")));
                }, args.toArray());
        return out;
    }

    /**
     * A waiting proposal with what a person needs to decide it from the board (fix 5): what it is, who
     * proposed it and from where, and the words it rests on. The quote is the speaker's, so it is quoted
     * as data; nothing here judges it.
     */
    private static Item decidable(Item item, String what, String proposedBy, String origin, String originRef,
                                  Evidence evidence) {
        var why = new StringBuilder(item.why());
        if (what != null && !what.isBlank()) {
            why.append(" — ").append(what);
        }
        if (proposedBy != null || origin != null) {
            why.append(" — proposed by ").append(proposedBy == null ? "unknown" : proposedBy);
            if (origin != null) {
                why.append(" (").append(origin.toLowerCase(java.util.Locale.ROOT))
                        .append(originRef == null || originRef.isBlank() ? "" : " " + originRef).append(")");
            }
        }
        why.append(" — evidence: ");
        if (evidence == null || evidence.citations() == 0) {
            why.append("none cited");
        } else {
            why.append(evidence.citations()).append(" citation(s)");
            if (evidence.firstQuote() != null) {
                why.append(", first: ").append(com.isc.edrak.common.QuotedData.json(evidence.firstQuote(), 200));
            }
        }
        return new Item(item.severity(), item.kind(), item.subject(), item.title(), why.toString(), item.owner(),
                item.age(), item.action(), item.version(), item.blockers(), item.state(), item.sessionId(),
                item.quotes());
    }

    /** What a proposal says in a line: its summary, an outside agent's confidence, the refs it names. */
    private static String essentials(String summary, java.math.BigDecimal confidence, List<String> refs) {
        var parts = new ArrayList<String>();
        if (summary != null && !summary.isBlank()) {
            parts.add(clip(summary, 240));
        }
        if (confidence != null) {
            parts.add("confidence " + confidence.stripTrailingZeros().toPlainString());
        }
        if (!refs.isEmpty()) {
            parts.add("names " + String.join(", ", refs));
        }
        return String.join(" — ", parts);
    }

    @SafeVarargs
    private static List<String> refs(List<String>... lists) {
        Set<String> out = new LinkedHashSet<>();
        for (var l : lists) {
            for (var r : l == null ? List.<String>of() : l) {
                if (r != null && !r.isBlank()) {
                    out.add(r);
                }
            }
        }
        return List.copyOf(out);
    }

    /** Evidence carried on the version itself (its quotes and turns), as the board states it. */
    private static Evidence quoted(List<String> quotes, List<String> turns) {
        var q = quotes == null ? List.<String>of() : quotes;
        var n = q.size() + (turns == null ? 0 : turns.size());
        return new Evidence(n, q.stream().filter(x -> x != null && !x.isBlank()).findFirst().orElse(null));
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    /** "the domain party (nawaar)": who a negotiation recorded absent (V107), in words; empty when nobody. */
    private List<String> negotiationAbsent(String negotiationRef) {
        if (negotiationRef == null) {
            return List.of();
        }
        try {
            return jdbc.queryForList("SELECT 'the ' || lower(a ->> 'role') || ' party (' || (a ->> 'agentId') || ')' "
                    + "FROM negotiation n, jsonb_array_elements(n.absent_parties) a WHERE n.public_id = ?",
                    String.class, negotiationRef);
        } catch (org.springframework.dao.DataAccessException unreadable) {
            return List.of();
        }
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        var s = text.strip();
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private Map<String, List<String>> confirmers() {
        var out = new HashMap<String, List<String>>();
        for (var d : domains.confirmedDomains()) {
            out.put(d.getDomain().getCode(), d.getConfirmationAuthorities());
        }
        return out;
    }

    private static List<String> owners(List<String> domainCodes, Map<String, List<String>> confirmers) {
        Set<String> out = new LinkedHashSet<>();
        for (var code : domainCodes == null ? List.<String>of() : domainCodes) {
            out.addAll(confirmers.getOrDefault(code, List.of()));
        }
        return List.copyOf(out);
    }

    /**
     * Whether the caller is cleared for the experience: for its most sensitive live (proposed or confirmed) version,
     * else its most sensitive version. Unknown is not readable.
     */
    private boolean experienceReadable(CallerIdentity caller, String experienceRef) {
        var all = experiences.findByExperiencePublicId(experienceRef);
        var live = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED).toList();
        var pool = live.isEmpty() ? all : live;
        return !pool.isEmpty() && pool.stream().allMatch(v -> caller.mayRead(v.getClassification()));
    }

}
