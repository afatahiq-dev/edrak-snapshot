package com.isc.edrak.authorityshadow;

import com.isc.edrak.accounts.ConsoleAccounts;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.DecisionTaken;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.evidence.DecisionEvidenceGatherer;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * Compares who decided each confirm and reject with who the authority map, version 2, says would have (ADR-095 §5,
 * Phase 2).
 *
 * <p>Heard after the deciding transaction commits and written in a transaction of its own, exactly as the decision's
 * evidence is ({@code DecisionEvidenceRecorder}): a comparison that fails is said in the log and the decision stands.
 * Every governed decision passes through {@code validation_record}, so this hears them all.
 *
 * <p>The outcome is one of four. NO_MAP: no map v2 was readable. NOT_COVERED: map v2 is readable and does not cover
 * the item. MATCH: the decider is a holder map v2 names (a named expert by their subject, a function by its code, a
 * bound capability by its class), or map v2 falls back for the item and the decider's function is its fallback.
 * MISMATCH otherwise, with the reason in a sentence. Nothing reads this to allow or refuse anything; Phase 3 and 4
 * are not authorized.
 *
 * <p>Switched by {@code edrak.authority-shadow.enabled} (default true), read on every decision so the switch is the
 * same one the map v2 reader answers to. Switched off, nothing is compared and nothing is written.
 */
@Component
public class ShadowComparisonRecorder {

    public static final String ENABLED_PROPERTY = "edrak.authority-shadow.enabled";
    public static final String ACTION_BACKFILL = "AUTHORITY_SHADOW_BACKFILL";

    private static final Logger log = LoggerFactory.getLogger(ShadowComparisonRecorder.class);

    /** What a backfill did. */
    public record Backfill(LocalDate since, boolean enabled, int examined, int recorded, int alreadyRecorded,
                           int failed, int capabilityVerdicts) {
    }

    private final ObjectProvider<ShadowAuthority> shadows;
    private final DecisionEvidenceGatherer gatherer;
    private final ShadowItems items;
    private final ShadowCapabilityVerdicts capabilities;
    private final JdbcTemplate jdbc;
    private final Environment environment;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate tx;

    public ShadowComparisonRecorder(ObjectProvider<ShadowAuthority> shadows, DecisionEvidenceGatherer gatherer,
                                    ShadowItems items, ShadowCapabilityVerdicts capabilities, JdbcTemplate jdbc,
                                    Environment environment, AuditService audit, Clock clock,
                                    PlatformTransactionManager transactions) {
        this.shadows = shadows;
        this.gatherer = gatherer;
        this.items = items;
        this.capabilities = capabilities;
        this.jdbc = jdbc;
        this.environment = environment;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean enabled() {
        return environment.getProperty(ENABLED_PROPERTY, Boolean.class, Boolean.TRUE);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDecision(DecisionTaken decision) {
        if (!enabled()) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> {
                compare(decision);
                if (AuditService.OBJECT_KNOWLEDGE_VERSION.equals(decision.objectType())) {
                    capabilities.pairForKnowledgeVersion(decision.objectId());
                }
            });
        } catch (RuntimeException failed) {
            log.warn("Who would have decided the {} of {} {} (validation record {}) was not compared; the decision "
                            + "stands: {}", decision.decision(), decision.objectType(), decision.objectId(),
                    decision.validationRecordId(), failed.toString());
        }
    }

