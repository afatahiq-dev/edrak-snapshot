package com.isc.edrak.pain;

import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Who holds domain authority in an area (ADR-103 amendment 2, the owner's rulings Q1 and Q2 of 11 November 2026).
 *
 * <p>A domain expert is a named person, or an explicitly authorized domain actor (Nawaar), with a defined scope and
 * accountability: an {@code area_expert} naming (ADR-093) that carries validation actions, an authority source, who
 * authorized it and when, and an effective period; it is revoked by removing the naming. Holding an area-function grant
 * is <b>not</b> domain authority: a grant still lets a person confirm a pain, recorded as
 * {@link ConfirmationBasis#PERSON_AREA_AUTHORITY}, and a domain expert's act is recorded as
 * {@link ConfirmationBasis#DOMAIN_EXPERT} or {@link ConfirmationBasis#DOMAIN_EXPERT_AGENT}.
 *
 * <p>A domain expert is never a required participant: Helix's delegated confirmation of an eligible pain needs no one
 * (amendment 1). Evidence gathering, proposing pains and asking Helix are other permissions; an agent needs no naming
 * for them. Read only when {@code edrak.pain.domain-authority.enabled}; off, no naming authorizes anything, as before.
 */
@Service
public class DomainAuthority {

    public static final String VALIDATE_PAIN = "VALIDATE_PAIN";
    public static final String RULE_CORE_PAIN = "RULE_CORE_PAIN";
    public static final String REVIEW_REGULATED_DECISION = "REVIEW_REGULATED_DECISION";
    public static final Set<String> ACTIONS = Set.of(VALIDATE_PAIN, RULE_CORE_PAIN, REVIEW_REGULATED_DECISION);

    /** One naming that authorizes an action in an area, as it stands. */
    public record Authorization(String id, String area, String actor, String actorType, List<String> actions,
                                String source, String authorizedBy, Instant from, Instant to) {

        /**
         * What a decision taken on this authority records beside its basis: which naming it used, the actor named
         * (an agent's id, which its token's subject does not carry), on what source and by whom. An agent decides
         * under a service account's subject, so without these the audit could not say which named agent it was.
         */
        public java.util.Map<String, Object> provenance() {
            var p = new java.util.LinkedHashMap<String, Object>();
            p.put("authority", id);
            p.put("authorityArea", area);
            p.put("authorizedActor", actor);
            p.put("authoritySource", source);
            p.put("authorizedBy", String.valueOf(authorizedBy));
            return p;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean enabled;

    public DomainAuthority(JdbcTemplate jdbc, Clock clock,
                           @Value("${edrak.pain.domain-authority.enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /** The actor a caller is in the registry: a person's subject, an agent's id; none for a system caller. */
    static Optional<String[]> actorOf(CallerIdentity caller) {
        if (caller == null || caller.actorType() == ActorType.SYSTEM) {
            return Optional.empty();
        }
        if (caller.isAgent()) {
            return caller.agentId() == null || caller.agentId().isBlank() ? Optional.empty()
                    : Optional.of(new String[]{caller.agentId(), "AGENT"});
        }
        return caller.subject() == null ? Optional.empty() : Optional.of(new String[]{caller.subject(), "HUMAN"});
    }

    /**
     * The naming authorizing {@code caller} to take {@code action} in every one of {@code areas} now; empty when any
     * area lacks one, when the switch is off, or for a system caller.
     */
    @Transactional(readOnly = true)
    public Optional<Authorization> authorizes(CallerIdentity caller, Collection<String> areas, String action) {
        if (!enabled || areas == null || areas.isEmpty() || !ACTIONS.contains(action)) {
            return Optional.empty();
        }
        var actor = actorOf(caller);
        if (actor.isEmpty()) {
            return Optional.empty();
        }
        Authorization first = null;
        for (var area : areas) {
            var found = live(area, actor.get()[0], actor.get()[1], action);
            if (found.isEmpty()) {
                return Optional.empty();
            }
            if (first == null) {
                first = found.getFirst();
            }
        }
        return Optional.ofNullable(first);
    }

    /** Every live naming in these areas that holds {@code action} now: who may validate there besides the grants. */
    @Transactional(readOnly = true)
    public List<Authorization> holders(Collection<String> areas, String action) {
        if (!enabled || areas == null || areas.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<Authorization>();
        for (var area : areas) {
            out.addAll(live(area, null, null, action));
        }
        return out;
    }

    private List<Authorization> live(String area, String actor, String actorType, String action) {
        var now = Timestamp.from(clock.instant());
        var sql = new StringBuilder("""
                select id, domain_code, person_sub, actor_type, validation_actions, authority_source, authorized_by,
                       effective_from, effective_to
                from area_expert
                where removed_at is null and domain_code = ? and ? = any(validation_actions)
                  and effective_from <= ? and (effective_to is null or effective_to > ?)""");
        var args = new ArrayList<Object>(List.of(area, action, now, now));
        if (actor != null) {
            sql.append(" and person_sub = ? and actor_type = ?");
            args.add(actor);
            args.add(actorType);
        }
        sql.append(" order by effective_from, person_sub");
        return jdbc.query(sql.toString(), (rs, n) -> {
            var actions = new ArrayList<String>();
            for (var a : (Object[]) rs.getArray("validation_actions").getArray()) {
                actions.add(String.valueOf(a));
            }
            var to = rs.getTimestamp("effective_to");
            return new Authorization(rs.getString("id"), rs.getString("domain_code"), rs.getString("person_sub"),
                    rs.getString("actor_type"), List.copyOf(actions), rs.getString("authority_source"),
                    rs.getString("authorized_by"), rs.getTimestamp("effective_from").toInstant(),
                    to == null ? null : to.toInstant());
        }, args.toArray());
    }
}
