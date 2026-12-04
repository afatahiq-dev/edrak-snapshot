package com.isc.edrak.retention;

import com.isc.edrak.governance.AuditActions;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Forgetting, as a faculty rather than a purge (ADR-042).
 *
 * <p>Three things leave memory, three ways. A proposal nobody decided
 * within the policy's window leaves <em>working memory</em> by being closed
 * — rejected with the reason on its record, content kept — never by
 * deletion. A source nothing cites, older than the window, is named for
 * Platform to remove from object storage; the record of it stays. Read
 * audit — the trace that someone recalled something, which grows with
 * every question — is the one thing actually deleted, and only by an act
 * that is itself audited: what was removed, up to when, under which policy
 * version, by whom. The audit of writes, validations, authority and keys
 * is never touched, and the guard says so.
 *
 * <p>Nothing here runs on a schedule, and nothing runs while the policy is
 * unsigned: the review always answers, the act always refuses.
 */
@Service
public class RetentionService {

    static final String ACTION_PURGE = "AUDIT_PURGED";
    static final String OBJECT_RETENTION = "RETENTION";

    /** The audit actions that are reads: the one list, shared with the activity log. */
    static final String READ_ACTION_PREDICATE = AuditActions.READ_PREDICATE;

    private final RetentionProperties policy;
    private final JdbcTemplate jdbc;
    private final AuditService auditService;
    private final Clock clock;

    public RetentionService(RetentionProperties policy, JdbcTemplate jdbc, AuditService auditService, Clock clock) {
        this.policy = policy;
        this.jdbc = jdbc;
        this.auditService = auditService;
        this.clock = clock;
    }

    public record Candidate(String publicId, String kind, long daysOld, String title, String owner, Long version) {
    }

    public record ReadAudit(long rows, String oldest, String cutoff, long neverForgotten) {
    }

    public record Review(boolean signed, List<String> signedBy, String policyVersion,
                         int readAuditMonths, int proposalMonths, int sourceMonths,
                         List<Candidate> staleProposals, List<Candidate> uncitedSources,
                         ReadAudit readAudit, int suspendedSessionDays, List<Candidate> expiredSessions, String note) {
    }

    @Transactional(readOnly = true)
    public Review review() {
        var now = clock.instant();
        var proposalCutoff = now.minus(policy.proposalMonths() * 30L, ChronoUnit.DAYS);
        var sourceCutoff = now.minus(policy.sourceMonths() * 30L, ChronoUnit.DAYS);
        var auditCutoff = now.minus(policy.readAuditMonths() * 30L, ChronoUnit.DAYS);

        var stale = new ArrayList<Candidate>();
        stale.addAll(candidates("select e.public_id as id, v.title, v.created_at, array_to_string(v.domain_codes, ',') as owner, v.version "
                + "from knowledge_version v join knowledge_entry e on e.id = v.knowledge_id where v.state = 'PROPOSED' and v.created_at < ?", "KNOWLEDGE", proposalCutoff, now));
        stale.addAll(candidates("select e.public_id as id, v.name as title, v.created_at, array_to_string(v.domain_codes, ',') as owner, v.version "
                + "from experience_version v join experience e on e.id = v.experience_id where v.state = 'PROPOSED' and v.created_at < ?", "EXPERIENCE", proposalCutoff, now));
        stale.addAll(candidates("select public_id as id, title, created_at, array_to_string(domain_codes, ',') as owner, null::bigint as version "
                + "from decision_record where state = 'PROPOSED' and created_at < ?", "DECISION", proposalCutoff, now));
        stale.addAll(candidates("select l.public_id as id, v.statement as title, v.created_at, array_to_string(v.domain_codes, ',') as owner, v.version "
                + "from learning_version v join learning l on l.id = v.learning_id where v.state = 'PROPOSED' and v.created_at < ?", "LEARNING", proposalCutoff, now));
        stale.addAll(candidates("select public_id as id, title, created_at, coalesce(assigned_owner_function, 'unrouted') as owner, null::bigint as version "
                + "from extraction_proposal where state = 'ROUTED' and created_at < ?", "EXTRACTION_PROPOSAL", proposalCutoff, now));

        var sources = candidates("select a.public_id as id, coalesce(a.original_filename, a.object_uri) as title, a.received_at as created_at, "
                + "coalesce(a.source_department, '') as owner, null::bigint as version from source_artifact a where a.received_at < ? "
                + "and not exists (select 1 from source_fragment f join knowledge_version_source_ref r on r.source_fragment_id = f.id where f.source_artifact_id = a.id) "
                + "and not exists (select 1 from source_fragment f join object_source_ref o on o.source_fragment_id = f.id where f.source_artifact_id = a.id) "
                + "and not exists (select 1 from source_fragment f join proposal_source_ref p on p.source_fragment_id = f.id "
                + "  join extraction_proposal x on x.id = p.proposal_id where f.source_artifact_id = a.id and x.state in ('ROUTED','PENDING','CONFIRMED'))",
                "SOURCE", sourceCutoff, now);

        var rows = jdbc.queryForObject("select count(*) from audit_event where " + READ_ACTION_PREDICATE + " and occurred_at < ?", Long.class,
                java.sql.Timestamp.from(auditCutoff));
        var oldest = jdbc.queryForList("select min(occurred_at) as t from audit_event where " + READ_ACTION_PREDICATE, java.sql.Timestamp.class);
        var kept = jdbc.queryForObject("select count(*) from audit_event where not " + READ_ACTION_PREDICATE, Long.class);
        var readAudit = new ReadAudit(rows == null ? 0 : rows,
                oldest.isEmpty() || oldest.getFirst() == null ? null : oldest.getFirst().toInstant().toString(),
                auditCutoff.toString(), kept == null ? 0 : kept);

        // ARP-001 §13: a suspended session is resumable according to the retention policy.
        var sessionCutoff = now.minus(policy.suspendedSessionDays(), ChronoUnit.DAYS);
        var expiredSessions = new ArrayList<Candidate>(candidates("select public_id as id, coalesce(purpose, agent_id) as title, function_code as owner, suspended_at as created_at, null::bigint as version "
                + "from agent_session where state = 'SUSPENDED' and suspended_at < ?", "AGENT_SESSION", sessionCutoff, now));
        // And a session left live with nothing said for as long (ADR-066). It
        // was never suspended, so the rule above could not see it; and until
        // ADR-066 every resume refreshed last_activity_at, so one an agent kept
        // reconnecting to looked active however long ago its conversation ended.
        // last_activity_at now moves only on a real act in the conversation.
        expiredSessions.addAll(candidates("select public_id as id, 'idle, never suspended: ' || coalesce(purpose, agent_id) as title, "
                + "function_code as owner, last_activity_at as created_at, null::bigint as version from agent_session "
                + "where state in ('ACTIVE', 'INTERVENTION_PENDING', 'GOVERNANCE_PENDING', 'CAPABILITY_NEGOTIATION') "
                + "and last_activity_at < ?", "AGENT_SESSION", sessionCutoff, now));

        return new Review(policy.signed(), policy.signedBy(), policy.policyVersion(),
                policy.readAuditMonths(), policy.proposalMonths(), policy.sourceMonths(),
                List.copyOf(stale), sources, readAudit, policy.suspendedSessionDays(), expiredSessions,
                policy.signed()
                        ? "Policy signed by " + String.join(", ", policy.signedBy()) + ". Closing a proposal is a validator's act; purging read audit is an audited act; removing a source's bytes is Platform's."
                        : "The retention policy is UNSIGNED (docs/production/decisions-required.md §2). Everything here is what the drafted numbers would do; nothing is removed until Compliance and Platform sign and the environment carries edrak.retention.signed-by.");
    }

