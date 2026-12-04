package com.isc.edrak.pain;

import java.util.List;

/**
 * The words a pain was taken from, as citations (ADR-036): verbatim
 * {@code quotes} that wait to be matched against the sealed transcript, and
 * {@code fragmentIds} (source fragment UUIDs) that resolve at once. Written to
 * {@code object_source_ref} with object type {@code PAIN_VERSION} through
 * {@code CitationService.cite}, the same path every governed object uses.
 */
public record PainEvidence(List<String> quotes, List<String> fragmentIds) {

    public static final PainEvidence NONE = new PainEvidence(List.of(), List.of());

    public PainEvidence {
        quotes = quotes == null ? List.of() : List.copyOf(quotes);
        fragmentIds = fragmentIds == null ? List.of() : List.copyOf(fragmentIds);
    }

    public boolean isEmpty() {
        return quotes.isEmpty() && fragmentIds.isEmpty();
    }
}
