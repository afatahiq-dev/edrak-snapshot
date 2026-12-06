package com.isc.edrak.manufacturing;

import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Who is the expert of an area (ADR-093).
 *
 * <p>Helix drafts what an experience is missing; somebody has to say whether the draft is right. Nawaar has no real
 * experts yet and Labeeb is not wired, so until 31 October 2026 every draft landed on the owner as a blank question.
 * This keeps the people named expert for an area — the ones the manufacturing engine brings an area's drafts to.
 *
 * <p>Naming is a governed act. Whoever may validate in the area names its experts (their function holds a confirm
 * grant over it, or the wildcard: the Knowledge Office); an agent never does. Every naming and removal is audited, with
 * the reason. When an area has nobody named, its drafts go to the people with authority over it, as everything else
 * there does — the engine never waits for an expert to be named.
 *
 * <p>Being named gives no authority. An expert who cannot validate in the area proposes what they accept, and a
 * person who can confirms it; an expert who can validate there confirms it in the same act.
 */
@Service
public class AreaExperts {

    public static final String OBJECT = "AREA_EXPERT";
    public static final String ACTION_NAMED = "AREA_EXPERT_NAMED";
    public static final String ACTION_REMOVED = "AREA_EXPERT_REMOVED";

    /** One person named expert for one area. */
    public record AreaExpert(String id, String areaCode, String personSub, String personName, String reason,
                         String namedBy, Instant namedAt) {
    }

    private final JdbcTemplate jdbc;
    private final AuthorityService authority;
    private final DomainRegistryService domains;
    private final AuditService audit;
    private final Clock clock;

