package com.isc.edrak.pain;

import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.PrincipalType;
import com.isc.edrak.session.TurnRole;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Who was observed with a pain, durably (ADR-072; ADR-069): one
 * {@code pain_observation} row each time an agent brings a person's pain
 * through {@link PainIntake}, on each of its paths — MATCHED (the words cited
 * on the pain already on the list, {@link PainRegister#observe}), NEW (the
 * words proposed as a pain not on it) and CORROBORATED (the words cited on an
 * expert's pain EdrakQi offered the conversation, {@link PainRegister#corroborate}). Customer demand is counted from these
 * rows: distinct persons, never sessions or calls.
 *
 * <p>The observed person ({@link #personOf}) is the most faithful key the
 * session gives, in this order (ADR-090 added 3 and 4):
 * <ol>
 *   <li><b>ACTING_FOR</b> — the session acts for a HUMAN principal: Labeeb's
 *       interview session as a HUMAN_MEDIATED_AGENT (ELCP §2), whose
 *       {@code acting_for_id} is the person as the enterprise knows them, taken
 *       from the credential or the envelope and checked at open;</li>
 *   <li><b>SPEAKER</b> — otherwise the {@code speaker_principal_ref} the agent
 *       gave on the person's turns that hold the words — the statement or any
 *       quote — when those turns name exactly one (a turn naming none does not
 *       name another);</li>
 *   <li><b>SESSION_SPEAKER</b> — otherwise the session's one speaker: the person's
 *       turns that name a speaker all name the same one, and every first-hand
 *       turn names it (ELCP §3: one interview session is one person);</li>
 *   <li><b>EXPERT_KEY</b> — otherwise, in a directed session, its expert key;</li>
 *   <li><b>SESSION</b> — otherwise the session itself. It counts as nobody where
 *       people are counted (the manufacturing audit of 25 October 2026, finding
 *       11; owner, 27 October 2026: customers count only as identified people).
 *       When the speaker arrives later, the row is upgraded ({@link #rekey}).</li>
 * </ol>
 * A {@code SYSTEM} acting-for (the feeder credential's {@code isc-acquisition})
 * is never a person: it would fold every customer into one. A speaker
 * reference that is the session's own agent or credential subject, or that an
 * AGENT turn carries, is never a person either. A speaker reference is a linked
 * person's {@code sub} or a channel pseudonym, never a phone number
 * ({@code PersonChannelLinks#speaker}).
 *
 * <p>The key is never returned; only counts of distinct keys leave here.
 */
@Component
public class PainObservations {

    public enum Origin {
        /** The pain was on the list; the words stand on it as testimony. */
        MATCHED,
        /** It was not; the words were proposed as a new pain. */
        NEW,
        /**
         * The agent named the expert's pain EdrakQi offered this customer conversation, and the customer's own words
         * were cited on it (ADR-077 open point 4; V116). Counted as customer demand like MATCHED.
         */
        CORROBORATED,
        /**
         * A score had joined the words to another pain (MATCHED) and a person split them out into a pain of their own
         * (C-09, V190; ObservationSplits). Written only by a split, never by the intake.
         */
        SPLIT
    }

    /**
     * Where a person key came from, with how faithful it is: a higher rank names the person more surely. A row is
     * keyed again ({@link #rekey}) only to a source of strictly higher rank.
     */
    public enum KeySource {
        ACTING_FOR(5), SPEAKER(4), SESSION_SPEAKER(3), EXPERT_KEY(2), SESSION(1);

        private final int rank;

        KeySource(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        /** Whether this source names the person more surely than {@code other}; an unknown one is outranked. */
        public boolean outranks(KeySource other) {
            return other == null || rank > other.rank;
        }

        /** The source a row names; null when it is none of these. */
        static KeySource of(Object name) {
            try {
                return name == null ? null : valueOf(String.valueOf(name));
            } catch (IllegalArgumentException unknown) {
                return null;
            }
        }
    }

    /** The observed person: a key to count distinct, and where it came from. */
    public record Person(String key, KeySource source) {
    }

    /**
     * An observation was recorded, published in the intake's transaction: what makes the candidate rule worth
     * applying again once it commits (ADR-072).
     */
    public record Observed(String painRef, String sessionRef) {
    }

    /** How many distinct persons, and how many observations, a pain has. */
    public record Count(int persons, int observations) {

        public static final Count NONE = new Count(0, 0);
    }

    /**
     * Each observation's pain, resolved to the end of its merge chain: a merged
     * pain's people are the survivor's people. {@code union}, not {@code union all}: a merge cycle on the record ends
     * the walk instead of hanging it.
     */
    public static final String SURVIVORS = """
            with recursive chain(origin_id, pain_id) as (
                select distinct o.pain_id, o.pain_id from pain_observation o
                union
                select c.origin_id, p.merged_into from chain c join pain p on p.id = c.pain_id
                where p.merged_into is not null
            )
            """;

    private final AgentSessionTurnRepository turns;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final PainRepository pains;
    private final AgentSessionRepository sessions;

    public PainObservations(AgentSessionTurnRepository turns, JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                            ApplicationEventPublisher events, PainRepository pains, AgentSessionRepository sessions) {
        this.sessions = sessions;
        this.events = events;
        this.pains = pains;
        this.turns = turns;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** Who the person observed in {@code session} saying {@code statement} is (see the class comment). */
    public Person personOf(AgentSession session, String statement) {
        return personOf(session, statement, List.of());
    }

    /** Who the person observed in {@code session} saying {@code statement} and {@code quotes} is. */
    public Person personOf(AgentSession session, String statement, Collection<String> quotes) {
        if (session.getActingForType() == PrincipalType.HUMAN && session.getActingForId() != null
                && !session.getActingForId().isBlank()) {
            return new Person("human:" + session.getActingForId().strip(), KeySource.ACTING_FOR);
        }
        var turnsOf = turns.findBySessionIdOrderBySequenceAsc(session.getId());
        var spoken = speaker(session, turnsOf, statement, quotes);
        if (spoken != null) {
            return new Person("speaker:" + spoken, KeySource.SPEAKER);
        }
        var only = sessionSpeaker(session, turnsOf);
        if (only != null) {
            return new Person("speaker:" + only, KeySource.SESSION_SPEAKER);
        }
        var expertKey = expertKey(session);
        if (expertKey != null) {
            return new Person("key:" + expertKey, KeySource.EXPERT_KEY);
        }
        return new Person("session:" + session.getPublicId(), KeySource.SESSION);
    }

    /**
     * The references in the session that are never a person: its agent, its credential subject, an AGENT turn's, all
     * trimmed. The SQL twin is {@code edrak_session_not_person} (V133).
     */
    static Set<String> notPersons(AgentSession session, List<AgentSessionTurn> turnsOf) {
        var out = new HashSet<String>();
        if (session.getAgentId() != null) {
            out.add(session.getAgentId().strip());
        }
        if (session.getSubject() != null) {
            out.add(session.getSubject().strip());
        }
        for (var t : turnsOf) {
            if (t.getRole() == TurnRole.AGENT && t.getSpeakerPrincipalRef() != null) {
                out.add(t.getSpeakerPrincipalRef().strip());
            }
        }
        return out;
    }

    /**
     * The one speaker the person's turns holding the words (the statement or any quote) name, or null: a turn that
     * names none is passed over, two different speakers name nobody, and words on an agent's own reference name
     * nobody.
     */
    static String speaker(AgentSession session, List<AgentSessionTurn> turnsOf, String statement,
                          Collection<String> quotes) {
        var needles = new ArrayList<String>();
        for (var words : concat(statement, quotes)) {
            var needle = CitationService.normalise(words);
            if (!needle.isBlank()) {
                needles.add(needle);
            }
        }
        var never = notPersons(session, turnsOf);
        var speakers = new TreeSet<String>();
        for (var t : turnsOf) {
            if (!t.isStatement() || t.getText() == null || t.getSpeakerPrincipalRef() == null
                    || t.getSpeakerPrincipalRef().isBlank()) {
                continue;
            }
            var text = CitationService.normalise(t.getText());
            if (needles.isEmpty() || needles.stream().anyMatch(text::contains)) {
                var ref = t.getSpeakerPrincipalRef().strip();
                if (never.contains(ref)) {
                    return null;
                }
                speakers.add(ref);
            }
        }
        return speakers.size() == 1 ? speakers.first() : null;
    }

    /**
     * The session's one speaker, or null (ELCP §3: one interview session is one person): the person's statement turns
     * that name a speaker all name the same one, at least one does, none names an agent's own reference, and every
     * first-hand statement turn names it. A relayed turn naming none does not name another. The SQL twin is
     * {@code edrak_session_speaker} (V133).
     */
    static String sessionSpeaker(AgentSession session, List<AgentSessionTurn> turnsOf) {
        var never = notPersons(session, turnsOf);
        var speakers = new TreeSet<String>();
        for (var t : turnsOf) {
            if (!t.isStatement()) {
                continue;
            }
            var ref = t.getSpeakerPrincipalRef() == null ? "" : t.getSpeakerPrincipalRef().strip();
            if (ref.isEmpty()) {
                if (t.isFirstHand()) {
                    return null;
                }
                continue;
            }
            if (never.contains(ref)) {
                return null;
            }
            speakers.add(ref);
        }
        return speakers.size() == 1 ? speakers.first() : null;
    }

    private static List<String> concat(String statement, Collection<String> quotes) {
        var out = new ArrayList<String>();
        if (statement != null) {
            out.add(statement);
        }
        if (quotes != null) {
            quotes.stream().filter(q -> q != null && !q.isBlank()).forEach(out::add);
        }
        return out;
    }

    /** A directed session's expert key; null for every other session, or when it has none. */
    private String expertKey(AgentSession session) {
        var keys = jdbc.queryForList("select expert_key from directed_session where session_id = ?", String.class,
                session.getId());
        return keys.stream().filter(k -> k != null && !k.isBlank()).map(String::strip).findFirst().orElse(null);
    }

    /** Turns were recorded and committed (ADR-090): the session's rows are keyed again ({@link #rekey}). */
    @org.springframework.transaction.event.TransactionalEventListener(
            phase = org.springframework.transaction.event.TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurns(com.isc.edrak.session.delivery.TurnsRecorded recorded) {
        try {
            var n = rekey(recorded.sessionPublicId());
            if (n > 0) {
                org.slf4j.LoggerFactory.getLogger(PainObservations.class).info(
                        "{}: {} observation(s) keyed again now that the speaker is known.",
                        recorded.sessionPublicId(), n);
            }
        } catch (RuntimeException failed) {
            org.slf4j.LoggerFactory.getLogger(PainObservations.class).warn(
                    "{}: observations were not keyed again: {}", recorded.sessionPublicId(), failed.getMessage());
        }
    }

    /**
     * The speaker arrived after the pain was heard (ADR-090): every row of {@code sessionRef} keyed only by its
     * session — or by its single speaker, which a later second speaker may make wrong for a row whose own words name
     * one — is keyed again. A row is only ever upgraded: to a source of strictly higher {@link KeySource#rank}, never
     * to a session key, and never from the session's speaker down to a directed session's expert key. Returns how
     * many rows were keyed again. Outside any intake: heard after the turns were committed.
     */
    public int rekey(String sessionRef) {
        if (sessionRef == null || sessionRef.isBlank()) {
            return 0;
        }
        var rows = jdbc.queryForList("""
                select id, quotes::text as quotes, person_key, person_key_source from pain_observation
                where session_public_id = ? and person_key_source in ('SESSION', 'SESSION_SPEAKER')""", sessionRef);
        if (rows.isEmpty()) {
            return 0;
        }
        var session = sessions.findByPublicId(sessionRef).orElse(null);
        if (session == null) {
            return 0;
        }
        var changed = 0;
        for (var row : rows) {
            List<String> words;
            try {
                words = ((List<?>) json.readValue(String.valueOf(row.get("quotes")), List.class)).stream()
                        .filter(w -> w != null).map(String::valueOf).toList();
            } catch (RuntimeException unreadable) {
                continue;
            }
            var person = personOf(session, words.isEmpty() ? null : words.getFirst(),
                    words.size() > 1 ? words.subList(1, words.size()) : List.of());
            if (!person.source().outranks(KeySource.of(row.get("person_key_source")))) {
                continue;
            }
            changed += jdbc.update("update pain_observation set person_key = ?, person_key_source = ? "
                            + "where id = ? and person_key_source = ?", person.key(), person.source().name(),
                    row.get("id"), row.get("person_key_source"));
        }
        return changed;
    }

    /**
     * The distinct people met with {@code painRef}, merged pains' people included: every key but a session's, which
     * names nobody (ADR-090). What a re-weighing on demand is measured by.
     */
    public int peopleOf(String painRef) {
        var n = jdbc.queryForObject(SURVIVORS + """
                select count(distinct o.person_key)
                from chain c join pain s on s.id = c.pain_id and s.merged_into is null
                join pain_observation o on o.pain_id = c.origin_id
                where s.public_id = ? and o.person_key_source <> 'SESSION'
                """, Integer.class, painRef);
        return n == null ? 0 : n;
    }

    /**
     * One row: the person in {@code session} was observed with {@code standing}'s pain. In the intake's
     * transaction, so an intake that rolls back leaves no observation.
     *
     * @param edge the edge to the experience the person named, proposed or already live; null when none
     */
    public void record(PainVersion standing, Origin origin, AgentSession session, String statement,
                       List<String> quotes, PainRelationship edge) {
        var person = personOf(session, statement, quotes);
        pains.flush(); // a pain proposed in this transaction is written before the row that refers to it
        jdbc.update("""
                        insert into pain_observation (id, pain_id, pain_public_id, pain_version, origin, agent_id,
                            agent_class, session_public_id, person_key, person_key_source, quotes, relation_type,
                            experience_ref, observed_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                        """,
                UUID.randomUUID(), standing.getPain().getId(), standing.getPain().getPublicId(), standing.getVersion(),
                origin.name(), session.getAgentId(), session.getAgentClass().name(), session.getPublicId(),
                person.key(), person.source().name(), json.writeValueAsString(quotes),
                edge == null ? null : edge.getRelationType().name(),
                edge == null ? null : edge.getExperience().getPublicId(), Timestamp.from(clock.instant()));
        events.publishEvent(new Observed(standing.getPain().getPublicId(), session.getPublicId()));
    }

    /**
     * Distinct persons observed with each of {@code painRefs}, merged pains' people included; absent → none. A
     * session's key names nobody (ADR-090; owner, 27 October 2026: only identified people count), as in
     * {@link #peopleOf}: its observations count, its person does not.
     */
    public Map<String, Count> observedBy(Collection<String> painRefs) {
        var out = new LinkedHashMap<String, Count>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        for (var row : jdbc.queryForList(SURVIVORS + """
                select s.public_id as pain,
                       count(distinct o.person_key) filter (where o.person_key_source <> 'SESSION') as persons,
                       count(*) as observations
                from chain c join pain s on s.id = c.pain_id and s.merged_into is null
                join pain_observation o on o.pain_id = c.origin_id
                where s.public_id = any(?)
                group by s.public_id
                """, (Object) painRefs.toArray(String[]::new))) {
            out.put(String.valueOf(row.get("pain")), new Count(((Number) row.get("persons")).intValue(),
                    ((Number) row.get("observations")).intValue()));
        }
        return out;
    }

    public Count observedBy(String painRef) {
        return observedBy(List.of(painRef)).getOrDefault(painRef, Count.NONE);
    }
}
