package com.isc.edrak.source;

/** Registration of one evidence span within an artifact. */
public record AddSourceFragmentCommand(
        LocatorType locatorType,
        String locator,
        String excerpt,
        String extractionMethod,
        String extractionVersion) {
}
