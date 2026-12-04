package com.isc.edrak.suggestion;

/**
 * What came of a suggestion put to a person. AFFIRMED only through a real proposal in the person's own
 * words that names the suggestion ({@code inspiredBy: SUG-…}); DECLINED when the person did not recognise
 * it; NOT_HEARD when the agent raised it and nobody answered to it.
 */
public enum SuggestionOutcome {
    AFFIRMED, DECLINED, NOT_HEARD
}
