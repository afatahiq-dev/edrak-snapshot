package com.isc.edrak.suggestion;

import java.util.List;

/** Helix's suggestions from one enrichment answer were filed (published after commit). */
public record HelixSuggestionsLanded(String enrichmentRef, List<String> refs, List<String> areaCodes) {
}
