package com.isc.edrak.experience;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the caller probably meant, when an experience lookup found nothing.
 *
 * <p>Built from a measurement rather than a hunch. Of every
 * {@code edrak.get_experience} refusal on the wire since capture began on
 * 5 October 2026 — four of sixteen calls, all of them Labeeb's — not one was
 * followed by a retry the agent decided on itself. The single retry that
 * happened came twenty-three seconds later and only because the human asked
 * the same question again. Three of the four times, Labeeb answered the human
 * about the record within four seconds of failing to read it; once it stated
 * that the record named no approving authority, having just been told nothing
 * at all. An agent that neither retries nor asks cannot be helped by a
 * {@code suggestions} field it would have to request. So the help goes in the
 * refusal itself, which is the one thing it is guaranteed to read.
 *
 * <p><strong>A suggestion is a read, and it is gated like one.</strong> Naming
 * an experience tells the caller it exists, which is exactly the oracle the
 * identical refusals in {@link ExperienceRecallService#visible} were written to
 * close. So a candidate is offered only to a caller who could have read it had
 * they spelled it correctly: clearance must cover its classification, and an
 * experience with nothing confirmed is named only to a caller who may read
 * proposals. A near-miss hint that names an object the caller is not entitled
 * to see is the same defect in a friendlier voice.
 *
 * <p><strong>It never guesses between two.</strong> The live corpus contains
 * {@code advertising-space-marketplace} (confirmed) and
 * {@code advertising-spaces-marketplace} (proposed) — one character apart, with
 * the same Arabic name on both. Picking one of those would be worse than
 * silence, because it would be believed. When a tier yields more than one
 * candidate they are all named, and the caller decides.
 */
@Service
public class ExperienceReferenceSuggester {

    /**
     * How many identifiers a failed read may look at.
     *
     * <p>This matches in memory over a projection, which is right for a plane
     * holding nineteen experiences and wrong for one holding fifty thousand.
     * The cap is the point at which the honest answer becomes "say nothing"
     * rather than "scan everything": beyond it the suggester returns no
     * suggestion, the refusal stays exactly as it was before this class
     * existed, and the fix is a trigram index in Postgres, not a larger number
     * here.
     */
    static final int CANDIDATE_CEILING = 2_000;

    /** More than this and the caller is being handed a catalogue, not a hint. */
    static final int MOST_SUGGESTIONS = 3;

    private final ExperienceVersionRepository versionRepository;

    public ExperienceReferenceSuggester(ExperienceVersionRepository versionRepository) {
        this.versionRepository = versionRepository;
    }

    /**
     * What the caller may have meant, or {@link Suggestions#none()}.
     *
     * <p>Nothing is a perfectly good answer and the common one: a reference
     * that resembles nothing gets no hint, because a hint that fires on
     * anything teaches the caller to ignore hints.
     */
    public Suggestions suggestionsFor(String reference, CallerIdentity caller) {
        if (reference == null || reference.isBlank() || caller == null) {
            // No caller means no entitlement to reason about, so nothing can be
            // named. Internal lookups pass null and want the bare refusal.
            return Suggestions.none();
        }
        var normalised = normalise(reference);
        if (normalised.isEmpty()) {
            return Suggestions.none();
        }

        var candidates = versionRepository.referenceCandidates(
                PageRequest.of(0, CANDIDATE_CEILING + 1));
        if (candidates.size() > CANDIDATE_CEILING) {
            return Suggestions.none();
        }

        var offerable = offerable(candidates, caller);
        if (offerable.isEmpty()) {
            return Suggestions.none();
        }

        // Tiers, in the order a human would try them. The first that matches
        // anything wins outright: a code spelled differently is a better answer
        // than a code spelled similarly, and mixing the two would rank a typo
        // above the thing the caller actually named.
        for (var tier : List.of(
                matchesSameIdentifier(offerable, normalised),
                matchesByTokens(offerable, normalised),
                matchesByDistance(offerable, normalised),
                matchesByName(offerable, reference))) {
            if (!tier.isEmpty()) {
                // Capped, and the cap is declared. A hint that names three of
                // six without saying so reads as the whole answer, and the
                // caller stops looking at the five it did not name.
                return new Suggestions(
                        tier.stream().limit(MOST_SUGGESTIONS).toList(), tier.size());
            }
        }
        return Suggestions.none();
    }

    /**
     * The codes worth naming, and how many there were before the cap.
     *
     * @param codes      at most {@link #MOST_SUGGESTIONS} identifiers, in a stable order
     * @param totalFound how many matched the tier these came from
     */
    public record Suggestions(List<String> codes, int totalFound) {

        public static Suggestions none() {
            return new Suggestions(List.of(), 0);
        }

        public boolean isEmpty() {
            return codes.isEmpty();
        }

        /** Whether naming them all would have been a catalogue. */
        public boolean truncated() {
            return totalFound > codes.size();
        }
    }

    /**
     * The identifiers this caller could have read, had they spelled one right.
     *
     * <p>Folded to one entry per code, because an experience with fourteen
     * versions is still one thing to suggest. A code is offerable if any
     * version of it is readable: that is the same rule
     * {@link ExperienceRecallService#visible} applies when it answers, so a
     * suggestion can never name something a correct spelling would have been
     * refused.
     */
    private Map<String, Candidate> offerable(
            List<ExperienceVersionRepository.ReferenceCandidate> rows, CallerIdentity caller) {
        var byCode = new LinkedHashMap<String, Candidate>();
        for (var row : rows) {
            if (row.getCode() == null) {
                continue;
            }
            var readable = caller.mayRead(classificationOf(row));
            var confirmed = row.getState() == LifecycleState.CONFIRMED;
            // A proposal is visible only to someone who takes part in proposals
            // (ADR-033). Naming one to a read-only caller would tell them an
            // identifier is real while refusing to say what it says.
            var visible = readable && (confirmed || caller.mayReadProposals());
            var existing = byCode.get(row.getCode());
            if (existing == null) {
                byCode.put(row.getCode(), new Candidate(
                        visible, visible ? namesOf(row) : new LinkedHashSet<>()));
            } else if (visible) {
                existing.visible = true;
                existing.names.addAll(namesOf(row));
            }
        }
        byCode.values().removeIf(candidate -> !candidate.visible);
        return byCode;
    }

    /**
     * Same identifier, written differently — case, underscores, spaces, stray
     * punctuation. The commonest near-miss there is and the one with no
     * ambiguity in it at all.
     */
    private List<String> matchesSameIdentifier(Map<String, Candidate> offerable, String normalised) {
        return offerable.keySet().stream()
                .filter(code -> normalise(code).equals(normalised))
                .sorted()
                .toList();
    }

    /**
     * The caller named part of the thing.
     *
     * <p>This is the tier that earns its place. The one real near-miss in the
     * record was {@code personal-health-record} for
     * {@code personal-health-record-sharing} — an edit distance of <strong>
     * eight</strong>, which every sane distance threshold refuses, and an exact
     * token subset, which this finds with precisely one hit. An agent that
     * abbreviates drops words off the end; it does not misspell.
     */
    private List<String> matchesByTokens(Map<String, Candidate> offerable, String normalised) {
        var wanted = tokens(normalised);
        if (wanted.isEmpty()) {
            return List.of();
        }
        return offerable.keySet().stream()
                .filter(code -> tokens(normalise(code)).containsAll(wanted))
                .sorted(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    /**
     * The caller mistyped it.
     *
     * <p>The budget scales with length so that a slip in a long code is
     * forgiven and a short code is not turned into a different short code:
     * {@code consultation-booking} and {@code wholesale-buying} must never
     * suggest each other. Closest distance only — if two codes tie, both are
     * named rather than one chosen.
     */
    private List<String> matchesByDistance(Map<String, Candidate> offerable, String normalised) {
        var budget = Math.max(1, Math.min(3, normalised.length() / 8));
        var best = budget + 1;
        var found = new ArrayList<String>();
        for (var code : offerable.keySet()) {
            var distance = distanceAtMost(normalised, normalise(code), budget);
            if (distance < 0 || distance > best) {
                continue;
            }
            if (distance < best) {
                best = distance;
                found.clear();
            }
            found.add(code);
        }
        found.sort(Comparator.naturalOrder());
        return found;
    }

    /**
     * The caller searched by the name a person would say.
     *
     * <p>Lookup takes a code or a public id and never a name, which is why
     * «مساحات الإعلان» was refused on 5 October. A name is not an identifier
     * and cannot become one here — two experiences in the live corpus carry the
     * same Arabic name — but it can be turned into the identifiers that answer
     * to it, which is what the caller needed. Matching is on the raw reference
     * rather than the identifier normalisation, because that strips the spaces
     * a name is made of.
     */
    private List<String> matchesByName(Map<String, Candidate> offerable, String reference) {
        var wanted = collapse(reference);
        if (wanted.length() < 3) {
            return List.of();
        }
        var found = new ArrayList<String>();
        offerable.forEach((code, candidate) -> {
            for (var name : candidate.names) {
                var folded = collapse(name);
                if (folded.equals(wanted) || folded.contains(wanted) || wanted.contains(folded)) {
                    found.add(code);
                    return;
                }
            }
        });
        found.sort(Comparator.naturalOrder());
        return found;
    }

    private Set<String> namesOf(ExperienceVersionRepository.ReferenceCandidate row) {
        var names = new LinkedHashSet<String>();
        if (row.getName() != null && !row.getName().isBlank()) {
            names.add(row.getName());
        }
        return names;
    }

    /**
     * An unreadable classification is the safe reading of a missing one: a row
     * with no classification is not evidence that anyone may see it.
     */
    private Classification classificationOf(ExperienceVersionRepository.ReferenceCandidate row) {
        return row.getClassification() == null ? Classification.RESTRICTED : row.getClassification();
    }

    /** One identifier form, to the extent two spellings of it are the same thing. */
    private String normalise(String value) {
        var lowered = value.trim().toLowerCase(Locale.ROOT);
        var builder = new StringBuilder(lowered.length());
        for (var character : lowered.toCharArray()) {
            if (Character.isLetterOrDigit(character)) {
                builder.append(character);
            } else if (!builder.isEmpty() && builder.charAt(builder.length() - 1) != '-') {
                builder.append('-');
            }
        }
        while (!builder.isEmpty() && builder.charAt(builder.length() - 1) == '-') {
            builder.setLength(builder.length() - 1);
        }
        return builder.toString();
    }

    /** Whitespace and case removed, nothing else — for names, which are prose. */
    private String collapse(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private Set<String> tokens(String normalised) {
        var tokens = new LinkedHashSet<String>();
        for (var token : normalised.split("-")) {
            if (!token.isBlank()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /**
     * Levenshtein distance, or -1 once it is certainly past the budget.
     *
     * <p>Bounded because the answer "further away than I care about" is reached
     * long before the full matrix is filled, and this runs on a failed read
     * against every identifier in the plane.
     */
    private int distanceAtMost(String left, String right, int budget) {
        if (Math.abs(left.length() - right.length()) > budget) {
            return -1;
        }
        var previous = new int[right.length() + 1];
        var current = new int[right.length() + 1];
        for (var column = 0; column <= right.length(); column++) {
            previous[column] = column;
        }
        for (var row = 1; row <= left.length(); row++) {
            current[0] = row;
            var rowBest = current[0];
            for (var column = 1; column <= right.length(); column++) {
                var substitution = previous[column - 1]
                        + (left.charAt(row - 1) == right.charAt(column - 1) ? 0 : 1);
                current[column] = Math.min(Math.min(current[column - 1] + 1, previous[column] + 1),
                        substitution);
                rowBest = Math.min(rowBest, current[column]);
            }
            if (rowBest > budget) {
                return -1;
            }
            var swap = previous;
            previous = current;
            current = swap;
        }
        var distance = previous[right.length()];
        return distance > budget ? -1 : distance;
    }

    /** One suggestible experience, folded across its versions. */
    private static final class Candidate {
        private boolean visible;
        private final Set<String> names;

        private Candidate(boolean visible, Set<String> names) {
            this.visible = visible;
            this.names = names;
        }
    }
}
