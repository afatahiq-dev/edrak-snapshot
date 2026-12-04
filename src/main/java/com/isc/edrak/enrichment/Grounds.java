package com.isc.edrak.enrichment;

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * On what an item Helix gave stands (ADR-103 amendment 2, P3; the owner's memo of 10 November 2026: Helix must
 * "distinguish observed cases from inferred analogies" and "expose its reasoning"):
 * <ul>
 *   <li>{@link #OBSERVED}: a real case, named (an organisation where it is seen) or sourced. Helix saying "observed"
 *       without naming a case or a source is read as {@link #INFERRED}, and what it said is kept in {@code basisSaid},
 *       so a reader is never told a case was seen that nobody can look up.</li>
 *   <li>{@link #INFERRED}: Helix's analogy or judgement; {@code why} says what it is drawn from.</li>
 *   <li>null: the answer did not say (an answer to an older question, or an item it left unmarked).</li>
 * </ul>
 * Kept on the suggestion's detail, never used to decide anything.
 */
public record Grounds(String basis, String basisSaid, String why, List<EnrichmentAnswerReader.Source> sources) {

    public static final String OBSERVED = "OBSERVED";
    public static final String INFERRED = "INFERRED";

    /** Nothing said of it. */
    public static final Grounds UNSAID = new Grounds(null, null, null, List.of());

    public Grounds {
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    /**
     * The grounds of one item of an answer: its {@code basis} ("observed" or "inferred", any case), {@code why} and
     * {@code sources}; {@code seenIn} is where the item says it is seen, which names the case when it names an
     * organisation.
     */
    static Grounds read(JsonNode item, List<EnrichmentAnswerReader.SeenIn> seenIn) {
        if (item == null || !item.isObject()) {
            return UNSAID;
        }
        var said = EnrichmentAnswerReader.string(item.path("basis"), 16);
        var why = EnrichmentAnswerReader.string(item.path("why"), EnrichmentAnswerReader.TEXT_CHARS);
        var sources = EnrichmentAnswerReader.sources(item.path("sources"));
        return of(said, why, sources, seenIn);
    }

    static Grounds of(String said, String why, List<EnrichmentAnswerReader.Source> sources,
                      List<EnrichmentAnswerReader.SeenIn> seenIn) {
        var word = said == null ? null : said.strip().toUpperCase(Locale.ROOT);
        String basis;
        if (OBSERVED.equals(word)) {
            var named = seenIn != null && seenIn.stream().anyMatch(p -> p.organisation() != null);
            basis = named || (sources != null && !sources.isEmpty()) ? OBSERVED : INFERRED;
        } else if (INFERRED.equals(word)) {
            basis = INFERRED;
        } else {
            basis = null;
        }
        if (basis == null && why == null && (sources == null || sources.isEmpty())) {
            return UNSAID;
        }
        return new Grounds(basis, basis != null && !basis.equals(word) ? said.strip() : null, why, sources);
    }

    /** Whether the answer said anything of it. */
    public boolean said() {
        return basis != null || why != null || !sources.isEmpty();
    }

    /** As a suggestion's detail keeps it; empty when nothing was said. */
    public Map<String, Object> asMap() {
        var out = new LinkedHashMap<String, Object>();
        if (basis != null) {
            out.put("basis", basis);
        }
        if (basisSaid != null) {
            out.put("basisSaid", basisSaid);
        }
        if (why != null) {
            out.put("why", why);
        }
        if (!sources.isEmpty()) {
            out.put("sources", sources.stream().map(EnrichmentAnswerReader.Source::asMap).toList());
        }
        return out;
    }
}
