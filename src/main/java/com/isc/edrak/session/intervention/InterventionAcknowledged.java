package com.isc.edrak.session.intervention;

import java.util.List;

/**
 * An agent acknowledged an intervention that asked for it (ARP-001 §6). Heard
 * in the acknowledging transaction by whatever raised it: an offered
 * opportunity becomes acknowledged by the builder (ADR-057), as a build
 * request does (ECD-001 §4).
 *
 * @param knowledgeRefs the intervention's institutional refs; the first is its primary object
 */
public record InterventionAcknowledged(String sessionPublicId, String agentId, String type,
                                       List<String> knowledgeRefs) {
}
