package com.isc.edrak.directed;

import java.util.function.Consumer;

/**
 * The port through which the directive composer asks a language model for one
 * directive (ADR-056). The core owns it; the console implements it over the
 * conversation model a person configured there (ADR-045, ADR-047), so the
 * directed session never reaches into the console and another console could
 * stand where ours stands.
 *
 * <p>One round, no tools, no thinking: EdrakQi composed the context, the model
 * only writes (ADR-048).
 */
public interface DirectiveModel {

    /** The provider's short name, for the directive's {@code composition} record. */
    String provider();

    /** The model it answers with, as configured. */
    String modelName();

    /** Whether a model is configured and has its credential; without one the composer is inert. */
    boolean configured();

    /**
     * Writes one answer.
     *
     * @param system    the instruction
     * @param user      the composed context
     * @param maxTokens the output ceiling
     * @param pieces    the text as it streams, for a model that streams; never called by one that does not
     * @return the whole answer's text
     */
    String write(String system, String user, int maxTokens, Consumer<String> pieces);
}