    private List<Candidate> candidates(String sql, String kind, Instant cutoff, Instant now) {
        var out = new ArrayList<Candidate>();
        for (var row : jdbc.queryForList(sql, java.sql.Timestamp.from(cutoff))) {
            var created = row.get("created_at") instanceof java.sql.Timestamp ts ? ts.toInstant() : now;
            out.add(new Candidate(String.valueOf(row.get("id")), kind, ChronoUnit.DAYS.between(created, now),
                    String.valueOf(row.get("title")), String.valueOf(row.get("owner")),
                    row.get("version") instanceof Number n ? n.longValue() : null));
        }
        return out;
    }

    public record Purge(boolean dryRun, long rows, String cutoff, String policyVersion, String actor) {
    }

    /**
     * Deletes read audit rows older than the policy's window — the one act
     * of true forgetting — under three guards: a validator's identity, a
     * signed policy, and a cut-off no later than the policy allows. The act
     * is audited before the rows go, and the append-only trigger is lowered
     * for exactly this statement, as V016 prescribes.
     */
    @Transactional
    public Purge purgeReadAudit(Instant before, boolean dryRun, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE) || caller.isAgent()) {
            throw new NotAuthorizedException("Forgetting is a human validator's act.");
        }
        var allowed = clock.instant().minus(policy.readAuditMonths() * 30L, ChronoUnit.DAYS);
        var cutoff = before == null || before.isAfter(allowed) ? allowed : before;
        var rows = jdbc.queryForObject("select count(*) from audit_event where " + READ_ACTION_PREDICATE + " and occurred_at < ?",
                Long.class, java.sql.Timestamp.from(cutoff));
        var count = rows == null ? 0 : rows;
        if (dryRun) {
            return new Purge(true, count, cutoff.toString(), policy.policyVersion(), caller.subject());
        }
        if (!policy.signed()) {
            throw new IllegalStateException("The retention policy is unsigned; read audit is kept until Compliance and Platform sign it "
                    + "(edrak.retention.signed-by). Dry run reports " + count + " row(s) that would go.");
        }
        auditService.recordAllowed(caller, ACTION_PURGE, OBJECT_RETENTION, UUID.randomUUID(), null, null,
                Map.of("rows", count, "cutoff", cutoff.toString(), "policyVersion", policy.policyVersion(),
                        "signedBy", policy.signedBy(), "scope", "read actions only; writes, validations, authority and keys untouched"));
        jdbc.execute("alter table audit_event disable trigger trg_audit_event_append_only");
        try {
            jdbc.update("delete from audit_event where " + READ_ACTION_PREDICATE + " and occurred_at < ?", java.sql.Timestamp.from(cutoff));
        } finally {
            jdbc.execute("alter table audit_event enable trigger trg_audit_event_append_only");
        }
        return new Purge(false, count, cutoff.toString(), policy.policyVersion(), caller.subject());
    }
}
