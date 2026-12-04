package com.isc.edrak.persona;

import java.util.List;

/**
 * An experience cannot be confirmed for the audience it names (CC-2).
 *
 * <p>A conflict rather than a bad request: the submission is well formed and
 * the experience may be perfectly sensible. What is wrong is the state of the
 * world it refers to — those personas do not exist yet, or exist only as
 * proposals nobody has confirmed.
 */
public class UnresolvedPersonaException extends RuntimeException {

    private final List<String> codes;

    public UnresolvedPersonaException(String experienceRef, List<String> codes) {
        super(message(experienceRef, codes));
        this.codes = List.copyOf(codes);
    }

    /** The codes that failed to resolve. Empty when the experience named none. */
    public List<String> getCodes() {
        return codes;
    }

    private static String message(String experienceRef, List<String> codes) {
        if (codes.isEmpty()) {
            return ("Experience %s cannot be confirmed: it names nobody it serves. Section 12 "
                    + "lists actors/personas as required, and an experience serving no one "
                    + "cannot be reviewed against Identity First or found by asking what the "
                    + "enterprise offers an audience.")
                    .formatted(experienceRef);
        }
        return ("Experience %s names %s, and no confirmed persona answers to that. Before "
                + "personas were governed a mistyped code created an audience of one. Ask "
                + "get_definitions for kind PERSONA to see who the enterprise has agreed to "
                + "serve, then correct the code — or propose and confirm the persona first if "
                + "this audience is genuinely new.")
                .formatted(experienceRef, String.join(", ", codes));
    }
}
