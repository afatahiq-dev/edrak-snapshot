package com.isc.edrak.api.dto;

import com.isc.edrak.experience.ExperienceVersion;

import java.util.List;

/**
 * One experience version over HTTP (section 12).
 *
 * <p>Carries canonical identity, version, state, authority and content hash for
 * the reason every governed response here does: section 16.2 requires that an
 * agent's grounding be inspectable, and a record whose version and integrity
 * cannot be checked cannot be audited later.
 */
public record ExperienceResponse(
        String canonicalObjectId,
        String canonicalPublicId,
        String code,
        long version,
        String name,
        String intent,
        String trigger,
        List<String> preconditions,
        List<String> personaCodes,
        String desiredHumanOutcome,
        String desiredBusinessOutcome,
        List<String> principleCodes,
        Integer interactionBudget,
        List<String> capabilityRefs,
        List<String> patternCodes,
        List<String> knowledgeRefs,
        List<String> domainCodes,
        String state,
        int authorityLevel,
        String ownerFunction,
        String classification,
        String effectiveFrom,
        String effectiveTo,
        String contentHash,
        boolean contentIntact,
        Long supersedesVersion,
        String createdBy,
        String createdAt,
        String validatedBy,
        String validatedAt,
        String origin,
        String originRef,
        Double confidence,
        // ADR-081: who withdrew this version and on what words; null unless it is WITHDRAWN.
        com.isc.edrak.withdrawal.Withdrawal withdrawal,
        // ADR-086: at proposal, each capability ref ISC's register does not hold, or holds without a person behind it.
        List<String> capabilityWarnings) {

    public static ExperienceResponse from(ExperienceVersion version) {
        return from(version, List.of());
    }

    public static ExperienceResponse from(ExperienceVersion version, List<String> capabilityWarnings) {
        return new ExperienceResponse(
                version.getExperience().getId().toString(),
                version.getExperience().getPublicId(),
                version.getExperience().getCode(),
                version.getVersion(),
                version.getName(),
                version.getIntent(),
                version.getTrigger(),
                version.getPreconditions(),
                version.getPersonaCodes(),
                version.getDesiredHumanOutcome(),
                version.getDesiredBusinessOutcome(),
                version.getPrincipleCodes(),
                version.getInteractionBudget(),
                version.getCapabilityRefs(),
                version.getPatternCodes(),
                version.getKnowledgeRefs(),
                version.getDomainCodes(),
                version.getState().name(),
                version.getAuthorityLevel(),
                version.getOwnerFunction(),
                version.getClassification().name(),
                version.getEffectiveFrom() == null ? null : version.getEffectiveFrom().toString(),
                version.getEffectiveTo() == null ? null : version.getEffectiveTo().toString(),
                version.getContentHash(),
                version.hasIntactContent(),
                version.getSupersedesVersion(),
                version.getCreatedBy(),
                version.getCreatedAt().toString(),
                version.getValidatedBy(),
                version.getValidatedAt() == null ? null : version.getValidatedAt().toString(),
                // Null for a person's version; an external suggestion says so for ever, adopted or not.
                version.getOrigin() == null ? null : version.getOrigin().name(),
                version.getOriginRef(),
                version.getConfidence() == null ? null : version.getConfidence().doubleValue(),
                version.getWithdrawal(),
                capabilityWarnings == null ? List.of() : capabilityWarnings);
    }
}
