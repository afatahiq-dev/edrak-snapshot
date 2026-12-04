package com.isc.edrak.session.settled;

import java.util.List;

/**
 * What a conversation has already settled, as the agent receives it on {@code edrak.relationship_resume} (always)
 * and on {@code edrak.relationship_sync} (when it changed): check it before asking, never ask a settled point again,
 * and ask about a contradiction once, quoting both answers. As the console shows it too.
 *
 * <p>Every answer is the person's own words, verbatim; every question is the agent's. Only what the reader's
 * clearance may read is here: a point the person said was confidential reaches a reader cleared for it, and is
 * otherwise counted in {@code withheld}.
 *
 * @param subject          what the conversation is about now (ADR-079): the current topic's subject
 *                         ({@link com.isc.edrak.session.topic.Topic#subject()}). Until the person moves the
 *                         conversation, its stated purpose or business objective; after, what they moved it to.
 *                         Everything below is this topic's alone: what was settled under an earlier topic stays
 *                         recorded and is not here, unless the person went back to that topic
 * @param experienceRefs   the experiences the conversation touched (recalled, cited, proposed), those the reader may
 *                         read
 * @param points           the questions the person answered on the current topic, oldest first: all of them up to
 *                         {@code edrak.settled.points} (80); beyond that the first {@code edrak.settled.foundation}
 *                         (10), which frame the conversation, and the most recent rest
 * @param undecided        the questions the person left open on the current topic ("I don't know", "later"): record
 *                         them as undecided; never propose a policy for the person
 * @param contradictions   two answers to the same question on the current topic that differ, both with their turn refs,
 *                         that the person has not yet settled: one they answered is kept resolved in the digest and
 *                         is not here
 * @param lastOpenQuestion the agent's last question on the current topic still waiting for the person's answer, or null;
 *                         every question in {@code points} is answered, whatever its answer field holds
 * @param digestVersion    the version of this digest; it changes whenever the digest does
 * @param pointsTotal      how many points the conversation has settled on the current topic in all
 * @param withheld         how many points, undecided points or contradictions the reader's clearance may not read
 * @param topicVersion     the current topic's version: 1 while the conversation is on its opening topic, then one
 *                         more at each shift
 * @param subjectSince     the turn sequence where the current topic began; 0 for the opening topic
 */
public record Settled(String subject, List<String> experienceRefs, List<Point> points, List<Point> undecided,
                      List<Contradiction> contradictions, OpenQuestion lastOpenQuestion, String digestVersion,
                      int pointsTotal, int withheld, int topicVersion, long subjectSince) {

    /** Where a point stands: the person answered it, left it undecided, or answered it twice in ways that clash. */
    public enum Status { ANSWERED, UNDECIDED, CONTRADICTED }

    /**
     * One question the conversation settled, as the agent receives it. Self-describing (Labeeb's report of 16 November
     * 2026, SES-00001294): an agent sees only a window of recent messages, so the record says where each point stands
     * and what the person answered, and never leaves the agent to guess from a missing value.
     *
     * @param question      the agent's question, its own words
     * @param answer        the person's answer, verbatim: their latest when the point was asked again. Under ARP-001
     *                      v1.2 it is cut at {@link #ANSWER_CHARS} and ends in "…" when cut; it is never paraphrased
     * @param turnRefs      the question's turn ref, then the answer's, then every later ask and answer that repeated it
     * @param askedAgain    how many times the agent asked it again after the person had answered, in any words: more
     *                      than 0 means the person was asked the same thing again; do not ask it once more
     * @param status        {@link Status#ANSWERED} in {@code points}, {@link Status#UNDECIDED} in {@code undecided},
     *                      {@link Status#CONTRADICTED} in a contradiction
     * @param answerTurnRef the turn ref of the person's latest answer to it, or null when there is none to name
     */
    public record Point(String question, String answer, List<String> turnRefs, int askedAgain, Status status,
                        String answerTurnRef) {

        public Point {
            turnRefs = turnRefs == null ? List.of() : List.copyOf(turnRefs);
            status = status == null ? Status.ANSWERED : status;
            answerTurnRef = answerTurnRef != null ? answerTurnRef
                    : turnRefs.size() >= 2 ? turnRefs.getLast() : null;
        }

        public Point(String question, String answer, List<String> turnRefs, int askedAgain) {
            this(question, answer, turnRefs, askedAgain, Status.ANSWERED, null);
        }

        Point as(Status standing) {
            return new Point(question, answer, turnRefs, askedAgain, standing, answerTurnRef);
        }

        Point clipped() {
            return new Point(clip(question, QUESTION_CHARS), clip(answer, ANSWER_CHARS), turnRefs, askedAgain, status,
                    answerTurnRef);
        }
    }

    /** The same question answered twice, differently. {@code turnRefs}: every turn of both. */
    public record Contradiction(String question, Point earlier, Point later, List<String> turnRefs) {
    }

    /** The agent's last question still waiting for the person's answer: {@code status} is always OPEN. */
    public record OpenQuestion(String question, String turnRef, String status) {

        public OpenQuestion {
            status = "OPEN";
        }

        public OpenQuestion(String question, String turnRef) {
            this(question, turnRef, "OPEN");
        }
    }

    /** Whether two questions are the same one, by the digest's own test: the same words, or most of their telling words. */
    public static boolean sameQuestion(String a, String b) {
        return DigestCues.sameQuestion(a, b);
    }

    /** The most characters of a question handed over under ARP-001 v1.2. */
    public static final int QUESTION_CHARS = 200;
    /** The most characters of an answer handed over under ARP-001 v1.2: the person's own words, cut, never reworded. */
    public static final int ANSWER_CHARS = 280;

    /**
     * As ARP-001 v1.2 hands it to the agent: every point with its status and the person's answer, each cut short.
     *
     * <p>Until 16 November 2026 v1.2 dropped the answers here (ADR-094: "the agent heard them") and a sync never
     * carried this at all. Labeeb's assistant sees only a window of recent messages: it read {@code answer: null} as
     * still open, kept the snapshot of its last resume, and asked the person again (SES-00001294, 15 November: eleven
     * answered questions asked again, the person complaining they had already answered). An agent's memory is
     * EdrakQi's to keep; the record carries the answers.
     */
    public Settled compact() {
        return new Settled(subject, experienceRefs, clipped(points), clipped(undecided),
                contradictions == null ? null : contradictions.stream().map(c -> new Contradiction(
                        clip(c.question(), QUESTION_CHARS), c.earlier().clipped(), c.later().clipped(), c.turnRefs()))
                        .toList(),
                lastOpenQuestion, digestVersion, pointsTotal, withheld, topicVersion, subjectSince);
    }

    /** What a session's protocol version is handed: v1.2 compact, v1.1 whole. */
    public static Settled forProtocol(Settled settled, String protocolVersion) {
        return settled == null || !com.isc.edrak.session.EdrakSelfDefinition.compact(protocolVersion) ? settled
                : settled.compact();
    }

    private static List<Point> clipped(List<Point> points) {
        return points == null ? null : points.stream().map(Point::clipped).toList();
    }

    static String clip(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        var end = max;
        if (Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end) + "…";
    }
}
