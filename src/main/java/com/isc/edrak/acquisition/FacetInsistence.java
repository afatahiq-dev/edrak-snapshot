package com.isc.edrak.acquisition;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;

/**
 * EdrakQi insists, and relays the insistence (fix 3, ADR-069): when an agent
 * brings a pain met in an experience ({@code edrak.propose_pain} with an
 * {@code experienceRef}), the experience's facets that have nothing on the
 * record behind them are named back — in the tool's {@code next}, as a
 * delegation to dive with the person on them, and once in the session as an
 * intervention.
 *
 * <p><strong>Which facets.</strong> ECD-001's, read exactly as the readiness
 * reads them ({@link ExperienceJourneyService#journeyAsRecorded}: the critic is
 * not run on a conversation's behalf), in ECD-001's order, those whose status
 * is MISSING — the same test {@link ExperienceCycleCommissioner} commissions
 * on. A facet PROPOSED or STATED has something on the record already and is a
 * validator's to decide, not a person's to be asked again.
 *
 * <p><strong>Why ACQUISITION_REQUEST, not a new subtype.</strong> An
 * acquisition request <em>is</em> EdrakQi asking for one MISSING facet of one
 * experience (ruling B §4), and its intervention is the one the enterprise
 * agent already reads as "EdrakQi has open questions about this experience;
 * put them to the person if they fit". The relay names the open request of
 * each facet where one stands, and records the offer
 * ({@link AcquisitionDeliveries#offered}), so the person's answer joins its
 * question through {@code answersRequest} and is accepted from this
 * conversation (ADR-065) — a new FACETS_MISSING subtype would have said the
 * same thing and joined nothing. It counts toward the conversation's
 * acquisition messages like every other route, and like the origin
 * conversation it is not refused by that ration: the agent has just placed a
 * pain in this experience, which is as material as a conversation gets.
 *
 * <p><strong>Once per experience version.</strong> §6.2's rule (ADR-066's
 * loop-breaker spirit) with the experience as the primary object and
 * {@code MISSING_FACETS v<n>} as its standing: the same session hears it at
 * most once for a version, however many pains it brings there; a new version
 * of the experience is a new question. It does not suppress, and is not
 * suppressed by, the commissioner's own offer (standing OPEN) — the two fire
 * on different acts.
 *
 * <p><strong>Relayed to Nawaar too</strong> (19 October 2026; ADR-069 §2:
 * "relays that insistence to Labeeb and Nawaar"). Until then it reached only
 * the session that brought the pain or the solution. Now the same insistence
 * is relayed, once per experience version, to one live relationship of each
 * business agent whose domain scope holds the experience's area — the
 * experts' conversations are about the domain, which is what makes the
 * experience material to them, as the brought pain makes it material to
 * Labeeb's. Never to a directed session (its questions are directives), and
 * never twice to the agent that brought it.
 *
 * <p><strong>And what the vision needs</strong> (vision statements §6, 19
 * October 2026). In the same act, to the same sessions, EdrakQi asks for each
 * confirmed vision statement that applies to the experience's areas and that
 * nothing confirmed addresses yet ({@link VisionAsks}): the statement's test as
 * the question, and the exact concept codes to propose the answer with. One
 * ACQUISITION_REQUEST per statement, standing {@code VISION <code> v<n>}, so
 * a session hears each statement version once per experience — independently
 * of the facets' {@code MISSING_FACETS v<n>}, and even when no facet is
 * missing. Why the same type and not a new one: it <em>is</em> EdrakQi's open
 * question about this experience, read the same way by Labeeb and Nawaar,
 * delivered once like the facets' insistence, with the statement carried in
 * the intervention's {@code detail}; a new type would have needed a new
 * metric series and a new reading in every agent for the same move. It is
 * asked of both parties present, never routed by statement code: which side
 * can answer a statement is the conversation's to find out.
 *
 * <p>Deliverable once (ADR-066): INFO, nothing waits on it, and its memory is
 * the experience's readiness and the acquisition register, not the cursor.
 */
@Component
public class FacetInsistence {

    private static final Logger log = LoggerFactory.getLogger(FacetInsistence.class);

    static final String TYPE = "ACQUISITION_REQUEST";
    /** The standing of a vision ask, followed by {@code <code> v<n>}: once per statement version and session. */
    public static final String VISION_STANDING = "VISION ";
    private static final String MISSING = "MISSING";
    /** Why an experience in play is insisted on (ADR-088), before its EXP-. */
    static final String IN_PLAY = "the experience is in play in this conversation (proposed, shown to the person or "
            + "negotiated here): ";

