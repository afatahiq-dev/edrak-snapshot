package com.isc.edrak.console;

import java.util.Map;

/**
 * One thing a model asked EdrakQi to do, in EdrakQi's own words rather than a
 * vendor's.
 *
 * <p>A model may ask in two ways: as a tool call, which is how a model that
 * calls tools speaks, or inside a structured answer, which is how a model that
 * only writes can speak (ADR-048). Both arrive here, and everything below —
 * the validation, the governance, the recording, the events a person sees — is
 * one path, not two. That is the whole promise of stage 2: what a model asks
 * for is judged the same way whichever wire it came in on.
 *
 * @param id    what the answer called this act, so a result can be sent back
 *              against it
 * @param tool  the act's name, as EdrakQi's conversation offers it
 * @param input what the model gave with it; never trusted, always validated by
 *              the handler
 */
public record ModelAct(String id, String tool, Map<String, Object> input) {

    /**
     * Nothing incomplete becomes an act. The constructor is the narrow gate
     * Architecture's ruling asks for (25 September, R1): an act exists only
     * with a name and an identity, and its arguments are frozen at the moment
     * it is made, so nothing can be edited into it between validation and the
     * handler.
     */
    public ModelAct {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("An act must carry an id, so its answer can be sent back against it.");
        }
        if (tool == null || tool.isBlank()) {
            throw new IllegalArgumentException("An act must name what it asks for.");
        }
        input = input == null ? Map.of() : Map.copyOf(input);
    }

    /**
     * The only way a model-originated act is made: named, and named among the
     * acts this conversation offered.
     *
     * <p>"No model-originated action can reach a handler except through a
     * validated ModelAct" is the ruling; this is where "validated" happens for
     * both wires. A name that was not offered yields nothing at all — not a
     * refused act to be handled later, no act.
     */
    public static java.util.Optional<ModelAct> validated(String id, String tool, Map<String, Object> input,
                                                         java.util.Collection<String> offered) {
        if (tool == null || !offered.contains(tool.strip())) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new ModelAct(id, tool.strip(), input));
    }
}
