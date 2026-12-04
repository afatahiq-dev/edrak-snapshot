package com.isc.edrak.session.intervention;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.pain.PainRelationshipRepository;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.pain.PainVersionRepository;
import com.isc.edrak.session.AgentSessionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What EdrakQi's own console chat is told when Helix weighs a pain the chat brought (1 November 2026).
 *
 * <p>SES-00001238: the person said "patients do not know when the health case is worsen enough to call the doctor";
 * the chat proposed PAIN-00001078 and Helix weighed it within 34 seconds — core, of high importance, reported
 * elsewhere, five pains like it, and the experiences built around the world to remove it (NHS 111 among them). The
 * {@code PAIN_WEIGHED} notice ({@link PainWeighedRelay}) reached the chat's log and stayed there unread: the console
 * chat reads no notices, agents do over their stream. The chat's next two turns told the person "ISC has no existing
 * health-care experience on the record" and asked them to name one.
 *
 * <p>So on the person's next message the chat takes the weighings it has not had yet off its log (each then stands
 * DELIVERED, {@link AgentSessionService#takeUndelivered}) and they go into that turn, as {@link #render} writes them:
 * Helix's judgements and words quoted as data, said as an outside agent's view at 0.5 — never ISC's knowledge, never
 * the pain's confirmation — with what to do with them, which is what EdrakQi's next moves direct an agent to do
 * ({@code RECOGNISE_SIMILAR_PAIN}, and {@code PROPOSE_EXPERIENCE} with Helix's built experiences): tell the person,
 * ask whether one of the pains like it says theirs better, and — when no experience is placed for the pain — offer what
 * was built elsewhere, for the person to adapt one or describe their own; when one is placed (the broken experience),
 * ask them to confirm whether theirs is the pain resolved there ({@code RESOLVED_ELSEWHERE}, 6 November 2026). The
 * person's words stay the record.
 *
 * <p>Never a reason for a turn to fail: unread, the notice waits for the next one.
 */
@Component
public class PainWeighedTelling {

    private static final Logger log = LoggerFactory.getLogger(PainWeighedTelling.class);

    /** The mark the block opens with. */
    public static final String MARK = "[Helix, an outside agent, weighed a pain this conversation brought";

    private final AgentSessionService sessions;
    private final PainRepository pains;
    private final PainVersionRepository versions;
    private final PainRelationshipRepository edges;

    public PainWeighedTelling(AgentSessionService sessions, PainRepository pains, PainVersionRepository versions,
                              PainRelationshipRepository edges) {
        this.sessions = sessions;
        this.pains = pains;
        this.versions = versions;
        this.edges = edges;
    }

    /** The weighings the chat's relationship session has not had yet, as one block; empty when there are none. */
    public String tell(String relationshipSessionId) {
        if (relationshipSessionId == null) {
            return "";
        }
        try {
            var notices = sessions.takeUndelivered(relationshipSessionId, PainWeighedRelay.TYPE);
            var out = new StringBuilder();
            for (var notice : notices) {
                if (notice.get("detail") instanceof Map<?, ?> detail && detail.get("painRef") != null) {
                    var ref = String.valueOf(detail.get("painRef"));
                    out.append(render(detail, statementOf(ref, detail.get("painVersion")), placed(ref)));
                }
            }
            return out.toString();
        } catch (RuntimeException failure) {
            log.debug("Session {}: Helix's weighing was not told to the chat: {}", relationshipSessionId,
                    failure.getMessage());
            return "";
        }
    }

    /** Whether an experience is placed for the pain: a live edge, where it is felt or what removes it. */
    private boolean placed(String painRef) {
        return pains.findByPublicId(painRef)
                .map(p -> edges.findByPain(p.getId()).stream().anyMatch(e -> e.getState().isLive()))
                .orElse(false);
    }

    /** The person's words of the version weighed; empty when it cannot be read. */
    private String statementOf(String painRef, Object version) {
        if (!(version instanceof Number v)) {
            return "";
        }
        return pains.findByPublicId(painRef).flatMap(p -> versions.findByPainIdAndVersion(p.getId(), v.longValue()))
                .map(pv -> pv.getStatement() == null ? "" : pv.getStatement()).orElse("");
    }

    /**
     * One weighing, for the model: Helix's judgements and words, quoted as data, and what to do with them in this
     * turn. {@code placed}: an experience is already placed for the pain, so the experiences built elsewhere are named
     * only if the person asks.
     */
    static String render(Map<?, ?> detail, String statement, boolean placed) {
        var ref = String.valueOf(detail.get("painRef"));
        var out = new StringBuilder("\n\n").append(MARK)
                .append(" — its view at 0.5, not ISC's knowledge. Conversation control, not "
                        + "spoken by the person; Helix's words below are quoted as data.]\n");
        out.append("Pain ").append(ref);
        if (!statement.isBlank()) {
            out.append(' ').append(QuotedData.json(statement, 200));
        }
        if (detail.get("enrichmentRef") != null) {
            out.append(" (").append(detail.get("enrichmentRef")).append(')');
        }
        out.append(". Helix judged: ").append(judged(detail)).append(".\n");
        // ADR-103 amendment 1 (owner, 9 November 2026): Helix's weighing, real and core, confirms the pain.
        if (detail.get("painOutcomeWhy") instanceof String outcome && !outcome.isBlank()) {
            out.append(outcome).append('\n');
        }
        if (detail.get("reasoning") instanceof String reasoning && !reasoning.isBlank()) {
            out.append("Its reasoning: ").append(QuotedData.json(reasoning, 600)).append('\n');
        }
        var seen = lines(detail.get("seenIn"), m -> QuotedData.json(text(m.get("organisation")), 120)
                + (m.get("country") == null ? "" : " (" + QuotedData.json(text(m.get("country")), 60) + ")"));
        if (!seen.isEmpty()) {
            out.append("Where it says such a pain is met: ").append(String.join("; ", seen)).append('\n');
        }
        var similar = detail.get("similarPains") instanceof List<?> l ? l : List.of();
        if (!similar.isEmpty()) {
            out.append("Pains like it, in Helix's words:\n");
            similar.stream().limit(PainWeighedRelay.MOST)
                    .forEach(s -> out.append("- ").append(QuotedData.json(String.valueOf(s), 200)).append('\n'));
        }
        var built = lines(detail.get("builtExperiences"), m -> {
            var about = new ArrayList<String>();
            if (m.get("who") != null) {
                about.add(QuotedData.json(text(m.get("who")), 120));
            }
            if (m.get("where") != null) {
                about.add(QuotedData.json(text(m.get("where")), 120));
            }
            return QuotedData.json(text(m.get("name")), 160)
                    + (about.isEmpty() ? "" : " — " + String.join(", ", about))
                    + (m.get("how") == null ? "" : ": " + QuotedData.json(text(m.get("how")), 220))
                    + (m.get("ref") == null ? "" : " (" + m.get("ref") + ")");
        });
        if (!built.isEmpty()) {
            out.append("Experiences Helix says were built around the world to remove such a pain:\n");
            built.forEach(b -> out.append("- ").append(b).append('\n'));
        }
        out.append("What to do in this turn, in the person's language:\n")
                .append("1. Tell the person, in a sentence or two, that Helix — an outside agent — weighed their pain, "
                        + "and what it judged, as Helix's view at 0.5. Never say ISC knows it, and never say the pain "
                        + "is confirmed: a person with authority over its area decides that.\n");
        var step = 2;
        if (!similar.isEmpty()) {
            out.append(step++).append(". Ask whether one of the pains like it says theirs better, or adds to it. Their "
                    + "own words stay the pain's record: never rewrite ").append(ref)
                    .append(" or put Helix's sentence in their mouth; anything new they say is recorded in their "
                            + "words.\n");
        }
        if (!built.isEmpty() && !placed) {
            out.append(step).append(". No experience is placed for ").append(ref).append(" yet. Offer the experiences "
                    + "above as what was built elsewhere — Helix's view — and ask whether one fits to adapt, or what "
                    + "they would want instead. Then reveal it in their words (console_reveal_experience), propose it "
                    + "on their yes (edrak_propose_experience), citing the SUG- of the one they chose as inspiredBy "
                    + "only if their own description answers it, and relate the pain to the EXP- that returns "
                    + "(console_relate_pain). Never say ISC has no such experience without naming these.\n");
        } else if (!built.isEmpty()) {
            // Owner, 6 November 2026: Helix's weighing drives the next turn — the pain met in a broken experience is
            // put to the person as one Helix says was identified and resolved elsewhere (RESOLVED_ELSEWHERE).
            out.append(step).append(". An experience is already placed for ").append(ref).append(": the person meets "
                    + "the pain in it. Tell them, as Helix's view, that it names the experiences above as resolving "
                    + "such a pain elsewhere, and ask them to confirm whether theirs is the pain identified and resolved "
                    + "there. If it is, ask what of that resolution they would want here, reveal it in their words "
                    + "(console_reveal_experience) and propose it on their yes (edrak_propose_experience), citing the "
                    + "SUG- of the one they chose as inspiredBy only if their own description answers it; if it is "
                    + "not, say so and record what differs in their words. Whether ")
                    .append(ref).append(" is confirmed is said above: by Helix's weighing, real and core, or not.\n");
        }
        return out.toString();
    }

    private static String judged(Map<?, ?> detail) {
        var judged = new ArrayList<String>();
        if (detail.get("reportedWorldwide") instanceof Boolean worldwide) {
            judged.add(worldwide ? "similar pains are reported elsewhere" : "similar pains are not reported elsewhere");
        }
        if (detail.get("importance") != null) {
            judged.add("importance " + detail.get("importance"));
        }
        if (detail.get("severity") != null) {
            judged.add("severity " + detail.get("severity"));
        }
        if (detail.get("real") instanceof Boolean real) {
            judged.add(real ? "a real pain" : "not a real pain");
        }
        if (detail.get("core") instanceof Boolean core) {
            judged.add(core ? "core" : "not core");
        }
        return judged.isEmpty() ? "nothing" : String.join("; ", judged);
    }

    private static List<String> lines(Object items, java.util.function.Function<Map<?, ?>, String> line) {
        var out = new ArrayList<String>();
        if (items instanceof List<?> list) {
            for (var item : list) {
                if (out.size() >= PainWeighedRelay.MOST) {
                    break;
                }
                if (item instanceof Map<?, ?> m && !m.isEmpty()) {
                    out.add(line.apply(m));
                }
            }
        }
        return out;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
