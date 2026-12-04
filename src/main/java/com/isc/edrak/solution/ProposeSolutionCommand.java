package com.isc.edrak.solution;

import com.isc.edrak.common.Classification;

import java.util.List;
import java.util.Locale;

/**
 * A proposed solution, or a new wording of one (ADR-071).
 *
 * <p>Identity is {@code painRef} plus {@code title} in its normal form.
 *
 * @param painRef                the {@code PAIN-} it answers, checked to exist and be live (required)
 * @param experienceRef          the experience the pain is felt in, or the one the solution remedies, by
 *                               {@code EXP-} or code, checked to exist; required for REMEDY and EXTENSION
 * @param kind                   REMEDY, NEW_EXPERIENCE or EXTENSION (required)
 * @param title                  what the solution is called (required)
 * @param summary                the solution in one or two sentences (required)
 * @param howItRemovesThePain    how it removes the pain (required)
 * @param steps                  what it does, in order, in words
 * @param capabilityRefs         capability registry ids it rests on (free strings, as an experience names them)
 * @param serviceRefs            {@code SVC-} ids it runs through, each checked to exist
 * @param transactionPatternRefs {@code TXP-} ids of how value changes hands in it, each checked to exist
 * @param expectedOutcome        what is expected once it is in place
 * @param proposedFor            whom it serves, in words
 * @param classification         null to take the pain's; never below the pain's
 * @param origin                 null to follow the caller (PERSON or AGENT); EXTERNAL_AGENT only from Java
 * @param externalRef            the {@code ENR-} request, required with EXTERNAL_AGENT and refused otherwise
 * @param sessionId              the session the person's words came from; required from an agent
 * @param evidence               the person's verbatim words and the turns they came from
 */
public record ProposeSolutionCommand(
        String painRef,
        String experienceRef,
        SolutionKind kind,
        String title,
        String summary,
        String howItRemovesThePain,
        List<String> steps,
        List<String> capabilityRefs,
        List<String> serviceRefs,
        List<String> transactionPatternRefs,
        String expectedOutcome,
        String proposedFor,
        Classification classification,
        SolutionOrigin origin,
        String externalRef,
        String sessionId,
        SolutionEvidence evidence) {

    public ProposeSolutionCommand {
        painRef = required(painRef, "A solution answers a pain: name its PAIN- id (find it with edrak.recall_pains, "
                + "or bring it first with edrak.propose_pain).").toUpperCase(Locale.ROOT);
        experienceRef = optional(experienceRef);
        if (kind == null) {
            throw new IllegalArgumentException("A solution says what kind of answer it is: REMEDY (of an existing "
                    + "experience), NEW_EXPERIENCE or EXTENSION.");
        }
        if (kind.needsExperience() && experienceRef == null) {
            throw new IllegalArgumentException("A %s is of an existing experience: name it (experienceRef)."
                    .formatted(kind));
        }
        title = required(title, "A solution needs a title: with its pain it is what makes it this solution.");
        summary = required(summary, "A solution needs a summary: the solution in one or two sentences.");
        howItRemovesThePain = required(howItRemovesThePain, "A solution says how it removes the pain; without "
                + "that it is not an answer to it.");
        steps = SolutionEvidence.clean(steps);
        capabilityRefs = SolutionEvidence.clean(capabilityRefs);
        serviceRefs = refs(serviceRefs);
        transactionPatternRefs = refs(transactionPatternRefs);
        expectedOutcome = optional(expectedOutcome);
        proposedFor = optional(proposedFor);
        externalRef = optional(externalRef);
        sessionId = optional(sessionId);
        evidence = evidence == null ? SolutionEvidence.NONE : evidence;
    }

    static String required(String value, String refusal) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(refusal);
        }
        return value.strip();
    }

    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static List<String> refs(List<String> refs) {
        return refs == null ? List.of() : refs.stream().filter(r -> r != null && !r.isBlank())
                .map(r -> r.strip().toUpperCase(Locale.ROOT)).distinct().toList();
    }
}
