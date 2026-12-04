package com.isc.edrak.standingrule;

import java.util.Set;
import java.util.UUID;

/** What stands behind one knowledge version, read from its citations and the session it was proposed in. */
public interface KnowledgeEvidence {

    /**
     * @param fromPersonOrRepresentative every citation is a person's statement in a sealed conversation, or the
     *                                   proposal came from the agent representing an identified person who agreed
     *                                   to record it (owner, 18 October 2026: "for now it is coming from the person
     *                                   or the agent representing the person")
     * @param anyAgentGuessOrExternal    any part is an agent's own reading or an outside agent's (Helix) suggestion
     * @param personKeys                 the distinct people it rests on (V097's person_key rule)
     * @param confirmedSourceMatches     confirmed sources it matches
     * @param allSealed                  every quote it cites resolves to a sealed statement
     */
    record Evidence(boolean fromPersonOrRepresentative, boolean anyAgentGuessOrExternal, Set<String> personKeys,
                    int confirmedSourceMatches, boolean allSealed) {

        public Evidence {
            personKeys = personKeys == null ? Set.of() : Set.copyOf(personKeys);
        }
    }

    Evidence of(UUID knowledgeVersionId);
}
