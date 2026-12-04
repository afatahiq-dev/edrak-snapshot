package com.isc.edrak.attention;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Everything one conversation filed, for the person who decides it (owner, 1 November 2026: two Nawaar interviews,
 * SES-00001239 and SES-00001240, filed some ninety proposals in an evening — 51 pains, 14 transaction patterns, 13
 * services, 10 knowledge items, 3 solutions, 2 experiences and a persona — every one waiting for the Knowledge Office,
 * scattered over six pages of the console).
 *
 * <p>Read only. Each item names the decision it waits for exactly as the attention board does (its kind, subject and
 * version, who it waits on, what would refuse a confirmation), so the console decides it through the same calls the
 * record's own page makes, as the signed-in person. Nothing here decides, and no item is decidable here that is not
 * decidable there: {@code mayDecide} is the board's own rule (a validator of a function it waits on, or the Knowledge
 * Office), and never true for the person who proposed it.
 *
 * <p>What a conversation filed is read from the record that says so: the proposal's own origin (a pain's, a service's
 * or a pattern's {@code origin_ref}, a solution's {@code session_ref}), the pains the conversation observed, and the
 * proposal tools' idempotency record ({@code tool_invocation}), which is where an experience, a knowledge item or a
 * persona proposed through an agent's session is tied to it. The person's words are the citations stored on each
 * version, with the turns they were spoken in where the version keeps them.
 */
@Service
public class SessionReview {

    /** The kinds, in the order a person decides them: what the conversation is for, then what it rests on. */
    static final List<String> ORDER = List.of("EXPERIENCE", "PAIN", "SOLUTION", "TRANSACTION_PATTERN", "SERVICE",
            "PERSONA", "KNOWLEDGE");

    private static final Pattern DECISION = Pattern.compile("^(PROPOSED|DEFERRED|DEFERRAL_DUE)_(.+)$");

    /** The person's words, verbatim, and the turn they were spoken in where the record keeps it. */
    public record ReviewedQuote(String text, String turnRef) {
    }

    /**
     * One proposal this conversation filed.
     *
     * @param kind           EXPERIENCE · PAIN · SOLUTION · TRANSACTION_PATTERN · SERVICE · PERSONA · KNOWLEDGE
     * @param ref            its public id ({@code PSN-…} for a persona)
     * @param subject        what the decide calls name it by: the ref, or a persona's code
     * @param version        the version this conversation filed
     * @param state          that version's state now
     * @param decision       the attention board's kind for the decision it waits on (PROPOSED_PAIN, DEFERRED_KNOWLEDGE…);
     *                       null when it waits on nobody here (decided, or a later version is the one that waits)
     * @param awaits         the functions that may decide it; empty when anyone with validate may
     * @param blockers       what would refuse a confirmation today, in the board's words
     * @param mayDecide      whether the caller may decide it, by the board's rule
     * @param whyNot         why not, when not: DECIDED, LATER_VERSION, PROPOSED_BY_YOU, NOT_YOURS, NOT_A_VALIDATOR
     * @param experienceRefs the experiences it is placed in or names
     * @param painRefs       the pains it answers (a solution's)
     * @param serviceRefs    the services it names (a pattern's or a solution's)
     */
    public record ReviewedProposal(String kind, String ref, String subject, long version, String state, String title,
                                   String text, List<String> areas, String proposedBy, Instant proposedAt,
                                   String origin, List<ReviewedQuote> quotes, String decision, List<String> awaits,
                                   List<String> blockers, boolean mayDecide, String whyNot,
                                   List<String> experienceRefs, List<String> painRefs, List<String> serviceRefs) {
    }

    /** The conversation and what it filed, with counts by kind and by state. */
    public record ConversationReview(String sessionId, String agentId, String purpose, String sessionState,
                                     List<ReviewedProposal> items, Map<String, Integer> byKind,
                                     Map<String, Integer> byState) {
    }

