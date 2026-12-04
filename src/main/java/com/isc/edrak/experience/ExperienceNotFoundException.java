package com.isc.edrak.experience;

/** No experience with that public id or business code. */
public class ExperienceNotFoundException extends RuntimeException {

    public ExperienceNotFoundException(String reference) {
        super("No experience %s.".formatted(reference));
    }

    public ExperienceNotFoundException(String reference, long version) {
        super("Experience %s has no version %d.".formatted(reference, version));
    }

    /**
     * A message already composed, rather than a reference to compose one from.
     * Takes a {@link CharSequence} so it cannot be confused with the
     * single-reference constructor above, which formats its argument.
     */
    private ExperienceNotFoundException(CharSequence message) {
        super(message.toString());
    }

    /**
     * The same refusal, carrying whatever would help the caller ask again.
     *
     * <p>Composed here rather than at the throw site so that the two sites in
     * {@link ExperienceRecallService} which mean opposite things go on saying
     * the same sentence. One is reached because no experience has that
     * identifier; the other because one does and the caller may not read it.
     * They must remain indistinguishable, which they are: the only additions
     * are the caller's own {@code includeProposed} — their input, not a
     * property of any object — and codes this caller is independently entitled
     * to read.
     *
     * @param reference       what the caller asked for, echoed back unchanged
     * @param suggestions     codes the caller may have meant and may read, possibly none
     * @param includeProposed whether the caller already asked for unconfirmed work
     */
    static ExperienceNotFoundException forRecall(
            String reference, ExperienceReferenceSuggester.Suggestions suggestions,
            boolean includeProposed) {
        var message = new StringBuilder("No experience %s.".formatted(reference));
        var codes = suggestions.codes();
        if (codes.size() == 1 && !suggestions.truncated()) {
            message.append(" Did you mean %s?".formatted(codes.get(0)));
        } else if (!codes.isEmpty()) {
            // Named together and never ranked: two codes one character apart
            // exist in this plane, and choosing between them would be believed.
            message.append(" Close identifiers: %s.".formatted(String.join(", ", codes)));
            if (suggestions.truncated()) {
                // Says that it is a sample, so the caller does not read three
                // of nine as the whole of it and stop looking.
                message.append((" %d identifiers are this close; search by intent with"
                        + " recall_experience rather than guessing.")
                        .formatted(suggestions.totalFound()));
            } else {
                message.append(" Ask for one of them by name.");
            }
        }
        if (!includeProposed) {
            // Says what is permitted rather than only what failed. Unconditional
            // on the record and conditional only on what the caller sent, so it
            // is the same sentence whether or not the identifier exists.
            message.append(" If you are continuing work that is not yet confirmed,"
                    + " ask again with includeProposed: true.");
        }
        return new ExperienceNotFoundException(message);
    }
}
