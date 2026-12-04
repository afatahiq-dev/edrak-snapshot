package com.isc.edrak.persona;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;

/**
 * A proposed definition of an audience (CC-2, section 12).
 *
 * @param code               stable business code, e.g. {@code small-business-owner}
 * @param actorType          human, organization or agent (section 12)
 * @param goals              what this actor is trying to achieve
 * @param constraints        what limits how they can be served — the field a
 *                           design has to work around, and will breach by
 *                           default if it never saw it
 * @param preferredLanguages BCP-47 tags; which language an audience reads is a
 *                           property of the audience, not of the index
 */
public record ProposePersonaCommand(
        String code,
        String name,
        ActorType actorType,
        String description,
        List<String> goals,
        List<String> constraints,
        List<String> preferredLanguages,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposePersonaCommand {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("A persona needs a code.");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A persona needs a name.");
        }
        if (actorType == null) {
            throw new IllegalArgumentException(
                    "A persona needs an actor type: section 12 distinguishes human, "
                            + "organization and agent participants, and a review that does not "
                            + "know which is reviewing the wrong thing.");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException(
                    "A persona needs a description. A code with no definition is the free-text "
                            + "string this aggregate replaced.");
        }
        code = code.trim().toLowerCase(java.util.Locale.ROOT);
        goals = goals == null ? List.of() : List.copyOf(goals);
        constraints = constraints == null ? List.of() : List.copyOf(constraints);
        preferredLanguages = preferredLanguages == null
                ? List.of() : List.copyOf(preferredLanguages);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
    }
}
