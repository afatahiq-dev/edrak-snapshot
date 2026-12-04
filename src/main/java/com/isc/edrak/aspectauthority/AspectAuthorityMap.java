package com.isc.edrak.aspectauthority;

import java.util.List;
import java.util.Optional;

/**
 * The authority map (ADR-068): for each readiness aspect (an ECD-001 facet code), the capability class that approves
 * it and the function that holds the authority when no capability of that class is registered. Only a CONFIRMED map
 * version is ever read; a draft map names no authority.
 */
public interface AspectAuthorityMap {

    /** The confirmed entry for a facet code, or empty when the confirmed map does not name it (or none is confirmed). */
    Optional<AspectAuthority> forFacet(String facetCode);

    /** Every entry of the confirmed map, empty when none is confirmed. */
    List<AspectAuthority> entries();

    /**
     * @param facetCode        an ECD-001 facet code, e.g. {@code money-flow}
     * @param capabilityClass  the capability class that approves it, e.g. {@code FINANCE}
     * @param fallbackFunction the function that approves it when no capability of the class is bound; the literal
     *                         {@code AREA} means the function holding CONFIRM authority over the experience's area
     * @param mapRef           the confirmed map version, e.g. {@code AMAP-00000001@2}, recorded on every act
     */
    record AspectAuthority(String facetCode, String capabilityClass, String fallbackFunction, String mapRef) {
        public static final String AREA = "AREA";
    }
}
