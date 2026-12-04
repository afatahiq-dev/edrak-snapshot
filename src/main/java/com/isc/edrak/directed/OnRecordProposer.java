package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.component.ComponentRegister;
import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.objective.ObjectiveService;
import com.isc.edrak.pain.PainIntake;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.suggestion.SuggestionOutcome;
import com.isc.edrak.suggestion.agent.SuggestionAffirmations;
import com.isc.edrak.transaction.ProposeServiceCommand;
import com.isc.edrak.transaction.ProposeTransactionPatternCommand;
import com.isc.edrak.transaction.ServiceRegister;
import com.isc.edrak.transaction.TransactionEvidence;
import com.isc.edrak.transaction.TransactionPatternRegister;
import com.isc.edrak.transaction.TransactionShape;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * EdrakQi proposes on the record (BAIP-001 §12.2; ADR-056): the agent voiced
 * an OFFER_TO_RECORD, the expert agreed, and the offer becomes a proposal,
 * made by EdrakQi under the agent's identity and scopes, through the same
 * propose service the agent's own tools use, with {@code sourceQuotes} taken
 * from the expert's turns. So every proposal has a directive behind it, the
 * expert's agreement on the record, and quotes that resolve when the session is
 * sealed.
 *
 * <p>ADR-057 adds three shapes, all resting on the expert's own words:
 * <ul>
 *   <li>an <b>experience</b> the expert described ({@code kind: EXPERIENCE}):
 *       proposed through the agent's {@code propose_experience}; the map's
 *       experience gains its {@code EXP-} ref, and the suggestion pool asks
 *       Helix about it, off this path ({@link SessionSuggestionPool});</li>
 *   <li>a <b>challenge</b> in delivering it ({@code facet}): knowledge tagged
 *       {@code facet:<code>} and bound to the experience in focus
 *       ({@code experience:EXP-…}), ECD-001's tagged evidence;</li>
 *   <li>the expert's <b>answer to a PUT_SUGGESTION</b> ({@code inspiredBy}):
 *       knowledge citing the expert's words, with the suggestion referenced
 *       as {@code inspiredBy:ENR-…} and never cited as evidence (§12.3).</li>
 *   <li>the expert's agreement with a Helix <b>PAIN suggestion</b>
 *       ({@code kind: PAIN}, {@code inspiredBy: SUG-…}; owner, 18 October
 *       2026): a pain proposed in the expert's words through
 *       {@link PainIntake}, the rule {@code edrak.propose_pain} applies,
 *       which records the suggestion AFFIRMED by this person. Any other
 *       suggestion's agreement is knowledge as above, and records AFFIRMED
 *       too; the suggestion is never cited and never confirmed.</li>
 * </ul>
 *
 * <p>ADR-059 (D-2) adds the <b>component</b>: when an experience the expert
 * agreed to record lands in a component of the map that the expert's own
 * words evidence, EdrakQi proposes the component ({@code COMP-…}, found again
 * by domain and name when a session already proposed it) and the COMPOSES edge
 * to the experience, citing the expert's turns about the component and the
 * words they agreed to record. The map's component gains the ref. A component
 * that is only EdrakQi's reading, with none of the expert's words behind it,
 * is never proposed (§5.2).
 *
 * <p>ADR-069 and ADR-070 add the <b>service</b> ({@code kind: SERVICE}) and
 * the <b>transaction pattern</b> ({@code kind: TRANSACTION_PATTERN}), the
 * real value: proposed through {@link ServiceRegister} and
 * {@link TransactionPatternRegister} with the expert's quotes and turns as
 * their evidence, linked to the experience in focus ({@code EXP-}), its
 * component ({@code COMP-}) and, for a pattern, the service in focus
 * ({@code SVC-}) when the map holds them on the record. A link the register
 * does not know ({@code UNKNOWN_REFERENCE}) is dropped and the proposal made
 * without it; a wording already waiting for a person's decision
 * ({@code SERVICE_PENDING}, {@code TRANSACTION_PATTERN_PENDING}) is told to
 * the agent and nothing more is proposed: the person decides the one first.
 *
 * <p>Off the directive's path (§9.4): it runs on the issuer's actor system
 * after the agreeing turn has committed, and never holds the session's row
 * lock while it proposes, so no utterance waits for it. It reads the session
 * before proposing and again after: nothing is proposed once consent is
 * withdrawn, and a proposal that lands as consent is withdrawn is flagged
 * {@code WITHDRAWN_CONSENT} like every other (§12.4). Then the map records it
 * and a {@code proposal} event tells the agent.
 */
