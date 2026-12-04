package com.isc.edrak.opportunity;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.directed.OpportunityNews;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.review.BuildRequestStore;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * From demand to business (BAIP-001 §12A; ADR-057): EdrakQi counts demand from
 * sealed directed sessions and from the customers Labeeb observed (ADR-072),
 * marks a candidate by a deterministic rule, a person
 * qualifies it, EdrakQi offers it to Labeeb as an {@code OPPORTUNITY_OFFERED}
 * intervention the way a build request is delivered, Labeeb records what its
 * customer said, the person's hand-off to the builder links it, and the next
 * Nawaar session in the area is told what became of it.
 *
 * <p>An opportunity is a canonical object (D-9, decided by Architecture on
 * 14 October 2026; ADR-059), governed like every versioned object: EdrakQi
 * proposes a version of the candidate whenever what it shows changes, a
 * person's qualification confirms the latest one (older ones are overtaken),
 * and a withdrawal rejects what was pending and archives what was confirmed.
 * Every act writes its audit row, its validation record and its outbox event,
 * and the qualified opportunity is drawn in the graph RESTS_ON its experiences.
 *
 * <p>Who does what:
 * <table>
 *   <tr><td>CANDIDATE</td><td>EdrakQi, by the rule, asynchronously after a seal or a confirmed pain</td></tr>
 *   <tr><td>QUALIFIED, WITHDRAWN</td><td>a person with validate authority over the area (CROSS_DOMAIN scope for a
 *       cross-domain opportunity); never an agent. Since ADR-068, also EdrakQi itself (SYSTEM edrakqi) after its
 *       constitutional gate passes, never for a cross-domain opportunity ({@link #qualifyByEdrakQi})</td></tr>
 *   <tr><td>OFFERED</td><td>EdrakQi, delivering to Labeeb's sessions; acknowledged by Labeeb</td></tr>
 *   <tr><td>TAKEN_UP, DECLINED</td><td>Labeeb (propose scope), with a reason and its customer's own words</td></tr>
 *   <tr><td>BUILD_REQUESTED</td><td>follows a person's hand-off to the builder ({@code BLD-})</td></tr>
 *   <tr><td>BUILT</td><td>the builder, or a person, once the build request is acknowledged</td></tr>
 * </table>
 */
@Service
public class OpportunityService implements OpportunityNews {

    private static final Logger log = LoggerFactory.getLogger(OpportunityService.class);

    public static final String TYPE = "OPPORTUNITY_OFFERED";
    public static final String RULE = "BAIP-001 §12A.2: a person qualified this demand as real and worth offering";
    static final String OBJECT = "OPPORTUNITY";
    static final String ACTION_CANDIDATE = "OPPORTUNITY_CANDIDATE";
    static final String ACTION_QUALIFIED = "OPPORTUNITY_QUALIFIED";
    static final String ACTION_OFFERED = "OPPORTUNITY_OFFERED";
    static final String ACTION_ACKNOWLEDGED = "OPPORTUNITY_ACKNOWLEDGED";
    static final String ACTION_TAKEN_UP = "OPPORTUNITY_TAKEN_UP";
    static final String ACTION_DECLINED = "OPPORTUNITY_DECLINED";
    static final String ACTION_WITHDRAWN = "OPPORTUNITY_WITHDRAWN";
    static final String ACTION_BUILD_REQUESTED = "OPPORTUNITY_BUILD_REQUESTED";
    static final String ACTION_BUILT = "OPPORTUNITY_BUILT";
    static final String ACTION_FOLDED = "OPPORTUNITY_FOLDED";
    /** EdrakQi proposed a new version of a candidate: what the candidate shows changed. */
    static final String ACTION_REVISED = "OPPORTUNITY_REVISED";
    /** validation_record.object_type of an opportunity's versions (V080). */
    public static final String OBJECT_VERSION = "OPPORTUNITY_VERSION";
    static final String PROPOSER = "edrakqi";

    private final OpportunityStore store;
    private final DemandLedger ledger;
    private final OpportunityEvidence evidence;
    private final DemandMatcher matcher;
    private final OpportunityProperties properties;
    private final AuthorityService authority;
    private final DomainRegistryService domains;
    private final InterventionService interventions;
    private final AgentSessionService sessions;
    private final AgentSessionRepository sessionRows;
    private final AgentSessionTurnRepository turns;
    private final DirectedSessionRepository directed;
    private final ObjectProvider<McpToolService> tools;
    private final BuildRequestStore buildRequests;
    private final AuditService audit;
    private final Clock clock;
    private final OutboxRecorder outbox;
    private final ValidationRecordRepository validations;
    private final TransactionTemplate tx;

    /** EdrakQi's stored gate verdicts: its own qualification acts only on the latest stored PASS (ADR-068). */
    private final ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts;

    public OpportunityService(OpportunityStore store, DemandLedger ledger, OpportunityEvidence evidence,
                              DemandMatcher matcher, OpportunityProperties properties, AuthorityService authority,
                              DomainRegistryService domains, InterventionService interventions,
                              AgentSessionService sessions, AgentSessionRepository sessionRows,
                              AgentSessionTurnRepository turns, DirectedSessionRepository directed,
                              ObjectProvider<McpToolService> tools, BuildRequestStore buildRequests, AuditService audit,
                              Clock clock, OutboxRecorder outbox, ValidationRecordRepository validations,
                              PlatformTransactionManager transactions,
                              ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts) {
        this.gateVerdicts = gateVerdicts;
        this.outbox = outbox;
        this.validations = validations;
        this.tx = new TransactionTemplate(transactions);
        this.store = store;
        this.ledger = ledger;
        this.evidence = evidence;
        this.matcher = matcher;
        this.properties = properties;
        this.authority = authority;
        this.domains = domains;
        this.interventions = interventions;
        this.sessions = sessions;
        this.sessionRows = sessionRows;
        this.turns = turns;
        this.directed = directed;
        this.tools = tools;
        this.buildRequests = buildRequests;
        this.audit = audit;
        this.clock = clock;
    }

    public OpportunityProperties properties() {
        return properties;
    }

    // ── the candidate rule ────────────────────────────────────────────────

    /** What one evaluation did. */
    public record Evaluated(int demanded, int candidates, int refreshed, int folded) {
    }

    /**
     * Counts demand from every sealed directed session and every customer Labeeb observed, groups demand that is the same experience across
     * domains, and applies the candidate rule (§12A.2). Deterministic; run by the evaluator actor, never on a
     * request or directive path.
     *
     * <p>Deliberately not one transaction: the similarity search is a read of its own, and a search that fails
     * must not roll back the counting. Each write is its own short statement.
     */
    public Evaluated evaluate() {
        var demand = ledger.all();
        var versions = new LinkedHashMap<String, OpportunityEvidence.Version>();
        for (var ref : demand.keySet()) {
            evidence.latest(ref).ifPresent(v -> versions.put(ref, v));
        }
        var groups = group(versions, demand);
        var now = clock.instant();
        int candidates = 0;
        int refreshed = 0;
        int folded = 0;
        for (var members : groups) {
            var existing = members.stream().map(store::openFor).flatMap(java.util.Optional::stream).findFirst().orElse(null);
            var primary = existing != null ? existing.experiencePublicId() : primaryOf(members, demand);
            var v = versions.get(primary);
            if (v == null) {
                v = evidence.latest(primary).orElse(null);
                if (v == null) {
                    continue;
                }
            }
            var merged = DemandLedger.Demand.merged(primary, members.stream().map(demand::get)
                    .filter(java.util.Objects::nonNull).toList());
            var pains = new ArrayList<Map<String, Object>>();
            var challenges = new ArrayList<Map<String, Object>>();
            var suggestions = new LinkedHashSet<String>();
            var areas = new TreeSet<String>(merged.areas());
            for (var member : members) {
                var mv = versions.get(member);
                if (mv == null) {
                    continue;
                }
                pains.addAll(evidence.confirmedPains(mv.experienceId()));
                challenges.addAll(evidence.challenges(mv));
                suggestions.addAll(evidence.outsideSuggestions(mv.experienceId()));
                areas.addAll(mv.domainCodes());
            }
            var verdict = CandidateRule.decide(pains.size(), challenges.size(), merged, properties.minExperts(),
                    properties.minCustomers());
            var foldedRefs = members.stream().filter(m -> !m.equals(primary)).toList();
            // ADR-088: the core pain first, by weight, across every experience the demand folded together.
            var weighed = evidence.byWeight(pains);
            var shape = shape(v, foldedRefs, areas, merged, weighed, challenges, suggestions, verdict,
                    evidence.corePainOf(weighed));
            if (existing == null) {
                if (!verdict.holds()) {
                    continue;
                }
                var experience = v;
                // The row, its first version and their record commit together: a
                // candidate never exists without the version a person is asked about.
                var row = tx.execute(status -> {
                    var created = store.create(experience.experienceId(), experience.publicId(), shape, now);
                    var first = store.propose(created.id(), PROPOSER, now);
                    audit.recordAllowed(CallerIdentity.system(PROPOSER), ACTION_CANDIDATE, OBJECT, created.id(),
                            created.publicId(), first.version(), Map.of("experience", experience.publicId() + "@"
                                    + experience.version(), "rule", verdict.wire(), "folded", foldedRefs,
                                    "crossDomain", shape.crossDomain(), "contentHash", first.contentHash()));
                    event(EventType.OPPORTUNITY_PROPOSED, created, OpportunityState.CANDIDATE, first.version());
                    return created;
                });
                candidates++;
                log.info("{} is a candidate: {} named by {} expert(s) in {} sealed session(s), {} customer(s) observed.",
                        row.publicId(), v.publicId(), merged.experts().size(), merged.sessions().size(),
                        merged.customers().size());
            } else if (!existing.state().ended()) {
                var newlyFolded = foldedRefs.stream().filter(f -> !existing.foldedExperiences().contains(f)).toList();
                tx.executeWithoutResult(status -> {
                    store.reshape(existing.publicId(), shape, now);
                    revise(existing, now);
                });
                refreshed++;
                if (!newlyFolded.isEmpty()) {
                    folded += newlyFolded.size();
                    audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_FOLDED, OBJECT, existing.id(),
                            existing.publicId(), null, Map.of("folded", newlyFolded, "areas", List.copyOf(areas),
                                    "because", "the same demand captured again (BAIP-001 §12A.3, across domains)"));
                }
            }
        }
        return new Evaluated(demand.size(), candidates, refreshed, folded);
    }

    /**
     * A candidate whose shape an evaluation changed gains a new PROPOSED
     * version: what EdrakQi now puts to a person. Only while it is a candidate.
     * Once a person qualified it, the register keeps counting demand on the row,
     * as ADR-057 has it, and the confirmed version stands as what the person
     * qualified; nothing a person did not see is ever confirmed in their name.
     */
    private void revise(OpportunityStore.Row o, java.time.Instant now) {
        if (o.state() != OpportunityState.CANDIDATE) {
            return;
        }
        var latest = store.latestVersion(o.id()).orElse(null);
        if (latest != null && latest.contentHash().equals(store.currentHash(o.id()))) {
            return;
        }
        var next = store.propose(o.id(), PROPOSER, now);
        audit.recordAllowed(CallerIdentity.system(PROPOSER), ACTION_REVISED, OBJECT, o.id(), o.publicId(),
                next.version(), Map.of("contentHash", next.contentHash(),
                        "previousVersion", latest == null ? 0 : latest.version(),
                        "because", "an evaluation changed what the candidate shows"));
        event(EventType.OPPORTUNITY_PROPOSED, o, OpportunityState.CANDIDATE, next.version());
    }

    /** One outbox event per act, in its transaction; the graph redraws the opportunity from the record. */
    private void event(EventType type, OpportunityStore.Row o, OpportunityState state, Long version) {
        outbox.record(type, OutboxRecorder.AGGREGATE_OPPORTUNITY, o.id(), o.publicId(), version,
                Map.of("state", state.name(), "experience", o.experiencePublicId(), "domainCode", o.domainCode()));
    }

    /** A lifecycle step after qualification: the node's state follows the record. */
    private void moved(OpportunityStore.Row o, OpportunityState to) {
        event(EventType.OPPORTUNITY_MOVED, o, to, store.confirmedVersion(o.id())
                .map(OpportunityStore.Version::version).orElse(null));
    }

    /** Demand that is the same experience, grouped (§12A.3): by the similarity search over the whole repository. */
    private List<List<String>> group(Map<String, OpportunityEvidence.Version> versions,
                                     Map<String, DemandLedger.Demand> demand) {
        var parent = new LinkedHashMap<String, String>();
        demand.keySet().forEach(ref -> parent.put(ref, ref));
        for (var entry : versions.entrySet()) {
            for (var match : matcher.matches(entry.getValue(), demand.keySet(), properties.matchMinScore())) {
                union(parent, entry.getKey(), match);
            }
        }
        // An opportunity already resting on several experiences keeps them together.
        for (var ref : demand.keySet()) {
            store.openFor(ref).ifPresent(o -> o.experiences().stream().filter(parent::containsKey)
                    .forEach(other -> union(parent, ref, other)));
        }
        var out = new LinkedHashMap<String, List<String>>();
        for (var ref : demand.keySet()) {
            out.computeIfAbsent(find(parent, ref), k -> new ArrayList<>()).add(ref);
        }
        return List.copyOf(out.values());
    }

    private static String find(Map<String, String> parent, String x) {
        var p = parent.get(x);
        while (p != null && !p.equals(x)) {
            x = p;
            p = parent.get(x);
        }
        return x;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        if (!parent.containsKey(a) || !parent.containsKey(b)) {
            return;
        }
        var ra = find(parent, a);
        var rb = find(parent, b);
        if (!ra.equals(rb)) {
            // The lower ref leads: stable from one evaluation to the next.
            if (ra.compareTo(rb) < 0) {
                parent.put(rb, ra);
            } else {
                parent.put(ra, rb);
            }
        }
    }

    /** The experience a new opportunity rests on: the most experts, then the most customers, then the lowest ref. */
    private static String primaryOf(List<String> members, Map<String, DemandLedger.Demand> demand) {
        return members.stream().sorted((a, b) -> {
            var ea = demand.get(a) == null ? 0 : demand.get(a).experts().size();
            var eb = demand.get(b) == null ? 0 : demand.get(b).experts().size();
            if (ea != eb) {
                return Integer.compare(eb, ea);
            }
            var ca = demand.get(a) == null ? 0 : demand.get(a).customers().size();
            var cb = demand.get(b) == null ? 0 : demand.get(b).customers().size();
            return ca != cb ? Integer.compare(cb, ca) : a.compareTo(b);
        }).findFirst().orElseThrow();
    }

    private static OpportunityStore.Shape shape(OpportunityEvidence.Version v, List<String> folded, Set<String> areas,
                                                DemandLedger.Demand demand, List<Map<String, Object>> pains,
                                                List<Map<String, Object>> challenges, Set<String> suggestions,
                                                CandidateRule.Verdict verdict,
                                                com.isc.edrak.pain.CorePain.Choice core) {
        var pain = new LinkedHashMap<String, Object>();
        pain.put("refs", pains.stream().map(p -> p.get("ref")).distinct().toList());
        if (core != null) {
            // ADR-088: which pain the experience is manufactured from, and why — Helix's weight as its advice at 0.5.
            var said = new LinkedHashMap<String, Object>();
            said.put("ref", core.painRef());
            said.put("why", core.why());
            pain.put("core", said);
        }
        pain.put("inTheirWords", pains.stream().map(p -> p.get("statement")).distinct().toList());
        pain.put("whoSuffers", pains.stream().map(p -> p.get("felt_by")).filter(java.util.Objects::nonNull).distinct()
                .toList());
        pain.put("attributedTo", List.copyOf(demand.functions()));
        var domain = v.domain().isBlank() && !areas.isEmpty() ? areas.iterator().next() : v.domain();
        var component = demand.components().isEmpty() ? null : String.join(", ", demand.components());
        return new OpportunityStore.Shape(v.version(), folded, domain, List.copyOf(areas), areas.size() > 1, component,
                pain, challenges, demand.wire(), Map.of(), verdict.wire(), List.copyOf(suggestions),
                List.copyOf(demand.sessions()), List.copyOf(demand.objectives()),
                String.join(", ", demand.capturedBy()));
    }

    // ── a person qualifies, or withdraws ──────────────────────────────────

    /**
     * QUALIFIED (§12A.2): a person with authority over the area says this demand is real and worth offering.
     * Never an agent. A cross-domain opportunity names the CROSS_DOMAIN authority scope it is confirmed under,
     * explicitly, and the person holds authority over that scope. Then EdrakQi offers it to Labeeb.
     *
     * <p>Qualifying is the opportunity's confirmation (D-9): it confirms the latest version EdrakQi proposed,
     * the one the person read. A person who names the version they read is refused when a newer evaluation has
     * overtaken it ({@code VERSION_OVERTAKEN}), so nobody qualifies a shape they did not see. Older proposed
     * versions are overtaken, as an experience's older proposals are.
     */
    @Transactional
    public OpportunityStore.Row qualify(String publicId, String note, String crossDomainScope, CallerIdentity caller) {
        return qualify(publicId, note, crossDomainScope, null, caller);
    }

    @Transactional
    public OpportunityStore.Row qualify(String publicId, String note, String crossDomainScope, Long version,
                                        CallerIdentity caller) {
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        requirePerson(caller, o, ACTION_QUALIFIED, "qualifies");
        if (o.state() != OpportunityState.CANDIDATE) {
            throw new RefusedException("OPPORTUNITY_NOT_A_CANDIDATE", 409, publicId + " is " + o.state()
                    + "; only a candidate is qualified.", "Nothing to qualify; read its state.");
        }
        if (!Boolean.TRUE.equals(o.rule().get("holds"))) {
            throw new RefusedException("RULE_NO_LONGER_HOLDS", 409, publicId + " no longer meets the candidate rule: "
                    + o.rule().get("checks") + ".", "Wait for the demand to be met again, or withdraw it.");
        }
        if (blank(note)) {
            throw new RefusedException("REASON_REQUIRED", 422, "Qualifying says this demand is real and worth offering; "
                    + "the reason goes on the record beside your name.", "Say why it is worth offering.");
        }
        var scope = requireAuthority(caller, o, crossDomainScope, ACTION_QUALIFIED);
        return confirmQualification(o, note.trim(), scope, version, caller, Map.of());
    }

    /**
     * QUALIFIED by EdrakQi (ADR-068, owner, 16 October 2026): "EdrakQi qualifies the opportunity and issues the build
     * request automatically", after its constitutional gate passed on the experience the demand rests on.
     *
     * <p>The one act in this class that is not a person's, and narrow on purpose: only the SYSTEM identity
     * {@code edrakqi}, only with a stored PASS verdict on an experience this opportunity rests on, only a candidate
     * whose rule still holds, and never a cross-domain one, whose CROSS_DOMAIN scope is named by a person and never
     * chosen by EdrakQi. The verdict is named in the validation record and the audit ({@link #QUALIFIED_BY_EDRAKQI},
     * {@code gateVerdict}). Then it is offered to Labeeb exactly as a person's qualification is. A person may still
     * qualify by hand; that path is unchanged.
     */
    @Transactional
    public OpportunityStore.Row qualifyByEdrakQi(String publicId, com.isc.edrak.aspectauthority.gate.GateVerdict verdict) {
        var caller = CallerIdentity.system(PROPOSER);
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        if (verdict == null || !verdict.passed() || verdict.id() == null) {
            deny(caller, o, ACTION_QUALIFIED, "no stored PASS verdict of the constitutional gate");
            throw new RefusedException("GATE_NOT_PASSED", 409, "EdrakQi qualifies only on a stored PASS of its "
                    + "constitutional gate (ADR-068).", "Evaluate the gate on the experience.");
        }
        var notActable = gateVerdicts.getIfAvailable() == null ? java.util.Optional.of("the gate's verdicts are not wired")
                : gateVerdicts.getIfAvailable().whyNotActable(verdict);
        if (notActable.isPresent()) {
            deny(caller, o, ACTION_QUALIFIED, notActable.get());
            throw new RefusedException("VERSION_OVERTAKEN", 409, "EdrakQi qualifies only on the latest stored PASS "
                    + "for the confirmed version: " + notActable.get() + ".", "Evaluate the gate on the experience again.");
        }
        if (!o.experiences().contains(verdict.experienceRef())) {
            deny(caller, o, ACTION_QUALIFIED, "the verdict is on " + verdict.experienceRef());
            throw new RefusedException("GATE_ON_ANOTHER_EXPERIENCE", 409, publicId + " rests on "
                    + String.join(", ", o.experiences()) + "; verdict " + verdict.id() + " is on "
                    + verdict.experienceRef() + ".", "Evaluate the gate on the experience it rests on.");
        }
        if (o.state() != OpportunityState.CANDIDATE) {
            throw new RefusedException("OPPORTUNITY_NOT_A_CANDIDATE", 409, publicId + " is " + o.state()
                    + "; only a candidate is qualified.", "Nothing to qualify; read its state.");
        }
        if (!Boolean.TRUE.equals(o.rule().get("holds"))) {
            throw new RefusedException("RULE_NO_LONGER_HOLDS", 409, publicId + " no longer meets the candidate rule: "
                    + o.rule().get("checks") + ".", "Wait for the demand to be met again, or withdraw it.");
        }
        if (o.crossDomain()) {
            throw new RefusedException("CROSS_DOMAIN_SCOPE_REQUIRED", 409, publicId + " rests on demand from "
                    + String.join(", ", o.areas()) + "; its CROSS_DOMAIN scope is named by a person, never chosen by "
                    + "EdrakQi.", "A person with the cross-domain authority qualifies it.");
        }
        var note = QUALIFIED_BY_EDRAKQI + ": EdrakQi's constitutional gate passed on " + verdict.experienceRef() + " v"
                + verdict.experienceVersion() + " (" + verdict.id() + ", ADR-068)";
        return confirmQualification(o, note, null, null, caller, Map.of("basis", QUALIFIED_BY_EDRAKQI,
                "gateVerdict", verdict.id(), "inputsHash", verdict.inputsHash()));
    }

    /** The validation-record reason prefix and audit basis of EdrakQi's qualification (ADR-068). */
    public static final String QUALIFIED_BY_EDRAKQI = "QUALIFIED_BY_EDRAKQI";

    private OpportunityStore.Row confirmQualification(OpportunityStore.Row o, String note, String scope, Long version,
                                                      CallerIdentity caller, Map<String, Object> basis) {
        var publicId = o.publicId();
        var versions = store.versions(o.id());
        var latest = versions.stream().filter(v -> "PROPOSED".equals(v.state())).findFirst().orElse(null);
        if (latest == null || (versions.getFirst().version() != latest.version())) {
            throw new RefusedException("VERSION_NOT_PROPOSED", 409, publicId + " has no proposed version to qualify.",
                    "Ask for the candidate rule to be applied again (POST /api/v1/opportunities/evaluate).");
        }
        if (version != null && version != latest.version()) {
            throw new RefusedException("VERSION_OVERTAKEN", 409, publicId + " version " + version + " was overtaken by "
                    + "version " + latest.version() + ": a newer evaluation changed what the opportunity shows.",
                    "Read version " + latest.version() + " and qualify that one.");
        }
        var now = clock.instant();
        var level = authority.authorityLevelOf(caller);
        for (var older : versions) {
            if ("PROPOSED".equals(older.state()) && older.version() < latest.version()) {
                var why = "Overtaken by the qualification of version %d.".formatted(latest.version());
                store.decide(older.id(), "PROPOSED", "REJECTED", caller.subject(), now, why);
                validations.save(new ValidationRecord(older.id(), OBJECT_VERSION, ValidationDecision.REJECT, why,
                        caller.subject(), caller.function(), level, now, CorrelationId.current()));
            }
        }
        store.decide(latest.id(), "PROPOSED", "CONFIRMED", caller.subject(), now, null);
        validations.save(new ValidationRecord(latest.id(), OBJECT_VERSION, ValidationDecision.APPROVE, note,
                caller.subject(), caller.function(), level, now, CorrelationId.current()));
        store.move(publicId, List.of(OpportunityState.CANDIDATE), OpportunityState.QUALIFIED, now,
                "qualified_by = ?, qualified_function = ?, qualified_at = ?, qualify_note = ?, addressed_to = ?, "
                        + "cross_domain_scope = ?",
                caller.subject(), caller.function(), java.sql.Timestamp.from(now), note, properties.addressedTo(),
                scope);
        var detail = new LinkedHashMap<String, Object>(Map.of("note", note,
                "experience", o.experiencePublicId(), "crossDomainScope", scope == null ? "" : scope,
                "addressedTo", properties.addressedTo(), "contentHash", latest.contentHash()));
        detail.putAll(basis);
        audit.recordAllowed(caller, ACTION_QUALIFIED, OBJECT, o.id(), publicId, latest.version(), detail);
        event(EventType.OPPORTUNITY_CONFIRMED, o, OpportunityState.QUALIFIED, latest.version());
        var qualified = store.find(publicId).orElseThrow();
        deliverToOpenSessions(qualified);
        return store.find(publicId).orElseThrow();
    }

    /** WITHDRAWN: a person with authority over the area takes it back, with a reason; never an agent. */
    @Transactional
    public OpportunityStore.Row withdraw(String publicId, String reason, CallerIdentity caller) {
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        requirePerson(caller, o, ACTION_WITHDRAWN, "withdraws");
        if (o.state().ended()) {
            throw new RefusedException("OPPORTUNITY_ENDED", 409, publicId + " is " + o.state() + ".", "Nothing to withdraw.");
        }
        if (blank(reason)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A withdrawal is kept with its reason.", "Say why.");
        }
        requireAuthority(caller, o, o.crossDomain() ? o.crossDomainScope() : null, ACTION_WITHDRAWN);
        var now = clock.instant();
        store.move(publicId, EnumSet.complementOf(EnumSet.of(OpportunityState.BUILT, OpportunityState.DECLINED,
                        OpportunityState.WITHDRAWN)), OpportunityState.WITHDRAWN, now,
                "withdrawn_by = ?, withdrawn_at = ?, withdraw_reason = ?", caller.subject(), java.sql.Timestamp.from(now),
                reason.trim());
        // What was pending is rejected and what was qualified is archived: the
        // person's withdrawal is the decision on every version still standing.
        var level = authority.authorityLevelOf(caller);
        var archived = false;
        Long last = null;
        for (var v : store.versions(o.id())) {
            if ("PROPOSED".equals(v.state())) {
                store.decide(v.id(), "PROPOSED", "REJECTED", caller.subject(), now, "Withdrawn: " + reason.trim());
                validations.save(new ValidationRecord(v.id(), OBJECT_VERSION, ValidationDecision.REJECT,
                        "Withdrawn: " + reason.trim(), caller.subject(), caller.function(), level, now,
                        CorrelationId.current()));
            } else if ("CONFIRMED".equals(v.state())) {
                store.decide(v.id(), "CONFIRMED", "ARCHIVED", caller.subject(), now, null);
                validations.save(new ValidationRecord(v.id(), OBJECT_VERSION, ValidationDecision.ARCHIVE,
                        "Withdrawn: " + reason.trim(), caller.subject(), caller.function(), level, now,
                        CorrelationId.current()));
                archived = true;
            } else {
                continue;
            }
            last = last == null ? v.version() : Math.max(last, v.version());
        }
        audit.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT, o.id(), publicId, last, Map.of("reason", reason.trim(),
                "from", o.state().name()));
        event(archived ? EventType.OPPORTUNITY_ARCHIVED : EventType.OPPORTUNITY_REJECTED, o, OpportunityState.WITHDRAWN,
                last);
        return store.find(publicId).orElseThrow();
    }

    private void requirePerson(CallerIdentity caller, OpportunityStore.Row o, String action, String verb) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, action, OBJECT, o.id(), o.publicId(), null, Map.of("reason",
                    caller.actorType() != ActorType.HUMAN ? "not a person" : "no validate scope",
                    "actorType", caller.actorType().name()));
            throw new RefusedException("QUALIFIED_BY_A_PERSON", 403, "A person with authority over the area "
                    + verb + " an opportunity; an agent never does (BAIP-001 §12A.2, EOC-001 art. 8).",
                    "A person with validate authority over '" + o.domainCode() + "' decides it in the console "
                            + "(What needs you, or Opportunities).");
        }
    }

    /** The authority the act is under: the area, or the cross-domain scope named for a cross-domain opportunity. */
    private String requireAuthority(CallerIdentity caller, OpportunityStore.Row o, String crossDomainScope, String action) {
        if (o.crossDomain()) {
            if (blank(crossDomainScope)) {
                throw new RefusedException("CROSS_DOMAIN_SCOPE_REQUIRED", 422, o.publicId() + " rests on demand from "
                        + String.join(", ", o.areas()) + "; a cross-domain opportunity is confirmed under a CROSS_DOMAIN "
                        + "authority scope, named explicitly, never as a fallback (BAIP-001 §12A.3, DomainKind).",
                        "Name the cross-domain scope (crossDomainScope) it is confirmed under.");
            }
            var scope = crossDomainScope.trim();
            if (!domains.crossDomainCodes().contains(scope)) {
                throw new RefusedException("NOT_A_CROSS_DOMAIN_SCOPE", 422, "'" + scope + "' is not a confirmed "
                        + "CROSS_DOMAIN authority scope.", "Name one the Knowledge Office confirmed as CROSS_DOMAIN.");
            }
            if (!authority.canValidate(caller, List.of(scope))) {
                deny(caller, o, action, "no validate authority over the cross-domain scope " + scope);
                throw new NotAuthorizedException("Function %s holds no validation authority over the cross-domain scope '%s'."
                        .formatted(caller.function(), scope));
            }
            return scope;
        }
        if (!authority.canValidate(caller, List.of(o.domainCode()))) {
            deny(caller, o, action, "no validate authority over the area");
            throw new NotAuthorizedException("Function %s holds no validation authority over '%s'; a person who does decides this opportunity."
                    .formatted(caller.function(), o.domainCode()));
        }
        return null;
    }

    private void deny(CallerIdentity caller, OpportunityStore.Row o, String action, String reason) {
        audit.recordDenied(caller, action, OBJECT, o.id(), o.publicId(), null, Map.of("reason", reason,
                "function", String.valueOf(caller.function())));
    }

    // ── offered to Labeeb, as a build request is delivered ────────────────

    /** Every live session of the builder hears now; sessions it opens or resumes later hear then. */
    public void deliverToOpenSessions(OpportunityStore.Row row) {
        for (var session : sessions.openSessions()) {
            if (session.getAgentId() != null && session.getAgentId().equalsIgnoreCase(row.addressedTo())
                    && session.getState().isLive()) {
                deliver(row, session.getPublicId());
            }
        }
    }

    /** One OPPORTUNITY_OFFERED intervention into one session of the builder; OFFERED once one has it. */
    public void deliver(OpportunityStore.Row row, String sessionPublicId) {
        if (row.deliveredSessions().contains(sessionPublicId)) {
            return;
        }
        var refs = new ArrayList<String>();
        refs.add(row.publicId());
        refs.addAll(row.experiences());
        var raised = interventions.raise(sessionPublicId, new InterventionService.Request(TYPE, InterventionService.ACTION,
                RULE, messageOf(row), refs, row.sessions(), "QUALIFIED", "OFFER",
                row.crossDomainScope() != null ? row.crossDomainScope() : row.domainCode(), List.of(), null));
        if (raised == null) {
            return;
        }
        store.delivered(row.publicId(), sessionPublicId);
        var now = clock.instant();
        if (store.move(row.publicId(), List.of(OpportunityState.QUALIFIED), OpportunityState.OFFERED, now,
                "offered_at = ?", java.sql.Timestamp.from(now))) {
            audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_OFFERED, OBJECT, row.id(), row.publicId(), null,
                    Map.of("session", sessionPublicId, "addressedTo", String.valueOf(row.addressedTo())));
            moved(row, OpportunityState.OFFERED);
        }
        log.info("Opportunity {} delivered to session {} of {}", row.publicId(), sessionPublicId, row.addressedTo());
    }

    /**
     * EdrakQi's word to the builder. The pain is the experts' words and the experience's name the proposer's,
     * so both are quoted data (QuotedData) and cannot read as part of the instruction; everything else is an
     * id or a count. Experts are attributed by function, never by name (EOC-001 art. 10).
     */
    static String messageOf(OpportunityStore.Row row) {
        var words = row.pain().get("inTheirWords") instanceof List<?> l ? l : List.of();
        var demand = row.demand();
        return "Opportunity " + row.publicId() + ": a potential business. " + demand.getOrDefault("experts", 0)
                + " domain expert(s) in " + demand.getOrDefault("sessions", 0) + " sealed session(s) named the demanded "
                + "experience " + String.join(", ", row.experiences()) + " in " + String.join(", ", row.areas())
                + (PROPOSER.equals(row.qualifiedBy())
                        ? "; EdrakQi qualified it as real and worth offering after its constitutional gate passed (ADR-068). "
                        : "; a person (" + row.qualifiedFunction() + ") qualified it as real and worth offering. ")
                + (words.isEmpty() ? "" : "The pain, in their words: " + words.stream().limit(3)
                .map(w -> QuotedData.json(String.valueOf(w), 200)).reduce((a, b) -> a + "; " + b).orElse("") + ". ")
                + "Offer it to the customers you serve. Acknowledge to say you have it. When a customer wants to run "
                + "or use it, record it with POST /api/v1/opportunities/" + row.publicId() + "/take-up, citing the "
                + "customer's own words from your sessions; when they say no, POST …/decline with the reason. Read "
                + "GET /api/v1/opportunities/" + row.publicId() + " for the whole opportunity. Nothing is built from "
                + "this alone: only a build request starts a build (ELCP-001 §6A).";
    }

    /** Labeeb acknowledged the intervention that carried it (as a build request is acknowledged). */
    @Transactional
    public void acknowledged(String publicId, String agentId) {
        var o = store.find(publicId).orElse(null);
        if (o == null || o.state() != OpportunityState.OFFERED) {
            return;
        }
        if (store.acknowledged(publicId, agentId, clock.instant())) {
            audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_ACKNOWLEDGED, OBJECT, o.id(), publicId, null,
                    Map.of("by", String.valueOf(agentId)));
        }
    }

    // ── Labeeb's word, with its customer's own ────────────────────────────

    /** One of the customer's quotes: the Labeeb session it was said in, and the words as said. */
    public record CustomerQuote(String session, String turnRef, String text) {
    }

    /**
     * TAKEN_UP (§12A.2): Labeeb found a customer who wants to run or use it. Recorded as a proposal citing the
     * customer's words from Labeeb's own sessions (ELCP-001), under Labeeb's identity, with propose scope.
     */
    @Transactional
    public OpportunityStore.Row takeUp(String publicId, String reason, String customerFunction,
                                       List<CustomerQuote> quotes, CallerIdentity caller) {
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        requireBuilder(caller, o, ACTION_TAKEN_UP);
        if (o.state() != OpportunityState.OFFERED) {
            throw new RefusedException("OPPORTUNITY_NOT_OFFERED", 409, publicId + " is " + o.state()
                    + "; only an offered opportunity is taken up.", "Wait for it to be offered to you.");
        }
        if (blank(reason)) {
            throw new RefusedException("REASON_REQUIRED", 422, "Say what the customer wants it for.",
                    "Give the reason in your words; the customer's words go in quotes.");
        }
        var checked = customersWords(quotes, caller);
        var proposal = tools.getObject().proposeKnowledge(publicId + ":take-up",
                "A customer takes up " + publicId + " (" + o.experiencePublicId() + ")",
                reason.trim() + (blank(customerFunction) ? "" : " (the customer: " + customerFunction.trim() + ")"),
                List.of(o.domainCode()), List.of("opportunity:" + publicId,
                        ExperienceFacets.EXPERIENCE_TAG_PREFIX + o.experiencePublicId()),
                Classification.INTERNAL, List.of(), checked.stream().map(CustomerQuote::text).toList(), caller);
        var takeUp = new LinkedHashMap<String, Object>();
        takeUp.put("by", caller.agentId());
        takeUp.put("reason", reason.trim());
        takeUp.put("customer", blank(customerFunction) ? null : customerFunction.trim());
        takeUp.put("inTheirWords", checked.stream().map(q -> Map.of("session", q.session(), "turnRef",
                q.turnRef() == null ? "" : q.turnRef(), "text", q.text())).toList());
        takeUp.put("proposal", proposal.canonicalPublicId());
        takeUp.put("standing", "PROPOSED: a person decides the proposal; the customer's words are Labeeb's evidence");
        var now = clock.instant();
        store.move(publicId, List.of(OpportunityState.OFFERED), OpportunityState.TAKEN_UP, now,
                "take_up = ?::jsonb, taken_up_at = ?", store.write(takeUp), java.sql.Timestamp.from(now));
        audit.recordAllowed(caller, ACTION_TAKEN_UP, OBJECT, o.id(), publicId, null, Map.of("proposal",
                proposal.canonicalPublicId(), "quotes", checked.size()));
        moved(o, OpportunityState.TAKEN_UP);
        return store.find(publicId).orElseThrow();
    }

    /** DECLINED (§12A.2): Labeeb or the customer says no, with a reason kept for the objective's owner. */
    @Transactional
    public OpportunityStore.Row decline(String publicId, String reason, List<CustomerQuote> quotes,
                                        CallerIdentity caller) {
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        requireBuilder(caller, o, ACTION_DECLINED);
        if (o.state() != OpportunityState.OFFERED && o.state() != OpportunityState.TAKEN_UP) {
            throw new RefusedException("OPPORTUNITY_NOT_OFFERED", 409, publicId + " is " + o.state()
                    + "; only an offered or taken-up opportunity is declined.", "Nothing to decline.");
        }
        if (blank(reason)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A decline is kept with its reason, which the "
                    + "objective's owner sees.", "Say why, in your words; the customer's in quotes.");
        }
        var checked = quotes == null || quotes.isEmpty() ? List.<CustomerQuote>of() : customersWords(quotes, caller);
        var takeUp = new LinkedHashMap<String, Object>(o.takeUp() == null ? Map.of() : o.takeUp());
        if (!checked.isEmpty()) {
            takeUp.put("declinedInTheirWords", checked.stream().map(q -> Map.of("session", q.session(), "text", q.text()))
                    .toList());
        }
        var now = clock.instant();
        store.move(publicId, List.of(OpportunityState.OFFERED, OpportunityState.TAKEN_UP), OpportunityState.DECLINED, now,
                "declined_by = ?, declined_at = ?, decline_reason = ?, take_up = ?::jsonb", caller.agentId(),
                java.sql.Timestamp.from(now), reason.trim(), store.write(takeUp));
        audit.recordAllowed(caller, ACTION_DECLINED, OBJECT, o.id(), publicId, null, Map.of("reason", reason.trim(),
                "from", o.state().name()));
        moved(o, OpportunityState.DECLINED);
        return store.find(publicId).orElseThrow();
    }

    private void requireBuilder(CallerIdentity caller, OpportunityStore.Row o, String action) {
        if (!caller.isAgent() || caller.agentId() == null || !caller.agentId().equalsIgnoreCase(o.addressedTo())
                || !caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            deny(caller, o, action, "not the agent it was offered to");
            throw new RefusedException("RECORDED_BY_THE_BUILDER", 403, o.publicId() + " was offered to "
                    + o.addressedTo() + "; what its customer said is recorded by that agent, with its propose scope "
                    + "(BAIP-001 §12A.2).", "The agent it was offered to records it from its own customer sessions.");
        }
    }

    /**
     * The customer's words, each found verbatim in a person's turn of one of the caller's own relationship
     * sessions, and never in a directed session: customers' words are Labeeb's evidence, experts' are Nawaar's
     * (§12A.3).
     */
    private List<CustomerQuote> customersWords(List<CustomerQuote> quotes, CallerIdentity caller) {
        if (quotes == null || quotes.isEmpty()) {
            throw new RefusedException("CUSTOMER_WORDS_REQUIRED", 422, "Taking up an opportunity rests on the "
                    + "customer's own words (BAIP-001 §12A.2).", "Quote what the customer said, with the session it "
                    + "was said in.");
        }
        var out = new ArrayList<CustomerQuote>();
        for (var q : quotes) {
            if (q == null || blank(q.session()) || blank(q.text())) {
                throw new RefusedException("QUOTE_INVALID", 422, "Each quote names its session and its words.",
                        "Send {session, text}, and turnRef when you have it.");
            }
            var session = sessionRows.findByPublicId(q.session().trim()).orElse(null);
            if (session == null || session.getAgentId() == null || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
                throw new RefusedException("QUOTE_NOT_FROM_YOUR_SESSIONS", 422, q.session() + " is not one of your "
                        + "sessions; a customer's words come from the sessions you hold with them.",
                        "Quote from your own ELCP session with the customer.");
            }
            if (directed.existsBySessionPublicId(session.getPublicId())) {
                throw new RefusedException("QUOTE_FROM_A_DIRECTED_SESSION", 422, q.session() + " is a directed session "
                        + "with a domain expert; customers' words are Labeeb's evidence, experts' are Nawaar's "
                        + "(BAIP-001 §12A.3).", "Quote from a session with the customer.");
            }
            var needle = CitationService.normalise(q.text());
            var found = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                    .filter(AgentSessionTurn::isStatement)
                    .filter(t -> blank(q.turnRef()) || q.turnRef().trim().equals(t.getTurnRef()))
                    .anyMatch(t -> CitationService.normalise(t.getText()).contains(needle));
            if (!found || needle.split(" ").length < 3) {
                throw new RefusedException("QUOTE_NOT_THE_CUSTOMERS", 422, "«" + clip(q.text(), 80) + "» is not found, "
                        + "word for word, in a person's turn of " + q.session() + " (at least three words).",
                        "Quote the customer exactly as they spoke, from that session.");
            }
            out.add(new CustomerQuote(session.getPublicId(), blank(q.turnRef()) ? null : q.turnRef().trim(), q.text().strip()));
        }
        return out;
    }

    // ── the build ─────────────────────────────────────────────────────────

    /** A person handed the experience to the builder (ECD-001 §4): the opportunity resting on it links to the BLD. */
    @Transactional
    public void buildRequested(BuildRequestStore.Issued issued) {
        var o = store.openFor(issued.experiencePublicId()).orElse(null);
        if (o == null || (o.state() != OpportunityState.OFFERED && o.state() != OpportunityState.TAKEN_UP)) {
            return;
        }
        var now = clock.instant();
        if (store.move(o.publicId(), List.of(OpportunityState.OFFERED, OpportunityState.TAKEN_UP),
                OpportunityState.BUILD_REQUESTED, now, "build_request = ?, build_requested_at = ?", issued.publicId(),
                java.sql.Timestamp.from(now))) {
            audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_BUILD_REQUESTED, OBJECT, o.id(), o.publicId(),
                    null, Map.of("buildRequest", issued.publicId(), "experience", issued.experiencePublicId() + "@"
                            + issued.experienceVersion(), "from", o.state().name()));
            moved(o, OpportunityState.BUILD_REQUESTED);
        }
    }

    /**
     * BUILT (§12A.2): the build is done. Said by the builder the build request was addressed to, or by a person
     * with authority over the area, once the builder has acknowledged the request; the experts' next session in
     * the area is told what became of their demand.
     */
    @Transactional
    public OpportunityStore.Row built(String publicId, String note, CallerIdentity caller) {
        var o = store.lock(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
        var builder = caller.isAgent() && caller.agentId() != null && caller.agentId().equalsIgnoreCase(o.addressedTo())
                && caller.hasScope(CallerIdentity.SCOPE_PROPOSE);
        var person = caller.actorType() == ActorType.HUMAN && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && authority.canValidate(caller, List.of(o.crossDomainScope() != null ? o.crossDomainScope() : o.domainCode()));
        if (!builder && !person) {
            deny(caller, o, ACTION_BUILT, "neither the builder nor a person with authority over the area");
            throw new RefusedException("BUILT_BY_THE_BUILDER", 403, "The builder " + o.addressedTo() + " says the build "
                    + "is done, or a person with authority over the area does.", "The builder reports it.");
        }
        if (o.state() != OpportunityState.BUILD_REQUESTED) {
            throw new RefusedException("NO_BUILD_REQUEST", 409, publicId + " is " + o.state() + "; only an opportunity "
                    + "with a build request is built (ELCP-001 §6A: only a build request starts a build).",
                    "A person hands the experience to the builder first.");
        }
        var bld = buildRequests.find(o.buildRequest()).orElse(null);
        // ADR-089: done means delivered with evidence (where it runs, the version, what was built per step), not
        // only acknowledged.
        if (bld == null || !(BuildRequestStore.BUILT.equals(bld.state()) || BuildRequestStore.LIVE.equals(bld.state()))) {
            throw new RefusedException("BUILD_NOT_DELIVERED", 409, o.buildRequest() + " is "
                    + (bld == null ? "not on the record" : bld.state()) + "; the build is done when the builder "
                    + "reports it BUILT with where it runs and what was built for each step (ADR-089).",
                    "The builder reports it with edrak.report_build, state BUILT and the evidence.");
        }
        var now = clock.instant();
        store.move(publicId, List.of(OpportunityState.BUILD_REQUESTED), OpportunityState.BUILT, now,
                "built_by = ?, built_at = ?, built_note = ?", builder ? caller.agentId() : caller.subject(),
                java.sql.Timestamp.from(now), blank(note) ? null : note.trim());
        audit.recordAllowed(caller, ACTION_BUILT, OBJECT, o.id(), publicId, null, Map.of("buildRequest", o.buildRequest(),
                "note", blank(note) ? "" : note.trim()));
        moved(o, OpportunityState.BUILT);
        return store.find(publicId).orElseThrow();
    }

    /**
     * The builder delivered the build with its evidence (ADR-089): the opportunity resting on it is BUILT, in the
     * reporting transaction, said by the builder and naming where it runs. Nothing when no opportunity waits on it.
     */
    @Transactional
    public void delivered(com.isc.edrak.review.BuildDeliveryService.Built built) {
        var o = store.forBuildRequest(built.publicId()).filter(x -> x.state() == OpportunityState.BUILD_REQUESTED)
                .orElse(null);
        if (o == null) {
            return;
        }
        var now = clock.instant();
        var note = "delivered as " + built.publicId() + ": " + built.where() + " (" + built.version() + ")";
        if (store.move(o.publicId(), List.of(OpportunityState.BUILD_REQUESTED), OpportunityState.BUILT, now,
                "built_by = ?, built_at = ?, built_note = ?", built.by(), java.sql.Timestamp.from(now), note)) {
            audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_BUILT, OBJECT, o.id(), o.publicId(), null,
                    Map.of("buildRequest", built.publicId(), "note", note, "by", String.valueOf(built.by())));
            moved(o, OpportunityState.BUILT);
        }
    }

    // ── what became of it ─────────────────────────────────────────────────

    /**
     * How many "what became of it" items one directed session is told (ADR-065).
     * The news is the area's by design (ADR-057), so it is chosen by area; but
     * it was unbounded, and an unbounded list in a directive's grounding is the
     * same catalogue SES-00000660 was handed. Newest first; whatever is not told
     * here stays untold, and is told in a later session in the area.
     */
    static final int TOLD_PER_SESSION = 3;

    @Override
    @Transactional
    public List<Map<String, Object>> tell(String domainCode, String sessionPublicId) {
        var out = new ArrayList<Map<String, Object>>();
        for (var o : store.pastCandidateIn(domainCode).reversed()) {
            if (out.size() >= TOLD_PER_SESSION) {
                break;
            }
            if (o.state() == OpportunityState.QUALIFIED || o.told().containsKey(o.state().name())) {
                continue;
            }
            var name = evidence.latest(o.experiencePublicId()).map(OpportunityEvidence.Version::name)
                    .orElse(o.experiencePublicId());
            var item = new LinkedHashMap<String, Object>();
            item.put("ref", o.publicId());
            item.put("standing", o.state().name());
            item.put("what", "What experts in " + domainCode + " told us about \"" + clip(name, 80) + "\" ("
                    + o.experiencePublicId() + ") became " + becameOf(o));
            item.put("kind", "WHAT_BECAME_OF_IT");
            out.add(item);
            var told = new LinkedHashMap<String, Object>(o.told());
            told.put(o.state().name(), sessionPublicId);
            store.told(o.publicId(), told);
        }
        return out;
    }

    private static String becameOf(OpportunityStore.Row o) {
        return switch (o.state()) {
            case OFFERED -> "an opportunity offered to Labeeb as a potential business";
            case TAKEN_UP -> "an opportunity a customer wants to run or use";
            case BUILD_REQUESTED -> "an experience being built as an app or mini-app (" + o.buildRequest() + ")";
            case BUILT -> "an app or mini-app, built (" + o.buildRequest() + ")";
            case DECLINED -> "an opportunity that was declined: " + clip(String.valueOf(o.declineReason()), 120);
            case WITHDRAWN -> "an opportunity that was withdrawn: " + clip(String.valueOf(o.withdrawReason()), 120);
            default -> "an opportunity (" + o.state() + ")";
        };
    }

    // ── reads ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<OpportunityStore.Row> list(String state, CallerIdentity caller) {
        requireRead(caller);
        if (blank(state)) {
            return store.all();
        }
        return store.inState(OpportunityState.valueOf(state.trim().toUpperCase()));
    }

    @Transactional(readOnly = true)
    public OpportunityStore.Row get(String publicId, CallerIdentity caller) {
        requireRead(caller);
        return store.find(publicId).orElseThrow(() -> new OpportunityNotFoundException(publicId));
    }

    /** Candidates waiting for a person, oldest first: what "What needs you" lists. */
    @Transactional(readOnly = true)
    public List<OpportunityStore.Row> waitingToBeQualified(CallerIdentity caller) {
        if (!caller.mayRead(Classification.INTERNAL) || !caller.mayReadProposals()) {
            return List.of();
        }
        return store.inState(OpportunityState.CANDIDATE).stream()
                .filter(o -> Boolean.TRUE.equals(o.rule().get("holds"))).toList();
    }

    /** An opportunity's versions, newest first: what was put to a person and what they decided. */
    @Transactional(readOnly = true)
    public List<OpportunityStore.Version> versionsOf(OpportunityStore.Row o) {
        return store.versions(o.id());
    }

    /** The standing of the experience an opportunity rests on, as the record holds it now. */
    @Transactional(readOnly = true)
    public String standingOf(OpportunityStore.Row o) {
        return evidence.latest(o.experiencePublicId()).map(OpportunityEvidence.Version::state).orElse("UNKNOWN");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> completenessOf(OpportunityStore.Row o) {
        return evidence.completeness(o.experiencePublicId());
    }

    private static void requireRead(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ) || !caller.mayRead(Classification.INTERNAL)) {
            throw new NotAuthorizedException("Reading opportunities takes the read scope and INTERNAL clearance: they "
                    + "carry the experts' words.");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
