package com.isc.edrak.transaction;

import com.isc.edrak.withdrawal.Withdrawal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * How a transaction pattern and a service read over REST and MCP alike
 * (ADR-070): detached records, so neither surface can render a lazy entity or
 * say something different from the other.
 */
public final class TransactionViews {

    private TransactionViews() {
    }

    /** The standing every proposal carries, said in the result as well as the tool description. */
    public static final String PROPOSAL_STANDING = "A proposal is not truth: it waits, PROPOSED, until a person "
            + "with validate authority over its domain confirms or rejects it. Agents never decide.";

    /**
     * One wording of a transaction pattern.
     *
     * @param ref        {@code TXP-…}
     * @param confidence 0.5 for an outside agent's suggestion (origin EXTERNAL_AGENT), otherwise null
     * @param retired    whether the pattern was retired (every wording rejected or withdrawn)
     * @param supersedesVersion the version this one stands in for: the CONFIRMED one it replaces once confirmed,
     *                   or the pending one the person corrected (ADR-081), which is then WITHDRAWN
     * @param withdrawal who withdrew this version and on what words (ADR-081); null unless WITHDRAWN
     */
    public record Pattern(String ref, long version, String state, String name, String summary,
                          List<String> domainCodes, List<TransactionShape.Party> parties,
                          List<TransactionShape.Exchange> exchanges, List<TransactionShape.Step> steps,
                          String moneyFlow, String settlement, List<String> trustRules, List<String> disputeRules,
                          List<TransactionShape.RiskCarrier> riskCarriers, List<String> seenIn,
                          List<String> experienceRefs, List<String> serviceRefs, TransactionEvidence evidence,
                          String classification, String origin, String originRef, BigDecimal confidence,
                          String externalRef, String proposedBy, Instant proposedAt, String validatedBy,
                          Instant validatedAt, String rejectionReason, Long supersedesVersion, String contentHash,
                          boolean retired, Withdrawal withdrawal) {

        public static Pattern from(TransactionPatternVersion v) {
            var p = v.getPattern();
            return new Pattern(p.getPublicId(), v.getVersion(), v.getState().name(), v.getName(), v.getSummary(),
                    v.getDomainCodes(), v.getParties(), v.getExchanges(), v.getSteps(), v.getMoneyFlow(),
                    v.getSettlement(), v.getTrustRules(), v.getDisputeRules(), v.getRiskCarriers(), v.getSeenIn(),
                    v.getExperienceRefs(), v.getServiceRefs(), v.getEvidence(), v.getClassification().name(),
                    v.getOrigin().name(), v.getOriginRef(), v.getConfidence(), v.getExternalRef(), v.getProposedBy(),
                    v.getProposedAt(), v.getValidatedBy(), v.getValidatedAt(), v.getRejectionReason(),
                    v.getSupersedesVersion(), v.getContentHash(), p.isArchived(), v.getWithdrawal());
        }
    }

    /** A pattern as a recall lists it: enough to choose, and its state. */
    public record PatternSummary(String ref, long version, String state, String name, String summary,
                                 List<String> domainCodes, List<String> experienceRefs, List<String> serviceRefs,
                                 String origin, BigDecimal confidence, Long supersedesVersion,
                                 Withdrawal withdrawal) {

        public static PatternSummary from(TransactionPatternVersion v) {
            return new PatternSummary(v.getPattern().getPublicId(), v.getVersion(), v.getState().name(), v.getName(),
                    v.getSummary(), v.getDomainCodes(), v.getExperienceRefs(), v.getServiceRefs(),
                    v.getOrigin().name(), v.getConfidence(), v.getSupersedesVersion(), v.getWithdrawal());
        }
    }

    /** One wording of a service; {@code supersedesVersion} and {@code withdrawal} as a pattern's. */
    public record Service(String ref, long version, String state, String name, String description,
                          String domainCode, String componentRef, List<String> experienceRefs,
                          List<String> capabilityRefs, TransactionEvidence evidence, String classification,
                          String origin, String originRef, BigDecimal confidence, String externalRef,
                          String proposedBy, Instant proposedAt, String validatedBy, Instant validatedAt,
                          String rejectionReason, Long supersedesVersion, String contentHash, boolean retired,
                          Withdrawal withdrawal) {

        public static Service from(BusinessServiceVersion v) {
            var s = v.getService();
            return new Service(s.getPublicId(), v.getVersion(), v.getState().name(), v.getName(), v.getDescription(),
                    s.getDomainCode(), v.getComponentRef(), v.getExperienceRefs(), v.getCapabilityRefs(),
                    v.getEvidence(), v.getClassification().name(), v.getOrigin().name(), v.getOriginRef(),
                    v.getConfidence(), v.getExternalRef(), v.getProposedBy(), v.getProposedAt(), v.getValidatedBy(),
                    v.getValidatedAt(), v.getRejectionReason(), v.getSupersedesVersion(), v.getContentHash(),
                    s.isArchived(), v.getWithdrawal());
        }
    }
}
