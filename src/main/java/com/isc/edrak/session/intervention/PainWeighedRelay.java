package com.isc.edrak.session.intervention;

import com.isc.edrak.common.ExternalSuggestion;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.enrichment.PainNotWeighed;
import com.isc.edrak.enrichment.PainWeighed;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.pain.PainVersionRepository;
import com.isc.edrak.session.AgentSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * EdrakQi tells the agent that brought a pain what the outside agent made of
 * it (fix 3, ADR-069): when Helix's PAIN_WEIGHT answer is recorded, the agent
 * session the pain was brought from receives one {@code PAIN_WEIGHED}
 * intervention carrying the pain, the judgements, the {@code ENR-} request and
 * the plain statement that this is an outside agent's view at 0.5 — not ISC's
 * knowledge, and not a confirmation.
 *
 * <p><strong>Which session.</strong> The one the pain version names: a pain
 * brought with {@code edrak.propose_pain} is AGENT_CONVERSATION, its
 * {@code originRef} the session the person's words were checked against
 * ({@link com.isc.edrak.pain.PainNotOnList#sessionRef()} is the same id).
 * Nothing new is stored to find it. A pain filed any other way — the console,
 * a review, the seed — has no agent session to tell, and nobody is told.
 *
 * <p><strong>When the session has ended.</strong> A weighing arrives minutes
 * after the pain, often after the conversation closed. It is still that
 * conversation's notice, so it is written to that session's log whatever its
 * state ({@link InterventionService#raiseOnRecord}) and waits there:
 * replayed on resume while the session is open, read with
 * {@code edrak.session_events} once it has closed. It is never sent to another
 * conversation of the agent — ADR-065's lesson is that a notice about one
 * conversation's subject does not belong in another.
 *
 * <p><strong>Once.</strong> §6.2's rule, with the pain as the primary object
 * at the weight's standing (PROPOSED): one {@code PAIN_WEIGHED} per pain
 * wording per session — a reworded pain is weighed again (23 November 2026),
 * and that weighing of version n is told at standing "PROPOSED vn". A second
 * weighing of the same wording is on the pain's own weighings
 * ({@code GET /api/v1/pains/{reference}/enrichments}), not repeated here.
 *
 * <p><strong>Not weighed.</strong> When the ask fails on the outside agent's
 * side ({@link PainNotWeighed}), the same session is told once per wording, as
 * {@code PAIN_NOT_WEIGHED}: why, that the pain stays proposed and unweighed,
 * and that EdrakQi asks again once Helix answers again. Until 23 November
 * 2026 it was never told, and waited for a weighing that did not come.
 *
 * <p><strong>Acknowledgement.</strong> Deliverable once (ADR-066,
 * {@link AcknowledgementPolicy}): nothing waits on it and its memory is the
 * suggestion row, not the session's cursor.
 */
@Component
public class PainWeighedRelay {

    private static final Logger log = LoggerFactory.getLogger(PainWeighedRelay.class);

    public static final String TYPE = "PAIN_WEIGHED";
    /** Said when the outside agent did not weigh a pain the session brought (23 November 2026). */
    public static final String NOT_WEIGHED_TYPE = "PAIN_NOT_WEIGHED";
    /** Said in every notice, in these words: what the weight is and is not. */
    public static final String OUTSIDE_VIEW = "an outside agent's view at 0.5, not ISC's knowledge";
    private static final List<String> JUDGEMENTS = List.of("reportedWorldwide", "importance", "real", "core");
    /** At most this many places, pieces of evidence and built experiences travel with the notice: enough to ask with. */
    static final int MOST = 5;
    /** How much of a built experience's "how it works" travels, in characters. */
    static final int HOW_CHARS = 200;

    private final InterventionService interventions;
    private final AgentSessionRepository sessions;
    private final PainRepository pains;
    private final PainVersionRepository painVersions;
    private final Clock clock;

    public PainWeighedRelay(InterventionService interventions, AgentSessionRepository sessions, PainRepository pains,
                            PainVersionRepository painVersions, Clock clock) {
        this.interventions = interventions;
        this.sessions = sessions;
        this.pains = pains;
        this.painVersions = painVersions;
        this.clock = clock;
    }

    /** Which personas a held pain names that nobody confirmed (ADR-103 amendment 1a); absent: not named. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.persona.PersonaService> personas;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonas(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.persona.PersonaService> personas) {
        this.personas = personas;
    }

    /**
     * After {@link com.isc.edrak.pain.HelixConfirmsPains} acted on the weighing (ADR-103 amendment 1), on its thread and
     * outside any transaction: the notice says what came of it.
     */
    @EventListener
    public void onSettled(com.isc.edrak.pain.HelixWeighingSettled settled) {
        var weighed = settled.weighed();
        try {
            relay(weighed);
        } catch (RuntimeException failure) {
            // The weight is on the record either way; failing to say so never undoes it.
            log.warn("{}: the session that brought {} was not told of its weighing: {}", weighed.request(),
                    weighed.painRef(), failure.getMessage());
        }
    }

    /** @return the intervention raised, or null when there is no agent session to tell or it was already told */
    public Intervention relay(PainWeighed weighed) {
        var version = pains.findByPublicId(weighed.painRef())
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), weighed.painVersion())).orElse(null);
        var session = sessionOf(version);
        if (session == null) {
            return null;
        }
        var detail = detail(weighed);
        outcome(detail, weighed, version);
        return interventions.raiseOnRecord(session.getPublicId(), new InterventionService.Request(TYPE,
                InterventionService.INFO,
                "an outside agent (" + advisor(weighed) + ") weighed a pain this session brought that is not on the "
                        + "pain list (ADR-053 amendment 2); its answer is recorded as a suggestion on the pain at 0.5",
                message(weighed, version.getStatement(), detail),
                List.of(weighed.painRef(), weighed.request()), List.of(weighed.request()),
                standing(weighed.painVersion()), "NONE", null, List.of(), clock.instant(), detail));
    }

    /**
     * The agent session owed the notice: the one a conversation pain was brought from, or, for a pain an agent revealed
     * when asked (ADR-106, AGENT_REPORT), the session the failed run was reported from; null when there is none.
     */
    private com.isc.edrak.session.AgentSession sessionOf(com.isc.edrak.pain.PainVersion version) {
        if (version == null || version.getOriginRef() == null) {
            return null;
        }
        String sessionRef = null;
        if (version.getOrigin() == PainOrigin.AGENT_CONVERSATION) {
            sessionRef = version.getOriginRef();
        } else if (version.getOrigin() == PainOrigin.AGENT_REPORT && revelations != null) {
            sessionRef = revelations.find(version.getOriginRef())
                    .map(com.isc.edrak.pain.revelation.PainRevelations.Request::sessionId).orElse(null);
        }
        if (sessionRef == null) {
            return null;
        }
        var session = sessions.findByPublicId(sessionRef).orElse(null);
        return session == null || session.getAgentId() == null ? null : session;
    }

    /** ADR-106: where a revealed pain's request was reported from. Null in a unit test. */
    private com.isc.edrak.pain.revelation.PainRevelations revelations;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRevelations(com.isc.edrak.pain.revelation.PainRevelations revelations) {
        this.revelations = revelations;
    }

    /** The standing a notice about a pain's wording is told at: PROPOSED for the first, "PROPOSED vn" for a rewording. */
    static String standing(long version) {
        return version <= 1 ? "PROPOSED" : "PROPOSED v" + version;
    }

    /** After the failure was recorded, on the worker's thread and outside any transaction. */
    @EventListener
    public void onNotWeighed(PainNotWeighed failed) {
        try {
            relayNotWeighed(failed);
        } catch (RuntimeException failure) {
            log.warn("{}: the session that brought {} was not told it was not weighed: {}", failed.request(),
                    failed.painRef(), failure.getMessage());
        }
    }

    /**
     * Tells the session that brought a still-pending pain that the outside agent did not weigh it, once per wording.
     *
     * @return the intervention raised, or null when there is no agent session to tell, the pain is no longer pending
     *         in that wording, or it was already told
     */
    public Intervention relayNotWeighed(PainNotWeighed failed) {
        var version = pains.findByPublicId(failed.painRef())
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), failed.painVersion())).orElse(null);
        if (version == null || version.getState() != com.isc.edrak.governance.LifecycleState.PROPOSED) {
            return null;
        }
        var session = sessionOf(version);
        if (session == null) {
            return null;
        }
        var who = failed.advisor() == null || failed.advisor().isBlank() ? "An outside agent" : failed.advisor();
        var why = failed.why() == null || failed.why().isBlank() ? "no reason given" : failed.why().strip();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("painRef", failed.painRef());
        detail.put("painVersion", failed.painVersion());
        detail.put("enrichmentRef", failed.request());
        detail.put("advisor", who);
        detail.put("why", why);
        detail.put("painState", "PROPOSED");
        detail.put("weighed", false);
        detail.put("askedAgain", "EdrakQi asks again on its own once " + who + " answers again; the weighing then "
                + "arrives in this session as " + TYPE + ".");
        var message = who + " did not weigh " + failed.painRef() + " " + QuotedData.json(version.getStatement(), 160)
                + ", the pain you brought (" + failed.request() + "): " + QuotedData.json(why, 200) + ". The pain stays "
                + "PROPOSED and unweighed. EdrakQi asks again on its own once " + who + " answers again; its weighing "
                + "then arrives here as " + TYPE + ". If the person asks, say the outside check has not been done yet. "
                + "Do not say " + who + " is weighing it now, and do not say it is real, core or confirmed. Meanwhile, "
                + "what the person says about it — what happens, to whom, how often, what it costs — still counts.";
        return interventions.raiseOnRecord(session.getPublicId(), new InterventionService.Request(NOT_WEIGHED_TYPE,
                InterventionService.INFO,
                "an outside agent (" + who + ") was asked to weigh a pain this session brought and did not; nothing "
                        + "was recorded on the pain",
                message, List.of(failed.painRef(), failed.request()), List.of(failed.request()),
                standing(failed.painVersion()), "NONE", null, List.of(), clock.instant(), detail));
    }

    /** Said when Helix's weighing confirmed the pain (ADR-103 amendment 1). */
    public static final String CONFIRMED_ON_WEIGHING = "CONFIRMED_ON_HELIX_WEIGHT";
    /** Said when the pain stays proposed after the weighing. */
    public static final String STAYS_PROPOSED = "STAYS_PROPOSED";

    /**
     * What came of the weighing for the pain (the owner's ruling of 9 November 2026, ADR-103 amendment 1), read after
     * {@link com.isc.edrak.pain.HelixConfirmsPains} acted on it: {@code painState}, {@code painOutcome} and
     * {@code painOutcomeWhy}. Helix judging it real and core confirms it; anything else leaves it proposed, for the
     * person to say more.
     */
    /**
     * Whether the version stands confirmed on Helix's weighing, read from its decision's function (ADR-103 amendment
     * 2), not guessed from who signed; the signer is the fallback where the decision cannot be read.
     */
    private boolean confirmedOnHelixWeight(com.isc.edrak.pain.PainVersion v) {
        var reader = painConfirmations == null ? null : painConfirmations.getIfAvailable();
        if (reader != null && v.getId() != null) {
            var c = reader.of(List.of(v.getId())).get(v.getId());
            if (c != null) {
                return com.isc.edrak.pain.ConfirmationBasis.HELIX_WEIGHT.equals(c.basis());
            }
        }
        return com.isc.edrak.pain.PersistentPainRegister.HELIX_CONFIRMER.equals(v.getValidatedBy());
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainConfirmations> painConfirmations;

    @org.springframework.beans.factory.annotation.Autowired
    void setPainConfirmations(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.PainConfirmations> painConfirmations) {
        this.painConfirmations = painConfirmations;
    }

    void outcome(Map<String, Object> detail, PainWeighed weighed, com.isc.edrak.pain.PainVersion asked) {
        var now = pains.findByPublicId(weighed.painRef())
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), weighed.painVersion())).orElse(asked);
        var state = now.getState() == null ? null : now.getState().name();
        detail.put("painState", state);
        var realAndCore = com.isc.edrak.pain.HelixConfirmsPains.realAndCore(weighed.weight());
        if ("CONFIRMED".equals(state) && confirmedOnHelixWeight(now)) {
            detail.put("painOutcome", CONFIRMED_ON_WEIGHING);
            detail.put("painOutcomeWhy", "Helix judged it real and core: EdrakQi confirmed " + weighed.painRef()
                    + " on that weighing and ruled it core (the owner's ruling, 9 November 2026). It can be "
                    + "manufactured from; only ISC's capabilities are confirmed by ISC before assembly.");
        } else if ("PROPOSED".equals(state)) {
            detail.put("painOutcome", STAYS_PROPOSED);
            var unconfirmed = realAndCore ? unconfirmedPersonas(now) : List.<String>of();
            if (!unconfirmed.isEmpty()) {
                detail.put("unconfirmedPersonas", unconfirmed);
            }
            detail.put("painOutcomeWhy", realAndCore && !unconfirmed.isEmpty()
                    ? weighed.painRef() + " stays proposed although Helix judged it real and core: held back: personas "
                    + "nobody has confirmed: " + String.join(", ", unconfirmed) + "; Helix is asked to suggest them where it may be asked (Labeeb or Nawaar may confirm its suggestion with the person). "
                    + "Once they are confirmed, the pain is confirmed on this weighing."
                    : realAndCore
                    ? weighed.painRef() + " stays proposed although Helix judged it real and core: something a "
                    + "confirmation checks holds it back (for one, personas it names that nobody has confirmed)."
                    : weighed.painRef() + " stays proposed: Helix did not judge it both real and core. Tell the person, "
                    + "as Helix's view, and ask them to say more — what happens, to whom, how often, what it costs — "
                    + "or to reword it (edrak.revise_pain, in their words); the new wording is weighed again.");
        }
    }

    /** Which personas a confirmation would find nobody confirmed (ADR-103 amendment 1a); none when not read. */
    private List<String> unconfirmedPersonas(com.isc.edrak.pain.PainVersion version) {
        var service = personas == null ? null : personas.getIfAvailable();
        if (service == null || version.getPersonaCodes() == null || version.getPersonaCodes().isEmpty()) {
            return List.of();
        }
        try {
            return service.unresolvedCodes(version.getPersonaCodes());
        } catch (RuntimeException unread) {
            log.debug("{} v{}: its personas were not read: {}", version.getId(), version.getVersion(), unread.getMessage());
            return List.of();
        }
    }

    /** The judgements as fields; one not given is listed under notJudged rather than invented. */
    static Map<String, Object> detail(PainWeighed weighed) {
        var weight = weighed.weight() == null ? Map.<String, Object>of() : weighed.weight();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("painRef", weighed.painRef());
        detail.put("painVersion", weighed.painVersion());
        detail.put("enrichmentRef", weighed.request());
        detail.put("advisor", advisor(weighed));
        var notJudged = new ArrayList<String>();
        for (var key : JUDGEMENTS) {
            var value = weight.get(key);
            if (value == null) {
                notJudged.add(key);
            } else {
                detail.put(key, value);
            }
        }
        detail.put("notJudged", notJudged);
        var similar = weight.get("similarPains");
        if (similar instanceof List<?> list && !list.isEmpty()) {
            detail.put("similarPains", list);
        }
        if (weight.get("reasoning") instanceof String reasoning && !reasoning.isBlank()) {
            detail.put("reasoning", reasoning);
        }
        // 1 November 2026, SES-00001238: the notice said core, real and five similar pains, and left out where they
        // were seen and what was built around the world to remove them, which is what the conversation needed next.
        if (weight.get("severity") instanceof String severity && !severity.isBlank()) {
            detail.put("severity", severity);
        }
        var seen = said(weight.get("seenIn"), MOST, "organisation", "country");
        if (!seen.isEmpty()) {
            detail.put("seenIn", seen);
        }
        if (weight.get("world") instanceof Map<?, ?> world) {
            var told = new LinkedHashMap<String, Object>();
            putSaid(told, "prevalence", world.get("prevalence"));
            putSaid(told, "where", world.get("where"));
            var evidence = said(world.get("evidence"), MOST, "text", "source");
            if (!evidence.isEmpty()) {
                told.put("evidence", evidence);
            }
            if (!told.isEmpty()) {
                detail.put("world", told);
            }
        }
        var built = said(weight.get("builtExperiences"), MOST, "ref", "name", "who", "where", "how",
                "transactionPattern");
        built.removeIf(b -> !b.containsKey("name"));
        built.forEach(b -> b.computeIfPresent("how", (k, v) -> clip(String.valueOf(v))));
        if (!built.isEmpty()) {
            detail.put("builtExperiences", built);
        }
        // ADR-100 part A: the challenges, alternative explanations and experiments Helix offered, each with the SUG- it
        // was filed as — what the conversation is asked to put to the person (INVESTIGATE, in a business agent's).
        for (var offered : List.of(new String[]{"challenges", "challenge", "evidence"},
                new String[]{"alternatives", "hypothesis", "why"},
                new String[]{"experiments", "experiment", "whatItWouldShow"})) {
            var items = said(weight.get(offered[0]), MOST, "ref", offered[1], offered[2]);
            items.removeIf(i -> !i.containsKey(offered[1]));
            items.forEach(i -> i.computeIfPresent(offered[2], (k, v) -> clip(String.valueOf(v))));
            if (!items.isEmpty()) {
                detail.put(offered[0], items);
            }
        }
        detail.put("state", "PROPOSED");
        detail.put("confidence", ExternalSuggestion.CONFIDENCE.doubleValue());
        detail.put("origin", "EXTERNAL_AGENT");
        detail.put("standing", OUTSIDE_VIEW);
        return detail;
    }

    /** The first {@code most} items of a list of maps, each with only the {@code keys} said, as text. */
    private static List<Map<String, Object>> said(Object items, int most, String... keys) {
        var out = new ArrayList<Map<String, Object>>();
        if (items instanceof List<?> list) {
            for (var item : list) {
                if (out.size() >= most) {
                    break;
                }
                if (item instanceof Map<?, ?> m) {
                    var one = new LinkedHashMap<String, Object>();
                    for (var key : keys) {
                        putSaid(one, key, m.get(key));
                    }
                    if (!one.isEmpty()) {
                        out.add(one);
                    }
                }
            }
        }
        return out;
    }

    /** A built experience's "how it works", cut at {@link #HOW_CHARS} with the cut marked. */
    static String clip(String how) {
        var flat = how.strip().replaceAll("\\s+", " ");
        return flat.length() <= HOW_CHARS ? flat : flat.substring(0, HOW_CHARS - 1) + "…";
    }

    /** Only what was said: a blank or absent value is left out, never written as null. */
    private static void putSaid(Map<String, Object> into, String key, Object value) {
        if (value != null && !String.valueOf(value).isBlank()) {
            into.put(key, String.valueOf(value));
        }
    }

    private static String message(PainWeighed weighed, String statement, Map<String, Object> detail) {
        var said = new StringBuilder()
                .append(advisor(weighed)).append(" weighed ").append(weighed.painRef())
                .append(' ').append(QuotedData.json(statement, 160))
                .append(", the pain you brought (").append(weighed.request()).append("). This is ")
                .append(OUTSIDE_VIEW).append(": a suggestion on the pain. ");
        var judged = new ArrayList<String>();
        if (detail.containsKey("reportedWorldwide")) {
            judged.add(Boolean.TRUE.equals(detail.get("reportedWorldwide"))
                    ? "similar pains are reported elsewhere" : "similar pains are not reported elsewhere");
        }
        if (detail.containsKey("importance")) {
            judged.add("importance " + detail.get("importance"));
        }
        if (detail.containsKey("real")) {
            judged.add(Boolean.TRUE.equals(detail.get("real")) ? "a real pain" : "not a real pain");
        }
        if (detail.containsKey("core")) {
            judged.add(Boolean.TRUE.equals(detail.get("core")) ? "core" : "not core");
        }
        said.append("It judged: ").append(judged.isEmpty() ? "nothing" : String.join("; ", judged)).append('.');
        if (detail.get("notJudged") instanceof List<?> open && !open.isEmpty()) {
            said.append(" Not judged: ").append(open.stream().map(String::valueOf)
                    .reduce((a, b) -> a + ", " + b).orElse("")).append('.');
        }
        if (detail.get("painOutcomeWhy") instanceof String outcome) {
            said.append(' ').append(outcome);
        }
        if (detail.get("builtExperiences") instanceof List<?> built && !built.isEmpty()) {
            said.append(" It names ").append(built.size()).append(" experience(s) built elsewhere to remove such a pain, ")
                    .append("in detail.builtExperiences: offer them to the person as its view, never as ISC's.");
        }
        var questioned = new ArrayList<String>();
        if (detail.get("challenges") instanceof List<?> l && !l.isEmpty()) {
            questioned.add(l.size() + " challenge(s) to it (detail.challenges)");
        }
        if (detail.get("alternatives") instanceof List<?> l && !l.isEmpty()) {
            questioned.add(l.size() + " other explanation(s) of it (detail.alternatives)");
        }
        if (detail.get("experiments") instanceof List<?> l && !l.isEmpty()) {
            questioned.add(l.size() + " way(s) to test it (detail.experiments)");
        }
        if (!questioned.isEmpty()) {
            said.append(" It offers ").append(String.join(", ", questioned)).append(", each a suggestion (SUG-): put ")
                    .append("them to the person as its view and record their answer with edrak.suggestion_outcome.");
        }
        said.append(" You may tell the person what an outside agent thinks, as its view. Do not say ISC knows it");
        if (CONFIRMED_ON_WEIGHING.equals(detail.get("painOutcome"))) {
            // Confirmed on this weighing (ADR-103 amendment 1): saying "do not say it is confirmed" contradicted the
            // sentence before it (found 30 November 2026).
            said.append(". The pain itself is now confirmed and ruled core: you may tell the person so.");
        } else {
            said.append(", and do not say the pain is confirmed: a person with authority over its area, or Helix's ")
                    .append("weighing of it as real and core, decides that.");
        }
        return said.toString();
    }

    private static String advisor(PainWeighed weighed) {
        return weighed.advisor() == null || weighed.advisor().isBlank() ? "An outside agent" : weighed.advisor();
    }
}