    private final AgentSessionService sessions;
    private final AttentionService attention;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SessionReview(AgentSessionService sessions, AttentionService attention, JdbcTemplate jdbc, ObjectMapper json) {
        this.sessions = sessions;
        this.attention = attention;
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The same rule the decision itself is refused by (OWN_PROPOSAL), so the page offers only what will go through. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private boolean proposedByYou(Row r, CallerIdentity caller) {
        if (ownProposals != null) {
            return ownProposals.ownProposal(caller, r.ref, r.version, r.proposedBy, r.areas);
        }
        return r.proposedBy != null && r.proposedBy.equals(caller.subject());
    }

    @Transactional(readOnly = true)
    public ConversationReview of(String sessionPublicId, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Reviewing what a conversation filed is a validator's: an agent proposes, "
                    + "and a person decides.");
        }
        var session = sessions.get(sessionPublicId, caller);
        var id = session.getPublicId();

        var rows = new ArrayList<Row>();
        rows.addAll(read("EXPERIENCE", """
                select x.public_id as ref, x.public_id as subject, v.version, v.state, v.name as title,
                       v.intent as text, v.domain_codes as areas, v.created_by as proposed_by, v.created_at as at,
                       v.origin, v.classification, array[x.public_id] as exp_refs, array[]::text[] as pain_refs,
                       array[]::text[] as svc_refs, null::text as evidence
                from experience_version v join experience x on x.id = v.experience_id
                where v.origin_ref = ? or (x.public_id, v.version) in (""" + TOOL + ")", id, id, "edrak.propose_experience"));
        rows.addAll(read("PAIN", """
                select p.public_id as ref, p.public_id as subject, v.version, v.state, v.statement as title,
                       v.felt_by as text, array[v.area_code] as areas, v.proposed_by, v.proposed_at as at, v.origin,
                       v.classification,
                       array(select x.public_id from pain_relationship r join experience x on x.id = r.experience_id
                             where r.pain_id = p.id and r.state in ('PROPOSED', 'CONFIRMED')
                             union select o.experience_ref from pain_observation o
                             where o.pain_id = p.id and o.session_public_id = ? and o.experience_ref is not null)
                           as exp_refs,
                       array[]::text[] as pain_refs, array[]::text[] as svc_refs,
                       (select jsonb_build_object('quotes', jsonb_agg(q)) from pain_observation o,
                               jsonb_array_elements_text(o.quotes) q
                        where o.pain_id = p.id and o.session_public_id = ? and jsonb_typeof(o.quotes) = 'array')::text
                           as evidence
                from pain_version v join pain p on p.id = v.pain_id
                where v.origin_ref = ?
                   or (p.public_id, v.version) in (select pain_public_id, pain_version from pain_observation
                                                   where session_public_id = ?)
                   or (p.public_id, v.version) in (""" + TOOL + ")", id, id, id, id, id, "edrak.propose_pain"));
        rows.addAll(read("SOLUTION", """
                select s.public_id as ref, s.public_id as subject, v.version, v.state, v.title, v.summary as text,
                       array[v.domain_code] as areas, v.proposed_by, v.proposed_at as at, v.origin, v.classification,
                       array_remove(array[v.experience_ref], null) as exp_refs,
                       array_remove(array[v.pain_ref], null) as pain_refs, coalesce(v.service_refs, '{}') as svc_refs,
                       v.evidence::text as evidence
                from solution_version v join solution s on s.id = v.solution_id
                where v.session_ref = ? or (s.public_id, v.version) in (""" + TOOL + ")", id, id, "edrak.propose_solution"));
        rows.addAll(read("TRANSACTION_PATTERN", """
                select t.public_id as ref, t.public_id as subject, v.version, v.state, v.name as title,
                       v.summary as text, v.domain_codes as areas, v.proposed_by, v.proposed_at as at, v.origin,
                       v.classification, coalesce(v.experience_refs, '{}') as exp_refs, array[]::text[] as pain_refs,
                       coalesce(v.service_refs, '{}') as svc_refs, v.evidence::text as evidence
                from transaction_pattern_version v join transaction_pattern t on t.id = v.pattern_id
                where v.origin_ref = ? or (t.public_id, v.version) in (""" + TOOL + ")",
                id, id, "edrak.propose_transaction_pattern"));
        rows.addAll(read("SERVICE", """
                select s.public_id as ref, s.public_id as subject, v.version, v.state, v.name as title,
                       v.description as text, array[s.domain_code] as areas, v.proposed_by, v.proposed_at as at,
                       v.origin, v.classification, coalesce(v.experience_refs, '{}') as exp_refs,
                       array[]::text[] as pain_refs, array[]::text[] as svc_refs, v.evidence::text as evidence
                from business_service_version v join business_service s on s.id = v.service_id
                where v.origin_ref = ? or (s.public_id, v.version) in (""" + TOOL + ")", id, id, "edrak.propose_service"));
        rows.addAll(read("PERSONA", """
                select p.public_id as ref, p.code as subject, v.version, v.state, v.name as title,
                       v.description as text, v.domain_codes as areas, v.created_by as proposed_by, v.created_at as at,
                       null::text as origin, v.classification, array[]::text[] as exp_refs, array[]::text[] as pain_refs,
                       array[]::text[] as svc_refs, null::text as evidence
                from persona_version v join persona p on p.id = v.persona_id
                where (p.public_id, v.version) in (""" + TOOL + ")", id, "edrak.propose_persona"));
        rows.addAll(read("KNOWLEDGE", """
                select e.public_id as ref, e.public_id as subject, v.version, v.state, v.title, v.content as text,
                       v.domain_codes as areas, v.created_by as proposed_by, v.created_at as at, v.origin,
                       v.classification, array[]::text[] as exp_refs, array[]::text[] as pain_refs,
                       array[]::text[] as svc_refs, null::text as evidence
                from knowledge_version v join knowledge_entry e on e.id = v.knowledge_id
                where v.origin_ref = ? or (e.public_id, v.version) in (""" + TOOL + ")", id, id, "edrak.propose_knowledge"));

