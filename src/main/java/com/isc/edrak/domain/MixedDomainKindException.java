package com.isc.edrak.domain;

import java.util.List;

/**
 * A proposal named a system domain and a business domain together (ADR-029).
 * Refused rather than filed under both, because either filing would be a
 * category error and the composition would leak system knowledge into
 * business recall and business authority into system knowledge.
 */
public class MixedDomainKindException extends IllegalArgumentException {

    public MixedDomainKindException(List<String> systemCodes, List<String> businessCodes) {
        super(("An object is about the business or about a system, never both: %s hold system "
                + "knowledge and %s hold business knowledge (ADR-029). File it under one kind.")
                .formatted(systemCodes, businessCodes));
    }
}
