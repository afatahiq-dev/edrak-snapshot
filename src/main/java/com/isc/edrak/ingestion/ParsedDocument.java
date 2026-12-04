package com.isc.edrak.ingestion;

import java.util.List;

/**
 * Text extracted from an uploaded original, with whatever structure the format
 * exposed.
 *
 * @param mediaType   the type actually detected, which may differ from the declared one
 * @param pages       page texts when the format has pages, otherwise a single block
 * @param parser      parser identity, recorded as extraction method (section 7)
 * @param parserVersion parser version, recorded alongside it
 */
public record ParsedDocument(String mediaType, List<String> pages, String parser,
                             String parserVersion) {

    public ParsedDocument {
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    public boolean hasPageStructure() {
        return pages.size() > 1;
    }

    public boolean isEmpty() {
        return pages.stream().allMatch(page -> page == null || page.isBlank());
    }
}