@Component
public class OnRecordProposer {

    private static final Logger log = LoggerFactory.getLogger(OnRecordProposer.class);

    public static final String INSPIRED_BY = "inspiredBy:";

    /**
     * What was offered and agreed.
     *
     * @param directive    the OFFER_TO_RECORD (or PUT_SUGGESTION) directive's id
     * @param agreedAt     the expert's turn that agreed
     * @param offer        the offer as the directive carried it: kind, title, statement, quotes; and for ADR-057
     *                     {@code facet}, {@code humanOutcome}, {@code businessOutcome}, {@code inspiredBy}
     * @param agent        the agent's identity, under which the proposal is made
     * @param at           the map's experience the offer is about, when EdrakQi offered it before close (ADR-060);
     *                     null for a composed offer, which lands where the agenda is
     */
    public record Offer(String sessionPublicId, String objectiveRef, int objectiveVersion, String directive,
                        String agreedAt, Map<String, Object> offer, CallerIdentity agent, At at) {

        public Offer(String sessionPublicId, String objectiveRef, int objectiveVersion, String directive,
                     String agreedAt, Map<String, Object> offer, CallerIdentity agent) {
            this(sessionPublicId, objectiveRef, objectiveVersion, directive, agreedAt, offer, agent, null);
        }
    }

    /** Where on the map an offer made before close points: the component's and the experience's indexes. */
    public record At(int component, int experience) {
    }

    private final DirectedSessionRepository repository;
    private final AgentSessionService sessions;
    private final ObjectiveService objectives;
    private final ObjectProvider<McpToolService> tools;
    private final DirectedRecords records;
    private final DirectedMetrics metrics;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ObjectProvider<SessionSuggestionPool> pool;
    private final ObjectProvider<ComponentRegister> components;
    private final AgentSessionRepository sessionRows;
    private final AgentSessionTurnRepository turnRows;
    private final ObjectProvider<ServiceRegister> services;
    private final ObjectProvider<TransactionPatternRegister> patterns;
    private final ObjectProvider<PainIntake> painIntake;
    private final ObjectProvider<SuggestionAffirmations> affirmations;

    public OnRecordProposer(DirectedSessionRepository repository, AgentSessionService sessions,
                            ObjectiveService objectives, ObjectProvider<McpToolService> tools, DirectedRecords records,
                            DirectedMetrics metrics, PlatformTransactionManager transactions, Clock clock,
                            ObjectProvider<SessionSuggestionPool> pool, ObjectProvider<ComponentRegister> components,
                            AgentSessionRepository sessionRows, AgentSessionTurnRepository turnRows,
                            ObjectProvider<ServiceRegister> services,
                            ObjectProvider<TransactionPatternRegister> patterns,
                            ObjectProvider<PainIntake> painIntake,
                            ObjectProvider<SuggestionAffirmations> affirmations) {
        this.painIntake = painIntake;
        this.affirmations = affirmations;
        this.services = services;
        this.patterns = patterns;
        this.components = components;
        this.sessionRows = sessionRows;
        this.turnRows = turnRows;
        this.repository = repository;
        this.sessions = sessions;
        this.objectives = objectives;
        this.tools = tools;
        this.records = records;
        this.metrics = metrics;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
        this.pool = pool;
    }

