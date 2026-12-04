package com.isc.edrak.aspectauthority;

import java.util.List;
import java.util.Optional;

/**
 * Which capability class a registered capability speaks for (ADR-068). A capability declares a class when it
 * registers, but a declaration is evidence, never authority: a binding counts only once a person holding the class's
 * fallback authority has confirmed it.
 */
public interface CapabilityClassBindings {

    /** The confirmed class of the capability registered under {@code registryId}, or empty. */
    Optional<String> confirmedClassOf(String registryId);

    /** The registry ids of capabilities with a confirmed binding to {@code capabilityClass}. */
    List<String> confirmedMembersOf(String capabilityClass);
}
