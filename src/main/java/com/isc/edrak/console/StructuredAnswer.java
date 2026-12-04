package com.isc.edrak.console;

import java.util.List;

/**
 * What a model that cannot call tools answers instead (ADR-048, stage 2).
 *
 * <p>The same turn, in one object: the words the person reads, and the acts
 * EdrakQi is asked to perform. Each act is judged, governed and recorded by
 * exactly the handler a tool call would have reached — see {@link ModelAct}.
 *
 * <p>Nothing here is trusted. An act naming a tool this conversation did not
 * offer is refused before any handler sees it, and the model is told which
 * ones it may name. The schema is sent to the endpoint when it can hold an
 * answer to one, so a malformed answer is the endpoint's error rather than
 * EdrakQi's guess.
 *
 * @param say      the words for the person; may be empty when the turn is only acts
 * @param acts     what the model asks EdrakQi to do, in order
 * @param problems what was wrong with the answer, empty when it was clean
 */
public record StructuredAnswer(String say, List<ModelAct> acts, List<String> problems) {

    public boolean usable() {
        return problems.isEmpty() && (!say.isBlank() || !acts.isEmpty());
    }

    static StructuredAnswer refused(String... problems) {
        return new StructuredAnswer("", List.of(), List.of(problems));
    }
}
