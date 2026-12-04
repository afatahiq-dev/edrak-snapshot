package com.isc.edrak.wire;

import com.isc.edrak.channel.AccessRequests;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Who reads the wire, and how much of it (ADR-092).
 *
 * <p>Until 29 October 2026 the wire was a validator's alone, and a validator reads every agent. The owner asked to
 * let other people into it, each for the agents he names: Labeeb's traffic, Nawaar's, or every agent's. This keeps
 * those grants, one live grant a person, and decides every reading of the wire by them.
 *
 * <p>The rule, for every endpoint under {@code /api/v1/wire}: the caller is a person, and either holds
 * {@code edrak.validate}, and reads everything as before, or holds a live grant here, and reads the rows of its agents
 * and nothing else. A row is an agent's by the rule the wire's agent filter already reads: its {@code agent_id} or its
 * {@code endpoint_name} names the agent, in any case, so a consult EdrakQi made of Helix on its own behalf is Helix's.
 * The grant is read from the record on every request, so taking it back holds on the very next call.
 *
 * <p>Who grants it is who may add a person ({@link AccessRequests#mayApprove}): a holder of {@code edrak.admin}, or a
 * Knowledge Office validator. Never to themselves, never without a reason, and every grant, change and removal on the
 * audit. A grant gives the wire and only the wire: not validation, not any other page.
 */
@Service
public class WireAccess {

    public static final String OBJECT = "PERSON_WIRE_ACCESS";
    public static final String ACTION_GRANTED = "WIRE_ACCESS_GRANTED";
    public static final String ACTION_CHANGED = "WIRE_ACCESS_CHANGED";
    public static final String ACTION_REVOKED = "WIRE_ACCESS_REVOKED";
    static final String ACTION_PARTIES_READ = "WIRE_ACCESS_AGENTS_READ";

    /** An agent as the wire names it, lower-cased: a registry id, a calling agent, or an endpoint EdrakQi consults. */
    static final Pattern AGENT = Pattern.compile("[a-z0-9][a-z0-9._:@-]{0,159}");
    /** A grant names a handful of agents; past this it is every agent, and should say so. */
    static final int MOST_AGENTS = 50;

    private static final Logger log = LoggerFactory.getLogger(WireAccess.class);

    private final JdbcTemplate jdbc;
    private final WireLive live;
    private final AuditService audit;
    private final Clock clock;

    public WireAccess(JdbcTemplate jdbc, WireLive live, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.live = live;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * A person's live grant.
     *
     * @param agents     the agents it gives, lower-case, empty when it gives every agent
     * @param changedAt  when it was last changed, or null when it stands as it was granted
     */
    public record WireGrant(String grantId, String personSub, boolean everyAgent, List<String> agents, String reason,
                        String grantedBy, Instant grantedAt, String changedBy, Instant changedAt) {
    }

    /**
     * How much of the wire one reader reads.
     *
     * @param everything true for a validator, and for a grant of every agent
     * @param agents     otherwise, the agents whose rows they read, lower-case
     * @param grantId    the grant it rests on; null for a validator, whose reading rests on no grant
     */
    public record Reach(boolean everything, Set<String> agents, UUID grantId) {

        static final Reach VALIDATOR = new Reach(true, Set.of(), null);

        /** Whether a row with this calling agent and this endpoint is within reach: either side names a held agent. */
        public boolean admits(String agentId, String endpointName) {
            return everything
                    || (agentId != null && agents.contains(agentId.toLowerCase(Locale.ROOT)))
                    || (endpointName != null && agents.contains(endpointName.toLowerCase(Locale.ROOT)));
        }

        /** Whether this agent's conversations are within reach (a session belongs to the agent that holds it). */
        public boolean holds(String agentId) {
            return everything || (agentId != null && agents.contains(agentId.toLowerCase(Locale.ROOT)));
        }

        /** The held agents as a SQL array parameter, for {@code lower(x) = any(?)}. */
        public String[] array() {
            return agents.toArray(String[]::new);
        }

        /** The audit's detail, naming the grant a reading rests on when it rests on one. */
        public Map<String, Object> detail(Map<String, Object> detail) {
            if (grantId == null) {
                return detail;
            }
            var out = new LinkedHashMap<String, Object>(detail);
            out.put("wireAccess", grantId.toString());
            out.put("everyAgent", everything);
            if (!everything) {
                out.put("agents", List.copyOf(agents));
            }
            return out;
        }
    }

    /**
     * An agent a grant may name: one the wire has heard, on either side, or one EdrakQi registers.
     *
     * @param id         lower-case, as a grant stores it
     * @param registered whether EdrakQi's registry holds a class for it ({@code agentClass})
     * @param rows       how many rows on the wire name it
     */
    public record WireParty(String id, boolean registered, String agentClass, long rows, Instant lastHeard) {
    }

    // ---- the rule for a reader ------------------------------------------------

    /**
     * What this caller reads of the wire, or a refusal. A person with {@code edrak.validate} reads everything; a person
     * with a live grant reads its agents; an agent never reads it here, whatever a grant row names for its subject.
     */
    public Reach reach(CallerIdentity caller) {
        if (caller == null || caller.isAgent() || caller.actorType() == ActorType.AGENT) {
            throw new NotAuthorizedException("Reading the wire is a person's reading: it carries both sides of every "
                    + "exchange, including other principals'. An agent reads its own conversation through its own "
                    + "credential.");
        }
        if (caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return Reach.VALIDATOR;
        }
        var grant = liveFor(caller.subject()).orElseThrow(() -> new NotAuthorizedException("Reading the wire is "
                + "a validator's, or a person's given the wire of named agents (ADR-092); you hold neither. A person "
                + "who may add people to the console can give it to you, from People."));
        return new Reach(grant.everyAgent(), grant.everyAgent() ? Set.of() : Set.copyOf(grant.agents()),
                UUID.fromString(grant.grantId()));
    }

    /** A person's live grant, read from the record. */
    @Transactional(readOnly = true)
    public Optional<WireGrant> liveFor(String personSub) {
        if (personSub == null || personSub.isBlank()) {
            return Optional.empty();
        }
        return jdbc.query("select " + COLUMNS + " from person_wire_access where person_sub = ? and revoked_at is null",
                GRANT, personSub).stream().findFirst();
    }

    // ---- granting -------------------------------------------------------------

    /** Whether this caller gives and takes back the wire: exactly who may add a person (ADR-085). */
    public static boolean mayGrant(CallerIdentity caller) {
        return AccessRequests.mayApprove(caller);
    }

    /**
     * Gives a person the wire of these agents, or of every agent, or changes what they hold. A reason is required
     * either way. A change closes the person's open streams of the wire, which reopen under the new grant.
     *
     * @param personName how the audit names them beside their subject; never required
     */
    @Transactional
    public WireGrant grant(CallerIdentity caller, String personSub, String personName, boolean everyAgent,
                       Collection<String> agents, String reason) {
        requireGranter(caller, "give a person the wire");
        var sub = personSub == null ? "" : personSub.strip();
        if (sub.isEmpty()) {
            throw new RefusedException("PERSON_REQUIRED", 422, "Name the person the wire is given to.", null);
        }
        var held = everyAgent ? List.<String>of() : normalised(agents);
        var why = reason == null ? "" : reason.strip();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("personSub", sub);
        if (personName != null && !personName.isBlank()) {
            detail.put("personName", clip(personName.strip(), 200));
        }
        detail.put("everyAgent", everyAgent);
        detail.put("agents", held);
        if (sub.equals(caller.subject())) {
            audit.recordDenied(caller, ACTION_GRANTED, OBJECT, null, null, null, detail);
            throw new RefusedException("WIRE_ACCESS_FOR_YOURSELF", 403, "Nobody gives the wire to themselves.",
                    "Ask another person who may add people to the console.");
        }
        if (why.isEmpty()) {
            throw new RefusedException("REASON_REQUIRED", 422, "Say why this person reads the wire of these agents; "
                    + "the reason is kept in the audit.", "Send reason.");
        }
        if (!everyAgent && held.isEmpty()) {
            throw new RefusedException("WIRE_AGENTS_REQUIRED", 422, "Name the agents whose traffic this person "
                    + "reads, or give every agent.", "Send agents, or everyAgent true.");
        }
        why = clip(why, 2000);
        detail.put("reason", why);
        var now = clock.instant();
        var standing = jdbc.query("select " + COLUMNS + " from person_wire_access where person_sub = ? "
                + "and revoked_at is null for update", GRANT, sub).stream().findFirst();
        UUID id;
        String action;
        if (standing.isEmpty()) {
            id = UUID.randomUUID();
            action = ACTION_GRANTED;
            jdbc.update("""
                    insert into person_wire_access (id, person_sub, every_agent, agents, reason, granted_by, granted_at)
                    values (?, ?, ?, ?, ?, ?, ?)
                    """, id, sub, everyAgent, held.toArray(String[]::new), why, caller.subject(), Timestamp.from(now));
        } else {
            var before = standing.get();
            id = UUID.fromString(before.grantId());
            action = ACTION_CHANGED;
            detail.put("wasEveryAgent", before.everyAgent());
            detail.put("wasAgents", before.agents());
            jdbc.update("""
                    update person_wire_access set every_agent = ?, agents = ?, reason = ?, changed_by = ?, changed_at = ?
                    where id = ?
                    """, everyAgent, held.toArray(String[]::new), why, caller.subject(), Timestamp.from(now), id);
            closeStreamsAfterCommit(sub);
        }
        audit.recordAllowed(caller, action, OBJECT, id, null, null, detail);
        log.info("Wire access {} for {} by {}: {}", action, sub, caller.subject(),
                everyAgent ? "every agent" : String.join(", ", held));
        return liveFor(sub).orElseThrow();
    }

    /**
     * Takes the wire back from a person. Their open streams of it are closed, and their next reading is refused.
     *
     * @return the grant taken back, or empty when they held none
     */
    @Transactional
    public Optional<WireGrant> revoke(CallerIdentity caller, String personSub, String reason) {
        requireGranter(caller, "take the wire back");
        var sub = personSub == null ? "" : personSub.strip();
        var standing = jdbc.query("select " + COLUMNS + " from person_wire_access where person_sub = ? "
                + "and revoked_at is null for update", GRANT, sub).stream().findFirst();
        if (standing.isEmpty()) {
            return Optional.empty();
        }
        var grant = standing.get();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("personSub", sub);
        detail.put("everyAgent", grant.everyAgent());
        detail.put("agents", grant.agents());
        if (sub.equals(caller.subject())) {
            audit.recordDenied(caller, ACTION_REVOKED, OBJECT, UUID.fromString(grant.grantId()), null, null, detail);
            throw new RefusedException("WIRE_ACCESS_FOR_YOURSELF", 403, "Nobody changes their own reading of the "
                    + "wire.", "Ask another person who may add people to the console.");
        }
        if (reason != null && !reason.isBlank()) {
            detail.put("reason", clip(reason.strip(), 2000));
        }
        jdbc.update("update person_wire_access set revoked_at = ?, revoked_by = ? where id = ?",
                Timestamp.from(clock.instant()), caller.subject(), UUID.fromString(grant.grantId()));
        audit.recordAllowed(caller, ACTION_REVOKED, OBJECT, UUID.fromString(grant.grantId()), null, null, detail);
        closeStreamsAfterCommit(sub);
        log.info("Wire access taken back from {} by {}", sub, caller.subject());
        return Optional.of(grant);
    }

    /**
     * The agents a grant may name, for the form: every party the wire has heard (the agents that called EdrakQi, and
     * the endpoints EdrakQi called out to), and every agent EdrakQi registers, by id, most heard first. EdrakQi's own
     * internal callers are not offered: what they did for an agent is that agent's, through its endpoint.
     */
    @Transactional(readOnly = true)
    public List<WireParty> parties(CallerIdentity caller) {
        requireGranter(caller, "list the agents of the wire");
        var heard = new TreeMap<String, Object[]>();
        jdbc.query("""
                        select lower(party) as id, count(*) as n, max(occurred_at) as last from (
                            select agent_id as party, occurred_at from mcp_exchange
                            where direction = 'INBOUND' and agent_id is not null
                            union all
                            select endpoint_name, occurred_at from mcp_exchange
                            where direction = 'OUTBOUND' and endpoint_name is not null
                              and endpoint_name not like '/%' and endpoint_name not like 'notifications/%'
                        ) heard group by lower(party)
                        """,
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> heard.put(rs.getString("id"),
                        new Object[]{rs.getLong("n"), rs.getTimestamp("last").toInstant()}));
        var registered = new TreeMap<String, String>();
        jdbc.query("select lower(agent_id) as id, agent_class from agent_role_assignment where revoked_at is null",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        registered.put(rs.getString("id"), rs.getString("agent_class")));
        var ids = new LinkedHashSet<String>(heard.keySet());
        ids.addAll(registered.keySet());
        var out = new ArrayList<WireParty>();
        for (var id : ids) {
            if (!AGENT.matcher(id).matches()) {
                continue;
            }
            var h = heard.get(id);
            out.add(new WireParty(id, registered.containsKey(id), registered.get(id), h == null ? 0L : (Long) h[0],
                    h == null ? null : (Instant) h[1]));
        }
        out.sort((a, b) -> a.rows() != b.rows() ? Long.compare(b.rows(), a.rows()) : a.id().compareTo(b.id()));
        audit.recordRead(caller, ACTION_PARTIES_READ, OBJECT, null, null, null, Map.of("agents", out.size()));
        return List.copyOf(out);
    }

    // ---- helpers ----------------------------------------------------------------

    private void requireGranter(CallerIdentity caller, String what) {
        if (!mayGrant(caller)) {
            throw new RefusedException("NOT_AN_ACCESS_APPROVER", 403, "Only a person holding edrak.admin, or a "
                    + "Knowledge Office validator, may " + what + "; agents never do.", null);
        }
    }

    /** The agents named, lower-case, each once, each one the wire could name. */
    public static List<String> normalised(Collection<String> named) {
        var out = new LinkedHashSet<String>();
        for (var raw : named == null ? List.<String>of() : named) {
            var id = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) {
                continue;
            }
            if (!AGENT.matcher(id).matches()) {
                throw new RefusedException("WIRE_AGENT_INVALID", 422, "«" + raw.strip() + "» is not an agent the "
                        + "wire can name.", "Choose from the agents EdrakQi lists, such as labeeb or nawaar.");
            }
            out.add(id);
        }
        if (out.size() > MOST_AGENTS) {
            throw new RefusedException("WIRE_AGENTS_TOO_MANY", 422, "A grant names at most " + MOST_AGENTS
                    + " agents.", "Give every agent instead.");
        }
        return List.copyOf(out);
    }

    /** After the change is on the record, so a stream reopening at once reads the new grant, not the old one. */
    private void closeStreamsAfterCommit(String personSub) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    live.closeFor(personSub);
                }
            });
        } else {
            live.closeFor(personSub);
        }
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static final String COLUMNS = "id, person_sub, every_agent, agents, reason, granted_by, granted_at, "
            + "changed_by, changed_at";

    private static final RowMapper<WireGrant> GRANT = (rs, n) -> {
        var array = rs.getArray("agents");
        var agents = array == null ? List.<String>of() : Arrays.asList((String[]) array.getArray());
        var changed = rs.getTimestamp("changed_at");
        return new WireGrant(rs.getString("id"), rs.getString("person_sub"), rs.getBoolean("every_agent"),
                List.copyOf(agents), rs.getString("reason"), rs.getString("granted_by"),
                rs.getTimestamp("granted_at").toInstant(), rs.getString("changed_by"),
                changed == null ? null : changed.toInstant());
    };
}
