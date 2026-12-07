package com.isc.edrak.common;

/**
 * The ceiling the model that answers now is held to (mining checklist C-10), as the core asks for it.
 *
 * <p>A port the core owns: the conversation model is chosen by the console, which implements this, so a core path
 * that sends EdrakQi's material to that model (the consistency check, the directive composer, the gate's advice, the
 * area fit on open) asks here instead of naming the console. Under ISC's own model there is no ceiling; under any
 * other provider, records within the ceiling only and never an unclassified one, and a person's words judged by
 * their confidentiality marker.
 */
public interface ModelCeiling {

    /** The ceiling under a provider outside ISC. */
    Classification outside();

    /** The ceiling held now; null when ISC's own model answers, or none is configured. */
    Classification now();

    /** Whether a record of this classification may be put in front of the model that answers now. */
    boolean admits(Classification classification);

    /** Whether words with no classification of their own may go to the model that answers now, by their marker. */
    boolean admitsWords(String words);
}
