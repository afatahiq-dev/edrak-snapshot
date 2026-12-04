package com.isc.edrak.transaction;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a transaction pattern or a service rests on, like every other proposal
 * (ADR-036): verbatim {@code quotes} of the speaker, written to
 * {@code object_source_ref} through {@code CitationService.cite} and matched
 * against the sealed transcript, and the session {@code turns} they came from
 * ({@code SES-…#t3}), kept with the version as proposed.
 */
public record TransactionEvidence(List<String> quotes, List<String> turns) {

    public static final TransactionEvidence NONE = new TransactionEvidence(List.of(), List.of());

    public TransactionEvidence {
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
    static TransactionEvidence from(Map<String, Object> json) {
        if (json == null) {
            return NONE;
        }
        return new TransactionEvidence((List<String>) json.get("quotes"), (List<String>) json.get("turns"));
    }
}