    public void propose(Offer o) {
        // Off a request, there is no correlation id; the proposal's is its directive's.
        var before = org.slf4j.MDC.get(com.isc.edrak.observability.CorrelationId.MDC_KEY);
        org.slf4j.MDC.put(com.isc.edrak.observability.CorrelationId.MDC_KEY, o.directive());
        try {
            proposeNow(o);
        } finally {
            if (before == null) {
                org.slf4j.MDC.remove(com.isc.edrak.observability.CorrelationId.MDC_KEY);
            } else {
                org.slf4j.MDC.put(com.isc.edrak.observability.CorrelationId.MDC_KEY, before);
            }
        }
    }

    /**
     * What the session looked like before proposing: still consenting, the component the agenda is on (and a
     * copy of it as the map held it), and the experience in focus. {@code experience} is the map's experience an
     * offer made before close names, or -1 for the agenda's.
     */
    private record Before(int component, int experience, String experienceInFocus,
                          Map<String, Object> componentOnTheMap, String serviceInFocus) {

        /** The component's canonical ref, when the map holds one. */
        String componentRef() {
            return componentOnTheMap != null && componentOnTheMap.get("ref") instanceof String r && r.startsWith("COMP-")
                    ? r : null;
        }
    }

    /** The component put on the record beside an experience: what the register did, or null when nothing was. */
    private record ComponentOnRecord(ComponentRegister.Proposed proposed, List<String> turns) {
    }

