package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.learning.ProposeLearningCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.time.LocalDate;
import java.util.List;

/**
 * A learning being proposed (section 16, {@code edrak.propose_learning}:
 * "Create evidence-backed PROPOSED learning").
 *
 * <p>{@code episodeRefs} is required and non-empty. Section 6.1 defines a
 * learning as "learned knowledge with evidence"; one with no evidence is an
 * assertion, and the system already has a place for those.
 */
public record ProposeLearningRequest(
        @NotBlank String experienceRef,
        Long experienceVersion,
        Long assemblyVersion,
        @NotBlank String statement,
        @NotBlank String observation,
        String recommendation,
        @NotEmpty List<String> episodeRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposeLearningCommand toCommand() {
        return new ProposeLearningCommand(experienceRef, experienceVersion, assemblyVersion,
                statement, observation, recommendation, episodeRefs, domainCodes,
                classification, ownerFunction, effectiveFrom);
    }
}
