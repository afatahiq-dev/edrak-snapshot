package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.Classification;

import java.util.List;

/**
 * A declaration about composing two capabilities (CC-8).
 *
 * @param reason        required. "These are incompatible" is an instruction;
 *                      the reason is what makes it knowledge somebody can act
 *                      on, argue with, or notice has stopped being true.
 * @param conditions    when the composition holds. Required for CONDITIONAL,
 *                      because a conditional declaration with no conditions is
 *                      an incompatibility nobody finished thinking about.
 * @param evidenceRefs  episodes this was learned from, when it was learned
 *                      rather than reasoned. Optional: incompatibilities are
 *                      often found in incidents that produced no episode, and
 *                      demanding evidence would produce fabricated evidence.
 */
public record DeclareCompatibilityCommand(
        String firstCapability,
        String secondCapability,
        CompatibilityKind kind,
        String reason,
        List<String> conditions,
        List<String> evidenceRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction) {

    public DeclareCompatibilityCommand {
        if (firstCapability == null || firstCapability.isBlank()
                || secondCapability == null || secondCapability.isBlank()) {
            throw new IllegalArgumentException("A declaration needs two capabilities.");
        }
        if (firstCapability.equals(secondCapability)) {
            throw new IllegalArgumentException(
                    "A capability composes with itself by definition; '%s' declared against "
                            .formatted(firstCapability) + "itself states nothing.");
        }
        if (kind == null) {
            throw new IllegalArgumentException(
                    "A declaration needs a kind: compatible, incompatible or conditional.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(
                    "A declaration needs a reason. Without one it is an instruction nobody can "
                            + "argue with, and nobody will notice when it stops being true.");
        }
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
        if (kind == CompatibilityKind.CONDITIONAL && conditions.isEmpty()) {
            throw new IllegalArgumentException(
                    "A conditional declaration needs its conditions. Without them it is an "
                            + "incompatibility that has not been thought through, and it would "
                            + "pass a validator in silence.");
        }
        if (kind != CompatibilityKind.CONDITIONAL && !conditions.isEmpty()) {
            throw new IllegalArgumentException(
                    "Conditions belong to a CONDITIONAL declaration. A condition on an "
                            + "unconditional one is a caveat the validator will never apply.");
        }
    }
}