    @SuppressWarnings("unchecked")
    private void proposeNow(Offer o) {
        var before = tx.execute(status -> repository.findBySessionPublicId(o.sessionPublicId())
                .filter(d -> d.getConsent() == ConsentState.GIVEN && !d.getState().ended())
                .map(d -> before(d, o.at())).orElse(null));
        if (before == null) {
            metrics.proposal("SKIPPED");
            log.info("{}: consent is no longer given; {} is not proposed.", o.sessionPublicId(), o.directive());
            return;
        }
        var offer = o.offer();
        var kind = String.valueOf(offer.getOrDefault("kind", "KNOWLEDGE"));
        var quotes = new ArrayList<String>();
        var turns = new ArrayList<String>();
        for (var q : (List<Map<String, Object>>) offer.getOrDefault("quotes", List.of())) {
            quotes.add(String.valueOf(q.get("text")));
            turns.add(o.sessionPublicId() + "#" + q.get("turnRef"));
        }
        var inspiredBy = offer.get("inspiredBy") instanceof String s && !s.isBlank() ? s : null;
        var facet = offer.get("facet") instanceof String f && !f.isBlank() ? f : null;
        McpToolService.ProposeResult result;
        String domain;
        Classification ceiling;
        try {
            var objective = objectives.get(o.objectiveRef(), o.objectiveVersion(), o.agent());
            domain = objective.getDomainCode();
            ceiling = objective.getClassificationCeiling();
            if (kind.equals("EXPERIENCE")) {
                var code = "dir-" + o.directive().replaceAll("[^0-9-]", "").replaceAll("^-+", "").toLowerCase();
                var command = new ProposeExperienceCommand(code, String.valueOf(offer.get("title")),
                        String.valueOf(offer.get("statement")), null, List.of(), List.of(),
                        String.valueOf(offer.get("humanOutcome")), String.valueOf(offer.get("businessOutcome")),
                        List.of(), null, List.of(), List.of(), List.of(), List.of(objective.getDomainCode()),
                        objective.getClassificationCeiling(), null, null, null);
                result = tools.getObject().proposeExperience(o.directive() + ":offer", command, List.of(), quotes,
                        o.agent());
            } else if (kind.equals("SERVICE") || kind.equals("TRANSACTION_PATTERN")) {
                result = proposeTransactional(o, before, kind, offer, domain, ceiling, quotes, turns);
            } else if (kind.equals("PAIN")) {
                // propose_pain's own rule: the expert's words, matched against the list, AFFIRMED on the suggestion.
                var language = offer.get("language") instanceof String l && !l.isBlank() ? l : "und";
                var intake = painIntake.getObject().bring(new PainIntake.BroughtPain(o.sessionPublicId(),
                        String.valueOf(offer.get("statement")), language, domain, List.of(), null, null, null,
                        List.of(), ceiling, inspiredBy), o.agent(), false);
                result = new McpToolService.ProposeResult(intake.pain(), intake.version(), intake.state(), false,
                        o.directive());
            } else {
                var concepts = new ArrayList<String>();
                if (facet != null) {
                    concepts.add(ExperienceFacets.tag(facet));
                }
                if ((facet != null || inspiredBy != null) && before.experienceInFocus() != null) {
                    concepts.add(ExperienceFacets.EXPERIENCE_TAG_PREFIX + before.experienceInFocus());
                }
                if (inspiredBy != null) {
                    concepts.add(INSPIRED_BY + inspiredBy);
                }
                var helix = inspiredBy != null && inspiredBy.startsWith("SUG-")
                        ? affirmations.getObject().requireCitable(inspiredBy, quotes, o.agent()) : null;
                result = tools.getObject().proposeKnowledge(o.directive() + ":offer", String.valueOf(offer.get("title")),
                        String.valueOf(offer.get("statement")), List.of(objective.getDomainCode()), concepts,
                        objective.getClassificationCeiling(), List.of(), quotes, o.agent());
                if (helix != null && !result.replayed()) {
                    var proposed = result.canonicalPublicId();
                    tx.executeWithoutResult(status -> affirmations.getObject().affirm(helix,
                            sessionRows.findByPublicId(o.sessionPublicId()).orElseThrow(), quotes.getFirst(),
                            o.agreedAt(), proposed, o.agent()));
                }
            }
        } catch (RuntimeException refused) {
            if (refused instanceof RefusedException r && (r.code().equals("SERVICE_PENDING")
                    || r.code().equals("TRANSACTION_PATTERN_PENDING"))) {
                // One pending wording per object: the person decides the one that waits before another is proposed.
                metrics.proposal("PENDING");
                log.info("{}: {} found a wording already waiting for a decision: {}", o.sessionPublicId(),
                        o.directive(), r.getMessage());
                tx.executeWithoutResult(status -> sessions.speak(o.sessionPublicId(), SessionEventType.ERROR, Map.of(
                        "code", "PROPOSAL_ALREADY_PENDING", "reason", "The expert agreed to record what "
                                + o.directive() + " offered; " + DirectiveSchema.clip(r.getMessage(), 300),
                        "remedy", "Nothing to do now: the expert's words stay on the transcript, and a person "
                                + "decides the pending wording first.",
                        "turnRef", o.agreedAt()), null, List.of()));
                return;
            }
            metrics.proposal("FAILED");
            log.warn("{}: {} could not be proposed: {}", o.sessionPublicId(), o.directive(), refused.getMessage());
            tx.executeWithoutResult(status -> sessions.speak(o.sessionPublicId(), SessionEventType.ERROR, Map.of(
                    "code", "PROPOSAL_NOT_MADE", "reason", "The expert agreed to record what " + o.directive()
                            + " offered, and it could not be proposed: " + DirectiveSchema.clip(refused.getMessage(), 300),
                    "remedy", "Nothing to do now; a validator can see the agreement on the record.",
                    "turnRef", o.agreedAt()), null, List.of()));
            return;
        }
        var objectType = switch (kind) {
            case "EXPERIENCE", "SERVICE", "TRANSACTION_PATTERN", "PAIN" -> kind;
            default -> "KNOWLEDGE";
        };
        // The consent flag names what the quotes are cited on: the registers cite a service's or a pattern's version.
        var flagType = switch (kind) {
            case "SERVICE" -> ServiceRegister.OBJECT_VERSION;
            case "TRANSACTION_PATTERN" -> TransactionPatternRegister.OBJECT_VERSION;
            default -> objectType;
        };
        var component = kind.equals("EXPERIENCE") && before.component() >= 0
                ? proposeComponent(o, before, domain, ceiling, result.canonicalPublicId(), quotes, turns) : null;
        var recorded = tx.execute(status -> {
            var d = repository.lock(o.sessionPublicId()).orElseThrow();
            if (d.getConsent() != ConsentState.GIVEN) {
                // Withdrawn while it was being proposed: the same lifecycle note every other proposal gets (§12.4).
                var why = "withdrawn: consent, while EdrakQi was proposing what the expert had agreed to record; "
                        + "a lifecycle note, not a deletion.";
                records.flag(d.getId(), flagType, result.canonicalPublicId(), result.version(), "WITHDRAWN_CONSENT",
                        why, clock.instant());
                if (component != null && component.proposed().created()) {
                    records.flag(d.getId(), ComponentRegister.OBJECT_COMPONENT_VERSION, component.proposed().ref(),
                            component.proposed().version(), "WITHDRAWN_CONSENT", why, clock.instant());
                } else if (component != null && component.proposed().compositionCreated()) {
                    records.flag(d.getId(), ComponentRegister.OBJECT_COMPONENT_COMPOSITION, component.proposed().ref(),
                            null, "WITHDRAWN_CONSENT", why, clock.instant());
                }
                metrics.proposal("WITHDRAWN");
                return false;
            }
            var map = new DecompositionMap(JsonPatch.copy(d.getDecompositionMap()));
            if (kind.equals("EXPERIENCE") && before.component() >= 0 && before.component() < map.components().size()) {
                map.experienceRecordedAt(before.component(), before.experience(), result.canonicalPublicId(),
                        result.version() == null ? 1L : result.version(), String.valueOf(offer.get("title")),
                        o.sessionPublicId() + "#" + o.agreedAt());
                if (component != null) {
                    recordComponent(o, d, map, before.component(), component);
                }
            }
            if ((kind.equals("SERVICE") || kind.equals("TRANSACTION_PATTERN")) && before.component() >= 0
                    && before.component() < map.components().size()) {
                var agreed = o.sessionPublicId() + "#" + o.agreedAt();
                var experience = before.experience() >= 0 ? before.experience() : map.lastExperience(before.component());
                if (experience < 0) {
                    experience = map.experienceFor(before.component(), agreed);
                }
                var version = result.version() == null ? 1L : result.version();
                if (kind.equals("SERVICE")) {
                    map.serviceRecorded(before.component(), experience, result.canonicalPublicId(), version,
                            String.valueOf(offer.get("title")), agreed);
                } else {
                    map.transactionRecorded(before.component(), experience, result.canonicalPublicId(), version,
                            String.valueOf(offer.get("title")), agreed);
                }
            }
            var entry = new LinkedHashMap<String, Object>();
            entry.put("ref", result.canonicalPublicId());
            entry.put("kind", objectType);
            entry.put("version", result.version());
            entry.put("standing", "PROPOSED");
            entry.put("title", offer.get("title"));
            entry.put("directive", o.directive());
            entry.put("evidence", turns);
            if (facet != null) {
                entry.put("facet", facet);
            }
            if (inspiredBy != null) {
                entry.put("inspiredBy", inspiredBy);
            }
            map.recorded(entry);
            d.map(JsonPatch.copy(map.map()));
            sessions.speak(o.sessionPublicId(), SessionEventType.MAP, Map.of("version", d.getMapVersion(),
                    "patch", map.operations(), "evidence", o.agreedAt()), null, List.of());
            var payload = new LinkedHashMap<String, Object>();
            payload.put("action", "PROPOSED_ON_THE_RECORD");
            payload.put("ref", result.canonicalPublicId());
            payload.put("publicId", result.canonicalPublicId());
            payload.put("kind", objectType);
            payload.put("version", result.version());
            payload.put("state", result.state());
            payload.put("quotes", offer.get("quotes"));
            payload.put("directive", o.directive());
            payload.put("agreedAt", o.agreedAt());
            if (facet != null) {
                payload.put("facet", facet);
            }
            if (inspiredBy != null) {
                payload.put("inspiredBy", inspiredBy);
                payload.put("note", "the expert's answer to an outside suggestion: the expert's words are the "
                        + "evidence; " + inspiredBy + " is referenced, never cited");
            }
            payload.put("proposedBy", "EdrakQi, under " + o.agent().subject());
            payload.put("decidedBy", "a person with authority over " + d.getObjectiveRef() + "'s area");
            sessions.pushGovernanceAction(o.sessionPublicId(), payload, "PROPOSED", List.of(result.canonicalPublicId()));
            metrics.proposal("PROPOSED");
            if (component != null && (component.proposed().created() || component.proposed().compositionCreated())) {
                pushComponent(o, d, component, result.canonicalPublicId());
            }
            return true;
        });
        // The map gained an experience: Helix is asked about it, off this path and through its own rules (§13).
        if (Boolean.TRUE.equals(recorded) && kind.equals("EXPERIENCE")) {
            var p = pool.getIfAvailable();
            if (p != null) {
                p.experienceNamed(o.sessionPublicId(), result.canonicalPublicId(),
                        result.version() == null ? 1L : result.version());
            }
        }
    }

