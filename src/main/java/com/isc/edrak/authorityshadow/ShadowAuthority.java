package com.isc.edrak.authorityshadow;

import java.util.List;
import java.util.Optional;

/**
 * Who the authority map, version 2, says would decide (ADR-095 §4 and §5 Phase 2).
 *
 * <p>Shadow only: nothing that allows or refuses a decision reads this. The shadow comparison asks it, after a decision
 * commits, who would have decided the same item, and records that next to who did. It reads only a CONFIRMED map that
 * carries version 2's knowledge perspectives ({@code authority_map_knowledge_entry}, V144); with none it answers empty,
 * unless {@code edrak.authority-shadow.read-proposed} is true (EdrakDev only), when it reads the newest PROPOSED one.
 */
public interface ShadowAuthority {

    /** How a holder is named. */
    enum HolderKind {
        /** A person named expert for the area ({@code area_expert}); holders are person subjects. */
        AREA_EXPERT,
        /** A function holding a live KNOWLEDGE CONFIRM grant over the area; holders are function codes. */
        FUNCTION,
        /** A capability class from the map; holders are class codes; the fallback function decides until one qualifies. */
        CAPABILITY_CLASS
    }

    /**
     * The perspective an item is decided from: a knowledge object kind ({@code KNOWLEDGE}, {@code PAIN},
     * {@code EXPERIENCE}, {@code COMPONENT}, {@code PERSONA}, {@code EVIDENCE_FACT}, {@code CUSTOMER_VALUE}) or an
     * ADR-068 facet code ({@code money-flow}, {@code compliance}, …).
     *
     * @param objectType   the validation record's object type ({@code KNOWLEDGE_VERSION}, {@code PAIN_VERSION}, …)
     * @param objectId     the canonical object id the validation record names
     * @param areaCodes    the areas (domain codes) the item belongs to; empty when it has none
     * @param facetCode    the facet when the item is a facet's evidence; null otherwise
     */
    record Item(String objectType, java.util.UUID objectId, List<String> areaCodes, String facetCode) {
    }

    /**
     * Who would decide.
     *
     * @param mapRef          the map version read, as {@code AMAP-00000001 v2}
     * @param perspective     the knowledge kind or facet code decided from
     * @param form            {@code KNOWLEDGE} or {@code DECISION} (ADR-095 §1)
     * @param holderKind      how {@link #holders()} are named
     * @param holders         the holders; for {@link HolderKind#CAPABILITY_CLASS} the class code
     * @param fallbackHolders who decides while the primary holder is absent or unqualified: function codes, or the
     *                        constitutional fallback when no one else holds authority over the area
     * @param fellBack        true when no primary holder exists (no expert named, no capability bound) and the fallback
     *                        would decide
     * @param mandatory       the perspective or area is a mandatory requirement (ADR-095 §6.4)
     * @param rulingStatus    {@code APPROVED}, or {@code PROPOSED_RULING} when the entry rests on a ruling Architecture
     *                        has not approved (ruling 7: customer value held by the domain expert)
     * @param rulingRef       e.g. {@code ADR-095 ruling 7}; null when none
     */
    record Expected(String mapRef, String perspective, String form, HolderKind holderKind, List<String> holders,
                    List<String> fallbackHolders, boolean fellBack, boolean mandatory, String rulingStatus,
                    String rulingRef) {
    }

    /** Who map v2 says would decide the item; empty when no v2 map is readable or the map does not cover it. */
    Optional<Expected> wouldDecide(Item item);

    /** The map version read, as {@code AMAP-00000001 v2}; empty when none is readable. */
    Optional<String> mapRef();
}
