package com.isc.edrak.provenance;

import java.util.List;

/**
 * A claim was about to be made true on evidence that rests on nothing.
 *
 * <p>A conflict rather than a bad request: the submission is well formed and
 * the validator holds the authority. What is wrong is the state of the world —
 * the claim cites words that no statement of any sealed transcript contains, so
 * nobody has checked that the person it is attributed to ever said them.
 *
 * <p>This exists because the opposite happened. On 4 October 2026 an agent
 * carrying an answer for the enterprise cited a quote that resolved to nothing;
 * the seal recorded <em>"No statement of the sealed transcript contains this
 * quote"</em>; and a validator then confirmed it, because the confirm path
 * never looked and no human surface showed it. The claim is now enterprise
 * truth, returned by recall at full authority, above knowledge that was earned.
 *
 * <p>The remedy is not always to refuse. A quote may be unresolved because its
 * conversation has not been sealed yet, which is ordinary and the validator may
 * know it. So this is a gate and not a wall: signing anyway is permitted, and
 * is recorded as the deliberate act it is.
 */
public class UnresolvedEvidenceException extends RuntimeException {

    /** How many quotes rest on nothing. */
    private final int count;

    /**
     * What confirming would make true. An experience is not a claim about the
     * world, so telling its validator they are about to make one is simply
     * wrong — and a sentence that misdescribes the act is a worse refusal than
     * no sentence. The clause differs; everything else about the gate does not.
     */
    private static final String A_CLAIM =
            "confirming it now would make the claim the enterprise's answer on the carrier's "
                    + "word alone";
    /**
     * A decision is neither a claim about the world nor a definition of how
     * someone is treated: it is the record that a choice was taken <em>and the
     * reasons it was taken</em>. ADR-010 is explicit that the reasoning is the
     * half that matters — "a record naming only the choice keeps what was
     * decided and destroys the evidence of what was weighed" — so the
     * consequence names the reasoning, not just the outcome.
     */
    private static final String A_DECISION =
            "confirming it now would make this the enterprise's record of a choice it took "
                    + "and the reasons it took it, on the carrier's word alone";
    private static final String AN_EXPERIENCE =
            "confirming it now would make this ISC's current definition of how it treats this "
                    + "person, on the carrier's word alone";

    public UnresolvedEvidenceException(String objectRef, long version, List<String> quotes) {
        this(objectRef + " v" + version, quotes, A_CLAIM);
    }

    private UnresolvedEvidenceException(String subject, List<String> quotes, String consequence) {
        super(message(subject, quotes, consequence));
        this.count = quotes.size();
    }

    /** The same gate, said in the words of what an experience actually is. */
    public static UnresolvedEvidenceException forExperience(String objectRef, long version,
                                                            List<String> quotes) {
        return new UnresolvedEvidenceException(objectRef + " v" + version, quotes, AN_EXPERIENCE);
    }

    /**
     * The same gate for a decision, which has no version to name.
     *
     * <p>A decision record is deliberately unversioned — changing one's mind is
     * a new decision that supersedes the old one, not a second version of it.
     * So this refusal cannot say "v1": there is no version 1, and a refusal
     * that states something false about the object it refuses is worse than a
     * terse one.
     */
    public static UnresolvedEvidenceException forDecision(String objectRef, List<String> quotes) {
        return new UnresolvedEvidenceException(objectRef, quotes, A_DECISION);
    }

    public int getCount() {
        return count;
    }

    /**
     * The subject is already written — "EXP-00000012 v3", or "DEC-00000008" for
     * an object that has no version — so one sentence serves every object type
     * and there is only ever one place the wording can drift.
     */
    private static String message(String subject, List<String> quotes, String consequence) {
        var named = quotes.stream().limit(3)
                .map(quote -> "\"" + shorten(quote) + "\"")
                .toList();
        // The literal "acceptUnresolvedEvidence" has to survive any rewording of
        // this sentence: the console detects the gate by matching that word in
        // the refusal, and offers the second press on the strength of it. Lose
        // the word and the second press silently disappears from every surface
        // with every test still green, so a test pins it.
        return ("%s rests on %d quote(s) that no sealed statement contains: %s%s. "
                + "Nobody has checked that the person this is attributed to said them, so "
                + "%s. Seal the conversation it came from and the quotes "
                + "resolve against what was actually said — or, if you know the evidence "
                + "stands and the conversation is simply not sealed yet, confirm again with "
                + "acceptUnresolvedEvidence and your decision is recorded as that.")
                .formatted(subject, quotes.size(), String.join(", ", named),
                        quotes.size() > 3 ? " and " + (quotes.size() - 3) + " more" : "",
                        consequence);
    }

    private static String shorten(String quote) {
        var clean = quote == null ? "" : quote.strip();
        return clean.length() <= 60 ? clean : clean.substring(0, 57) + "…";
    }
}
