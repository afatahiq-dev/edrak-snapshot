package com.isc.edrak.suggestion;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;

import java.util.List;
import java.util.Map;

/**
 * The register of Helix's suggestions (owner, 18 October 2026: "keep Helix's ideas out of the owner's
 * review list"). A suggestion guides the agents: Labeeb, for people who do not know which pain to name;
 * Nawaar, for areas the experts may miss. It has no confirm path at all: only a person's own words,
 * proposed by an agent citing it, reach the owner's list.
 */
public interface HelixSuggestionRegister {

    /** What the enrichment worker hands over for one suggestion. */
    record NewSuggestion(SuggestionKind kind, String areaCode, String experienceRef, String enrichmentRef,
                         String text, String language, Map<String, Object> detail, List<String> seenIn,
                         Classification classification) {
    }

    /** A list filter; any field may be null. */
    record Filter(String areaCode, String experienceRef, SuggestionKind kind, String text, Integer limit,
                  String aboutPain, Long offset) {

        public Filter(String areaCode, String experienceRef, SuggestionKind kind, String text, Integer limit,
                      String aboutPain) {
            this(areaCode, experienceRef, kind, text, limit, aboutPain, null);
        }

        public Filter(String areaCode, String experienceRef, SuggestionKind kind, String text, Integer limit) {
            this(areaCode, experienceRef, kind, text, limit, null, null);
        }
    }

    /** One outcome; {@code resultingRef} only with AFFIRMED, {@code personKey} as {@code pain_observation} keys a person. */
    record RecordOutcome(String suggestionRef, SuggestionOutcome outcome, String sessionPublicId, String turnRef,
                         String resultingRef, String personKey) {
    }

    /** Files Helix's suggestions from one enrichment answer; publishes {@link HelixSuggestionsLanded} after commit. */
    List<HelixSuggestionView> suggest(List<NewSuggestion> suggestions, CallerIdentity requester);

    List<HelixSuggestionView> list(Filter filter, CallerIdentity caller);

    /** How many suggestions {@code filter} holds in all, its limit and offset aside (25 November 2026). */
    default long count(Filter filter, CallerIdentity caller) {
        return list(filter, caller).size();
    }

    HelixSuggestionView require(String ref, CallerIdentity caller);

    /** Records one outcome, counted once per person; publishes {@link HelixSuggestionOutcomeRecorded} after commit. */
    HelixSuggestionView recordOutcome(RecordOutcome outcome, CallerIdentity caller);

    /**
     * What recording an outcome did: the suggestion as it stands after, and whether a row was written for the
     * conversation — false when the same conversation had already recorded the same answer for the same person.
     */
    record Recorded(HelixSuggestionView view, boolean recorded) {
    }

    /** The same as {@link #recordOutcome}, saying whether anything was written. */
    default Recorded record(RecordOutcome outcome, CallerIdentity caller) {
        return new Recorded(recordOutcome(outcome, caller), true);
    }

    /** Open suggestions per area, for the owner's count line and the agents' sessions. */
    Map<String, Integer> openCountByArea(CallerIdentity caller);
}
