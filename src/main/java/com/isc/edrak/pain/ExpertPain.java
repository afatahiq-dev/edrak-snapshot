package com.isc.edrak.pain;

/**
 * A pain domain experts brought through Nawaar, as it may be offered to a customer conversation (ADR-077): the
 * pain's statement as recorded (the expert's wording, V070), its area and state, how many experts and observations
 * stand behind it, and Helix's view of it said as an outside agent's. Never a quote, a person, the expert's session
 * or the agent's name: those stay where they were said.
 *
 * @param broughtBy    always {@link #BROUGHT_BY}
 * @param experts      distinct experts observed with it
 * @param observations every time any agent brought it
 * @param helix        Helix's latest weighing; null when it never weighed this pain
 * @param overlap      how close it is to what the conversation is about, for ranking: the conversation model's
 *                     confidence that this customer would recognise it (ADR-079 part 2); 0 before it is judged
 */
public record ExpertPain(String pain, long version, String statement, String statementLanguage, String area,
                         String state, String broughtBy, int experts, int observations,
                         PainHelixWeights.Helix helix, double overlap) {

    public static final String BROUGHT_BY = "domain experts (via Nawaar)";

    /** The same pain at another overlap: ranked against other words. */
    public ExpertPain at(double closeness) {
        return new ExpertPain(pain, version, statement, statementLanguage, area, state, broughtBy, experts,
                observations, helix, closeness);
    }
}