    public AreaExperts(JdbcTemplate jdbc, AuthorityService authority, DomainRegistryService domains, AuditService audit,
                       Clock clock) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.domains = domains;
        this.audit = audit;
        this.clock = clock;
    }

    private static final String COLUMNS = "id, domain_code, person_sub, person_name, reason, named_by, named_at";

    private static AreaExpert row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new AreaExpert(rs.getObject("id", UUID.class).toString(), rs.getString("domain_code"),
                rs.getString("person_sub"), rs.getString("person_name"), rs.getString("reason"),
                rs.getString("named_by"), rs.getTimestamp("named_at").toInstant());
    }

    /** The live experts of these areas, oldest naming first. */
    @Transactional(readOnly = true)
    public List<AreaExpert> of(Collection<String> areas) {
        if (areas == null || areas.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM area_expert WHERE removed_at IS NULL AND domain_code = ANY(?) "
                + "ORDER BY named_at, person_sub", AreaExperts::row, (Object) areas.toArray(String[]::new));
    }

    /** Every live naming, by area. */
    @Transactional(readOnly = true)
    public List<AreaExpert> all() {
        return jdbc.query("SELECT " + COLUMNS + " FROM area_expert WHERE removed_at IS NULL "
                + "ORDER BY domain_code, named_at", AreaExperts::row);
    }

    /** Whether this person is named expert for any of these areas. */
    @Transactional(readOnly = true)
    public boolean isExpert(String personSub, Collection<String> areas) {
        if (personSub == null || areas == null || areas.isEmpty()) {
            return false;
        }
        var n = jdbc.queryForObject("SELECT count(*) FROM area_expert WHERE removed_at IS NULL AND person_sub = ? "
                + "AND domain_code = ANY(?)", Long.class, personSub, areas.toArray(String[]::new));
        return n != null && n > 0;
    }

    /** Whether this caller may name or remove an area's experts: a person who may validate in the area. */
    public boolean mayName(CallerIdentity caller, String area) {
        return caller != null && !caller.isAgent() && area != null && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && authority.canValidate(caller, List.of(area));
    }

    /**
     * Names a person expert for an area. Naming someone already named answers with the standing naming and writes
     * nothing.
     */
    @Transactional
    public AreaExpert name(CallerIdentity caller, String area, String personSub, String personName, String reason) {
        var code = area == null ? null : area.strip();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("area", String.valueOf(code));
        detail.put("person", String.valueOf(personSub));
        if (!mayName(caller, code)) {
            audit.recordDenied(caller, ACTION_NAMED, OBJECT, null, null, null, detail);
            throw new NotAuthorizedException(("Naming the expert of %s is for a person who may validate in it, or the "
                    + "Knowledge Office; an agent never names one.").formatted(code));
        }
        if (domains.confirmed(code).isEmpty()) {
            throw new RefusedException("AREA_NOT_GOVERNED", 422, code + " is not an area ISC governs.",
                    "Name an expert for a confirmed area.", "area");
        }
        if (personSub == null || personSub.isBlank()) {
            throw new RefusedException("EXPERT_PERSON_REQUIRED", 422, "Name the person: their sign-in subject.",
                    "Send personSub.", "personSub");
        }
        if (reason == null || reason.isBlank()) {
            throw new RefusedException("EXPERT_REASON_REQUIRED", 422, "Say why this person is the area's expert; "
                    + "the reason is kept in the audit.", "Send reason.", "reason");
        }
        var sub = personSub.strip();
        var standing = jdbc.query("SELECT " + COLUMNS + " FROM area_expert WHERE removed_at IS NULL AND domain_code = ? "
                + "AND person_sub = ?", AreaExperts::row, code, sub);
        if (!standing.isEmpty()) {
            return standing.getFirst();
        }
        var id = UUID.randomUUID();
        var now = clock.instant();
        var name = personName == null || personName.isBlank() ? null : personName.strip();
        jdbc.update("INSERT INTO area_expert (id, domain_code, person_sub, person_name, reason, named_by, named_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", id, code, sub, name, reason.strip(), caller.subject(),
                Timestamp.from(now));
        detail.put("reason", reason.strip());
        if (name != null) {
            detail.put("name", name);
        }
        audit.recordAllowed(caller, ACTION_NAMED, OBJECT, id, null, null, detail);
        return new AreaExpert(id.toString(), code, sub, name, reason.strip(), caller.subject(), now);
    }

    public static final String ACTION_AUTHORIZED = "DOMAIN_AUTHORITY_GRANTED";

    /**
     * Gives a named actor validation actions in an area (ADR-103 amendment 2, Q1/Q2): a person, or an agent such as
     * Nawaar by its agent id. Names the actor first when not named. The authority source, who authorized and the
     * effective period are kept on the naming and in the audit; revocation is {@link #remove}. Only a person who may
     * validate in the area authorizes; an agent never does. A new authorization replaces the actions an earlier one gave
     * without rewriting it: the earlier grant's row is closed and kept, and a new row, pointing back at it through
     * {@code supersedes}, holds the new grant (C-04).
     */
    @Transactional
    public AreaExpert authorize(CallerIdentity caller, String area, String actor, String actorType,
                                java.util.Collection<String> actions, String source, Instant from, Instant to,
                                String reason) {
        var code = area == null ? null : area.strip();
        var type = actorType == null || actorType.isBlank() ? "HUMAN" : actorType.strip().toUpperCase(java.util.Locale.ROOT);
        var wanted = actions == null ? List.<String>of() : actions.stream().filter(java.util.Objects::nonNull)
                .map(a -> a.strip().toUpperCase(java.util.Locale.ROOT)).distinct().sorted().toList();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("area", String.valueOf(code));
        detail.put("actor", String.valueOf(actor));
        detail.put("actorType", type);
        detail.put("actions", wanted);
        if (!mayName(caller, code)) {
            audit.recordDenied(caller, ACTION_AUTHORIZED, OBJECT, null, null, null, detail);
            throw new NotAuthorizedException(("Authorizing domain validation in %s is for a person who may validate in "
                    + "it, or the Knowledge Office; an agent never authorizes one.").formatted(code));
        }
        if (!type.equals("HUMAN") && !type.equals("AGENT")) {
            throw new RefusedException("ACTOR_TYPE_UNKNOWN", 422, "actorType is HUMAN or AGENT.", "Send one.",
                    "actorType");
        }
        if (wanted.isEmpty() || !com.isc.edrak.pain.DomainAuthority.ACTIONS.containsAll(wanted)) {
            throw new RefusedException("AUTHORITY_ACTIONS_REQUIRED", 422, "Name the actions: "
                    + com.isc.edrak.pain.DomainAuthority.ACTIONS + ".", "Send actions.", "actions");
        }
        if (source == null || source.isBlank()) {
            throw new RefusedException("AUTHORITY_SOURCE_REQUIRED", 422, "Say on what authority this actor validates "
                    + "in the area (a ruling, an appointment, a law).", "Send source.", "source");
        }
        var start = from == null ? clock.instant() : from;
        if (to != null && !to.isAfter(start)) {
            throw new RefusedException("AUTHORITY_PERIOD_EMPTY", 422, "The authority ends before it starts.",
                    "Send an end after the start, or none.", "to");
        }
        var expert = name(caller, code, actor, null, reason == null || reason.isBlank() ? source : reason);
        var now = clock.instant();
        // A grant once given is part of the record (C-04): a new one does not rewrite it. The standing row is closed
        // and a new row carries the same naming forward with the new grant, pointing back at the row it replaces, so
        // what the actor could do in the area, on what authority and since when, stays readable for every period.
        var held = UUID.fromString(expert.id());
        var granted = jdbc.queryForObject("SELECT authorized_at IS NOT NULL FROM area_expert WHERE id = ?",
                Boolean.class, held);
        if (Boolean.TRUE.equals(granted)) {
            var next = UUID.randomUUID();
            jdbc.update("UPDATE area_expert SET removed_at = ?, removed_by = ?, removed_reason = ? WHERE id = ?",
                    Timestamp.from(now), caller.subject(), "Superseded by a new grant (" + next + ").", held);
            jdbc.update("""
                    INSERT INTO area_expert (id, domain_code, person_sub, person_name, reason, named_by, named_at,
                        supersedes)
                    SELECT ?, domain_code, person_sub, person_name, reason, named_by, named_at, id
                    FROM area_expert WHERE id = ?""", next, held);
            detail.put("supersedes", held.toString());
            expert = new AreaExpert(next.toString(), expert.areaCode(), expert.personSub(), expert.personName(),
                    expert.reason(), expert.namedBy(), expert.namedAt());
        }
        jdbc.update("""
                UPDATE area_expert SET actor_type = ?, validation_actions = ?, authority_source = ?, authorized_by = ?,
                    authorized_at = ?, effective_from = ?, effective_to = ? WHERE id = ?""", type,
                wanted.toArray(String[]::new), source.strip(), caller.subject(), Timestamp.from(now),
                Timestamp.from(start), to == null ? null : Timestamp.from(to), UUID.fromString(expert.id()));
        detail.put("source", source.strip());
        detail.put("from", start.toString());
        if (to != null) {
            detail.put("to", to.toString());
        }
        audit.recordAllowed(caller, ACTION_AUTHORIZED, OBJECT, UUID.fromString(expert.id()), null, null, detail);
        return expert;
    }

    /** Closes a naming; empty when the person was not named for the area. */
    @Transactional
    public Optional<AreaExpert> remove(CallerIdentity caller, String area, String personSub, String reason) {
        var code = area == null ? null : area.strip();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("area", String.valueOf(code));
        detail.put("person", String.valueOf(personSub));
        if (!mayName(caller, code)) {
            audit.recordDenied(caller, ACTION_REMOVED, OBJECT, null, null, null, detail);
            throw new NotAuthorizedException(("Removing the expert of %s is for a person who may validate in it, or "
                    + "the Knowledge Office.").formatted(code));
        }
        var standing = jdbc.query("SELECT " + COLUMNS + " FROM area_expert WHERE removed_at IS NULL AND domain_code = ? "
                + "AND person_sub = ?", AreaExperts::row, code, personSub == null ? "" : personSub.strip());
        if (standing.isEmpty()) {
            return Optional.empty();
        }
        var expert = standing.getFirst();
        var why = reason == null || reason.isBlank() ? null : reason.strip();
        jdbc.update("UPDATE area_expert SET removed_at = ?, removed_by = ?, removed_reason = ? WHERE id = ?",
                Timestamp.from(clock.instant()), caller.subject(), why, UUID.fromString(expert.id()));
        if (why != null) {
            detail.put("reason", why);
        }
        audit.recordAllowed(caller, ACTION_REMOVED, OBJECT, UUID.fromString(expert.id()), null, null, detail);
        return Optional.of(expert);
    }
}
