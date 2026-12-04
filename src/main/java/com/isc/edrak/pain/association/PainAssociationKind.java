package com.isc.edrak.pain.association;

/**
 * How two pains on the record may be associated ({@code pain_association.kind}, V176). Every kind is an association
 * proposed on evidence, never an identity: no kind merges two pains or changes either of them.
 *
 * <ul>
 *   <li>{@link #SEMANTICALLY_RELATED} — the two statements speak of related things (their words, or Helix said so).</li>
 *   <li>{@link #STRUCTURALLY_SIMILAR} — comparable structure: felt in the same experience, or in experiences that
 *       share a transaction pattern, whatever the words.</li>
 *   <li>{@link #POSSIBLE_SAME_CORE_PAIN} — the evidence suggests the two statements may refer to the same underlying
 *       pain. A question for a person, never a merge ({@code PainRegister.merge} stays a person's act).</li>
 *   <li>{@link #MAY_BE_SYMPTOM_OF} — the source may be a manifestation of the target. Only from Helix's
 *       MAY_BE_SYMPTOM_OF words (its alternatives) matching the target.</li>
 *   <li>{@link #CAUSALLY_RELATED} — one causes the other. Only on evidence a person records; the scorer never
 *       assigns it: causality is not established by similarity or by embedding distance.</li>
 * </ul>
 */
public enum PainAssociationKind {
    SEMANTICALLY_RELATED,
    STRUCTURALLY_SIMILAR,
    POSSIBLE_SAME_CORE_PAIN,
    MAY_BE_SYMPTOM_OF,
    CAUSALLY_RELATED
}
