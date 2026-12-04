package com.isc.edrak.graph;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Identities for graph nodes that have no canonical row.
 *
 * <p>Only Domain is left. Section 10.1 gives it a label and section 6.1 gives
 * it no table, so its node identity is derived from the code — {@code merchant}
 * — rather than allocated. A domain is what authority is granted over and has
 * nothing else to say about itself, which is why it is still here.
 *
 * <p>Persona left in CC-2 and Outcome in CC-3. Both now have canonical rows and
 * carry a real id and version as section 10.3 asks. That either ever belonged
 * in this file is the argument those items made: an object identified only by a
 * string somebody typed cannot be governed, and both a persona and a target are
 * claims the enterprise makes rather than labels.
 *
 * <p>Derivation must be deterministic, because section 10.3 requires a full
 * rebuild to reproduce the graph: a random id would make every rebuild create
 * new Domain nodes and orphan every edge that pointed at the old ones.
 */
final class DerivedNodeIds {

    private DerivedNodeIds() {
    }

    static UUID forDomain(String code) {
        return derive("domain:" + code);
    }

    private static UUID derive(String namespacedCode) {
        return UUID.nameUUIDFromBytes(namespacedCode.getBytes(StandardCharsets.UTF_8));
    }
}
