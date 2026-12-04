package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.aspectauthority.gate.GateVerdict.BindingStanding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Whether a constitutional-gate verdict establishes governed manufacturing completion (goal §6.4; ADR-103 G): the one
 * reading every reader that claims completion uses — the gate's own surface, the blueprint's {@code completes}, and
 * EdrakQi's hand-off.
 *
 * <p>{@link GateBindings#standing(GateVerdict)} compares the binding alone. This reads, besides, everything else the
 * verdict rests on, now:
 * <ul>
 *   <li>the record the gate would judge, read again ({@link ConstitutionalRecord#read}) and hashed as the gate hashes
 *       it: any difference — evidence withdrawn or added, the readiness, the critic, the facets — makes the verdict
 *       STALE, with what moved (audit D-1);</li>
 *   <li>whether the verdict was recorded in dry run (audit D-5);</li>
 *   <li>the chosen design's decision (DEC-), its state and who confirmed it against who chose (audit D-4, decision
 *       D5);</li>
 *   <li>the pain the chosen round answers: its version CONFIRMED by someone independent of it, and ruled core by
 *       someone independent of it — a person with authority over the area, or Helix's weighing by the owner's
 *       delegation, each named by its basis (goal §5.6, decision D5; audit B-1, B-3, B-4; ADR-103 amendments 1, 2).</li>
 * </ul>
 * The rules themselves are {@link GateBindings}'s pure functions; this only reads what they are applied to. Kept apart
 * from {@link GateBindings} because {@link ConstitutionalRecord} depends on it.
 */
@Component
public class GateStandings {

    private static final Logger log = LoggerFactory.getLogger(GateStandings.class);

    private final ConstitutionalRecord record;
    private final GateBindings bindings;
    private final ConstitutionalGateVerdicts verdicts;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<com.isc.edrak.governance.OwnProposals> ownProposals;
    private final ObjectProvider<com.isc.edrak.pain.PainContests> contests;
    private final ObjectProvider<DesignApprovalProperties> approval;

    public GateStandings(ConstitutionalRecord record, GateBindings bindings, ConstitutionalGateVerdicts verdicts,
                         JdbcTemplate jdbc, ObjectProvider<com.isc.edrak.governance.OwnProposals> ownProposals,
                         ObjectProvider<com.isc.edrak.pain.PainContests> contests,
                         ObjectProvider<DesignApprovalProperties> approval) {
        this.approval = approval;
        this.record = record;
        this.bindings = bindings;
        this.verdicts = verdicts;
        this.jdbc = jdbc;
        this.ownProposals = ownProposals;
        this.contests = contests;
    }

    /** The verdict's full standing: whether it is current, and whether it completes manufacturing. */
    public BindingStanding standing(GateVerdict verdict) {
        return standing(verdict, false);
    }

    /**
     * @param issuingBlueprint a blueprint is being issued on this verdict: the newest blueprint on the record is about
     *                         to be replaced by one that cites it, so it does not make the verdict stale
     */
    public BindingStanding standing(GateVerdict verdict, boolean issuingBlueprint) {
        if (verdict == null) {
            return null;
        }
        if (verdict.binding() == null) {
            return bindings.standing(verdict, issuingBlueprint);
        }
        GateInputs now;
        try {
            now = record.read(verdict.experienceRef(), null);
        } catch (RuntimeException unreadable) {
            log.warn("{}: the record it was reached on cannot be read again: {}", verdict.id(), unreadable.getMessage());
            return new BindingStanding(GateVerdict.BindingState.STALE, false,
                    List.of(GateBindings.INPUTS_MOVED, "the record cannot be read again now")); // detail in the log only
        }
        return standing(verdict, now, issuingBlueprint, false);
    }

    /**
     * Against inputs already read (EdrakQi's act path reads them once to see the PASS still holds).
     *
     * @param asIfLive read the verdict as though it were not in dry run: what EdrakQi <em>would</em> do in dry run
     */
    BindingStanding standing(GateVerdict verdict, GateInputs now, boolean issuingBlueprint, boolean asIfLive) {
        if (verdict == null) {
            return null;
        }
        var b = verdict.binding();
        if (b == null) {
            return bindings.standing(verdict, issuingBlueprint);
        }
        var completion = new GateBindings.Completion(!asIfLive && verdicts.dryRun(verdict.id()),
                GateBindings.inputsMoved(verdict, now), bindings.approval(b.designRef()), painAuthority(b),
                secondApproval());
        return GateBindings.standing(verdict.id(), verdict.passed(), b, bindings.now(verdict.experienceRef()),
                issuingBlueprint, completion);
    }

    /** Whether a second person confirms the design's choice before completion (default off, ADR-103 amendment 1). */
    boolean secondApproval() {
        var p = approval == null ? null : approval.getIfAvailable();
        return p != null && p.designSecondApproval();
    }

    /** The verdict, with its standing, as {@code reader} may see it ({@link GateBindings#forReader}). */
    public GateVerdict forReader(GateVerdict verdict, com.isc.edrak.security.CallerIdentity reader) {
        return bindings.forReader(verdict, reader);
    }

    /**
     * Who stands behind the pain the bound round answers, read now; null when the round answers none or the parts
     * that judge independence are not wired (which never completes).
     */
    GateBindings.PainAuthority painAuthority(GateVerdict.Binding b) {
        if (b.painRef() == null || b.painVersion() == null) {
            return null;
        }
        var own = ownProposals.getIfAvailable();
        var pains = contests.getIfAvailable();
        if (own == null || pains == null) {
            return null;
        }
        var rows = jdbc.query("SELECT v.id, v.state, v.proposed_by, v.validated_by, "
                        + "(SELECT r.decided_by_function FROM validation_record r WHERE r.canonical_object_id = v.id "
                        + "AND r.object_type = 'PAIN_VERSION' AND r.decision = 'APPROVE' ORDER BY r.decided_at DESC "
                        + "LIMIT 1), (SELECT r.under_rule_ref IS NOT NULL FROM validation_record r "
                        + "WHERE r.canonical_object_id = v.id AND r.object_type = 'PAIN_VERSION' "
                        + "AND r.decision = 'APPROVE' ORDER BY r.decided_at DESC LIMIT 1) FROM pain p "
                        + "JOIN pain_version v ON v.pain_id = p.id WHERE p.public_id = ? AND v.version = ?",
                (rs, i) -> new Object[]{rs.getObject(1, java.util.UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBoolean(6)}, b.painRef(), b.painVersion());
        if (rows.isEmpty()) {
            return new GateBindings.PainAuthority(b.painRef(), b.painVersion(), null, null, false, null, false, false);
        }
        var r = rows.getFirst();
        var proposal = new com.isc.edrak.governance.OwnProposals.Proposal(
                com.isc.edrak.pain.PainRegister.OBJECT_PAIN_VERSION, (java.util.UUID) r[0], b.painRef(),
                b.painVersion(), (String) r[2]);
        var confirmedBy = (String) r[3];
        var ruling = pains.rulingOf(b.painRef()).orElse(null);
        var contested = jdbc.queryForList("SELECT public_id FROM pain_contest WHERE pain_public_id = ? "
                + "AND pain_version = ? AND state IN ('OPEN', 'RESPONDED', 'AWAITING_PEER', 'OVERTURNED') ORDER BY public_id",
                String.class,
                b.painRef(), b.painVersion());
        return new GateBindings.PainAuthority(b.painRef(), b.painVersion(), (String) r[1], confirmedBy,
                confirmedBy != null && own.independentOf(proposal, confirmedBy),
                ruling == null ? null : ruling.ref(), ruling != null && ruling.core(),
                ruling != null && own.independentOf(proposal, ruling.ruledBy()), contested,
                confirmedBy == null ? null : com.isc.edrak.pain.ConfirmationBasis.of((String) r[4], (Boolean) r[5]),
                ruling == null ? null : ruling.basis());
    }
}
