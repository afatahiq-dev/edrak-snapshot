package com.isc.edrak.enrichment;

/** Who started an enrichment request. */
public enum EnrichmentTrigger {
    /** A person, from the console or from their chat; the proposals are made in their name. */
    PERSON,
    /**
     * EdrakQi itself, after an experience was proposed or confirmed; the
     * proposals are made by the system agent {@code edrakqi-enrichment}.
     */
    AUTOMATIC
}
