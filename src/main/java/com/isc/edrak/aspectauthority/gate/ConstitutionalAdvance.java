package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.opportunity.OpportunityService;
import com.isc.edrak.opportunity.OpportunityState;
import com.isc.edrak.opportunity.OpportunityStore;
import com.isc.edrak.review.BuildHandoverService;
import com.isc.edrak.review.BuildRequestStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What EdrakQi does after its constitutional gate passes (ADR-068): it qualifies the candidate opportunity resting on
 * the experience, and it hands the experience to the builder once a customer exists (the opportunity is TAKEN_UP) or
 * when no opportunity rests on it at all. In dry-run it does neither and records what it would have done.
 *
 * <p>Each act goes through the service that owns it ({@link OpportunityService#qualifyByEdrakQi},
 * {@link BuildHandoverService#handOverByEdrakQi}), which refuses on its own terms; a refusal is recorded as what
 * EdrakQi is waiting on, never retried around.
 */
@Component
public class ConstitutionalAdvance {

    private static final Logger log = LoggerFactory.getLogger(ConstitutionalAdvance.class);

    private final OpportunityService opportunities;
    private final OpportunityStore register;
    private final BuildHandoverService handover;
    private final BuildRequestStore buildRequests;

    public ConstitutionalAdvance(OpportunityService opportunities, OpportunityStore register,
                                 BuildHandoverService handover, BuildRequestStore buildRequests) {
        this.opportunities = opportunities;
        this.register = register;
        this.handover = handover;
        this.buildRequests = buildRequests;
    }

    /**
     * @param verdict the PASS, carrying its full standing ({@link GateStandings}); in dry run, read as though it were
     *                live. EdrakQi hands over only on one whose standing completes manufacturing (ADR-103 G, audit
     *                D-2): a PASS in principle (NO_DESIGN), a STALE one, one on a round nobody chose or whose design's
     *                decision is not confirmed by a second person is recorded as why nothing was handed over
     * @return what was done (or would have been, in dry-run), for the verdict's {@code acted}
     */
    Map<String, Object> act(GateVerdict verdict, boolean dryRun) {
        var acted = new LinkedHashMap<String, Object>();
        var ref = verdict.experienceRef();
        var opportunity = register.latestFor(ref).orElse(null);
        var handedOver = buildRequests.forExperience(ref).stream()
                .anyMatch(b -> b.experienceVersion() == verdict.experienceVersion() && !BuildRequestStore.WITHDRAWN.equals(b.state()));
        var qualifiable = opportunity != null && opportunity.state() == OpportunityState.CANDIDATE
                && Boolean.TRUE.equals(opportunity.rule().get("holds")) && !opportunity.crossDomain();
        acted.put("opportunity", opportunity == null ? null : opportunity.publicId());
        var standing = verdict.standing();
        var completes = standing != null && standing.completes();
        if (standing != null) {
            acted.put("standing", standing.state().name());
        }
        acted.put("completes", completes);
        var notComplete = completes ? null : "the verdict does not complete manufacturing ("
                + (standing == null ? "its standing was not read"
                : standing.state().name() + (standing.why() == null || standing.why().isEmpty() ? ""
                : ": " + GateBindings.withoutEvidenceRefs(String.join("; ", standing.why()))))
                + "); EdrakQi hands over only a completed one";

        if (dryRun) {
            acted.put("dryRun", true);
            acted.put("wouldQualify", qualifiable);
            // Nothing is qualified in dry-run, so a candidate never reaches a customer and the hand-off still waits.
            acted.put("wouldHandOver", completes && !handedOver
                    && (opportunity == null || opportunity.state() == OpportunityState.TAKEN_UP));
            if (!completes && !handedOver) {
                acted.put("wouldHoldHandOver", notComplete);
            }
            return acted;
        }
        acted.put("dryRun", false);
        if (qualifiable) {
            try {
                var qualified = opportunities.qualifyByEdrakQi(opportunity.publicId(), verdict);
                acted.put("qualified", qualified.publicId());
                log.info("EdrakQi qualified {} after its constitutional gate passed on {} ({}).", qualified.publicId(), ref, verdict.id());
            } catch (RefusedException refused) {
                acted.put("qualifyRefused", refused.code() + ": " + refused.getMessage());
            }
        } else if (opportunity != null && opportunity.state() == OpportunityState.CANDIDATE) {
            acted.put("qualifyWaits", opportunity.crossDomain()
                    ? "cross-domain: a person names the CROSS_DOMAIN scope and qualifies it"
                    : "the candidate rule no longer holds");
        }
        if (handedOver) {
            return acted;
        }
        if (!completes) {
            acted.put("handOverHeld", notComplete);
            log.info("EdrakQi did not hand {} v{} over after {}: {}", ref, verdict.experienceVersion(), verdict.id(),
                    notComplete);
            return acted;
        }
        try {
            var bld = handover.handOverByEdrakQi(ref, verdict.experienceVersion(), verdict);
            acted.put("handedOver", bld.publicId());
            log.info("EdrakQi handed {} v{} to {} as {} after its constitutional gate ({}).", ref,
                    verdict.experienceVersion(), bld.addressedTo(), bld.publicId(), verdict.id());
        } catch (RefusedException refused) {
            acted.put("handOverWaits", refused.code() + ": " + refused.getMessage());
        } catch (IllegalStateException refused) {
            acted.put("handOverRefused", refused.getMessage());
        }
        return acted;
    }
}
