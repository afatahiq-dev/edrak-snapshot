package com.isc.edrak.pain;

import java.util.List;

/**
 * Who could be the second person deciding a contest (ADR-090 amendment 3): the people EdrakQi knows who hold confirming
 * authority over an area now. Read to say, before anyone tries, that a contest waits because nobody can decide it
 * (ADR-095 §3, "No qualified authority: the item waits, shown as authority missing"). Never read to allow or refuse:
 * the decision itself checks the person deciding, whoever they are.
 */
public interface ContestPeers {

    /** A person, by their sign-in subject, and the function their authority is held under. */
    record Candidate(String subject, String function) {
    }

    /** The people known to hold live CONFIRM authority over {@code area}, by subject. */
    List<Candidate> holding(String area);
}
