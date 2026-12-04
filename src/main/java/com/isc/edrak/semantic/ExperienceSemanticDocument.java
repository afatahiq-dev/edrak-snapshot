package com.isc.edrak.semantic;

import com.isc.edrak.experience.ExperienceVersion;

import java.util.List;
import java.util.stream.Stream;

/**
 * What an experience <em>means</em>, as one deterministic text for the
 * embedding model — {@value #VERSION}.
 *
 * <p>The A3 ruling of 2026-09-12: define and version one representation
 * containing only the fields that carry the business meaning of the
 * experience. So this is the name, the intent, the trigger, the preconditions
 * and the two desired outcomes — the sentences a business person would use to
 * say what the experience is for — and nothing else. Not the codes: persona,
 * capability, pattern, principle, knowledge and domain references are governed
 * vocabulary an agent discovers through {@code get_definitions}, and
 * embedding them would make the vector match on identifiers rather than on
 * meaning. Not the governance metadata: lifecycle, authority, classification,
 * audit and provenance remain canonical, and semantic similarity can neither
 * read nor confer any of them.
 *
 * <p>Deterministic: the same version yields the same text, byte for byte, so
 * two projections of it agree and a change to this representation is a change
 * to {@link #VERSION}, which every stored point carries, and which the
 * projection record carries through {@link #projectionId}, so a changed
 * representation makes every stored point stale and re-embedded.
 *
 * <p>v2, 7 November 2026: a field recording a gap is not meaning. Fourteen of
 * production's experiences hold a business outcome that reads "NOT YET GIVEN BY
 * THE BUSINESS — …"; embedded, that sentence pulled every one of them towards
 * the others. A field starting with {@link #GAP_MARKER} is left out, as an
 * empty field is. The record keeps it: the gap stays visible everywhere but in
 * the vector.
 */
public final class ExperienceSemanticDocument {

    /** The representation's identity, written into every experience point's payload. */
    public static final String VERSION = "experience-semantic-document/v2";

    /** How a field that nobody supplied is recorded instead of invented. */
    public static final String GAP_MARKER = "NOT YET GIVEN";

    /**
     * The projection identity an experience point is recorded under: the
     * embedding profile and this representation, so a new representation is
     * as stale as a new model. Short, to fit the record's 96 characters.
     */
    public static String projectionId(String profileId) {
        return profileId + "+esd/v2";
    }

    private ExperienceSemanticDocument() {
    }

    public static String of(ExperienceVersion version) {
        List<String> preconditions = version.getPreconditions();
        return Stream.of(
                        version.getName(),
                        version.getIntent(),
                        version.getTrigger(),
                        preconditions == null || preconditions.isEmpty()
                                ? null : String.join(" ", preconditions),
                        version.getDesiredHumanOutcome(),
                        version.getDesiredBusinessOutcome())
                .filter(part -> part != null && !part.isBlank())
                .map(String::strip)
                .filter(part -> !isGap(part))
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }

    /** A field that records what nobody has given yet. */
    static boolean isGap(String field) {
        return field.regionMatches(true, 0, GAP_MARKER, 0, GAP_MARKER.length());
    }
}