        // Classification first: what the caller may not read is not named here, as on the board.
        var readable = rows.stream().filter(r -> r.classification == null || caller.mayRead(r.classification)).toList();
        var cited = citations(readable);
        var board = waitingOnTheBoard(caller);
        var fn = caller.function() == null ? "" : caller.function().toUpperCase(java.util.Locale.ROOT);

        var seen = new LinkedHashSet<String>();
        var items = new ArrayList<ReviewedProposal>();
        for (var r : readable) {
            if (!seen.add(r.kind + "|" + r.ref + "|" + r.version)) {
                continue; // filed by its origin and by the tool's record at once: one item
            }
            var quotes = new ArrayList<ReviewedQuote>(cited.getOrDefault(r.ref + "|" + r.version, List.of()));
            for (var q : evidenceQuotes(r.evidence)) {
                if (quotes.stream().noneMatch(x -> x.text().equals(q.text()))) {
                    quotes.add(q);
                }
            }
            var waiting = board.get(r.kind + "|" + r.subject);
            String decision = null;
            List<String> awaits = List.of();
            List<String> blockers = List.of();
            String whyNot = null;
            if (waiting == null) {
                whyNot = "DECIDED";
            } else if (waiting.version() != null && waiting.version() != r.version) {
                // Several open drafts of one object are one decision on the board: the latest. This one is not it.
                whyNot = "LATER_VERSION";
                awaits = waiting.owner();
            } else {
                decision = waiting.kind();
                awaits = waiting.owner() == null ? List.of() : waiting.owner();
                blockers = waiting.blockers() == null ? List.of() : waiting.blockers();
                if (proposedByYou(r, caller)) {
                    whyNot = "PROPOSED_BY_YOU";
                } else if (!awaits.contains(fn) && !"KNOWLEDGE_OFFICE".equals(fn)) {
                    whyNot = "NOT_YOURS";
                }
            }
            items.add(new ReviewedProposal(r.kind, r.ref, r.subject, r.version, r.state, r.title, r.text, r.areas,
                    r.proposedBy, r.at, r.origin, List.copyOf(quotes), decision, awaits, blockers,
                    decision != null && whyNot == null, whyNot, r.expRefs, r.painRefs, r.svcRefs));
        }
        items.sort(java.util.Comparator.comparingInt((ReviewedProposal i) -> ORDER.indexOf(i.kind()))
                .thenComparing(ReviewedProposal::proposedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparing(ReviewedProposal::ref));
        var byKind = new LinkedHashMap<String, Integer>();
        var byState = new LinkedHashMap<String, Integer>();
        for (var i : items) {
            byKind.merge(i.kind(), 1, Integer::sum);
            byState.merge(i.state(), 1, Integer::sum);
        }
        return new ConversationReview(id, session.getAgentId(), session.getPurpose(),
                session.getState() == null ? null : session.getState().name(), List.copyOf(items), byKind, byState);
    }

