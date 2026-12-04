package com.isc.edrak.directed;

import java.util.List;
import java.util.Map;

/**
 * "What became of it" (BAIP-001 §12A.2 BUILT; ADR-057), as a directed session
 * reads it at open: what became of a demand this area's experts named before,
 * as grounding items a GROUND may cite. The opportunity register implements
 * it; the directed session never names that register.
 */
public interface OpportunityNews {

    /**
     * The opportunities in this area whose state changed since a Nawaar session in the area was last told,
     * each as a grounding item ({@code ref}, {@code standing}, {@code what}); marks them told to this session,
     * so each change is told once, in the next session in the area.
     */
    List<Map<String, Object>> tell(String domainCode, String sessionPublicId);
}
