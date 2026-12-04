package com.isc.edrak.session.unrecorded;

import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.unrecorded.UnrecordedWords.Quote;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * EdrakQi's {@link UnrecordedWordsFinder} (owner, 19 October 2026): what a relationship session's people said that no
 * proposal of the session cites.
 *
 * <p>It reads the session's statement turns (HUMAN turns in the speaker's own words; a sentence EdrakQi composed and
 * the person selected is not testimony) after the watermark ({@link UnrecordedWordsWatermark}), has the
 * {@link UnrecordedWordsReader} find what they carry, and leaves out every quote the record already cites or the
 * prompt already asked about. A quote is cited when a quote of a proposal from this session holds it or lies inside
 * it, word for word after {@link CitationService#normalise}: the pending citations the session's agent wrote while
 * the session was open ({@code object_source_ref}, every proposal kind: pains, transaction patterns, solutions,
 * knowledge, experiences), the pain observations of the session, and the evidence quotes of the transaction patterns
 * and solutions it proposed. A proposal's quote of fewer than three words covers only itself.
 *
 * <p>It never proposes, never sends and never writes anything but its own watermark.
 */
@Component
public class SessionUnrecordedWordsFinder implements UnrecordedWordsFinder {

    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final UnrecordedWordsWatermark watermark;
    private final UnrecordedWordsReader reader;
    private final UnrecordedWordsProperties properties;
    private final JdbcTemplate jdbc;

    public SessionUnrecordedWordsFinder(AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                                        UnrecordedWordsWatermark watermark, UnrecordedWordsReader reader,
                                        UnrecordedWordsProperties properties, JdbcTemplate jdbc) {
        this.sessions = sessions;
        this.turns = turns;
        this.watermark = watermark;
        this.reader = reader;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    @Override
    public List<UnrecordedWords> find(String sessionPublicId) {
        return find(sessionPublicId, q -> false);
    }

    @Override
    public List<UnrecordedWords> find(String sessionPublicId, Predicate<Quote> alreadyPrompted) {
        var session = session(sessionPublicId);
        if (session == null) {
            return List.of();
        }
        var all = turns.findBySessionIdOrderBySequenceAsc(session.getId());
        if (all.isEmpty()) {
            return List.of();
        }
        var upTo = all.getLast().getSequence();
        var was = watermark.claim(session.getId(), upTo);
        var fresh = all.stream().filter(t -> t.getSequence() > was && t.getSequence() <= upTo).toList();
        return look(session, fresh, alreadyPrompted);
    }

    @Override
    public List<UnrecordedWords> findAll(String sessionPublicId, Predicate<Quote> alreadyPrompted) {
        var session = session(sessionPublicId);
        if (session == null) {
            return List.of();
        }
        return look(session, turns.findBySessionIdOrderBySequenceAsc(session.getId()), alreadyPrompted);
    }

    private AgentSession session(String sessionPublicId) {
        if (!Boolean.TRUE.equals(properties.enabled()) || sessionPublicId == null || sessionPublicId.isBlank()) {
            return null;
        }
        return sessions.findByPublicId(sessionPublicId.strip()).orElse(null);
    }

    private List<UnrecordedWords> look(AgentSession session, List<AgentSessionTurn> read,
                                       Predicate<Quote> alreadyPrompted) {
        var heard = read.stream().filter(AgentSessionTurn::isStatement)
                .filter(t -> t.getText() != null && !t.getText().isBlank())
                .map(t -> new HeardTurn(t.getTurnRef(), t.getSequence(), t.getText())).toList();
        if (heard.isEmpty()) {
            return List.of();
        }
        var found = reader.read(session.getPublicId(), heard, domainOf(session), experiencesOf(session));
        var cited = cited(session);
        var seen = new LinkedHashSet<String>();
        var out = new ArrayList<UnrecordedWords>();
        for (var words : found) {
            var quotes = words.quotes().stream()
                    .filter(q -> !covered(q.text(), cited))
                    .filter(q -> alreadyPrompted == null || !alreadyPrompted.test(q))
                    .filter(q -> seen.add(CitationService.normalise(q.text())))
                    .toList();
            if (quotes.isEmpty()) {
                continue;
            }
            out.add(new UnrecordedWords(words.sessionPublicId(), words.kind(), quotes, words.gist(), words.tool(),
                    words.experienceRef(), words.domainCode()));
            if (out.size() >= properties.cap()) {
                break;
            }
        }
        return out;
    }

    /** Whether a proposal's quote holds the words, or lies inside them (when it is three words or more). */
    static boolean covered(String quote, Set<String> cited) {
        var q = CitationService.normalise(quote);
        for (var c : cited) {
            if (c.contains(q) || c.split(" ").length >= SpokenWords.MINIMUM_WORDS && q.contains(c)) {
                return true;
            }
        }
        return false;
    }

    /** Every quote a proposal from this session cites, normalised. */
    private Set<String> cited(AgentSession session) {
        var ref = session.getPublicId();
        var rows = new ArrayList<String>();
        // The seal's own window (CitationService.resolveQuotes): what this agent cited while the session was open.
        var until = session.getClosedAt() == null ? java.time.Instant.now().plus(java.time.Duration.ofDays(1))
                : session.getClosedAt();
        rows.addAll(jdbc.queryForList("""
                select quote from object_source_ref
                 where created_by = ? and quote is not null and created_at >= ? and created_at <= ?
                """, String.class, session.getSubject(), Timestamp.from(session.getOpenedAt()), Timestamp.from(until)));
        rows.addAll(jdbc.queryForList("""
                select q from pain_observation o, jsonb_array_elements_text(o.quotes) q
                 where o.session_public_id = ? and jsonb_typeof(o.quotes) = 'array'
                """, String.class, ref));
        rows.addAll(jdbc.queryForList("""
                select q from transaction_pattern_version v, jsonb_array_elements_text(v.evidence -> 'quotes') q
                 where v.origin_ref = ? and jsonb_typeof(v.evidence -> 'quotes') = 'array'
                """, String.class, ref));
        rows.addAll(jdbc.queryForList("""
                select q from solution_version v, jsonb_array_elements_text(v.evidence -> 'quotes') q
                 where v.session_ref = ? and jsonb_typeof(v.evidence -> 'quotes') = 'array'
                """, String.class, ref));
        var out = new LinkedHashSet<String>();
        for (var r : rows) {
            var n = r == null ? "" : CitationService.normalise(r);
            if (!n.isBlank()) {
                out.add(n);
            }
        }
        return out;
    }

    /** The session's area: the first governed domain of its scope, or null. */
    private static String domainOf(AgentSession session) {
        var scope = session.getDomainScope();
        return scope == null ? null : scope.stream().filter(d -> d != null && !d.isBlank() && !"*".equals(d.strip()))
                .map(String::strip).findFirst().orElse(null);
    }

    /** The experiences the session recalled, cited or proposed (its touched objects named EXP-…). */
    private static Set<String> experiencesOf(AgentSession session) {
        var out = new LinkedHashSet<String>();
        var context = session.getContext();
        if (context != null && context.get("touched_objects") instanceof List<?> objects) {
            objects.stream().map(String::valueOf).filter(o -> o.startsWith("EXP-")).forEach(out::add);
        }
        return out;
    }
}
