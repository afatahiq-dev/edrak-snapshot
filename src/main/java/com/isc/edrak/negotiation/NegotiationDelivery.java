package com.isc.edrak.negotiation;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How a negotiation reaches the agents it is put to (fix 4, ADR-074): as
 * INTERVENTION events of three kinds on their sessions' logs.
 *
 * <table>
 *   <tr><td>{@code OFFER}</td><td>each round, to every party; asks for an acknowledgement, which is the party's
 *       receipt, recorded on the notice (ADR-066 {@code AcknowledgementPolicy})</td></tr>
 *   <tr><td>{@code COUNTER_OFFER}</td><td>a party's counter, relayed to the other parties; delivered once</td></tr>
 *   <tr><td>{@code AGREEMENT}</td><td>every party present agreed one round, and what EdrakQi proposed from it;
 *       delivered once, saying who did not take part</td></tr>
 *   <tr><td>{@code DECISION_REQUEST}</td><td>once per party and negotiation, while it is open: the decision
 *       explain-preserve-trust demands and nobody has recorded, and the facets the draft lacks that are decided
 *       rather than observed — asked of the domain party (data-consent, boundaries, compliance, and the decision
 *       itself) and, where it is theirs, of the customer party (data-consent, feedback); delivered once</td></tr>
 * </table>
 *
 * <p><strong>The decision the critic requires</strong> (19 October 2026, the
 * line rehearsal's gap 7). The critic's explain-preserve-trust rule fails an
 * experience no confirmed decision explains, and no player was ever asked to
 * record one: data-consent, feedback, boundaries and compliance had no path but
 * the owner's own knowledge. EdrakQi now asks the parties to record what their
 * people decided — Nawaar with the experts, with {@code edrak.record_decision}
 * citing their words — and a person confirms it or not. Asking decides nothing.
 *
 * <p><strong>And what the vision needs</strong> (vision statements §6, 19
 * October 2026). The same DECISION_REQUEST names, to both parties, each
 * confirmed vision statement that applies to the negotiation's area and that
 * nothing confirmed bound to its experience addresses ({@link
 * com.isc.edrak.acquisition.VisionAsks}, the gate's own query): the statement's
 * test as the question and the exact concept codes to propose the answer with.
 * Carried in the existing request rather than a new notice: it is the same
 * move (EdrakQi asks a party for what only its people can settle, a person
 * confirms), once per party and negotiation, and the agreed draft would
 * otherwise stall at the gate's check C-3 with nobody ever asked.
 *
 * <p><strong>Which session.</strong> For Labeeb (CUSTOMER), the sessions the
 * pain was brought or observed in, when one of them is open; for Nawaar
 * (DOMAIN), a session whose domain scope holds the pain's area. Otherwise the
 * agent's most recently active open session. A live session hears now; a
 * suspended one finds it on its log when it resumes. An agent with no open
 * session at all is owed it, and hears on the next session it opens or
 * resumes ({@link NegotiationListeners}) — even Nawaar, while it is not
 * connected: the negotiation is the memory, not the cursor.
 *
 * <p><strong>Once.</strong> A notice is delivered once per party, kind and
 * round (the {@code negotiation_notice} key), whichever of its sessions it
 * lands in, and {@link InterventionService} refuses a repeat into one session.
 * Nothing here listens to the events it raises, so a negotiation cannot feed
 * itself (ADR-066): an agent's counter makes one relay and one new offer per
 * party, and the round limit bounds how many counters there can be.
 */
@Component
public class NegotiationDelivery {

    private static final Logger log = LoggerFactory.getLogger(NegotiationDelivery.class);

    public static final String OFFER = "OFFER";
    public static final String COUNTER_OFFER = "COUNTER_OFFER";
    public static final String AGREEMENT = "AGREEMENT";
    public static final String DECISION_REQUEST = "DECISION_REQUEST";
    /** The critic's rule that wants a confirmed decision behind the experience (ExplainTrustCheck). */
    static final String EXPLAIN_PRESERVE_TRUST = "explain-preserve-trust";
    /** The facets that are a domain's decision rather than an observation, asked of the domain party. */
    static final List<String> DOMAIN_DECIDES = List.of("data-consent", "boundaries", "compliance");
    /** The facets the people who met the pain have a say in, asked of the customer party. */
    static final List<String> CUSTOMER_DECIDES = List.of("data-consent", "feedback");
    static final String TOOL_RECORD_DECISION = "edrak.record_decision";
    static final String TOOL_PROPOSE_KNOWLEDGE = "edrak.propose_knowledge";
    /** Said in every notice, in these words. */
    public static final String STANDING = "a draft EdrakQi composed and negotiates; agreeing proposes, and a person "
            + "with authority confirms or not (ADR-004)";
    static final String RULE = "fix 4, ADR-074: EdrakQi composes candidate experiences and negotiates them with "
            + "Labeeb and Nawaar";

    /** One notice a party is owed. {@code about} is whose counter, for a relay. */
    record Owed(String kind, int round, String about, NegotiationStore.Party to) {
    }

    /**
     * What EdrakQi asks one party to record: the decision itself (the domain party only), the decided facets the
     * draft lacks, and the vision statements nothing confirmed addresses (both parties). Empty when there is
     * nothing to ask that party.
     */
    record DecisionAsk(boolean decision, List<String> facets, List<com.isc.edrak.acquisition.VisionAsks.Ask> vision) {

        DecisionAsk {
            vision = vision == null ? List.of() : List.copyOf(vision);
        }

        DecisionAsk(boolean decision, List<String> facets) {
            this(decision, facets, List.of());
        }

        boolean empty() {
            return !decision && facets.isEmpty() && vision.isEmpty();
        }
    }

    private final NegotiationStore store;
    private final AgentSessionService sessions;
    private final InterventionService interventions;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.VisionAsks> visionAsks;
    private final Clock clock;

    public NegotiationDelivery(NegotiationStore store, AgentSessionService sessions, InterventionService interventions,
                               JdbcTemplate jdbc, PlatformTransactionManager transactions,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.VisionAsks>
                                       visionAsks, Clock clock) {
        this.store = store;
        this.sessions = sessions;
        this.interventions = interventions;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.visionAsks = visionAsks;
        this.clock = clock;
    }

    /** Everything a negotiation owes its parties, to whichever of their sessions can hear it. */
    public int deliver(String negotiationRef) {
        var row = store.find(negotiationRef).orElse(null);
        if (row == null) {
            return 0;
        }
        var delivered = 0;
        for (var owed : owed(row)) {
            if (deliver(row, owed, null)) {
                delivered++;
            }
        }
        return delivered;
    }

    /** A session of an agent opened or resumed: what any negotiation owes that agent lands in it. */
    public int deliverTo(AgentSession session) {
        if (session.getAgentId() == null || !session.getState().isOpen()) {
            return 0;
        }
        var delivered = 0;
        for (var row : store.openWithParty(session.getAgentId())) {
            for (var owed : owed(row)) {
                if (owed.to().agentId().equalsIgnoreCase(session.getAgentId()) && deliver(row, owed, session)) {
                    delivered++;
                }
            }
        }
        return delivered;
    }

    /** What the negotiation's state owes each party now. */
    List<Owed> owed(NegotiationStore.Row row) {
        var out = new ArrayList<Owed>();
        if (row.state().open()) {
            for (var party : row.parties()) {
                out.add(new Owed(OFFER, row.currentRound(), "", party));
                // Keyed on round 1: asked once per negotiation, whatever round it is delivered in.
                out.add(new Owed(DECISION_REQUEST, 1, "", party));
            }
            // The counter that made this round, relayed to the parties that did not make it.
            for (var move : store.moves(row.id())) {
                if ("COUNTER".equals(move.kind()) && move.round() == row.currentRound() - 1) {
                    for (var party : row.parties()) {
                        if (!party.agentId().equalsIgnoreCase(move.agentId())) {
                            out.add(new Owed(COUNTER_OFFER, move.round(), move.agentId().toLowerCase(java.util.Locale.ROOT),
                                    party));
                        }
                    }
                }
            }
        } else if (row.state() == NegotiationState.AGREED && row.agreedRound() != null) {
            for (var party : row.parties()) {
                out.add(new Owed(AGREEMENT, row.agreedRound(), "", party));
            }
        }
        return out;
    }

    private boolean deliver(NegotiationStore.Row row, Owed owed, AgentSession arrived) {
        if (store.noticed(row.id(), owed.round(), owed.kind(), owed.about(), owed.to().agentId())) {
            return false;
        }
        var session = arrived != null ? arrived : sessionFor(row, owed.to());
        if (session == null) {
            return false;
        }
        var ask = DECISION_REQUEST.equals(owed.kind()) ? decisionAsk(row, owed.to(), session) : null;
        if (ask != null && ask.empty()) {
            // Nothing to ask this party now; asked if the draft or the record later leaves something open.
            return false;
        }
        try {
            return Boolean.TRUE.equals(tx.execute(status -> {
                if (!store.claimNotice(row.id(), owed.round(), owed.kind(), owed.about(), owed.to().agentId(),
                        session.getPublicId(), clock.instant())) {
                    return false;
                }
                var raised = interventions.raise(session.getPublicId(), ask != null ? decisionRequest(row, owed, ask)
                        : request(row, owed));
                store.noticeRaised(row.id(), owed.round(), owed.kind(), owed.about(), owed.to().agentId(),
                        raised == null ? null : raised.interventionId());
                return true;
            }));
        } catch (RuntimeException failure) {
            // The negotiation stands either way; the notice stays owed and is tried on the agent's next arrival.
            log.warn("{}: the {} of round {} did not reach {}: {}", row.publicId(), owed.kind(), owed.round(),
                    session.getPublicId(), failure.getMessage());
            return false;
        }
    }

    /** The open session the party hears in, or null when it has none: the notice then waits for its arrival. */
    AgentSession sessionFor(NegotiationStore.Row row, NegotiationStore.Party party) {
        var open = sessions.openSessions().stream()
                .filter(s -> s.getAgentId() != null && s.getAgentId().equalsIgnoreCase(party.agentId())).toList();
        if (open.isEmpty()) {
            return null;
        }
        Set<String> preferred = NegotiationService.CUSTOMER.equals(party.role())
                ? sessionsThatBrought(row.painRef())
                : new HashSet<>(open.stream().filter(s -> s.getDomainScope() != null
                && s.getDomainScope().contains(row.domainCode())).map(AgentSession::getPublicId).toList());
        // openSessions() is newest activity first.
        return open.stream().filter(s -> s.getState().isLive() && preferred.contains(s.getPublicId())).findFirst()
                .or(() -> open.stream().filter(s -> s.getState().isLive()).findFirst())
                .or(() -> open.stream().filter(s -> preferred.contains(s.getPublicId())).findFirst())
                .orElse(open.getFirst());
    }

    /** The sessions a pain was brought from or observed in (V097's observations, and the version's origin). */
    private Set<String> sessionsThatBrought(String painRef) {
        var out = new HashSet<>(jdbc.queryForList("SELECT DISTINCT session_public_id FROM pain_observation "
                + "WHERE pain_public_id = ?", String.class, painRef));
        out.addAll(jdbc.queryForList("SELECT DISTINCT v.origin_ref FROM pain_version v JOIN pain p ON p.id = v.pain_id "
                + "WHERE p.public_id = ? AND v.origin = 'AGENT_CONVERSATION' AND v.origin_ref IS NOT NULL",
                String.class, painRef));
        return out;
    }

    // ── the decision the critic requires ──────────────────────────────────

    /**
     * What to ask this party now: the decision when the experience has none on the record, proposed or confirmed
     * (a new experience has none by definition) — the domain party's to bring, with the experts — the decided
     * facets the current round still lacks that are this party's people's to say, and, of either party, the vision
     * statements that apply to the area and that nothing confirmed addresses, as the session may hear them.
     */
    DecisionAsk decisionAsk(NegotiationStore.Row row, NegotiationStore.Party party, AgentSession session) {
        var draft = store.round(row.id(), row.currentRound()).draft();
        var domain = NegotiationService.DOMAIN.equals(party.role());
        var theirs = domain ? DOMAIN_DECIDES : CUSTOMER_DECIDES;
        var facets = theirs.stream().filter(draft.missingFacets()::contains).toList();
        var clearance = session == null ? null : session.getClearance();
        return new DecisionAsk(domain && !decisionOnRecord(row), facets, visionAsks(row).stream()
                .map(a -> a.heardAt(clearance)).toList());
    }

    /** The vision statements the negotiation's experience must still address; none when they cannot be read. */
    private List<com.isc.edrak.acquisition.VisionAsks.Ask> visionAsks(NegotiationStore.Row row) {
        var asks = visionAsks.getIfAvailable();
        if (asks == null) {
            return List.of();
        }
        try {
            return asks.unaddressed(row.experienceRef(), null, List.of(row.domainCode()));
        } catch (RuntimeException unread) {
            log.warn("{}: the vision statements its experience must address were not read: {}", row.publicId(),
                    unread.getMessage());
            return List.of();
        }
    }

    /** Whether a decision about the negotiation's experience stands on the record, proposed or confirmed. */
    boolean decisionOnRecord(NegotiationStore.Row row) {
        if (row.experienceRef() == null) {
            return false;
        }
        var n = jdbc.queryForObject("SELECT count(*) FROM decision_record d JOIN experience e ON e.id = d.experience_id "
                + "WHERE e.public_id = ? AND d.state IN ('PROPOSED', 'CONFIRMED')", Long.class, row.experienceRef());
        return n != null && n > 0;
    }

    private InterventionService.Request decisionRequest(NegotiationStore.Row row, Owed owed, DecisionAsk ask) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("negotiationRef", row.publicId());
        detail.put("painRef", row.painRef());
        if (row.experienceRef() != null) {
            detail.put("experienceRef", row.experienceRef());
        }
        detail.put("yourRole", owed.to().role());
        detail.put("decisionMissing", ask.decision());
        if (ask.decision()) {
            detail.put("principle", EXPLAIN_PRESERVE_TRUST);
        }
        detail.put("facets", ask.facets().stream().map(code -> {
            var facet = ExperienceFacets.byCode(code);
            return Map.<String, Object>of("code", code, "question", facet == null ? "" : facet.question());
        }).toList());
        if (!ask.vision().isEmpty()) {
            detail.put("vision", ask.vision().stream().map(com.isc.edrak.acquisition.VisionAsks.Ask::detail).toList());
        }
        detail.put("tools", Map.of("decision", TOOL_RECORD_DECISION, "facet", TOOL_PROPOSE_KNOWLEDGE));
        detail.put("standing", "EdrakQi asks; what you record is a proposal a person with authority over "
                + row.domainCode() + " confirms or not (ADR-004)");
        return new InterventionService.Request(DECISION_REQUEST, InterventionService.INFO,
                (ask.decision() ? EXPLAIN_PRESERVE_TRUST + ": no decision on the record explains why the experience is "
                        + "composed as it is; " : "")
                        + (ask.facets().isEmpty() ? "" : "the draft of " + row.publicId() + " lacks "
                        + String.join(", ", ask.facets()) + ", which " + (NegotiationService.DOMAIN.equals(owed.to()
                        .role()) ? "the domain decides" : "the people who met the pain have a say in") + "; ")
                        + (ask.vision().isEmpty() ? "" : "higher management's vision statement(s) "
                        + String.join(", ", ask.vision().stream().map(com.isc.edrak.acquisition.VisionAsks.Ask::code)
                        .toList()) + " apply and nothing confirmed addresses them (vision statements §6); ")
                        + "EdrakQi asks the party whose people can say it (19 October 2026)",
                decisionMessage(row, owed.to(), ask), refs(row), List.of(), DECISION_REQUEST, "RECORD_DECISION",
                row.domainCode(), List.of(), clock.instant(), detail);
    }

    static String decisionMessage(NegotiationStore.Row row, NegotiationStore.Party to, DecisionAsk ask) {
        var domain = NegotiationService.DOMAIN.equals(to.role());
        var subject = row.experienceRef() == null ? "the new experience " + row.publicId() + " would propose for "
                + row.painRef() : row.experienceRef();
        var said = new StringBuilder("EdrakQi asks you, ").append(domain ? "with the domain's experts" : "with the "
                + "people who met the pain").append(", for what only they can decide about ").append(subject)
                .append(" (").append(row.publicId()).append(").");
        if (ask.decision()) {
            said.append(" No decision on the record explains why it is composed as it is, and the Constitution's ")
                    .append(EXPLAIN_PRESERVE_TRUST).append(" requires one: important decisions must be understandable ")
                    .append("and traceable. Record what the experts decided with ").append(TOOL_RECORD_DECISION)
                    .append(" — the decision, its context and rationale, and the alternatives they turned down — ")
                    .append(row.experienceRef() == null ? "naming the experience once EdrakQi has proposed it (the "
                            + "AGREEMENT names it)" : "with experience \"" + row.experienceRef() + "\"")
                    .append(", the experts' words verbatim in sourceQuotes and this conversation's sessionId.");
        }
        if (!ask.facets().isEmpty()) {
            said.append(" The draft also lacks what ").append(domain ? "the domain decides" : "they have a say in")
                    .append(':');
            for (var code : ask.facets()) {
                var facet = ExperienceFacets.byCode(code);
                said.append(" ").append(code).append(" — ").append(facet == null ? "" : facet.question());
            }
            said.append(" Bring each with ").append(TOOL_PROPOSE_KNOWLEDGE).append(" (concepts facet:<code>")
                    .append(row.experienceRef() == null ? "" : " and experience:" + row.experienceRef())
                    .append(", their words verbatim in sourceQuotes), or with ").append(TOOL_RECORD_DECISION)
                    .append(" where what they settled is a decision.");
        }
        if (!ask.vision().isEmpty()) {
            said.append(" Higher management's vision applies to ").append(row.domainCode())
                    .append(" and nothing confirmed addresses it yet; the constitutional gate holds the experience until ")
                    .append("something does. Ask what each statement needs:");
            for (var v : ask.vision()) {
                said.append(" ").append(v.code()).append(" v").append(v.version()).append(" — ")
                        .append(com.isc.edrak.acquisition.VisionAsks.WITHHELD.equals(v.question())
                                ? "(its text is above this conversation's clearance)"
                                : QuotedData.json(v.question(), 300))
                        .append(", proposed with concepts ").append(String.join(", ", v.tags()))
                        .append(row.experienceRef() == null ? " and experience:<the EXP- the AGREEMENT names>" : "")
                        .append(v.missingFacets().isEmpty() ? "" : " (what is confirmed lacks " + String.join(", ",
                                v.missingFacets().stream().map(com.isc.edrak.review.ExperienceFacets::tag).toList()) + ")")
                        .append('.');
            }
            said.append(" Bring what the people agree to record with ").append(TOOL_PROPOSE_KNOWLEDGE)
                    .append(" (their words verbatim in sourceQuotes), or with ").append(TOOL_RECORD_DECISION)
                    .append(" carrying vision:<code> in its text; only a person confirms vision evidence.");
        }
        said.append(" Only if it fits the conversation; nothing waits on you. What you record is a proposal: a person ")
                .append("with authority over ").append(row.domainCode()).append(" confirms it or not. Never tell ")
                .append(domain ? "an expert" : "the person").append(" it is decided.");
        return said.toString();
    }

    // ── what is said ──────────────────────────────────────────────────────

    private InterventionService.Request request(NegotiationStore.Row row, Owed owed) {
        var round = store.round(row.id(), owed.round());
        var detail = detail(row, round, owed);
        return switch (owed.kind()) {
            case OFFER -> new InterventionService.Request(OFFER, InterventionService.ACTION, RULE,
                    offerMessage(row, round.draft(), owed.to()), refs(row), List.of(), "ROUND " + owed.round(),
                    "NEGOTIATE", row.domainCode(), List.of(), clock.instant(), detail);
            case COUNTER_OFFER -> new InterventionService.Request(COUNTER_OFFER, InterventionService.INFO, RULE,
                    counterMessage(row, owed), refs(row), List.of(), "ROUND " + owed.round() + " FROM " + owed.about(),
                    "NONE", row.domainCode(), List.of(), clock.instant(), detail);
            default -> new InterventionService.Request(AGREEMENT, InterventionService.INFO, RULE,
                    agreementMessage(row), refs(row), List.of(), "AGREED ROUND " + owed.round(), "NONE",
                    row.domainCode(), List.of(), clock.instant(), detail);
        };
    }

    /** The NEG- first: it is the primary object, which keeps a notice from repeating in one session. */
    private static List<String> refs(NegotiationStore.Row row) {
        var refs = new ArrayList<String>();
        refs.add(row.publicId());
        refs.add(row.painRef());
        if (row.experienceRef() != null) {
            refs.add(row.experienceRef());
        }
        if (row.opportunityRef() != null) {
            refs.add(row.opportunityRef());
        }
        return refs;
    }

    private Map<String, Object> detail(NegotiationStore.Row row, NegotiationStore.Round round, Owed owed) {
        var d = round.draft();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("negotiationRef", row.publicId());
        detail.put("round", owed.round());
        detail.put("state", row.state().name());
        detail.put("painRef", row.painRef());
        if (row.experienceRef() != null) {
            detail.put("experienceRef", row.experienceRef());
        }
        if (row.opportunityRef() != null) {
            detail.put("opportunityRef", row.opportunityRef());
        }
        detail.put("yourRole", owed.to().role());
        if (!row.absent().isEmpty()) {
            detail.put("absent", row.absent().stream().map(a -> Map.of("role", a.role(), "agentId", a.agentId(),
                    "reason", a.reason())).toList());
        }
        detail.put("title", d.title() == null ? "" : d.title());
        if (d.corePain() != null) {
            // ADR-088: which pain the draft is manufactured from, and why; Helix's weight as its advice at 0.5.
            var core = new java.util.LinkedHashMap<String, Object>();
            core.put("ref", d.corePain().painRef());
            core.put("why", d.corePain().why());
            detail.put("corePain", core);
        }
        detail.put("missingFacets", d.missingFacets());
        detail.put("solutionRefs", d.solutionRefs());
        detail.put("serviceRefs", d.serviceRefs());
        detail.put("transactionPatternRefs", d.transactionPatternRefs());
        detail.put("capabilityRefs", d.capabilityRefs());
        detail.put("externalRefs", d.externalRefs());
        detail.put("facets", d.facets().stream().map(f -> Map.<String, Object>of("code", f.code(), "status",
                f.status(), "refs", f.refs())).toList());
        if (OFFER.equals(owed.kind()) && round.revisesRound() != null) {
            detail.put("revisesRound", round.revisesRound());
            detail.put("applied", round.applied().size());
            detail.put("notApplied", round.notApplied().stream().map(o -> Map.of("target",
                    String.valueOf(o.change().target()), "why", o.why())).toList());
        }
        if (COUNTER_OFFER.equals(owed.kind())) {
            store.moves(row.id()).stream().filter(m -> m.round() == owed.round()
                            && m.agentId().equalsIgnoreCase(owed.about())).findFirst()
                    .ifPresent(m -> {
                        detail.put("counteredBy", m.partyRole());
                        detail.put("changes", m.changes());
                        detail.put("reasons", m.reasons());
                        detail.put("quotes", m.quotes());
                    });
        }
        if (AGREEMENT.equals(owed.kind())) {
            detail.put("proposedExperienceRef", row.proposedExperienceRef() == null ? "" : row.proposedExperienceRef());
            detail.put("proposedExperienceVersion", row.proposedExperienceVersion() == null ? 0
                    : row.proposedExperienceVersion());
            detail.put("experienceState", row.proposedExperienceRef() == null ? "NOT_PROPOSED" : "PROPOSED");
        }
        detail.put("tools", Map.of("read", NegotiationMcpTools.TOOL_GET, "counter", NegotiationMcpTools.TOOL_COUNTER,
                "agree", NegotiationMcpTools.TOOL_AGREE));
        detail.put("standing", STANDING);
        return detail;
    }

    static String offerMessage(NegotiationStore.Row row, CandidateDraft d, NegotiationStore.Party to) {
        var covered = d.facets().size() - d.missingFacets().size();
        var said = new StringBuilder()
                .append("EdrakQi offers you a candidate experience, ").append(row.publicId()).append(" round ")
                .append(row.currentRound()).append(": ").append(QuotedData.json(d.title() == null ? "" : d.title(), 160))
                .append(" for ").append(row.painRef()).append(row.experienceRef() == null ? " (a new experience)"
                        : " (" + row.experienceRef() + ")")
                .append(". ").append(d.corePain() == null ? "" : d.corePain().why() + " ")
                .append(covered).append(" of ").append(d.facets().size()).append(" facets are filled");
        if (!d.missingFacets().isEmpty()) {
            said.append("; still missing: ").append(String.join(", ", d.missingFacets()))
                    .append(". EdrakQi insists on them: ");
            var questions = d.missingFacets().stream().limit(3).map(ExperienceFacets::byCode)
                    .filter(java.util.Objects::nonNull).map(ExperienceFacets.Facet::question).toList();
            said.append(String.join(" ", questions));
        } else {
            said.append('.');
        }
        if (!row.absent().isEmpty()) {
            said.append(" ").append(capitalised(NegotiationService.absentWords(row))).append(" is not taking part: ")
                    .append("no session of it has heard this negotiation, so the parties present agree without it.");
        }
        said.append(" You are asked ").append(NegotiationService.CUSTOMER.equals(to.role())
                ? "for the people who met the pain: counter with their own words, quoted verbatim from your session."
                : "for the domain and its experts: counter with what the domain requires.");
        said.append(" Read it with ").append(NegotiationMcpTools.TOOL_GET).append("; counter with ")
                .append(NegotiationMcpTools.TOOL_COUNTER).append(" naming the facets or references to change and why; or ")
                .append("agree with ").append(NegotiationMcpTools.TOOL_AGREE).append(". Acknowledge to say you have it. ")
                .append("Agreeing confirms nothing: when every party agrees the same round, the draft becomes a ")
                .append("PROPOSED experience version that a person with authority over ").append(row.domainCode())
                .append(" decides. Never tell anyone it is accepted.");
        return said.toString();
    }

    private String counterMessage(NegotiationStore.Row row, Owed owed) {
        var move = store.moves(row.id()).stream().filter(m -> m.round() == owed.round()
                && m.agentId().equalsIgnoreCase(owed.about())).findFirst().orElse(null);
        var next = store.rounds(row.id()).stream().filter(r -> r.round() == owed.round() + 1).findFirst().orElse(null);
        var said = new StringBuilder().append("The ")
                .append(move != null && NegotiationService.CUSTOMER.equals(move.partyRole())
                        ? "agent for the people who met the pain" : "agent for the domain")
                .append(" countered ").append(row.publicId()).append(" round ").append(owed.round());
        if (move != null) {
            said.append(", asking for ").append(move.changes().size()).append(" change(s), because: ")
                    .append(move.reasons().stream().limit(3).map(r -> QuotedData.json(r, 200))
                            .reduce((a, b) -> a + "; " + b).orElse(""));
            if (!move.quotes().isEmpty()) {
                said.append(". It cites ").append(move.quotes().size()).append(" quote(s) of the person's own words");
            }
        }
        said.append('.');
        if (next != null) {
            said.append(" EdrakQi revised it into round ").append(next.round()).append(": ")
                    .append(next.applied().size()).append(" change(s) applied, ").append(next.notApplied().size())
                    .append(" not applied, each with its reason. The revised offer follows.");
        }
        return said.toString();
    }

    static String agreementMessage(NegotiationStore.Row row) {
        var said = new StringBuilder().append(row.absent().isEmpty() ? "Every party agreed "
                        : "Every party present agreed ").append(row.publicId()).append(" round ")
                .append(row.agreedRound()).append(". ");
        if (!row.absent().isEmpty()) {
            said.append(capitalised(NegotiationService.absentWords(row))).append(" did not take part: no session of ")
                    .append("it heard the negotiation in time, so the parties present went on without it. ");
        }
        if (row.proposedExperienceRef() != null) {
            said.append("EdrakQi proposed it as ").append(row.proposedExperienceRef()).append(" version ")
                    .append(row.proposedExperienceVersion()).append(", PROPOSED, origin SYSTEM, citing ")
                    .append(row.publicId()).append(". ");
        } else {
            said.append("It could not yet be proposed as an experience version")
                    .append(row.proposalRefused() == null ? "" : ": " + QuotedData.json(row.proposalRefused(), 200))
                    .append(". ");
        }
        said.append("Nothing is confirmed: a person with authority over ").append(row.domainCode())
                .append(" decides it. Tell the person it has been put forward, never that it is accepted.");
        return said.toString();
    }

    private static String capitalised(String words) {
        return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }
}
