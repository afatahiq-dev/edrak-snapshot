package com.isc.edrak.semantic;

import com.isc.edrak.knowledge.KnowledgeVersion;

import java.util.stream.Stream;

/**
 * Builds the text that gets embedded (section 9.3: "Embed normalized semantic
 * text, not security secrets or entire binary sources").
 *
 * <p>Only the semantic surface of a claim goes in: its title, its content, and
 * the concept vocabulary that describes it. Classification, authority level,
 * owner and dates are filters, not meaning — putting them in the vector would
 * make two unrelated INTERNAL claims look alike, and would smear governance
 * metadata into a similarity score where it cannot be enforced.
 */
public final class SemanticText {

    private SemanticText() {
    }

    public static String of(KnowledgeVersion version) {
        return Stream.of(
                        version.getTitle(),
                        version.getContent(),
                        String.join(" ", version.getConceptCodes()),
                        String.join(" ", version.getDomainCodes()))
                .filter(part -> part != null && !part.isBlank())
                .map(String::strip)
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }
}
