package com.isc.edrak.ingestion;

import com.isc.edrak.source.LocatorType;

/**
 * One semantic span of a document, destined to become a
 * {@link com.isc.edrak.source.SourceFragment}.
 *
 * @param locatorType how the span is addressed within the document
 * @param locator     the address itself, e.g. {@code p.3/¶2}
 * @param text        the span's text
 */
public record SourceSegment(LocatorType locatorType, String locator, String text) {
}
