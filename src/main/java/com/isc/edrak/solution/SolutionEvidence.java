package com.isc.edrak.solution;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a solution rests on (ADR-036): the person's verbatim {@code quotes},
 * written to {@code object_source_ref} through {@code CitationService.cite},
 * and the session {@code turns} they came from ({@code SES-…#t3}), kept with
 * the version as proposed. From an agent, every quote must be found word for
 * word in a person's turn of the agent's own session, as
 * {@code edrak.propose_pain} holds a pain's words.
 */
public record SolutionEvidence(List<String> quotes, List<String> turns) {

    public static final SolutionEvidence NONE = new SolutionEvidence(List.of(), List.of());

    public SolutionEvidence {
        quotes = clean(quotes);
        turns = clean(turns);
    }

    static List<String> clean(List<String> values) {
        return values == null ? List.of()
                : values.stream().filter(v -> v != null && !v.isBlank()).map(String::strip).distinct().toList();
    }

    Map<String, Object> json() {
        var m = new LinkedHashMap<String, Object>();
        m.put("quotes", quotes);
        m.put("turns", turns);
        return m;
    }

    @SuppressWarnings("unchecked")
    static SolutionEvidence from(Map<String, Object> json) {
        if (json == null) {
            return NONE;
        }
        return new SolutionEvidence((List<String>) json.get("quotes"), (List<String>) json.get("turns"));
    }
}
