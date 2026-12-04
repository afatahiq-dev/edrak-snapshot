package com.isc.edrak.pain;

/**
 * Helix's weighing would have confirmed a pain Labeeb or Nawaar brought (ADR-103 amendment 1), and the pain names a
 * persona nobody has confirmed, so the confirmation was held back. Published once per such persona code inside the
 * transaction that recorded the refusal; heard after it commits, so Helix is asked to suggest the persona (the owner,
 * 9 November 2026: "let Helix suggest the persona, to be confirmed by Labeeb, Nawaar, or the EdrakQi console").
 *
 * @param personaCode the persona code with no CONFIRMED version
 * @param painRef     the pain held back ({@code PAIN-})
 * @param painVersion the version Helix weighed
 * @param areaCode    the pain version's area
 */
public record PersonaHeld(String personaCode, String painRef, long painVersion, String areaCode) {
}
