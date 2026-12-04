package com.isc.edrak.session.continuity;

import com.isc.edrak.common.Classification;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.SessionRefusedException;
import com.isc.edrak.session.settled.ConversationDigest;
import com.isc.edrak.session.settled.DigestStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A new conversation continues an earlier one, or an experience (ADR-104; owner, 17 November 2026: <em>"how to resume
 * working on the same experience for better enhancement?"</em>).
 *
 * <p>A CLOSING or CLOSED session is never reopened: its transcript is evidence (ADR-067). What it settled, and the
 * experiences it worked on, are carried into the new conversation instead. The earlier session is read and nothing
 * is written to it.
 *
 * <ul>
 *   <li><b>What was settled</b>: its digest's answered and undecided points, within the new session's clearance,
 *       copied into the new session's digest before its first turn, at sequence 0 and with each turn ref prefixed by
 *       the session it was settled in ({@code SES-00001294#msg-…}). Open contradictions and the last open question
 *       are moments of the earlier conversation and are not carried.</li>
 *   <li><b>The experiences</b>: the one named, and those the earlier session proposed, named in its pains or
 *       solutions, or touched — at most {@link #MAX_EXPERIENCES}, readable at the new session's clearance, with a
 *       PROPOSED or CONFIRMED version. They are in play for the agenda from the first sync (ADR-088).</li>
 * </ul>
 *
 * <p>An agent continues only its own conversations, and never one that belonged to another principal.
 */
@Component
public class Continuation {

    /** The key in the session's context. */
    public static final String CONTEXT_KEY = "continues";
    /** The most experiences one conversation continues. */
    static final int MAX_EXPERIENCES = 5;
    /** The separator between the session a carried point was settled in and its own turn ref. */
    public static final String REF_SEPARATOR = "#";

    private static final Set<String> LIVE = Set.of("PROPOSED", "CONFIRMED");

    /** What the agent asked to continue; either may be null. */
    public record Continues(String session, String experience) {
        public Continues {
            session = session == null || session.isBlank() ? null : session.strip();
            experience = experience == null || experience.isBlank() ? null : experience.strip();
        }

        public boolean any() {
            return session != null || experience != null;
        }
    }

    /** An experience continued: its ref, the name and state of its latest live version. */
    public record Experience(String ref, String name, String state) {
    }

    /** What was checked, before the new session is saved: carried once it is. */
    public record Plan(AgentSession earlier, List<Experience> experiences) {
    }

    private final AgentSessionRepository sessions;
    private final DigestStore digests;
    private final JdbcTemplate jdbc;

    public Continuation(AgentSessionRepository sessions, DigestStore digests, JdbcTemplate jdbc) {
        this.sessions = sessions;
        this.digests = digests;
        this.jdbc = jdbc;
    }

    /** ADR-106: an agent whose conversations EdrakQi does not read is carried no settled points. Null in a unit test. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    /**
     * Checks what {@code session} (not yet saved) may continue.
     *
     * @return the plan, or null when nothing was asked
     * @throws SessionRefusedException naming why, when it may not
     */
    public Plan check(Continues continues, AgentSession session) {
        if (continues == null || !continues.any()) {
            return null;
        }
        var clearance = clearanceOf(session);
        AgentSession earlier = null;
        if (continues.session() != null) {
            earlier = sessions.findByPublicId(continues.session()).orElseThrow(() -> new SessionRefusedException(
                    "continuesSession " + continues.session() + " is not a conversation EdrakQi holds. Name the SES- id "
                            + "an earlier relationship_open returned to you (ADR-104)."));
            if (!earlier.getAgentId().equals(session.getAgentId())) {
                // Said the same as a missing one: whether another agent's conversation exists is not this agent's to learn.
                throw new SessionRefusedException("continuesSession " + continues.session() + " is not a conversation "
                        + "EdrakQi holds with agent '" + session.getAgentId() + "'. An agent continues only its own "
                        + "conversations (ADR-104).");
            }
            var before = earlier.getOwningPrincipal();
            var now = session.getOwningPrincipal();
            if (before != null && now != null && !before.equals(now)) {
                throw new SessionRefusedException("continuesSession " + continues.session() + " was held for another "
                        + "principal than this conversation is. What one business settled is never carried into "
                        + "another's conversation (ADR-104, ADR-049).");
            }
        }
        var experiences = new LinkedHashMap<String, Experience>();
        if (continues.experience() != null) {
            var named = experience(continues.experience(), clearance);
            if (named == null) {
                throw new SessionRefusedException("continuesExperience " + continues.experience() + " is not an "
                        + "experience you may read. Name an EXP- ref edrak.recall_experience or a proposal returned to "
                        + "you (ADR-104).");
            }
            if (!LIVE.contains(named.state())) {
                throw new SessionRefusedException("continuesExperience " + continues.experience() + " was "
                        + named.state() + ": there is nothing left to enhance. Propose the experience again with "
                        + "edrak.propose_experience if the person still wants it (ADR-104).");
            }
            experiences.put(named.ref(), named);
        }
        if (earlier != null) {
            for (var ref : experiencesOf(earlier)) {
                if (experiences.size() >= MAX_EXPERIENCES) {
                    break;
                }
                var e = experiences.containsKey(ref) ? null : experience(ref, clearance);
                if (e != null && LIVE.contains(e.state())) {
                    experiences.put(ref, e);
                }
            }
        }
        return new Plan(earlier, List.copyOf(experiences.values()));
    }

    /**
     * Carries the plan into {@code session}, now saved: the earlier conversation's settled points into its digest.
     *
     * @return what the agent is told, kept in the session's context under {@link #CONTEXT_KEY}
     */
    public Map<String, Object> carry(AgentSession session, Plan plan) {
        var told = new LinkedHashMap<String, Object>();
        var points = List.<ConversationDigest.Point>of();
        var undecided = List.<ConversationDigest.Point>of();
        if (plan.earlier() != null) {
            told.put("session", plan.earlier().getPublicId());
            told.put("sessionState", plan.earlier().getState().name());
            // Owner, 3 December 2026 ("stop the summary"): no summary for an agent EdrakQi does not read, so none is
            // carried into its new conversation either; the experiences it continues still are.
            var stored = com.isc.edrak.session.ConversationReading.off(reading, session) ? null
                    : digests.load(plan.earlier().getId()).orElse(null);
            if (stored != null) {
                var clearance = clearanceOf(session);
                var from = plan.earlier().getPublicId();
                points = stored.digest().points().stream().filter(p -> readable(p, clearance))
                        .map(p -> carried(p, from)).toList();
                undecided = stored.digest().undecided().stream().filter(p -> readable(p, clearance))
                        .map(p -> carried(p, from)).toList();
            }
            if (!points.isEmpty() || !undecided.isEmpty()) {
                digests.save(session.getId(), 0, new ConversationDigest(points, undecided, List.of(), null, 0),
                        "CUES");
            }
        }
        told.put("experiences", plan.experiences().stream().map(e -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("ref", e.ref());
            m.put("name", e.name());
            m.put("state", e.state());
            return (Map<String, Object>) m;
        }).toList());
        told.put("carriedPoints", points.size());
        told.put("carriedUndecided", undecided.size());
        return told;
    }

    /** The experiences a session continues, as its context records them (ADR-104); none when it continues nothing. */
    public static List<String> experiencesOf(Map<String, Object> context) {
        if (context == null || !(context.get(CONTEXT_KEY) instanceof Map<?, ?> continues)
                || !(continues.get("experiences") instanceof List<?> list)) {
            return List.of();
        }
        var out = new ArrayList<String>();
        for (var e : list) {
            if (e instanceof Map<?, ?> m && m.get("ref") instanceof String ref && !ref.isBlank()) {
                out.add(ref);
            }
        }
        return List.copyOf(out);
    }

    /** A point of the earlier conversation, as the new one's foundation. */
    static ConversationDigest.Point carried(ConversationDigest.Point p, String from) {
        var refs = p.turnRefs().stream().map(r -> r.startsWith("SES-") && r.contains(REF_SEPARATOR) ? r
                : from + REF_SEPARATOR + r).toList();
        return new ConversationDigest.Point(p.question(), p.answer(), refs, p.topic(), p.classification(), 0, 0,
                p.askedAgain());
    }

    /** The experiences the earlier session worked on, in the order it met them. */
    private List<String> experiencesOf(AgentSession earlier) {
        var id = earlier.getPublicId();
        var out = new LinkedHashSet<String>();
        out.addAll(experiencesOf(earlier.getContext()));
        out.addAll(jdbc.queryForList("""
                select result_public_id from tool_invocation where session_public_id = ?
                   and tool_name = 'edrak.propose_experience' and result_public_id like 'EXP-%'
                 order by 1""", String.class, id));
        out.addAll(jdbc.queryForList("select distinct experience_ref from pain_observation where session_public_id = ? "
                + "and experience_ref like 'EXP-%' order by 1", String.class, id));
        out.addAll(jdbc.queryForList("select distinct experience_ref from solution_version where session_ref = ? "
                + "and experience_ref like 'EXP-%' order by 1", String.class, id));
        if (earlier.getContext() != null && earlier.getContext().get("touched_objects") instanceof List<?> touched) {
            touched.stream().map(String::valueOf).filter(r -> r.startsWith("EXP-")).forEach(out::add);
        }
        out.removeIf(r -> r == null || r.isBlank());
        return List.copyOf(out);
    }

    /**
     * The experience as {@code clearance} may read it: its latest PROPOSED or CONFIRMED version, else its latest
     * version (so a refusal can name its state); null when it does not exist or is above the clearance.
     */
    private Experience experience(String ref, Classification clearance) {
        var rows = jdbc.queryForList("""
                select v.name, v.state, v.classification from experience e
                  join experience_version v on v.experience_id = e.id
                 where e.public_id = ?
                 order by case when v.state in ('PROPOSED', 'CONFIRMED') then 0 else 1 end, v.version desc
                 limit 1""", ref.strip());
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        try {
            var classification = row.get("classification") == null ? Classification.INTERNAL
                    : Classification.valueOf(String.valueOf(row.get("classification")));
            if (!clearance.isAtLeastAsSensitiveAs(classification)) {
                return null;
            }
        } catch (IllegalArgumentException unknown) {
            return null;
        }
        return new Experience(ref.strip(), (String) row.get("name"), String.valueOf(row.get("state")));
    }

    private static Classification clearanceOf(AgentSession session) {
        return session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
    }

    private static boolean readable(ConversationDigest.Point p, Classification clearance) {
        try {
            return clearance.isAtLeastAsSensitiveAs(p.classification() == null ? Classification.INTERNAL
                    : Classification.valueOf(p.classification()));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }
}
