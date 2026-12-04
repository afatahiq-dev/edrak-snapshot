package com.isc.edrak.aspectauthority;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * One row of an authority map version: a facet, the class of capability that approves it, and the function that
 * approves it when no capability of that class is bound.
 *
 * <p>{@code capabilityClass} may be null: no capability class approves the facet, and it is people's only (the
 * fallback function). {@code fallbackFunction} is a function code or {@link AspectAuthorityMap.AspectAuthority#AREA}.
 *
 * <p>{@code mandatory} (V144, ADR-095 §6.4) marks a legal, regulatory or safety requirement. Read-only here: it is
 * written only by a migration (map version 2), a version proposed through the API carries the column's default,
 * false, and no ADR-068 reader looks at it. Only the Phase 2 shadow reads it.
 */
@Embeddable
public class AspectAuthorityEntry {

    @Column(name = "facet_code", nullable = false, length = 64, updatable = false)
    private String facetCode;

    @Column(name = "capability_class", length = 64, updatable = false)
    private String capabilityClass;

    @Column(name = "fallback_function", nullable = false, length = 64, updatable = false)
    private String fallbackFunction;

    @Column(name = "mandatory", nullable = false, insertable = false, updatable = false)
    private boolean mandatory;

    protected AspectAuthorityEntry() {
    }

    public AspectAuthorityEntry(String facetCode, String capabilityClass, String fallbackFunction) {
        this.facetCode = facetCode;
        this.capabilityClass = capabilityClass;
        this.fallbackFunction = fallbackFunction;
    }

    public String getFacetCode() {
        return facetCode;
    }

    public String getCapabilityClass() {
        return capabilityClass;
    }

    public String getFallbackFunction() {
        return fallbackFunction;
    }

    public boolean isMandatory() {
        return mandatory;
    }
}
