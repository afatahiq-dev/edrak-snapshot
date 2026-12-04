package com.isc.edrak.suggestion;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Helix's suggestions over PostgreSQL (V099). The contract is
 * {@link HelixSuggestionRegister}'s; what this class decides where it left a
 * choice:
 *
 * <ul>
 *   <li><strong>Who files.</strong> Filing and recording an outcome need
 *       {@code edrak.propose}: the enrichment worker files as whoever the
 *       request was for, an agent records what a person said.</li>
 *   <li><strong>Who reads.</strong> A suggestion is less than a draft, so it is
 *       read only by a caller who may read proposals
 *       ({@link CallerIdentity#mayReadProposals()}) and is cleared for its
 *       classification. Anything else is not found, exactly as a missing one;
 *       listings omit it. Reads are audited ({@code _READ}).</li>
 *   <li><strong>People, not rows.</strong> AFFIRMED and DECLINED count distinct
 *       {@code person_key}s (pain_observation's key, V097); with none given the
 *       session stands in ({@code session:SES-}), as V097 does for one interview
 *       session. The same proposal citing a suggestion twice records once. One
 *       person declining in two conversations writes a row for each (V124), so
 *       each conversation knows it was answered there, and still counts — and is
 *       told to Helix — once; declining twice in one conversation records once.
 *       NOT_HEARD counts times raised.</li>
 *   <li><strong>Open.</strong> A suggestion nobody has yet affirmed in their
 *       own words.</li>
 *   <li><strong>Events.</strong> {@link HelixSuggestionsLanded} and
 *       {@link HelixSuggestionOutcomeRecorded} are published in the writing
 *       transaction, as every other event here; listeners hear them with
 *       {@code @TransactionalEventListener(phase = AFTER_COMMIT)}, so nothing
 *       is heard of a write that rolled back.</li>
 *   <li><strong>Never confirmable.</strong> There is no state to move and no
 *       method that moves one; the table refuses UPDATE and DELETE.</li>
 * </ul>
 */
@Service
public class PersistentHelixSuggestionRegister implements HelixSuggestionRegister {

    public static final String OBJECT_SUGGESTION = "HELIX_SUGGESTION";
    public static final String ACTION_FILED = "HELIX_SUGGESTION_FILED";
    public static final String ACTION_OUTCOME = "HELIX_SUGGESTION_OUTCOME_RECORDED";
    public static final String ACTION_READ = "HELIX_SUGGESTION_READ";
    public static final String ACTION_LIST_READ = "HELIX_SUGGESTIONS_READ";

    static final int DEFAULT_LIMIT = 50;
    /** An area's suggestions leave out those that speak to one weighed pain (ADR-053 amendment 7). */
    static final String NOT_ABOUT_A_PAIN = " AND s.kind NOT IN (" + String.join(", ", SuggestionKind.ABOUT_A_PAIN
            .stream().map(k -> "'" + k.name() + "'").sorted().toList()) + ")";
    static final int MAX_LIMIT = 200;
    private static final int TEXT_CHARS = 4000;
    private static final Pattern SUG = Pattern.compile("^SUG-\\d{8}$");
    private static final Pattern ENR = Pattern.compile("^ENR-\\d{8}$");
    private static final Pattern EXP = Pattern.compile("^EXP-\\d{8}$");
    /** What an affirmation names: the pain, experience, transaction pattern or knowledge proposed (V105). */
    private static final Pattern RESULTING = Pattern.compile("^(PAIN|EXP|TXP|KN)-\\d{8}$");

    private static final String VIEW = """
            SELECT s.*,
                   (SELECT count(DISTINCT coalesce(o.person_key, o.id::text)) FROM helix_suggestion_outcome o
                     WHERE o.suggestion_id = s.id AND o.outcome = 'AFFIRMED') AS affirmed_by,
                   (SELECT count(DISTINCT coalesce(o.person_key, o.id::text)) FROM helix_suggestion_outcome o
                     WHERE o.suggestion_id = s.id AND o.outcome = 'DECLINED') AS declined_by,
                   (SELECT count(*) FROM helix_suggestion_outcome o
                     WHERE o.suggestion_id = s.id AND o.outcome = 'NOT_HEARD') AS not_heard_by,
                   (SELECT coalesce(array_agg(r.resulting_ref ORDER BY r.first_at, r.resulting_ref), '{}')
                      FROM (SELECT o.resulting_ref, min(o.recorded_at) AS first_at FROM helix_suggestion_outcome o
                             WHERE o.suggestion_id = s.id AND o.outcome = 'AFFIRMED'
                             GROUP BY o.resulting_ref) r) AS resulting_refs
              FROM helix_suggestion s
            """;

    private final JdbcTemplate jdbc;
    private final PublicIdSequence publicIds;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;
    private final Clock clock;

    public PersistentHelixSuggestionRegister(JdbcTemplate jdbc, PublicIdSequence publicIds, AuditService audit,
                                             ApplicationEventPublisher events, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.publicIds = publicIds;
        this.audit = audit;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    // ---- writes ------------------------------------------------------------------

    @Override
    @Transactional
    public List<HelixSuggestionView> suggest(List<NewSuggestion> suggestions, CallerIdentity requester) {
        requireProposeScope(requester, ACTION_FILED, null);
        if (suggestions == null || suggestions.isEmpty()) {
            return List.of();
        }
        suggestions.forEach(PersistentHelixSuggestionRegister::requireWellFormed);
        var now = clock.instant();
        var refsByRequest = new LinkedHashMap<String, List<String>>();
        var areasByRequest = new LinkedHashMap<String, LinkedHashSet<String>>();
        var ids = new ArrayList<UUID>();
        for (var s : suggestions) {
            var id = UUID.randomUUID();
            var ref = publicIds.nextSuggestionPublicId();
            jdbc.update("""
                    INSERT INTO helix_suggestion (id, public_id, kind, area_code, experience_ref, enrichment_ref, text,
                                                  language, detail, seen_in, classification, requested_by, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?)
                    """, id, ref, s.kind().name(), s.areaCode(), s.experienceRef(), s.enrichmentRef(),
                    s.text().strip(), s.language(), json.writeValueAsString(s.detail() == null ? Map.of() : s.detail()),
                    json.writeValueAsString(s.seenIn() == null ? List.of() : s.seenIn()), s.classification().name(),
                    requester.subject(), Timestamp.from(now));
            var detail = new LinkedHashMap<String, Object>();
            detail.put("kind", s.kind().name());
            detail.put("enrichmentRef", s.enrichmentRef());
            if (s.areaCode() != null) {
                detail.put("areaCode", s.areaCode());
            }
            if (s.experienceRef() != null) {
                detail.put("experienceRef", s.experienceRef());
            }
            detail.put("classification", s.classification().name());
            audit.recordAllowed(requester, ACTION_FILED, OBJECT_SUGGESTION, id, ref, null, detail);
            ids.add(id);
            refsByRequest.computeIfAbsent(s.enrichmentRef(), k -> new ArrayList<>()).add(ref);
            var areas = areasByRequest.computeIfAbsent(s.enrichmentRef(), k -> new LinkedHashSet<>());
            if (s.areaCode() != null) {
                areas.add(s.areaCode());
            }
        }
        refsByRequest.forEach((enr, refs) -> events.publishEvent(
                new HelixSuggestionsLanded(enr, List.copyOf(refs), List.copyOf(areasByRequest.get(enr)))));
        return ids.stream().map(id -> jdbc.query(VIEW + " WHERE s.id = ?", this::view, id).getFirst()).toList();
    }

    @Override
    @Transactional
    public HelixSuggestionView recordOutcome(RecordOutcome outcome, CallerIdentity caller) {
        return record(outcome, caller).view();
    }

    /**
     * Records one outcome. A DECLINED is written for each conversation it is said in, so that conversation's next
     * move knows it was answered (SES-00001000: the person had declined the suggestion in another session, nothing
     * was written, and the move stood on every sync while the agent was told "Recorded"); Helix hears a person's
     * decline once, as before. {@link HelixSuggestionAnswered} is published for every outcome from a conversation.
     */
    @Override
    @Transactional
    public Recorded record(RecordOutcome outcome, CallerIdentity caller) {
        var ref = outcome == null ? null : outcome.suggestionRef();
        requireProposeScope(caller, ACTION_OUTCOME, ref);
        if (outcome.outcome() == null) {
            throw new IllegalArgumentException("An outcome is AFFIRMED, DECLINED or NOT_HEARD.");
        }
        if (outcome.outcome() == SuggestionOutcome.AFFIRMED) {
            if (outcome.resultingRef() == null || !RESULTING.matcher(outcome.resultingRef()).matches()) {
                throw new IllegalArgumentException("AFFIRMED names the PAIN-, EXP-, TXP- or KN- proposed from the "
                        + "person's own words; a suggestion is affirmed only by a real proposal citing it.");
            }
        } else if (outcome.resultingRef() != null) {
            throw new IllegalArgumentException("Only AFFIRMED names a resulting PAIN-, EXP-, TXP- or KN-.");
        }
        // Locked, so two outcomes for one suggestion count in turn.
        var row = jdbc.query("SELECT id, public_id, classification FROM helix_suggestion WHERE public_id = ? "
                + "FOR UPDATE", (rs, i) -> new Object[]{rs.getObject("id", UUID.class), rs.getString("public_id"),
                Classification.valueOf(rs.getString("classification"))}, ref).stream().findFirst()
                .filter(r -> visible(caller, (Classification) r[2]))
                .orElseThrow(() -> new HelixSuggestionNotFoundException(ref));
        var suggestionId = (UUID) row[0];
        var personKey = outcome.personKey() != null && !outcome.personKey().isBlank() ? outcome.personKey()
                : outcome.sessionPublicId() != null ? "session:" + outcome.sessionPublicId() : null;
        var already = switch (outcome.outcome()) {
            // One person's words on one proposal count once; two people on the same pain are two people.
            case AFFIRMED -> exists("SELECT count(*) FROM helix_suggestion_outcome WHERE suggestion_id = ? "
                    + "AND outcome = 'AFFIRMED' AND resulting_ref = ? AND coalesce(person_key, '') = coalesce(?, '')",
                    suggestionId, outcome.resultingRef(), personKey);
            // One person declines once in each conversation; their declines elsewhere do not answer this one.
            case DECLINED -> personKey != null && exists("SELECT count(*) FROM helix_suggestion_outcome "
                    + "WHERE suggestion_id = ? AND outcome = 'DECLINED' AND person_key = ? "
                    + "AND coalesce(session_public_id, '') = coalesce(?, '')", suggestionId, personKey,
                    outcome.sessionPublicId());
            case NOT_HEARD -> false;
        };
        // Helix counts people: a person who declined elsewhere already is not news to it.
        var newToHelix = outcome.outcome() != SuggestionOutcome.DECLINED || personKey == null
                || !exists("SELECT count(*) FROM helix_suggestion_outcome WHERE suggestion_id = ? "
                + "AND outcome = 'DECLINED' AND person_key = ?", suggestionId, personKey);
        if (!already) {
            var id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO helix_suggestion_outcome (id, suggestion_id, suggestion_public_id, outcome,
                                                          session_public_id, turn_ref, resulting_ref, person_key,
                                                          recorded_by, agent_id, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, suggestionId, ref, outcome.outcome().name(), outcome.sessionPublicId(),
                    outcome.turnRef(), outcome.resultingRef(), personKey, caller.subject(), caller.agentId(),
                    Timestamp.from(clock.instant()));
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("outcome", outcome.outcome().name());
        if (outcome.sessionPublicId() != null) {
            detail.put("session", outcome.sessionPublicId());
        }
        if (outcome.turnRef() != null) {
            detail.put("turnRef", outcome.turnRef());
        }
        if (outcome.resultingRef() != null) {
            detail.put("resultingRef", outcome.resultingRef());
        }
        detail.put("recorded", !already);
        audit.recordAllowed(caller, ACTION_OUTCOME, OBJECT_SUGGESTION, suggestionId, ref, null, detail);
        var view = jdbc.query(VIEW + " WHERE s.id = ?", this::view, suggestionId).getFirst();
        if (!already && newToHelix) {
            events.publishEvent(new HelixSuggestionOutcomeRecorded(ref, outcome.outcome(), outcome.resultingRef(),
                    view.affirmedBy(), view.declinedBy()));
        }
        if (outcome.sessionPublicId() != null) {
            events.publishEvent(new HelixSuggestionAnswered(ref, outcome.sessionPublicId(), outcome.outcome(),
                    !already));
        }
        return new Recorded(view, !already);
    }

    // ---- reads -------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<HelixSuggestionView> list(Filter filter, CallerIdentity caller) {
        var f = filter == null ? new Filter(null, null, null, null, null) : filter;
        var limit = f.limit() == null || f.limit() <= 0 ? DEFAULT_LIMIT : Math.min(f.limit(), MAX_LIMIT);
        var detail = new LinkedHashMap<String, Object>();
        if (f.areaCode() != null) {
            detail.put("areaCode", f.areaCode());
        }
        if (f.experienceRef() != null) {
            detail.put("experienceRef", f.experienceRef());
        }
        if (f.kind() != null) {
            detail.put("kind", f.kind().name());
        }
        if (!caller.mayReadProposals()) {
            detail.put("returned", 0);
            audit.recordRead(caller, ACTION_LIST_READ, OBJECT_SUGGESTION, null, null, null, detail);
            return List.of();
        }
        var args = new ArrayList<Object>();
        var sql = new StringBuilder(VIEW).append(where(f, caller, args));
        var offset = f.offset() == null ? 0 : Math.max(0, f.offset());
        if (offset > 0) {
            detail.put("offset", offset);
        }
        sql.append(" ORDER BY s.created_at DESC, s.public_id DESC LIMIT ").append(limit).append(" OFFSET ").append(offset);
        var out = jdbc.query(sql.toString(), this::view, args.toArray());
        detail.put("returned", out.size());
        audit.recordRead(caller, ACTION_LIST_READ, OBJECT_SUGGESTION, null, null, null, detail);
        return out;
    }

    /** How many suggestions the filter holds in all (25 November 2026: the console pages 18,000 of them). */
    @Override
    @Transactional(readOnly = true)
    public long count(Filter filter, CallerIdentity caller) {
        var f = filter == null ? new Filter(null, null, null, null, null) : filter;
        if (!caller.mayReadProposals()) {
            return 0;
        }
        var args = new ArrayList<Object>();
        var n = jdbc.queryForObject("SELECT count(*) FROM helix_suggestion s" + where(f, caller, args), Long.class,
                args.toArray());
        return n == null ? 0 : n;
    }

    /** The WHERE clause of a listing, its arguments added to {@code args}. */
    private String where(Filter f, CallerIdentity caller, List<Object> args) {
        var sql = new StringBuilder(" WHERE s.classification IN (")
                .append(String.join(", ", readable(caller).stream().map(c -> "'" + c.name() + "'").toList()))
                .append(")");
        if (f.areaCode() != null && !f.areaCode().isBlank()) {
            sql.append(" AND s.area_code = ?");
            args.add(f.areaCode());
        }
        if (f.experienceRef() != null && !f.experienceRef().isBlank()) {
            sql.append(" AND s.experience_ref = ?");
            args.add(f.experienceRef());
        }
        if (f.kind() != null) {
            sql.append(" AND s.kind = ?");
            args.add(f.kind().name());
        } else {
            // ADR-053 amendment 7: what speaks to one weighed pain is read on its weighing, or asked for by kind.
            sql.append(NOT_ABOUT_A_PAIN);
        }
        if (f.aboutPain() != null && !f.aboutPain().isBlank()) {
            // What speaks to one pain (ADR-053 amendment 7; ADR-103 amendment 2, P3): its repairs, adaptations …
            sql.append(" AND s.detail->>'aboutPain' = ?");
            args.add(f.aboutPain().strip());
        }
        if (f.text() != null && !f.text().isBlank()) {
            // The words in its text, or a reference it carries: its SUG-, the ENR- it came from, its experience, its
            // area, or what was proposed from it (25 November 2026: the console searches here, not in one page).
            sql.append(" AND (strpos(lower(s.text), lower(?)) > 0 OR upper(s.public_id) = upper(?)"
                    + " OR upper(s.enrichment_ref) = upper(?) OR upper(coalesce(s.experience_ref, '')) = upper(?)"
                    + " OR lower(coalesce(s.area_code, '')) = lower(?)"
                    + " OR EXISTS (SELECT 1 FROM helix_suggestion_outcome o WHERE o.suggestion_id = s.id"
                    + " AND upper(o.resulting_ref) = upper(?)))");
            for (int i = 0; i < 6; i++) {
                args.add(f.text().strip());
            }
        }
        return sql.toString();
    }

    @Override
    @Transactional(readOnly = true)
    public HelixSuggestionView require(String ref, CallerIdentity caller) {
        if (ref == null || !SUG.matcher(ref).matches()) {
            throw new HelixSuggestionNotFoundException(ref);
        }
        var view = jdbc.query(VIEW + " WHERE s.public_id = ?", this::view, ref).stream().findFirst()
                .filter(v -> visible(caller, v.classification()))
                .orElseThrow(() -> new HelixSuggestionNotFoundException(ref));
        audit.recordRead(caller, ACTION_READ, OBJECT_SUGGESTION, null, ref, null, Map.of("kind", view.kind().name()));
        return view;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Integer> openCountByArea(CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            return Map.of();
        }
        var out = new LinkedHashMap<String, Integer>();
        jdbc.query("SELECT s.area_code, count(*) AS n FROM helix_suggestion s WHERE s.area_code IS NOT NULL"
                + NOT_ABOUT_A_PAIN + " AND s.classification IN (" + String.join(", ", readable(caller).stream()
                .map(c -> "'" + c.name() + "'").toList()) + ") AND NOT EXISTS (SELECT 1 FROM "
                + "helix_suggestion_outcome o WHERE o.suggestion_id = s.id AND o.outcome = 'AFFIRMED') "
                + "GROUP BY s.area_code ORDER BY s.area_code", rs -> {
                    out.put(rs.getString("area_code"), rs.getInt("n"));
                });
        return out;
    }

    // ---- rules -------------------------------------------------------------------

    private static void requireWellFormed(NewSuggestion s) {
        if (s == null || s.kind() == null) {
            throw new IllegalArgumentException("A suggestion names its kind: PAIN, EXPERIENCE or KNOWLEDGE.");
        }
        if (s.text() == null || s.text().isBlank()) {
            throw new IllegalArgumentException("A suggestion carries Helix's words.");
        }
        if (s.text().strip().codePointCount(0, s.text().strip().length()) > TEXT_CHARS) {
            throw new IllegalArgumentException("A suggestion's words are at most %d characters.".formatted(TEXT_CHARS));
        }
        if (s.enrichmentRef() == null || !ENR.matcher(s.enrichmentRef()).matches()) {
            throw new IllegalArgumentException("A suggestion names the ENR- request it came from, not "
                    + s.enrichmentRef() + ".");
        }
        if (s.experienceRef() != null && !EXP.matcher(s.experienceRef()).matches()) {
            throw new IllegalArgumentException("experienceRef is an EXP- reference, not " + s.experienceRef() + ".");
        }
        if (s.kind() != SuggestionKind.EXPERIENCE && (s.areaCode() == null || s.areaCode().isBlank())) {
            throw new IllegalArgumentException("A " + s.kind() + " suggestion is filed in an area.");
        }
        if (s.classification() == null) {
            throw new IllegalArgumentException("A suggestion carries a classification.");
        }
    }

    private void requireProposeScope(CallerIdentity caller, String action, String ref) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_SUGGESTION, null, ref, null,
                Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }

    private static boolean visible(CallerIdentity caller, Classification classification) {
        return caller.mayReadProposals() && caller.mayRead(classification);
    }

    private static List<Classification> readable(CallerIdentity caller) {
        return Arrays.stream(Classification.values()).filter(caller::mayRead).toList();
    }

    private boolean exists(String countSql, Object... args) {
        var n = jdbc.queryForObject(countSql, Long.class, args);
        return n != null && n > 0;
    }

    @SuppressWarnings("unchecked")
    private HelixSuggestionView view(ResultSet rs, int row) throws SQLException {
        var resulting = rs.getArray("resulting_refs");
        var legacyRef = rs.getString("legacy_object_ref");
        return new HelixSuggestionView(rs.getString("public_id"), SuggestionKind.valueOf(rs.getString("kind")),
                rs.getString("area_code"), rs.getString("experience_ref"), rs.getString("enrichment_ref"),
                rs.getString("text"), rs.getString("language"),
                (Map<String, Object>) json.readValue(rs.getString("detail"), Map.class),
                ((List<Object>) json.readValue(rs.getString("seen_in"), List.class)).stream()
                        .map(String::valueOf).toList(),
                Classification.valueOf(rs.getString("classification")), rs.getInt("affirmed_by"),
                rs.getInt("declined_by"), rs.getInt("not_heard_by"),
                resulting == null ? List.of() : List.of((String[]) resulting.getArray()), legacyRef,
                rs.getTimestamp("created_at").toInstant());
    }
}