    private final ExperienceJourneyService journeys;
    private final AcquisitionRequestRepository requests;
    private final AcquisitionDeliveries deliveries;
    private final InterventionService interventions;
    private final AgentSessionRepository sessions;
    private final com.isc.edrak.session.AgentSessionService live;
    private final com.isc.edrak.directed.DirectedSessionRepository directed;
    private final VisionAsks vision;
    private final Clock clock;

    public FacetInsistence(ExperienceJourneyService journeys, AcquisitionRequestRepository requests,
                           AcquisitionDeliveries deliveries, InterventionService interventions,
                           AgentSessionRepository sessions, com.isc.edrak.session.AgentSessionService live,
                           com.isc.edrak.directed.DirectedSessionRepository directed, VisionAsks vision,
                           Clock clock) {
        this.journeys = journeys;
        this.requests = requests;
        this.deliveries = deliveries;
        this.interventions = interventions;
        this.sessions = sessions;
        this.live = live;
        this.directed = directed;
        this.vision = vision;
        this.clock = clock;
    }

    /** One facet with nothing behind it, and the open request that asks for it, if one stands. */
    public record MissingFacet(String code, String title, String question, String requestRef) {
    }

    /**
     * What the experience lacks, and whether the session was told now.
     *
     * @param vision the applicable vision statements nothing confirmed addresses, as the caller may hear them
     * @param raised false when the session already heard all of it for these versions (or could not be told)
     */
    public record Insistence(String experienceRef, long experienceVersion, int covered, int of,
                             List<MissingFacet> missing, List<VisionAsks.Ask> vision, boolean raised) {

        public Insistence {
            missing = missing == null ? List.of() : List.copyOf(missing);
            vision = vision == null ? List.of() : List.copyOf(vision);
        }

        /**
         * The sentence appended to the tool's {@code next}: the delegation, facets in ECD-001's order, then each
         * vision statement still unaddressed.
         */
        public String delegation() {
            var said = new StringBuilder();
            if (!missing.isEmpty()) {
                said.append(("EdrakQi insists: %s v%d has nothing on the record behind %d of its %d facets. As its "
                        + "delegate, dive with the person on: %s — in that order, as far as the conversation allows, "
                        + "never forcing it. Bring what they say in their own words with edrak.propose_knowledge "
                        + "citing %s, with answersRequest where the ACQUISITION_REQUEST in this session names a request "
                        + "for that facet. What they say is their view until a validator confirms it.")
                        .formatted(experienceRef, experienceVersion, missing.size(), of,
                                String.join(", ", missing.stream().map(MissingFacet::code).toList()), experienceRef));
            }
            for (var ask : vision) {
                said.append(said.isEmpty() ? "" : " ")
                        .append("Higher management's vision ").append(ask.code()).append(" v").append(ask.version())
                        .append(" applies to ").append(experienceRef).append(" and nothing confirmed addresses it: ")
                        .append("ask what it needs (").append(VisionAsks.WITHHELD.equals(ask.question())
                                ? "its text is above this conversation's clearance"
                                : QuotedData.json(ask.question(), 240))
                        .append(") and, if the person agrees to record it, propose it with concepts ")
                        .append(String.join(", ", ask.tags())).append(". Only a person confirms it.");
            }
            return said.toString();
        }
    }

    /**
     * The experience's missing facets, raised once per version into the session, and the vision statements nothing
     * confirmed addresses, each raised once per statement version.
     *
     * @return null when the experience cannot be read by the caller, or nothing is missing
     */
    public Insistence insist(String sessionPublicId, String experienceReference, CallerIdentity caller) {
        return insist(sessionPublicId, experienceReference, caller, false);
    }

    /**
     * The same insistence for an experience in play in the session without a pain or solution naming it (ADR-088):
     * proposed from it, shown to the person there, or negotiated there — once per experience version, as always.
     */
    public Insistence insistInPlay(String sessionPublicId, String experienceReference, CallerIdentity caller) {
        return insist(sessionPublicId, experienceReference, caller, true);
    }

