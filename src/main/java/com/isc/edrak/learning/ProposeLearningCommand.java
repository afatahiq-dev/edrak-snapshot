package com.isc.edrak.learning;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;

/**
 * A learning being proposed (section 16, {@code edrak.propose_learning}:
 * "Create evidence-backed PROPOSED learning").
 *
 * <p>{@code episodeRefs} is required and must not be empty. Section 6.1 defines
 * a learning as "learned knowledge with evidence", and a learning with no
 * evidence is an assertion — which the system already has a place for, in
 * knowledge, where it goes through a validator who can weigh it as such.
 *
 * @param observation what the evidence shows
 * @param statement   what is concluded from it; kept apart so a validator can
 *                    judge the inference and not only the conclusion
 */
public record ProposeLearningCommand(
        String experienceRef,
        Long experienceVersion,
        Long assemblyVersion,
        String statement,
        String observation,
        String recommendation,
        List<String> episodeRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposeLearningCommand {
        episodeRefs = episodeRefs == null ? List.of() : List.copyOf(episodeRefs);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("A learning needs a statement.");
        }
        if (observation == null || observation.isBlank()) {
            throw new IllegalArgumentException(
                    "A learning needs an observation: what in the evidence led to it. Without "
                            + "one a validator can weigh the conclusion but not the inference.");
        }
        if (episodeRefs.isEmpty()) {
            throw new IllegalArgumentException(
                    "A learning cites the episodes it rests on. One with no evidence is an "
                            + "assertion, and belongs in knowledge where it is weighed as one.");
        }
    }
}
