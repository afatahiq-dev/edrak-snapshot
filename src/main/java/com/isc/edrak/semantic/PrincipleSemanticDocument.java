package com.isc.edrak.semantic;

import com.isc.edrak.constitution.ConstitutionVersion;

import java.util.List;
import java.util.stream.Stream;

/**
 * A Constitution principle as text to be found by meaning.
 *
 * <p>The Constitution was reachable only by fetching all of it. That is fine
 * for a document and wrong for a blueprint: nineteen principles carried in
 * every prompt cost their tokens on every call, and ISC's own model caches
 * nothing. What a conversation actually needs is the two or three that bear on
 * the matter in hand, and "bears on this" is a question about meaning.
 *
 * <p>What goes into the vector is what a person would recognise the principle
 * by: its name, what it means, the test it states, and the shapes it forbids.
 * The anti-patterns earn their place — a design usually announces itself by
 * resembling something a principle was written against, not by resembling the
 * principle's own words.
 */
public final class PrincipleSemanticDocument {

    /** The representation's identity, written into every principle point's payload. */
    public static final String VERSION = "principle-semantic-document/v1";

    private PrincipleSemanticDocument() {
    }

    public static String of(ConstitutionVersion version) {
        List<String> antiPatterns = version.getAntiPatterns();
        return Stream.of(
                        version.getTitle(),
                        version.getInterpretation(),
                        version.getNormativeTest(),
                        antiPatterns == null || antiPatterns.isEmpty() ? null : String.join("\n", antiPatterns))
                .filter(part -> part != null && !part.isBlank())
                .map(String::strip)
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }
}