    /**
     * Compares the decisions already on the record since {@code since}, oldest first, and pairs the capability
     * verdicts given since then: the shadow's two weeks start when map v2 is confirmed, and this lets the report show
     * what came before. Idempotent: a decision already compared is left as it is. Each decision is compared in its own
     * transaction, so one that fails is counted and the rest go on. An administrator's act ({@code edrak.admin}), by
     * a person, and on the record.
     */
    public Backfill backfill(LocalDate since, CallerIdentity caller) {
        if (since == null) {
            throw new IllegalArgumentException("Say from when: ?since=2026-10-19.");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("since", since.toString());
        if (caller.isAgent() || !caller.hasScope(ConsoleAccounts.SCOPE_ADMIN)) {
            audit.recordDenied(caller, ACTION_BACKFILL, ShadowReportReader.OBJECT_TYPE, null, null, null, detail);
            throw new NotAuthorizedException("Comparing past decisions is an administrator's act: a person holding "
                    + ConsoleAccounts.SCOPE_ADMIN + ".");
        }
        if (!enabled()) {
            return new Backfill(since, false, 0, 0, 0, 0, 0);
        }
        var from = since.atStartOfDay(ZoneOffset.UTC).toInstant();
        var decisions = jdbc.query("""
                select v.id, v.canonical_object_id, v.object_type, v.decision, v.reason, v.decided_by, v.decided_at,
                       v.correlation_id, v.under_rule_ref
                from validation_record v
                where v.decision in ('APPROVE', 'REJECT') and v.decided_at >= ?
                order by v.decided_at, v.id""", (rs, n) -> new DecisionTaken(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getString(3), ValidationDecision.valueOf(rs.getString(4)),
                rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getString(8), rs.getString(9)),
                Timestamp.from(from));
        int recorded = 0;
        int already = 0;
        int failed = 0;
        for (var d : decisions) {
            try {
                var wrote = tx.execute(status -> compare(d));
                if (Boolean.TRUE.equals(wrote)) {
                    recorded++;
                } else {
                    already++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("Backfill: the {} of {} {} (validation record {}) was not compared: {}", d.decision(),
                        d.objectType(), d.objectId(), d.validationRecordId(), e.toString());
            }
        }
        var paired = tx.execute(status -> capabilities.pairSince(from));
        var result = new Backfill(since, true, decisions.size(), recorded, already, failed,
                paired == null ? 0 : paired);
        detail.put("examined", result.examined());
        detail.put("recorded", result.recorded());
        detail.put("alreadyRecorded", result.alreadyRecorded());
        detail.put("failed", result.failed());
        detail.put("capabilityVerdicts", result.capabilityVerdicts());
        tx.executeWithoutResult(status -> audit.recordAllowed(caller, ACTION_BACKFILL,
                ShadowReportReader.OBJECT_TYPE, null, null, null, detail));
        return result;
    }

    /**
     * ADR-103 amendment 2: a decision the owner delegated outside the authority map — a pain confirmed on Helix's
     * weighing, a persona an agent confirmed on Helix's suggestion — is never read as a person deciding out of turn.
     * It stays a MISMATCH against map v2 (the map does not hold the delegation), saying so, so the shadow's counts
     * can set it apart; null for any other decision.
     */
    static String delegated(String function) {
        var basis = com.isc.edrak.pain.ConfirmationBasis.of(function);
        if (com.isc.edrak.pain.ConfirmationBasis.HELIX_WEIGHT.equals(basis)) {
            return "DELEGATED: confirmed on Helix's weighing under the owner's ruling of 9 November 2026 (ADR-103 "
                    + "amendment 1), which map v2 does not hold";
        }
        if (com.isc.edrak.pain.ConfirmationBasis.HELIX_SUGGESTION.equals(basis)) {
            return "DELEGATED: an agent confirmed Helix's persona suggestion under the owner's ruling of 9 November "
                    + "2026 (ADR-103 amendment 1a), which map v2 does not hold";
        }
        return null;
    }

    /** Compares one decision; true when a row was written, false when it was already compared. */
    boolean compare(DecisionTaken d) {
        var already = jdbc.queryForObject(
                "select count(*) from authority_shadow_comparison where validation_record_id = ?", Long.class,
                d.validationRecordId());
        if (already != null && already > 0) {
            return false;
        }
        var functions = jdbc.queryForList("select decided_by_function from validation_record where id = ?",
                String.class, d.validationRecordId());
        var function = functions.isEmpty() ? null : functions.getFirst();
        var named = gatherer.name(d);
        var areas = items.areasOf(d.objectType(), d.objectId());
        var facet = items.facetOf(d.objectType(), d.objectId());

        var shadow = shadows.getIfAvailable();
        var mapRef = shadow == null ? null : shadow.mapRef().orElse(null);
        ShadowAuthority.Expected expected = null;
        String outcome;
        String reason = null;
        if (mapRef == null) {
            outcome = "NO_MAP";
        } else {
            expected = shadow.wouldDecide(new ShadowAuthority.Item(d.objectType(), d.objectId(), areas, facet))
                    .orElse(null);
            if (expected == null) {
                outcome = "NOT_COVERED";
            } else {
                reason = delegated(function);
                if (reason == null) {
                    reason = mismatch(expected, d.decidedBy(), function, capabilityClassOf(d));
                }
                outcome = reason == null ? "MATCH" : "MISMATCH";
            }
        }
        var e = expected;
        return jdbc.update("""
                        insert into authority_shadow_comparison (id, validation_record_id, object_type, object_id,
                            object_public_id, object_version, area_codes, facet_code, perspective, map_ref, form,
                            expected_holder_kind, expected_holders, fallback_holders, fell_back, mandatory,
                            ruling_status, ruling_ref, decided_by, decided_by_function, actor_type, decision, outcome,
                            mismatch_reason, decided_at, recorded_at, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (validation_record_id) do nothing""",
                UUID.randomUUID(), d.validationRecordId(), d.objectType(), d.objectId(), named.objectPublicId(),
                named.objectVersion(), array(areas), facet, e == null ? null : e.perspective(),
                e == null ? mapRef : e.mapRef(), e == null ? null : e.form(),
                e == null || e.holderKind() == null ? null : e.holderKind().name(),
                e == null ? null : array(e.holders()), e == null ? null : array(e.fallbackHolders()),
                e == null ? null : e.fellBack(), e != null && e.mandatory(), e == null ? null : e.rulingStatus(),
                e == null ? null : e.rulingRef(), d.decidedBy(), function, named.actorType(), decision(d.decision()),
                outcome, reason, Timestamp.from(d.decidedAt()), Timestamp.from(clock.instant()),
                d.correlationId()) > 0;
    }

    /**
     * Null when the decider is who map v2 expects; otherwise why not, in a sentence. The fallback counts only when map
     * v2 falls back for the item: a fallback deciding where an expert is named is the mismatch Phase 2 is looking for.
     */
    static String mismatch(ShadowAuthority.Expected e, String decidedBy, String function, String capabilityClass) {
        var holders = e.holders() == null ? List.<String>of() : e.holders();
        var fallbacks = e.fallbackHolders() == null ? List.<String>of() : e.fallbackHolders();
        var kind = e.holderKind() == null ? ShadowAuthority.HolderKind.FUNCTION : e.holderKind();
        var isHolder = switch (kind) {
            case AREA_EXPERT -> decidedBy != null && holders.contains(decidedBy);
            case FUNCTION -> contains(holders, function);
            case CAPABILITY_CLASS -> contains(holders, capabilityClass);
        };
        if (isHolder || (e.fellBack() && contains(fallbacks, function))) {
            return null;
        }
        var map = e.mapRef() == null ? "map v2" : e.mapRef();
        var who = decidedBy + (function == null ? "" : " (" + function + ")");
        if (e.fellBack()) {
            return "decided by " + who + "; " + map + " names no " + words(kind) + " for the " + e.perspective()
                    + " perspective and falls back to " + list(fallbacks);
        }
        var named = map + " names " + words(kind) + " " + list(holders);
        if (contains(fallbacks, function)) {
            return "decided by the " + function + " fallback; " + named;
        }
        return "decided by " + who + ", not a holder of the " + e.perspective() + " perspective; " + named;
    }

    /** The class of the capability that signed, when a capability decided the knowledge version as an aspect. */
    private String capabilityClassOf(DecisionTaken d) {
        if (!AuditService.OBJECT_KNOWLEDGE_VERSION.equals(d.objectType())) {
            return null;
        }
        var classes = jdbc.queryForList("""
                select capability_class from aspect_confirmation
                where knowledge_version_id = ? and confirmed_by_kind = 'CAPABILITY' and signatory_subject = ?
                order by decided_at desc limit 1""", String.class, d.objectId(), d.decidedBy());
        return classes.isEmpty() ? null : classes.getFirst();
    }

    private static boolean contains(List<String> values, String value) {
        return value != null && values.stream().anyMatch(v -> v != null && v.equalsIgnoreCase(value));
    }

    private static String words(ShadowAuthority.HolderKind kind) {
        return switch (kind) {
            case AREA_EXPERT -> "expert";
            case FUNCTION -> "function";
            case CAPABILITY_CLASS -> "capability class";
        };
    }

    private static String list(List<String> values) {
        return values.isEmpty() ? "no one" : String.join(", ", values);
    }

    static String decision(ValidationDecision decision) {
        return decision == ValidationDecision.APPROVE ? "CONFIRMED" : "REJECTED";
    }

    private static String[] array(List<String> values) {
        return values == null ? new String[0] : values.toArray(String[]::new);
    }
}