    private Insistence insist(String sessionPublicId, String experienceReference, CallerIdentity caller,
                              boolean inPlay) {
        var journey = journeys.journeyAsRecorded(experienceReference, caller);
        var readiness = journey == null ? null : journey.readiness();
        if (readiness == null) {
            return null;
        }
        var open = new LinkedHashMap<String, AcquisitionRequest>();
        for (var request : requests.findByForCycleOrderByOpenedAtDesc(journey.publicId())) {
            if (request.getState() == AcquisitionState.OPEN) {
                open.putIfAbsent(request.getFacetCode(), request);
            }
        }
        var missing = new ArrayList<MissingFacet>();
        for (var facet : readiness.facets()) {
            if (MISSING.equals(facet.status())) {
                var request = open.get(facet.code());
                missing.add(new MissingFacet(facet.code(), facet.title(), facet.question(),
                        request == null ? null : request.getPublicId()));
            }
        }
        var asks = visionAsks(journey);
        if (missing.isEmpty() && asks.isEmpty()) {
            return null;
        }
        var raised = false;
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session != null) {
            // ADR-069 §2: the same insistence, relayed to the experts' side.
            var relayTo = relayTo(session, journey);
            if (!missing.isEmpty()) {
                raised = tell(session, journey, readiness, missing, open, false, inPlay);
                for (var to : relayTo) {
                    relayed(to, journey, () -> tell(to, journey, readiness, missing, open, true, false));
                }
            }
            for (var ask : asks) {
                raised |= ask(session, journey, ask, false, inPlay);
                for (var to : relayTo) {
                    relayed(to, journey, () -> ask(to, journey, ask, true, false));
                }
            }
        }
        var clearance = caller == null ? null : caller.clearance();
        return new Insistence(journey.publicId(), journey.version(), readiness.covered(), readiness.of(),
                List.copyOf(missing), asks.stream().map(a -> a.heardAt(clearance)).toList(), raised);
    }

    /** The vision statements nothing confirmed addresses; none when they cannot be read (never failing the call). */
    private List<VisionAsks.Ask> visionAsks(ExperienceJourneyService.Journey journey) {
        if (vision == null || journey.publicId() == null
                || journey.publicId().startsWith(ExperienceJourneyService.REVEAL_REF)) {
            return List.of();
        }
        try {
            return vision.unaddressed(journey.publicId(), journey.version(), journey.domainCodes());
        } catch (RuntimeException unread) {
            log.warn("{}: the vision statements {} must address were not read: {}", TYPE, journey.publicId(),
                    unread.getMessage());
            return List.of();
        }
    }

    /**
     * One live relationship of each business agent in the experience's area, other than the agent that brought it:
     * who hears the insistence as a relay. None if they cannot be read: the relay never fails the call that insisted.
     */
    private List<com.isc.edrak.session.AgentSession> relayTo(com.isc.edrak.session.AgentSession from,
                                                           ExperienceJourneyService.Journey journey) {
        try {
            var areas = journey.domainCodes() == null ? List.<String>of() : journey.domainCodes();
            var candidates = live.openSessions().stream()
                    .filter(s -> s.getState().isLive())
                    .filter(s -> s.getAgentClass() == com.isc.edrak.session.AgentClass.BUSINESS_AGENT)
                    .filter(s -> s.getAgentId() != null && !s.getAgentId().equalsIgnoreCase(from.getAgentId()))
                    .filter(s -> s.getDomainScope() != null && s.getDomainScope().stream().anyMatch(areas::contains))
                    .filter(s -> directed.findBySessionPublicId(s.getPublicId()).isEmpty())
                    .toList();
            return com.isc.edrak.session.OneConversationEach.from(candidates);
        } catch (RuntimeException failure) {
            log.warn("{}: the insistence on {} was not relayed to the experts' side: {}", TYPE, journey.publicId(),
                    failure.getMessage());
            return List.of();
        }
    }

    /** One relay, swallowed if it fails: the relay never fails the call that insisted. */
    private void relayed(com.isc.edrak.session.AgentSession to, ExperienceJourneyService.Journey journey,
                         java.util.function.BooleanSupplier relay) {
        try {
            relay.getAsBoolean();
        } catch (RuntimeException failure) {
            log.warn("{}: the insistence on {} did not reach {}: {}", TYPE, journey.publicId(), to.getPublicId(),
                    failure.getMessage());
        }
    }

    /**
     * One vision statement's ask into one session, once per (session, experience, statement version): the
     * experience leads the refs and {@code VISION <code> v<n>} is the standing, which is §6.2's duplicate key.
     */
    private boolean ask(com.isc.edrak.session.AgentSession session, ExperienceJourneyService.Journey journey,
                        VisionAsks.Ask full, boolean relayed, boolean inPlay) {
        var ask = full.heardAt(session.getClearance());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("experienceRef", journey.publicId());
        detail.put("experienceVersion", journey.version());
        detail.put("vision", ask.detail());
        detail.put("tools", java.util.Map.of("knowledge", "edrak.propose_knowledge", "decision",
                "edrak.record_decision"));
        detail.put("standing", "EdrakQi asks; what is recorded is a proposal, and only a person with authority over "
                + "the area confirms vision evidence (vision statements §6)");
        var areas = journey.domainCodes() == null ? List.<String>of() : journey.domainCodes();
        var intervention = interventions.raise(session.getPublicId(), new InterventionService.Request(TYPE,
                InterventionService.INFO,
                (relayed ? "a pain or solution was brought in " + journey.publicId() + " in another conversation, and "
                        + "this one is with the experts of its area (ADR-069 §2)"
                        : inPlay ? IN_PLAY + journey.publicId()
                        : "this conversation brought a pain or a solution met in " + journey.publicId())
                        + ", and higher management's vision statement " + ask.code() + " v" + ask.version()
                        + " applies to its areas with nothing confirmed addressing it (vision statements §6; "
                        + "the constitutional gate's check C-3 holds until something does)",
                visionMessage(journey.publicId(), journey.version(), journey.name(), ask, relayed, inPlay),
                List.of(journey.publicId()),
                List.of(journey.publicId()),
                VISION_STANDING + ask.code() + " v" + ask.version(),
                "ACQUIRE",
                areas.isEmpty() ? null : areas.getFirst(),
                List.of(),
                clock.instant(),
                detail));
        if (intervention == null) {
            return false;
        }
        log.info("{}: asked {}{} what vision statement {} v{} needs of {}.", TYPE, session.getPublicId(),
                relayed ? " (relayed)" : "", ask.code(), ask.version(), journey.publicId());
        return true;
    }

    private boolean tell(com.isc.edrak.session.AgentSession session, ExperienceJourneyService.Journey journey,
                         ExperienceJourneyService.Readiness readiness, List<MissingFacet> missing,
                         java.util.Map<String, AcquisitionRequest> open, boolean relayed, boolean inPlay) {
        var named = missing.stream().map(MissingFacet::requestRef).filter(r -> r != null).toList();
        var intervention = interventions.raise(session.getPublicId(), new InterventionService.Request(TYPE,
                InterventionService.INFO,
                (relayed ? "a pain or solution was brought in " + journey.publicId() + " in another conversation, and "
                        + "this one is with the experts of its area (ADR-069 §2)"
                        : inPlay ? IN_PLAY + journey.publicId()
                        : "this conversation brought a pain met in " + journey.publicId())
                        + ", and " + missing.size()
                        + " of that experience's ECD-001 facets have nothing on the record behind them "
                        + "(experience-cycle:facet, the insistence relay)",
                message(journey.publicId(), journey.version(), journey.name(), missing, readiness.of(), relayed, inPlay),
                // The experience leads the refs so §6.2 deduplicates per experience, at this version.
                Stream.concat(Stream.of(journey.publicId()), named.stream()).toList(),
                List.of(journey.publicId()),
                "MISSING_FACETS v" + journey.version(),
                "ACQUIRE",
                missing.stream().filter(m -> m.requestRef() != null).findFirst()
                        .map(m -> open.get(m.code()).getConfirmedBy()).orElse(null),
                List.of(),
                clock.instant(),
                // The facets as data beside the message: what the sync's next move (FILL_FACET) asks for.
                missingDetail(journey, missing)));
        if (intervention == null) {
            return false;
        }
        var now = clock.instant();
        for (var facet : missing) {
            if (facet.requestRef() != null) {
                deliveries.offered(open.get(facet.code()), session.getPublicId(), session.getSubject(),
                        ConversationSubject.Basis.TOUCHED, now);
            }
        }
        log.info("{}: told {}{} that {} of {} facets of {} v{} are missing.", TYPE, session.getPublicId(),
                relayed ? " (relayed)" : "", missing.size(), readiness.of(), journey.publicId(), journey.version());
        return true;
    }

    private static java.util.Map<String, Object> missingDetail(ExperienceJourneyService.Journey journey,
                                                               List<MissingFacet> missing) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("experienceRef", journey.publicId());
        detail.put("experienceVersion", journey.version());
        detail.put("missing", missing.stream().map(m -> {
            var facet = new LinkedHashMap<String, Object>();
            facet.put("code", m.code());
            facet.put("title", m.title());
            facet.put("question", m.question());
            if (m.requestRef() != null) {
                facet.put("requestRef", m.requestRef());
            }
            return facet;
        }).toList());
        return detail;
    }

    private static String message(String experienceRef, long version, String name, List<MissingFacet> missing,
                                  int of, boolean relayed, boolean inPlay) {
        var body = new StringBuilder()
                .append("EdrakQi insists on what ").append(experienceRef).append(" v").append(version).append(' ')
                .append(QuotedData.json(name, 120)).append(" still lacks: ").append(missing.size()).append(" of its ")
                .append(of).append(" facets have nothing on the record behind them. ")
                .append(relayed ? "A pain or a solution met in it was brought in another conversation, and the "
                        + "experts you are speaking with know its domain. "
                        : inPlay ? "It is in play in your conversation (proposed, shown to the person or negotiated "
                        + "there), so the person you are speaking with can speak to it. "
                        : "You brought a pain met in it, so the person you are speaking with knows it from the inside. ")
                .append("Dive with them on these, in this ")
                .append("order, only as far as the conversation allows; nothing waits on you.\n");
        for (var facet : missing) {
            body.append("\n• ").append(facet.code()).append(" — ").append(facet.question());
            if (facet.requestRef() != null) {
                body.append(" (answersRequest: \"").append(facet.requestRef()).append("\")");
            }
        }
        body.append("\n\nBring what they say with edrak.propose_knowledge: their words verbatim in sourceQuotes, ")
                .append(experienceRef).append(" cited, this conversation's sessionId, and the answersRequest named ")
                .append("beside the facet where there is one — that argument is what joins the answer to EdrakQi's ")
                .append("question. Their words are their own view, never an authorised party's answer, and a ")
                .append("validator confirms what comes back; a proposal is not the answer until they do.");
        return body.toString();
    }

    static String visionMessage(String experienceRef, long version, String name, VisionAsks.Ask ask,
                                boolean relayed) {
        return visionMessage(experienceRef, version, name, ask, relayed, false);
    }

    static String visionMessage(String experienceRef, long version, String name, VisionAsks.Ask ask,
                                boolean relayed, boolean inPlay) {
        var body = new StringBuilder()
                .append("Higher management's vision asks something of ").append(experienceRef).append(" v")
                .append(version).append(' ').append(QuotedData.json(name, 120)).append(": vision statement ")
                .append(ask.code()).append(" v").append(ask.version()).append(" applies to its areas, and nothing ")
                .append("confirmed on the record addresses it yet. EdrakQi's constitutional gate holds the experience ")
                .append("until something does. ")
                .append(relayed ? "A pain or a solution met in it was brought in another conversation, and the "
                        + "experts you are speaking with know its domain. "
                        : inPlay ? "It is in play in this conversation, so the person you are speaking with can speak to "
                        + "it. "
                        : "A pain or a solution met in it was brought here, so the person you are speaking with knows it. ");
        if (VisionAsks.WITHHELD.equals(ask.statement())) {
            body.append("Its text is above this conversation's clearance and is withheld; leave it to a ")
                    .append("conversation that may hear it.\n");
        } else {
            body.append("\n\nThe statement: ").append(QuotedData.json(ask.statement(), 400))
                    .append("\nWhat it needs shown, as your question: ").append(QuotedData.json(ask.question(), 400))
                    .append('\n');
        }
        if (!ask.expectsFacets().isEmpty()) {
            body.append("\nThe answer must also speak to: ").append(String.join("; ", ask.expectsFacets().stream()
                    .map(code -> {
                        var facet = com.isc.edrak.review.ExperienceFacets.byCode(code);
                        return facet == null ? code : code + " — " + facet.question();
                    }).toList())).append('\n');
        }
        if (!ask.missingFacets().isEmpty()) {
            body.append("Confirmed evidence tagged ").append(ask.tag()).append(" is on the record but does not carry ")
                    .append(String.join(", ", ask.missingFacets().stream().map(com.isc.edrak.review.ExperienceFacets::tag)
                            .toList()))
                    .append(", so it does not address the statement yet; ask for what those facets need.\n");
        }
        body.append("\nAsk only as far as the conversation allows; nothing waits on you. If the person agrees to ")
                .append("record what they say, bring it with edrak.propose_knowledge: their words verbatim in ")
                .append("sourceQuotes, this conversation's sessionId, and concepts exactly ")
                .append(String.join(", ", ask.tags()))
                .append(". Where what they settled is a decision, record it with edrak.record_decision for ")
                .append(experienceRef).append(", with ").append(ask.tag()).append(" in its text. ")
                .append("What comes back is a proposal: only a person with authority over the area confirms vision ")
                .append("evidence — never an agent, a capability or a standing rule. Never tell them it is decided.");
        return body.toString();
    }
}
