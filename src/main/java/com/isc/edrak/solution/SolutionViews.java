package com.isc.edrak.solution;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * How a solution reads over REST and MCP alike (ADR-071): detached records, so
 * neither surface can render a lazy entity or say something different from
 * the other.
 */
public final class SolutionViews {

    private SolutionViews() {
    }

    /** The standing every proposal carries, said in the result as well as the tool description. */
    public static final String PROPOSAL_STANDING = "A proposal is not truth: it waits, PROPOSED, until a person "
            + "with validate authority over the pain's area confirms or rejects it. Agents never decide.";

    /**
     * One wording of a solution.
     *
     * @param ref        {@code SOL-…}
     * @param domainCode the pain's area: whose authority decides
     * @param sessionRef the session the person's words came from
     * @param confidence 0.5 for an outside agent's suggestion (origin EXTERNAL_AGENT), otherwise null
     * @param retired    whether the solution was retired (every wording rejected or withdrawn)
     * @param supersedesVersion the version this one stands in for: the CONFIRMED one it replaces once confirmed,
     *                   or the pending one the person corrected (ADR-081), which is then WITHDRAWN
     * @param withdrawal who withdrew this version and on what words (ADR-081); null unless WITHDRAWN
     */
    public record Solution(String ref, long version, String state, String painRef, String experienceRef,
                           String kind, String title, String summary, String howItRemovesThePain,
                           List<String> steps, List<String> capabilityRefs, List<String> serviceRefs,
                           List<String> transactionPatternRefs, String expectedOutcome, String proposedFor,
                           String domainCode, String sessionRef, SolutionEvidence evidence, String classification,
                           String origin, BigDecimal confidence, String externalRef, String proposedBy,
                           Instant proposedAt, String validatedBy, Instant validatedAt, String rejectionReason,
                           Long supersedesVersion, String contentHash, boolean retired,
                           com.isc.edrak.withdrawal.Withdrawal withdrawal) {

        public static Solution from(SolutionVersion v) {
            var s = v.getSolution();
            return new Solution(s.getPublicId(), v.getVersion(), v.getState().name(), v.getPainRef(),
                    v.getExperienceRef(), v.getKind().name(), v.getTitle(), v.getSummary(),
                    v.getHowItRemovesThePain(), v.getSteps(), v.getCapabilityRefs(), v.getServiceRefs(),
                    v.getTransactionPatternRefs(), v.getExpectedOutcome(), v.getProposedFor(), v.getDomainCode(),
                    v.getSessionRef(), v.getEvidence(), v.getClassification().name(), v.getOrigin().name(),
                    v.getConfidence(), v.getExternalRef(), v.getProposedBy(), v.getProposedAt(), v.getValidatedBy(),
                    v.getValidatedAt(), v.getRejectionReason(), v.getSupersedesVersion(), v.getContentHash(),
                    s.isArchived(), v.getWithdrawal());
        }
    }

    /** A solution as a recall lists it: enough to choose, and its state. */
    public record Summary(String ref, long version, String state, String painRef, String experienceRef, String kind,
                          String title, String summary, String domainCode, String origin, BigDecimal confidence,
                          Long supersedesVersion, com.isc.edrak.withdrawal.Withdrawal withdrawal) {

        public static Summary from(SolutionVersion v) {
            return new Summary(v.getSolution().getPublicId(), v.getVersion(), v.getState().name(), v.getPainRef(),
                    v.getExperienceRef(), v.getKind().name(), v.getTitle(), v.getSummary(), v.getDomainCode(),
                    v.getOrigin().name(), v.getConfidence(), v.getSupersedesVersion(), v.getWithdrawal());
        }
    }
}