    /**
     * The expert did not take up a Helix suggestion put to them: DECLINED (not agreed) or NOT_HEARD (unclear),
     * on the register, once per person. Off the directive's path, after the turn committed; failing to record it
     * never touches the session.
     */
    public void settled(String sessionPublicId, String suggestionRef, SuggestionOutcome outcome, String turnRef,
                        String said, CallerIdentity agent) {
        var a = affirmations.getIfAvailable();
        if (a == null || !a.available()) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> sessionRows.findByPublicId(sessionPublicId).ifPresent(session ->
                    a.settle(suggestionRef, outcome, session, turnRef, said, agent)));
        } catch (RuntimeException failed) {
            log.warn("{}: {} on {} was not recorded: {}", sessionPublicId, outcome, suggestionRef, failed.getMessage());
        }
    }

    /**
     * ADR-070: a service or a transaction pattern the expert agreed to record, proposed through its register under
     * the agent's identity (origin AGENT, followed from the caller), with the expert's quotes and turns as its
     * evidence and the map's records in focus as its links. A link the register does not know is dropped and the
     * proposal made again without the links, so the expert's agreement is not lost to a stale map.
     */
    @SuppressWarnings("unchecked")
    private McpToolService.ProposeResult proposeTransactional(Offer o, Before before, String kind,
                                                              Map<String, Object> offer, String domain,
                                                              Classification ceiling, List<String> quotes,
                                                              List<String> turns) {
        var evidence = new TransactionEvidence(quotes, turns);
        var experiences = before.experienceInFocus() == null ? List.<String>of() : List.of(before.experienceInFocus());
        try {
            return proposeTransactional(o, kind, offer, domain, ceiling, evidence, experiences,
                    before.componentRef(), before.serviceInFocus());
        } catch (RefusedException refused) {
            if (!refused.code().equals("UNKNOWN_REFERENCE")) {
                throw refused;
            }
            log.info("{}: {} named a record the register does not know ({}); proposed without the links.",
                    o.sessionPublicId(), o.directive(), refused.getMessage());
            return proposeTransactional(o, kind, offer, domain, ceiling, evidence, List.of(), null, null);
        }
    }

    @SuppressWarnings("unchecked")
    private McpToolService.ProposeResult proposeTransactional(Offer o, String kind, Map<String, Object> offer,
                                                              String domain, Classification ceiling,
                                                              TransactionEvidence evidence, List<String> experiences,
                                                              String componentRef, String serviceRef) {
        var title = String.valueOf(offer.get("title"));
        var statement = String.valueOf(offer.get("statement"));
        if (kind.equals("SERVICE")) {
            var p = services.getObject().propose(new ProposeServiceCommand(title, statement, domain, componentRef,
                    experiences, List.of(), ceiling, null, o.sessionPublicId(), null, evidence), o.agent());
            return new McpToolService.ProposeResult(p.ref(), p.version(), p.state(), !p.newVersion(), o.directive());
        }
        var parties = parts(offer, "parties").stream()
                .map(m -> new TransactionShape.Party(m.get("role"), m.get("description"))).toList();
        var exchanges = parts(offer, "exchanges").stream()
                .map(m -> new TransactionShape.Exchange(m.get("from"), m.get("to"), m.get("what"), m.get("when")))
                .toList();
        var steps = parts(offer, "steps").stream()
                .map(m -> new TransactionShape.Step(null, m.get("actor"), m.get("action"),
                        m.get("kind") == null ? null : TransactionShape.StepKind.valueOf(m.get("kind")))).toList();
        var risks = parts(offer, "riskCarriers").stream()
                .map(m -> new TransactionShape.RiskCarrier(m.get("risk"), m.get("carriedBy"))).toList();
        var p = patterns.getObject().propose(new ProposeTransactionPatternCommand(title, statement, List.of(domain),
                parties, exchanges, steps, text(offer.get("moneyFlow")), text(offer.get("settlement")),
                texts(offer.get("trustRules")), texts(offer.get("disputeRules")), risks, List.of(), experiences,
                serviceRef == null ? List.of() : List.of(serviceRef), ceiling, null, o.sessionPublicId(), null,
                evidence), o.agent());
        return new McpToolService.ProposeResult(p.ref(), p.version(), p.state(), !p.newVersion(), o.directive());
    }

    /** One part of a transaction offer as the schema checked it: a list of objects with text fields. */
    private static List<Map<String, String>> parts(Map<String, Object> offer, String part) {
        if (!(offer.get(part) instanceof List<?> items)) {
            return List.of();
        }
        var out = new ArrayList<Map<String, String>>();
        for (var item : items) {
            if (item instanceof Map<?, ?> m) {
                var entry = new LinkedHashMap<String, String>();
                m.forEach((k, v) -> entry.put(String.valueOf(k), v == null ? null : String.valueOf(v)));
                out.add(entry);
            }
        }
        return out;
    }

    private static String text(Object value) {
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private static List<String> texts(Object value) {
        return value instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }

    /**
     * The component the agenda is on, and the experience ref the map holds for it (or the last on the map). An
     * offer EdrakQi made before close names its component and experience instead (ADR-060): by then the agenda
     * may stand on another component, and the experience recorded must be the one the expert agreed to.
     */
    @SuppressWarnings("unchecked")
    private static Before before(DirectedSession d, At at) {
        var map = new DecompositionMap(d.getDecompositionMap());
        if (at != null && at.component() >= 0 && at.component() < map.components().size()) {
            var c = map.components().get(at.component());
            var refs = map.experienceRefs();
            return new Before(at.component(), at.experience(), refs.isEmpty() ? null : refs.get(refs.size() - 1),
                    JsonPatch.copy(c), map.serviceRefInFocus(at.component(), at.experience()));
        }
        var index = d.getAgenda().get("component") instanceof Number n ? n.intValue() : 0;
        String inFocus = null;
        if (index >= 0 && index < map.components().size()
                && map.components().get(index).get("experiences") instanceof List<?> l) {
            for (var e : l) {
                if (e instanceof Map<?, ?> m && m.get("ref") instanceof String r && r.startsWith("EXP-")) {
                    inFocus = r;
                }
            }
        }
        if (inFocus == null && !map.experienceRefs().isEmpty()) {
            var all = map.experienceRefs();
            inFocus = all.get(all.size() - 1);
        }
        if (index >= map.components().size()) {
            index = map.components().isEmpty() ? -1 : map.components().size() - 1;
        }
        return new Before(index, -1, inFocus, index >= 0 ? JsonPatch.copy(map.components().get(index)) : null,
                index >= 0 ? map.serviceRefInFocus(index, map.lastExperience(index)) : null);
    }

    /**
     * The map's component gains its {@code COMP-} ref and standing; a component proposed now is listed with what
     * else EdrakQi proposed on the record, with the expert's turns it rests on.
     */
    private static void recordComponent(Offer o, DirectedSession d, DecompositionMap map, int index,
                                        ComponentOnRecord component) {
        var p = component.proposed();
        map.componentRecorded(index, p.ref(), p.version(), p.standing());
        if (p.created()) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("ref", p.ref());
            entry.put("kind", "COMPONENT");
            entry.put("version", p.version());
            entry.put("standing", p.standing());
            entry.put("title", map.components().get(index).get("name"));
            entry.put("directive", o.directive());
            entry.put("evidence", component.turns());
            map.recorded(entry);
        }
    }

    /** The agent hears what was put on the record about the component, as it hears every proposal (§12.2). */
    private void pushComponent(Offer o, DirectedSession d, ComponentOnRecord component, String experienceRef) {
        var p = component.proposed();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("action", "PROPOSED_ON_THE_RECORD");
        payload.put("ref", p.ref());
        payload.put("publicId", p.ref());
        payload.put("kind", "COMPONENT");
        payload.put("version", p.version());
        payload.put("state", p.standing());
        payload.put("created", p.created());
        payload.put("composes", experienceRef);
        payload.put("composition", p.composition());
        payload.put("evidence", component.turns());
        payload.put("directive", o.directive());
        payload.put("agreedAt", o.agreedAt());
        payload.put("proposedBy", "EdrakQi, under " + o.agent().subject());
        payload.put("decidedBy", "a person with authority over " + d.getObjectiveRef() + "'s area");
        sessions.pushGovernanceAction(o.sessionPublicId(), payload, "PROPOSED", List.of(p.ref()));
    }

    /**
     * D-2 (ADR-059): the component the agreed experience lands in is put on the record, with the COMPOSES edge
     * to it, when the expert's own words in this session evidence the component. Never for EdrakQi's reading
     * alone (§5.2), never without the quotes that make it the expert's. A refusal is logged and leaves the
     * experience's proposal as it is: the component is asked about again the next time something is recorded
     * in it.
     */
    @SuppressWarnings("unchecked")
    private ComponentOnRecord proposeComponent(Offer o, Before before, String domain, Classification ceiling,
                                               String experienceRef, List<String> experienceQuotes,
                                               List<String> experienceTurns) {
        var c = before.componentOnTheMap();
        var register = components.getIfAvailable();
        if (c == null || register == null || !(c.get("name") instanceof String name) || name.isBlank()) {
            return null;
        }
        var prefix = o.sessionPublicId() + "#";
        var turns = ((List<Object>) (c.get("evidence") instanceof List<?> l ? l : List.of())).stream()
                .map(String::valueOf).filter(e -> e.startsWith(prefix)).distinct().toList();
        if (turns.isEmpty()) {
            // Not evidenced by this expert, in this session: nothing of theirs to cite for it.
            return null;
        }
        var spoken = sessionRows.findByPublicId(o.sessionPublicId())
                .map(s -> turnRows.findBySessionIdOrderBySequenceAsc(s.getId())).orElse(List.of());
        var quotes = new ArrayList<String>();
        for (var turn : turns) {
            var ref = turn.substring(prefix.length());
            spoken.stream().filter(AgentSessionTurn::isStatement).filter(t -> ref.equals(t.getTurnRef()))
                    .map(AgentSessionTurn::getText).filter(text -> text != null && !text.isBlank())
                    .findFirst().ifPresent(quotes::add);
        }
        if (quotes.isEmpty()) {
            return null;
        }
        var people = c.get("people") instanceof List<?> p ? p.stream().map(String::valueOf).toList() : List.<String>of();
        try {
            var proposed = register.proposeFromSession(new ComponentRegister.SessionProposal(domain, name,
                    c.get("boundary") instanceof String b ? b : null, c.get("owner") instanceof String w ? w : null,
                    people, ceiling, o.sessionPublicId(), c.get("ref") instanceof String r ? r : null, quotes, turns,
                    experienceRef, experienceQuotes, experienceTurns), o.agent());
            return new ComponentOnRecord(proposed, turns);
        } catch (RuntimeException refused) {
            metrics.proposal("FAILED");
            log.warn("{}: the component '{}' could not be put on the record beside {}: {}", o.sessionPublicId(),
                    name, experienceRef, refused.getMessage());
            return null;
        }
    }
}
