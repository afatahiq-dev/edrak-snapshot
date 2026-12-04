package com.isc.edrak.pain;

import java.util.List;

/**
 * A proposed edge between a pain and an experience under {@code isc.pain} v1
 * (ISC Ontology v1 §4.1, §5, §7).
 *
 * <p>Always ASSERTED in this cut: the quote is evidence that the assertion was
 * made, not that it is true, so the edge enters PROPOSED and waits for every
 * affected area's confirmer. The ontology id and version are not a parameter:
 * the register stamps {@link PainRelationType#ONTOLOGY_ID} and
 * {@link PainRelationType#ONTOLOGY_VERSION}, the only version that exists.
 *
 * @param relationType    FELT_IN, FELT_LEAVING, FELT_ENTERING or REMOVES (required)
 * @param painRef         {@code PAIN-########} (required)
 * @param experienceRef   the experience's code or {@code EXP-########} (required)
 * @param evidenceQuote   the person's words placing the pain, verbatim (required, §7)
 * @param speakerFunction the function that spoke those words, when it is not the
 *                        caller's own (Labeeb relaying MERCHANT_OPERATIONS); null
 *                        means the caller's function
 * @param sourceRefs      source fragment ids that already hold the words; may be empty
 * @param origin          where it was proposed (required)
 * @param originRef       chat id / session id / review reference; required unless SEED
 */
public record ProposePainRelationshipCommand(
        PainRelationType relationType,
        String painRef,
        String experienceRef,
        String evidenceQuote,
        String speakerFunction,
        List<String> sourceRefs,
        PainOrigin origin,
        String originRef) {

    public ProposePainRelationshipCommand {
        if (relationType == null) {
            throw new IllegalArgumentException(
                    "A pain relationship needs a type: FELT_IN, FELT_LEAVING, FELT_ENTERING or REMOVES.");
        }
        if (painRef == null || painRef.isBlank()) {
            throw new IllegalArgumentException("A pain relationship needs the pain it is about.");
        }
        if (experienceRef == null || experienceRef.isBlank()) {
            throw new IllegalArgumentException("A pain relationship needs the experience it is about.");
        }
        if (evidenceQuote == null || evidenceQuote.isBlank()) {
            throw new IllegalArgumentException(
                    "A pain relationship needs the person's words placing the pain (§7); an edge without "
                            + "them is a guess.");
        }
        if (origin == null) {
            throw new IllegalArgumentException("A pain relationship needs an origin.");
        }
        if (origin.requiresReference() && (originRef == null || originRef.isBlank())) {
            throw new IllegalArgumentException(
                    "A pain relationship proposed from %s needs the reference of that place.".formatted(origin));
        }
        painRef = painRef.strip();
        experienceRef = experienceRef.strip();
        evidenceQuote = evidenceQuote.strip();
        speakerFunction = speakerFunction == null || speakerFunction.isBlank() ? null : speakerFunction.strip();
        sourceRefs = sourceRefs == null ? List.of() : List.copyOf(sourceRefs);
        originRef = originRef == null || originRef.isBlank() ? null : originRef.strip();
    }
}