    /** The proposal tool's own record of what it filed in this session: the idempotency row, per tool. */
    private static final String TOOL = "select result_public_id, result_version from tool_invocation "
            + "where session_public_id = ? and tool_name = ? and result_public_id is not null";

    private record Row(String kind, String ref, String subject, long version, String state, String title, String text,
                       List<String> areas, String proposedBy, Instant at, String origin, Classification classification,
                       List<String> expRefs, List<String> painRefs, List<String> svcRefs, String evidence) {
    }

    private List<Row> read(String kind, String sql, Object... args) {
        return jdbc.query(sql, (rs, n) -> new Row(kind, rs.getString("ref"), rs.getString("subject"),
                rs.getLong("version"), rs.getString("state"), rs.getString("title"), rs.getString("text"),
                strings(rs, "areas"), rs.getString("proposed_by"),
                rs.getTimestamp("at") == null ? null : rs.getTimestamp("at").toInstant(), rs.getString("origin"),
                classification(rs.getString("classification")), strings(rs, "exp_refs"), strings(rs, "pain_refs"),
                strings(rs, "svc_refs"), rs.getString("evidence")), args);
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        var array = rs.getArray(column);
        if (array == null) {
            return List.of();
        }
        return Arrays.stream((Object[]) array.getArray()).filter(java.util.Objects::nonNull).map(String::valueOf)
                .filter(s -> !s.isBlank()).distinct().toList();
    }

    private static Classification classification(String value) {
        try {
            return value == null ? null : Classification.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED; // a value nobody can name is read as the most guarded
        }
    }

    /** The citations stored on these versions, read at once: the words each rests on, oldest first. */
    private Map<String, List<ReviewedQuote>> citations(List<Row> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        var refs = rows.stream().map(Row::ref).distinct().toArray(String[]::new);
        var out = new HashMap<String, List<ReviewedQuote>>();
        jdbc.query("select object_public_id, object_version, quote from object_source_ref "
                        + "where object_public_id = any(?) and quote is not null order by created_at",
                rs -> {
                    var key = rs.getString("object_public_id") + "|" + rs.getLong("object_version");
                    var list = out.computeIfAbsent(key, k -> new ArrayList<>());
                    var text = rs.getString("quote");
                    if (list.stream().noneMatch(q -> q.text().equals(text))) {
                        list.add(new ReviewedQuote(text, null));
                    }
                }, (Object) refs);
        return out;
    }

    /** {"quotes": [...], "turns": [...]} as a version keeps its evidence; a turn is paired with its quote by place. */
    private List<ReviewedQuote> evidenceQuotes(String evidence) {
        if (evidence == null || evidence.isBlank()) {
            return List.of();
        }
        try {
            var node = json.readTree(evidence);
            var quotes = node.path("quotes");
            var turns = node.path("turns");
            var out = new ArrayList<ReviewedQuote>();
            for (var n = 0; n < quotes.size(); n++) {
                var text = quotes.get(n).asString();
                if (text == null || text.isBlank()) {
                    continue;
                }
                var turn = turns.size() == quotes.size() ? turns.get(n).asString() : null;
                out.add(new ReviewedQuote(text, turn));
            }
            return out;
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    /** The board's decisions, by kind and subject: what waits, on whom, and what would refuse it. */
    private Map<String, AttentionService.Item> waitingOnTheBoard(CallerIdentity caller) {
        var out = new HashMap<String, AttentionService.Item>();
        for (var i : attention.forCaller(caller).items()) {
            var m = DECISION.matcher(i.kind() == null ? "" : i.kind());
            if (m.matches()) {
                out.putIfAbsent(m.group(2) + "|" + i.subject(), i);
            }
        }
        return out;
    }
}
