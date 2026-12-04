package com.isc.edrak.negotiation;

import java.util.List;

/**
 * What EdrakQi composes from the record and puts to the agents (fix 4,
 * ADR-074): a candidate experience assembled from a confirmed pain, the
 * solutions proposed against it, the services and transaction patterns it
 * runs through, the capabilities it rests on, Helix's suggestions, and each
 * of the experience's facets filled from what stands behind it.
 *
 * <p>A draft is not truth. It is what EdrakQi offers in a negotiation; what
 * the agents agree to becomes a proposed experience version that a person
 * confirms (ADR-004). Every reference is a public id that existed when the
 * draft was composed.
 *
 * @param painRef                the core pain the experience removes (PAIN-)
 * @param experienceRef          the experience it remedies or extends (EXP-), or null for a new one
 * @param title                  what the experience is called
 * @param summary                the experience in one or two sentences
 * @param solutionRefs           the solutions it is composed from (SOL-)
 * @param serviceRefs            the services it runs through (SVC-)
 * @param transactionPatternRefs how value changes hands in it (TXP-)
 * @param capabilityRefs         the ISC capabilities it is built on (registry ids)
 * @param facets                 every ECD-001 facet, in order, with what fills it
 * @param missingFacets          the facet codes nothing on the record fills yet, in order
 * @param externalRefs           the Helix requests whose suggestions were used (ENR-)
 * @param evidenceRefs           anything else cited (KNW-, CRT-, quotes' sessions)
 * @param corePain               why {@code painRef} is the core pain, when EdrakQi chose it among several (ADR-088):
 *                               Helix's weight cited as its advice at 0.5, and the people who met it; null on a
 *                               draft composed before ADR-088 or for a single pain named by a person
 */
public record CandidateDraft(String painRef, String experienceRef, String title, String summary,
                             List<String> solutionRefs, List<String> serviceRefs,
                             List<String> transactionPatternRefs, List<String> capabilityRefs,
                             List<FacetPart> facets, List<String> missingFacets,
                             List<String> externalRefs, List<String> evidenceRefs,
                             com.isc.edrak.pain.CorePain.Choice corePain) {

    @com.fasterxml.jackson.annotation.JsonCreator
    public CandidateDraft {
        solutionRefs = List.copyOf(solutionRefs == null ? List.of() : solutionRefs);
        serviceRefs = List.copyOf(serviceRefs == null ? List.of() : serviceRefs);
        transactionPatternRefs = List.copyOf(transactionPatternRefs == null ? List.of() : transactionPatternRefs);
        capabilityRefs = List.copyOf(capabilityRefs == null ? List.of() : capabilityRefs);
        facets = List.copyOf(facets == null ? List.of() : facets);
        missingFacets = List.copyOf(missingFacets == null ? List.of() : missingFacets);
        externalRefs = List.copyOf(externalRefs == null ? List.of() : externalRefs);
        evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
    }

    /** A draft without the core pain's reasons: as every draft was before ADR-088. */
    public CandidateDraft(String painRef, String experienceRef, String title, String summary,
                          List<String> solutionRefs, List<String> serviceRefs,
                          List<String> transactionPatternRefs, List<String> capabilityRefs,
                          List<FacetPart> facets, List<String> missingFacets,
                          List<String> externalRefs, List<String> evidenceRefs) {
        this(painRef, experienceRef, title, summary, solutionRefs, serviceRefs, transactionPatternRefs, capabilityRefs,
                facets, missingFacets, externalRefs, evidenceRefs, null);
    }

    /** The same draft, saying why its pain is the core pain (ADR-088). */
    public CandidateDraft withCorePain(com.isc.edrak.pain.CorePain.Choice why) {
        return new CandidateDraft(painRef, experienceRef, title, summary, solutionRefs, serviceRefs,
                transactionPatternRefs, capabilityRefs, facets, missingFacets, externalRefs, evidenceRefs, why);
    }

    /**
     * One facet of the draft.
     *
     * @param code   the ECD-001 facet code (pain, outcome, personas, journey, …)
     * @param status COVERED, PARTIAL or MISSING, as the readiness computation grades it
     * @param refs   the public ids that fill it
     * @param text   what the draft says for that facet, composed from those refs; null when MISSING
     */
    public record FacetPart(String code, String status, List<String> refs, String text) {

        public FacetPart {
            refs = List.copyOf(refs == null ? List.of() : refs);
        }
    }
}
