package com.isc.edrak.alternative;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.OwnProposals;
import com.isc.edrak.outcome.OutcomeNotFoundException;
import com.isc.edrak.pain.PainNotFoundException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The human outcome that relieves a pain (V159; ADR-100 part C). An outcome (OUT-) stays bound to its areas as before;
 * this binds it as well to one pain as worded in one version: "when this pain, as the person said it in version n, is
 * gone, this is what is true for them". EdrakQi, an agent or a person proposes the link; a person with authority over
 * the pain's area confirms or rejects it, never their own proposal. A new wording of the pain is a new link: the link
 * to the old wording stays as it was decided.
 *
 * <p>{@link #forPain} is the read the blueprint and the alternatives use: the outcomes linked to a pain, confirmed
 * first. Over the API a caller reads a link only when cleared for the pain version and the outcome it names, and only
 * a caller who reads proposals sees one not CONFIRMED.
 */
@Service
public class OutcomePainLinks {

    public static final String OBJECT = "OUTCOME_PAIN_LINK";
    public static final String ACTION_PROPOSED = "OUTCOME_PAIN_LINK_PROPOSED";
    public static final String ACTION_CONFIRMED = "OUTCOME_PAIN_LINK_CONFIRMED";
    public static final String ACTION_REJECTED = "OUTCOME_PAIN_LINK_REJECTED";

    /** What a link to a wording since superseded reads (audit C-5): it relieved the pain as it was worded then. */
    public static final String STALE = "STALE";

    /**
     * One link, as the record holds it.
     *
     * @param painVersionState the state of the pain version it names, now (CONFIRMED, SUPERSEDED, PROPOSED…)
     * @param reads            what the link reads now (audit C-5): {@link #STALE} when it is live (PROPOSED or
     *                         CONFIRMED) and the wording it names is no longer the one in force (SUPERSEDED); else its
     *                         state. The row's state is never rewritten: the decision stays as it was made.
     */
    public record Link(String ref, String outcomeRef, String outcomeCode, String outcomeName, String painRef,
                       long painVersion, String areaCode, String statement, String state, String proposedBy,
                       String proposedByType, Instant proposedAt, String decidedBy, Instant decidedAt,
                       String decisionReason, List<String> causedBy, String painVersionState, String reads) {

        public boolean confirmed() {
            return "CONFIRMED".equals(state);
        }

        /** Confirmed, and on the wording of the pain in force: what completion and the blueprint read. */
        public boolean confirmedAndCurrent() {
            return confirmed() && !STALE.equals(reads);
        }
    }

    private final JdbcTemplate jdbc;
    private final AuthorityService authority;
    private final AuditService audit;
    private final Clock clock;
    private final ObjectProvider<OwnProposals> ownProposals;

    public OutcomePainLinks(JdbcTemplate jdbc, AuthorityService authority, AuditService audit, Clock clock,
                            ObjectProvider<OwnProposals> ownProposals) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.audit = audit;
        this.clock = clock;
        this.ownProposals = ownProposals;
    }

    /**
     * Proposes that {@code outcomeRef} (OUT- or its code) is the human outcome relieving {@code painRef} as worded in
     * {@code painVersion} (its confirmed version when null). Idempotent: the live link of the same three is returned.
     */
    @Transactional
    public Link propose(String outcomeRef, String painRef, Long painVersion, String statement, List<String> causedBy,
                        CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_PROPOSED, OBJECT, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("Say what is true for the person when the pain is gone (statement).");
        }
        var causes = Refs.causes(causedBy);
        var outcome = outcome(outcomeRef);
        var pain = pain(painRef, painVersion);
        // Audit C-5: an outcome relieves the pain as it is worded now, or as it is being worded (PROPOSED, to be
        // confirmed before the link is); a wording already superseded is history, not something to link to anew.
        if ("SUPERSEDED".equals(pain.state())) {
            throw new IllegalArgumentException(pain.ref() + " v" + pain.version() + " is SUPERSEDED: link the outcome "
                    + "to the wording in force.");
        }
        var existing = live(outcome.id(), pain.id(), pain.version());
        if (existing != null) {
            return existing;
        }
        var id = UUID.randomUUID();
        var ref = Refs.next(jdbc, "OPL", "outcome_pain_link_public_id_seq");
        var now = clock.instant();
        try {
            jdbc.update("INSERT INTO outcome_pain_link (id, public_id, outcome_id, outcome_public_id, pain_id, "
                            + "pain_public_id, pain_version, area_code, statement, state, proposed_by, proposed_by_type, "
                            + "proposed_at, caused_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PROPOSED', ?, ?, ?, ?)",
                    id, ref, outcome.id(), outcome.ref(), pain.id(), pain.ref(), pain.version(), pain.area(),
                    statement.strip(), caller.subject(), type(caller), Timestamp.from(now),
                    causes.toArray(String[]::new));
        } catch (DuplicateKeyException raced) {
            var won = live(outcome.id(), pain.id(), pain.version());
            if (won != null) {
                return won;
            }
            throw raced;
        }
        audit.recordAllowed(caller, ACTION_PROPOSED, OBJECT, id, ref, null, detail("outcome", outcome.ref(),
                "pain", pain.ref(), "painVersion", pain.version(), "area", pain.area(), "causedBy", causes));
        return require(ref);
    }

    /** PROPOSED → CONFIRMED by a person with authority over the pain's area, with a reason. */
    @Transactional
    public Link confirm(String ref, String reason, CallerIdentity caller) {
        return decide(ref, "CONFIRMED", ACTION_CONFIRMED, reason, caller);
    }

    /** PROPOSED → REJECTED by a person with authority over the pain's area, with a reason. */
    @Transactional
    public Link reject(String ref, String reason, CallerIdentity caller) {
        return decide(ref, "REJECTED", ACTION_REJECTED, reason, caller);
    }

    private Link decide(String ref, String to, String action, String reason, CallerIdentity caller) {
        // Locked before it is read: a concurrent decision waits, then finds it decided and is refused (409).
        var key = ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT);
        jdbc.query("SELECT id FROM outcome_pain_link WHERE public_id = ? FOR UPDATE", rs -> { }, key);
        var link = require(ref);
        var id = jdbc.queryForObject("SELECT id FROM outcome_pain_link WHERE public_id = ?", UUID.class, link.ref());
        if (caller.actorType() != ActorType.HUMAN) {
            audit.recordDenied(caller, action, OBJECT, id, link.ref(), null, Map.of("reason", "not a person"));
            throw new NotAuthorizedException("Only a person decides which outcome relieves a pain; an agent or "
                    + "EdrakQi proposes it.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A decision on an outcome's link to a pain needs a reason.");
        }
        if (!authority.canValidate(caller, List.of(link.areaCode()))) {
            audit.recordDenied(caller, action, OBJECT, id, link.ref(), null,
                    Map.of("function", String.valueOf(caller.function()), "area", link.areaCode()));
            throw new NotAuthorizedException("Function %s holds no validation authority over %s."
                    .formatted(caller.function(), link.areaCode()));
        }
        var own = ownProposals.getIfAvailable();
        if (own != null) {
            own.refuseOwn(caller, action, OBJECT, id, link.ref(), null, link.proposedBy(), List.of(link.areaCode()));
        }
        if (!"PROPOSED".equals(link.state())) {
            throw new IllegalStateException(link.ref() + " is " + link.state() + "; only a PROPOSED link is decided.");
        }
        if ("CONFIRMED".equals(to)) {
            // Audit C-5 (goal §6.1 "the outcome must connect explicitly to the confirmed core-pain version"): a link is
            // confirmed only on a pain version a person confirmed and still in force, and an outcome a person confirmed.
            if (!"CONFIRMED".equals(link.painVersionState())) {
                throw new IllegalStateException(link.ref() + " names " + link.painRef() + " v" + link.painVersion()
                        + ", which is " + link.painVersionState() + ": a link is confirmed only on the confirmed "
                        + "wording of the pain.");
            }
            var outcomeConfirmed = jdbc.queryForObject("SELECT count(*) FROM outcome_definition_version v "
                    + "JOIN outcome_definition d ON d.id = v.outcome_id WHERE d.public_id = ? AND v.state = 'CONFIRMED'",
                    Long.class, link.outcomeRef());
            if (outcomeConfirmed == null || outcomeConfirmed == 0) {
                throw new IllegalStateException(link.ref() + " names " + link.outcomeRef() + ", which has no confirmed "
                        + "version: a person confirms the outcome before its link to a pain.");
            }
        }
        var n = jdbc.update("UPDATE outcome_pain_link SET state = ?, decided_by = ?, decided_by_function = ?, "
                        + "decided_at = ?, decision_reason = ? WHERE id = ? AND state = 'PROPOSED'", to, caller.subject(),
                caller.function(), Timestamp.from(clock.instant()), reason.strip(), id);
        if (n != 1) {
            throw new IllegalStateException(link.ref() + " is no longer PROPOSED; it was decided meanwhile.");
        }
        audit.recordAllowed(caller, action, OBJECT, id, link.ref(), null, detail("outcome", link.outcomeRef(),
                "pain", link.painRef(), "painVersion", link.painVersion(), "reason", reason.strip()));
        return require(link.ref());
    }

    /** One link by its OPL-. */
    @Transactional(readOnly = true)
    public Link require(String ref) {
        var found = query("WHERE l.public_id = ?", ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT));
        if (found.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "No outcome-pain link " + ref + ".");
        }
        return found.getFirst();
    }

    /**
     * The outcomes linked to a pain, PROPOSED or CONFIRMED (rejected ones are history, not an answer), confirmed
     * first, then the newest pain version first. With {@code painVersion}, only the links to that wording.
     */
    @Transactional(readOnly = true)
    public List<Link> forPain(String painRef, Long painVersion) {
        var ref = painRef == null ? "" : painRef.strip().toUpperCase(Locale.ROOT);
        return painVersion == null
                ? query("WHERE l.pain_public_id = ? AND l.state IN ('PROPOSED', 'CONFIRMED')", ref)
                : query("WHERE l.pain_public_id = ? AND l.pain_version = ? AND l.state IN ('PROPOSED', 'CONFIRMED')",
                ref, painVersion);
    }

    /**
     * The outcomes linked to a pain as {@code caller} may read them: cleared for the pain version and the outcome each
     * names, and only CONFIRMED links unless the caller reads proposals.
     */
    @Transactional(readOnly = true)
    public List<Link> forPain(String painRef, Long painVersion, CallerIdentity caller) {
        var ref = painRef == null ? "" : painRef.strip().toUpperCase(Locale.ROOT);
        var levels = readableLevels(caller);
        return painVersion == null
                ? query("WHERE l.pain_public_id = ? AND l.state IN ('PROPOSED', 'CONFIRMED')" + readable(caller),
                ref, levels, levels)
                : query("WHERE l.pain_public_id = ? AND l.pain_version = ? AND l.state IN ('PROPOSED', 'CONFIRMED')"
                + readable(caller), ref, painVersion, levels, levels);
    }

    /** Every link of an outcome, whatever its state: the internal read. */
    @Transactional(readOnly = true)
    public List<Link> forOutcome(String outcomeRef) {
        var outcome = outcome(outcomeRef);
        return query("WHERE l.outcome_id = ?", outcome.id());
    }

    /**
     * The links of an outcome as {@code caller} may read them: cleared for the pain version and the outcome each names;
     * a caller who does not read proposals sees only the CONFIRMED ones.
     */
    @Transactional(readOnly = true)
    public List<Link> forOutcome(String outcomeRef, CallerIdentity caller) {
        var outcome = outcome(outcomeRef);
        var levels = readableLevels(caller);
        return query("WHERE l.outcome_id = ?" + readable(caller), outcome.id(), levels, levels);
    }

    /**
     * The condition a caller's read adds: the pain version the link names, and the outcome's version in force, within
     * the caller's clearance (two parameters, both {@link #readableLevels}); CONFIRMED only for a caller who does not
     * read proposals.
     */
    private static String readable(CallerIdentity caller) {
        return " AND (SELECT pv.classification FROM pain_version pv WHERE pv.pain_id = l.pain_id "
                + "AND pv.version = l.pain_version) = ANY(?) AND coalesce((SELECT v.classification FROM "
                + "outcome_definition_version v WHERE v.outcome_id = l.outcome_id ORDER BY CASE v.state "
                + "WHEN 'CONFIRMED' THEN 0 ELSE 1 END, v.version DESC LIMIT 1), 'PUBLIC') = ANY(?)"
                + (caller.mayReadProposals() ? "" : " AND l.state = 'CONFIRMED'");
    }

    private static String[] readableLevels(CallerIdentity caller) {
        var out = new ArrayList<String>();
        for (var c : Classification.values()) {
            if (caller.mayRead(c)) {
                out.add(c.name());
            }
        }
        return out.toArray(String[]::new);
    }

    /** The confirmed outcome that relieves the pain as worded in its version in force; null when none is confirmed. */
    @Transactional(readOnly = true)
    public Link confirmedFor(String painRef, long painVersion) {
        return forPain(painRef, painVersion).stream().filter(Link::confirmedAndCurrent).findFirst().orElse(null);
    }

    /**
     * Audit C-5: the outcomes confirmed to relieve each pain as worded now — CONFIRMED links on a pain version still
     * in force, never a stale one — by pain, the newest decision first. For the blueprint and readiness.
     */
    @Transactional(readOnly = true)
    public Map<String, List<Link>> confirmedAndCurrent(java.util.Collection<String> painRefs) {
        var out = new LinkedHashMap<String, List<Link>>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        for (var l : query("WHERE l.pain_public_id = ANY(?) AND l.state = 'CONFIRMED'",
                (Object) painRefs.stream().map(r -> r.strip().toUpperCase(Locale.ROOT)).toArray(String[]::new))) {
            if (l.confirmedAndCurrent()) {
                out.computeIfAbsent(l.painRef(), k -> new ArrayList<>()).add(l);
            }
        }
        return out;
    }

    private Link live(UUID outcome, UUID pain, long version) {
        return query("WHERE l.outcome_id = ? AND l.pain_id = ? AND l.pain_version = ? "
                + "AND l.state IN ('PROPOSED', 'CONFIRMED')", outcome, pain, version).stream().findFirst().orElse(null);
    }

    private List<Link> query(String where, Object... args) {
        return jdbc.query("SELECT l.*, d.code AS outcome_code, (SELECT v.name FROM outcome_definition_version v "
                + "WHERE v.outcome_id = d.id ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, v.version DESC "
                + "LIMIT 1) AS outcome_name, (SELECT pv.state FROM pain_version pv WHERE pv.pain_id = l.pain_id "
                + "AND pv.version = l.pain_version) AS pain_version_state "
                + "FROM outcome_pain_link l JOIN outcome_definition d ON d.id = l.outcome_id "
                + where + " ORDER BY CASE l.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, "
                + "l.pain_version DESC, l.proposed_at DESC", OutcomePainLinks::link, args);
    }

    private static Link link(ResultSet rs, int i) throws SQLException {
        var state = rs.getString("state");
        var painState = rs.getString("pain_version_state");
        return new Link(rs.getString("public_id"), rs.getString("outcome_public_id"), rs.getString("outcome_code"),
                rs.getString("outcome_name"), rs.getString("pain_public_id"), rs.getLong("pain_version"),
                rs.getString("area_code"), rs.getString("statement"), state,
                rs.getString("proposed_by"), rs.getString("proposed_by_type"), instant(rs, "proposed_at"),
                rs.getString("decided_by"), instant(rs, "decided_at"), rs.getString("decision_reason"),
                Refs.array(rs.getArray("caused_by")), painState, reads(state, painState));
    }

    /** Audit C-5: a live link (PROPOSED or CONFIRMED) to a superseded wording reads STALE; else its own state. */
    static String reads(String state, String painVersionState) {
        var live = "PROPOSED".equals(state) || "CONFIRMED".equals(state);
        return live && "SUPERSEDED".equals(painVersionState) ? STALE : state;
    }

    record Outcome(UUID id, String ref) {
    }

    record PainAt(UUID id, String ref, long version, String area, String state) {
    }

    private Outcome outcome(String reference) {
        var ref = reference == null ? "" : reference.strip();
        return jdbc.query("SELECT id, public_id FROM outcome_definition WHERE public_id = ? OR code = ?",
                (rs, i) -> new Outcome(rs.getObject("id", UUID.class), rs.getString("public_id")),
                ref.toUpperCase(Locale.ROOT), ref).stream().findFirst()
                .orElseThrow(() -> new OutcomeNotFoundException(reference));
    }

    /** The pain at the version named, or at its confirmed version; refused when that version does not stand. */
    private PainAt pain(String reference, Long version) {
        var ref = reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
        var rows = jdbc.query("SELECT p.id, p.public_id, pv.version, pv.area_code, pv.state FROM pain p "
                        + "JOIN pain_version pv ON pv.pain_id = p.id WHERE p.public_id = ? "
                        + "AND p.archived_at IS NULL AND p.merged_into IS NULL "
                        + (version == null ? "AND pv.state = 'CONFIRMED'" : "AND pv.version = ?"),
                (rs, i) -> Map.<String, Object>of("id", rs.getObject("id", UUID.class), "ref", rs.getString("public_id"),
                        "version", rs.getLong("version"), "area", rs.getString("area_code"),
                        "state", rs.getString("state")),
                version == null ? new Object[]{ref} : new Object[]{ref, version});
        if (rows.isEmpty()) {
            throw new PainNotFoundException(version == null ? ref + " (no confirmed version)" : ref + " v" + version);
        }
        var r = rows.getFirst();
        var state = String.valueOf(r.get("state"));
        if (!"CONFIRMED".equals(state) && !"PROPOSED".equals(state) && !"SUPERSEDED".equals(state)) {
            throw new IllegalArgumentException(ref + " v" + r.get("version") + " is " + state
                    + ": an outcome relieves a pain as it was worded and kept, not a rejected wording.");
        }
        return new PainAt((UUID) r.get("id"), (String) r.get("ref"), (Long) r.get("version"), (String) r.get("area"),
                state);
    }

    static String type(CallerIdentity caller) {
        return caller.actorType() == null ? "SYSTEM" : caller.actorType().name();
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    static Map<String, Object> detail(Object... kv) {
        var out = new LinkedHashMap<String, Object>();
        for (var i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                out.put(String.valueOf(kv[i]), kv[i + 1]);
            }
        }
        return out;
    }
}
