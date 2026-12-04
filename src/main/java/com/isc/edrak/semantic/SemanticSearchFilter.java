package com.isc.edrak.semantic;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;

import java.time.LocalDate;
import java.util.List;

/**
 * Hard filters applied inside the index, before results are returned.
 *
 * <p>Section 17: "Same authorization semantics apply to Qdrant/Neo4j results;
 * no bypass via search." Filtering after retrieval would mean the index had
 * already returned identifiers the caller may not know exist, and would let a
 * top-k limit be consumed entirely by rows the caller cannot see.
 *
 * @param states        lifecycle states in scope; default recall is CONFIRMED only
 * @param maxClassification the caller's clearance
 * @param domains       optional domain restriction
 * @param effectiveOn   the date the claim must be in force on
 */
public record SemanticSearchFilter(
        List<LifecycleState> states,
        Classification maxClassification,
        List<String> domains,
        LocalDate effectiveOn,
        String objectType) {

    public SemanticSearchFilter {
        states = states == null || states.isEmpty() ? List.of(LifecycleState.CONFIRMED)
                : List.copyOf(states);
        domains = domains == null ? List.of() : List.copyOf(domains);
        // The index holds more than one typed object since the A3 ruling; a
        // search names the type it wants, and defaults to knowledge so every
        // existing caller keeps receiving exactly what it always did.
        objectType = objectType == null || objectType.isBlank()
                ? SemanticPayload.OBJECT_TYPE_KNOWLEDGE : objectType;
    }

    /** The shape every caller used before the index held experiences: knowledge. */
    public SemanticSearchFilter(List<LifecycleState> states, Classification maxClassification,
                                List<String> domains, LocalDate effectiveOn) {
        this(states, maxClassification, domains, effectiveOn, SemanticPayload.OBJECT_TYPE_KNOWLEDGE);
    }

    /** The same filter, asking for experiences instead. */
    /** Only the Constitution — the principles that bear on a matter, not all of them. */
    public SemanticSearchFilter forPrinciples() {
        return new SemanticSearchFilter(states, maxClassification, List.of(), effectiveOn,
                SemanticPayload.OBJECT_TYPE_PRINCIPLE);
    }

    public SemanticSearchFilter forExperiences() {
        return new SemanticSearchFilter(states, maxClassification, domains, effectiveOn,
                SemanticPayload.OBJECT_TYPE_EXPERIENCE);
    }

    /**
     * The same filter, pinned to an object type named at runtime.
     *
     * <p>{@link #forExperiences()} and {@link #forPrinciples()} are the two
     * types a caller knows at the point of writing. This one exists for the
     * callers that treat the plane as a parameter — {@link SemanticBackground}
     * measures whichever plane it is asked about (ruling R-A4-02, 2026-10-02) —
     * and it pins the same MUST filter on {@link SemanticPayload#OBJECT_TYPE},
     * so no caller can be handed a type it did not ask for.
     *
     * @param objectType the payload value: {@code KNOWLEDGE}, {@code EXPERIENCE}
     *                   or {@code CONSTITUTION_PRINCIPLE}
     */
    public SemanticSearchFilter forObjectType(String objectType) {
        return new SemanticSearchFilter(states, maxClassification, domains, effectiveOn, objectType);
    }

    /** Default recall: confirmed, currently effective, within the caller's clearance. */
    public static SemanticSearchFilter defaultRecall(Classification clearance, LocalDate on) {
        return new SemanticSearchFilter(List.of(LifecycleState.CONFIRMED), clearance, List.of(), on);
    }
}
