package com.isc.edrak.pain;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * Mining checklist C-09: a pain merges only on a person's confirmation, never on a similarity score.
 *
 * <p>The intake records a person's words as testimony on an existing pain when their wording overlaps it enough
 * ({@code edrak.pain.match-threshold}); no person decided that the two sayings are one pain. This lets a person with
 * authority over the area undo such a match: the words become a pain of their own, PROPOSED, and the observation
 * follows them, so every count reads it where it now belongs. Only a MATCHED observation splits: a corroboration was
 * the agent's naming, and a NEW one is already its own pain. Each split is kept in {@code pain_observation_split}
 * (append-only) and audited.
 */
@Service
public class ObservationSplits {

    public static final String ACTION_SPLIT = "PAIN_OBSERVATION_SPLIT";

    /** One statement a score joined to this pain: what a person may split out. */
    public record Matched(UUID id, String sessionRef, String agentId, List<String> quotes, Instant observedAt) {
    }

    /** The result of a split: the pain the words now stand on. */
    public record Split(UUID observation, String fromPain, String intoPain, String reason) {
    }

    private final JdbcTemplate jdbc;
    private final PainRegister register;
    private final PainRepository pains;
    private final AuthorityService authority;
    private final DomainAuthority domainAuthority;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;

    public ObservationSplits(JdbcTemplate jdbc, PainRegister register, PainRepository pains, AuthorityService authority,
                             DomainAuthority domainAuthority, AuditService audit, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.register = register;
        this.pains = pains;
        this.authority = authority;
        this.domainAuthority = domainAuthority;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    /** The statements a score joined to this pain, oldest first, for a caller who may read the pain. */
    @Transactional(readOnly = true)
    public List<Matched> matched(String painRef, CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain().getPublicId();
        return jdbc.query("""
                select id, session_public_id, agent_id, quotes::text, observed_at from pain_observation
                where pain_public_id = ? and origin = 'MATCHED' order by observed_at, id""",
                (rs, i) -> new Matched(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        quotes(rs.getString(4)), rs.getTimestamp(5).toInstant()), pain);
    }

    /**
     * Splits one matched statement out of this pain: proposed as a pain of its own in the person's words, and the
     * observation moved onto it.
     */
    @Transactional
    public Split split(String painRef, UUID observationId, String reason, CallerIdentity caller) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Splitting a statement out of a pain says why.");
        }
        var current = register.require(painRef, caller);
        var pain = current.getPain().getPublicId();
        var rows = jdbc.queryForList("""
                select o.id, o.origin, o.pain_version, o.session_public_id, o.quotes::text as quotes,
                       v.statement_language, v.area_code, v.classification
                from pain_observation o join pain p on p.id = o.pain_id
                join pain_version v on v.pain_id = p.id and v.version = o.pain_version
                where o.id = ? and o.pain_public_id = ? for update of o""", observationId, pain);
        if (rows.isEmpty()) {
            throw new RefusedException("OBSERVATION_NOT_ON_PAIN", 404, observationId + " is not an observation of "
                    + pain + ".", "List the statements matched to it: GET /api/v1/pains/" + pain + "/matched.");
        }
        var row = rows.getFirst();
        var area = (String) row.get("area_code");
        var detail = new LinkedHashMap<String, Object>();
        detail.put("observation", observationId.toString());
        detail.put("areaCode", area);
        if (!mayDecide(caller, area)) {
            audit.recordDenied(caller, ACTION_SPLIT, "PAIN", null, pain, null, detail);
            throw new NotAuthorizedException(("Splitting a statement out of %s is for a person who may validate "
                    + "pains in %s; an agent never does.").formatted(pain, area));
        }
        if (!"MATCHED".equals(row.get("origin"))) {
            throw new RefusedException("OBSERVATION_NOT_MATCHED", 409, observationId + " is " + row.get("origin")
                    + ": only a statement a score joined to the pain (MATCHED) is split out.",
                    "A corroboration was the agent's naming; a NEW statement is already its own pain.");
        }
        var quotes = quotes((String) row.get("quotes"));
        var session = (String) row.get("session_public_id");
        var proposed = register.propose(new ProposePainCommand(quotes.getFirst(),
                (String) row.get("statement_language"), area, List.of(), null,
                com.isc.edrak.common.Classification.valueOf((String) row.get("classification")),
                PainOrigin.AGENT_CONVERSATION, session, new PainEvidence(quotes, List.of())), caller);
        var into = proposed.getPain();
        pains.flush(); // the new pain is written before the observation that now refers to it
        var now = clock.instant();
        jdbc.update("""
                update pain_observation set pain_id = ?, pain_public_id = ?, pain_version = ?, origin = 'SPLIT'
                where id = ?""", into.getId(), into.getPublicId(), proposed.getVersion(), observationId);
        jdbc.update("""
                insert into pain_observation_split (id, observation_id, from_pain_public_id, from_pain_version,
                    into_pain_public_id, split_by, split_at, reason)
                values (?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), observationId, pain,
                ((Number) row.get("pain_version")).longValue(), into.getPublicId(), caller.subject(),
                Timestamp.from(now), reason.strip());
        detail.put("into", into.getPublicId());
        detail.put("session", String.valueOf(session));
        detail.put("reason", reason.strip());
        audit.recordAllowed(caller, ACTION_SPLIT, "PAIN", null, pain, null, detail);
        return new Split(observationId, pain, into.getPublicId(), reason.strip());
    }

    private boolean mayDecide(CallerIdentity caller, String area) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return false;
        }
        return authority.canValidate(caller, List.of(area))
                || domainAuthority.authorizes(caller, List.of(area), DomainAuthority.VALIDATE_PAIN).isPresent();
    }

    private List<String> quotes(String raw) {
        return raw == null ? List.of() : json.readValue(raw, new TypeReference<List<String>>() { });
    }
}
