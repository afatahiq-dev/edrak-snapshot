package com.isc.edrak.pain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The pain intake (ADR-069; {@link PainIntake}).
 *
 * @param matchThreshold the lexical overlap ({@code TextSimilarity.jaccard} of the two statements' significant
 *                       tokens) at or above which a pain an agent brings is the pain already on the list, and is
 *                       recorded as testimony on it rather than proposed again
 *                       ({@code EDRAK_PAIN_MATCH_THRESHOLD}, default 0.5). Configuration, not governed, as the
 *                       opportunity match score is
 * @param corroborateFloor the least overlap (the same Jaccard) between the customer's words and an expert's pain for
 *                       {@code corroborates} to be accepted when the conversation model never judged the pain
 *                       relevant to the conversation ({@code EDRAK_PAIN_CORROBORATE_FLOOR}, default 0.05). A sanity
 *                       floor, not a match: the agent already names the pain, so this only refuses words that share
 *                       nothing at all with it — most likely the wrong pain named. A judged pain needs no shared word
 *                       (ADR-079 part 2): Arabic words share none with an English statement
 * @param contested      what a contested pain does to the core choice ({@link Contested})
 * @param contest        how a contest is answered and decided ({@link Contest})
 * @param contestFromHelixWeight whether Helix's PAIN_WEIGHT saying a confirmed pain is not real or not core opens a
 *                       contest by itself ({@code EDRAK_PAIN_CONTEST_FROM_HELIX_WEIGHT}, default false; audit A-1,
 *                       DECISIONS D3, ADR-103 part A). Off, Helix's view stays on the pain as advice and only a person
 *                       opens a contest (goal §5.2: "A Helix challenge must not automatically become a confirmed
 *                       contradiction or contested pain")
 */
@ConfigurationProperties(prefix = "edrak.pain")
public record PainProperties(Double matchThreshold, Double corroborateFloor, Contested contested, Contest contest,
                             Boolean contestFromHelixWeight) {

    /** As before ADR-103 part A: Helix's weighing opens no contest. */
    public PainProperties(Double matchThreshold, Double corroborateFloor, Contested contested, Contest contest) {
        this(matchThreshold, corroborateFloor, contested, contest, false);
    }

    /**
     * A contested pain (ADR-095 §6.3; {@link PainContests}).
     *
     * @param excludeFromCore whether a pain with an OPEN contest is kept from being chosen the core pain
     *                        ({@code EDRAK_PAIN_CONTESTED_EXCLUDE_FROM_CORE}, default false). Off until Architecture
     *                        approves ADR-095 ruling 3 (contested knowledge): until then contests are recorded and
     *                        shown, and change no choice
     */
    public record Contested(Boolean excludeFromCore) {

        public Contested {
            excludeFromCore = Boolean.TRUE.equals(excludeFromCore);
        }
    }

    /**
     * How a contest is closed (ADR-090 amendment 3; {@link PainContests}).
     *
     * @param peerRequired whether a contest needs two acts — the expert's response, then a second person's decision
     *                     ({@code EDRAK_PAIN_CONTEST_PEER_REQUIRED}, default true). False restores amendment 2's single
     *                     act ({@code …/resolve}), by any person with authority over the area who did not raise it
     */
    public record Contest(Boolean peerRequired) {

        public Contest {
            peerRequired = peerRequired == null || peerRequired;
        }
    }

    /** Whether a contest is closed in two acts, the expert's response and a second person's decision. */
    public boolean contestPeerRequired() {
        return contest.peerRequired();
    }

    /** Whether a contested pain is kept from being chosen the core pain. */
    public boolean excludeContestedFromCore() {
        return contested.excludeFromCore();
    }

    public static final double DEFAULT_MATCH_THRESHOLD = 0.5;
    public static final double DEFAULT_CORROBORATE_FLOOR = 0.05;

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public PainProperties {
        matchThreshold = matchThreshold == null || matchThreshold <= 0 || matchThreshold > 1
                ? DEFAULT_MATCH_THRESHOLD : matchThreshold;
        corroborateFloor = corroborateFloor == null || corroborateFloor < 0 || corroborateFloor > 1
                ? DEFAULT_CORROBORATE_FLOOR : corroborateFloor;
        contested = contested == null ? new Contested(false) : contested;
        contest = contest == null ? new Contest(true) : contest;
        contestFromHelixWeight = Boolean.TRUE.equals(contestFromHelixWeight);
    }

    /** Whether Helix's weighing alone opens a contest on a confirmed pain (default false, ADR-103 part A). */
    public boolean helixWeightOpensContest() {
        return contestFromHelixWeight;
    }
}
