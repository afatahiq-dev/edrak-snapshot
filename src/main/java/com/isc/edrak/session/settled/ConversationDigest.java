package com.isc.edrak.session.settled;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/**
 * What one conversation has settled so far, as EdrakQi keeps it (V113): the agent's questions with the person's
 * answers in the person's own words, what the person left undecided, the answers that contradict an earlier one (both
 * kept, never one overwriting the other) and the question still waiting for an answer. Built incrementally: every
 * build reads the turns after {@code lastSequence} only.
 *
 * <p>Every answer is the person's turn text exactly as synced; a question is the agent's own sentence. Nothing here
 * is a paraphrase, and nothing is anyone's decision but the person's.
 *
 * @param points          the questions the person answered, in the order they were answered; a contradicted answer
 *                        stands here as the person's latest, and both answers stand in {@code contradictions}
 * @param undecided       the questions the person left open: "I don't know", "later", «مادري»
 * @param contradictions  a later answer that differs from an earlier one to the same question; open, or resolved by
 *                        the person's later answer and kept as resolved
 * @param lastOpenQuestion the agent's last question the person has not answered yet, or null
 * @param lastSequence    the last turn sequence read
 */
public record ConversationDigest(List<Point> points, List<Point> undecided, List<Contradiction> contradictions,
                                 OpenQuestion lastOpenQuestion, int lastSequence) {

    /** The most points kept; the oldest go first. Undecided points and contradictions are kept whatever their number. */
    static final int KEPT = 300;

    public ConversationDigest {
        points = points == null ? List.of() : List.copyOf(points);
        undecided = undecided == null ? List.of() : List.copyOf(undecided);
        contradictions = contradictions == null ? List.of() : List.copyOf(contradictions);
    }

    public static ConversationDigest empty() {
        return new ConversationDigest(List.of(), List.of(), List.of(), null, 0);
    }

    /**
     * One question and the person's answer.
     *
     * @param question         the agent's question, its own words
     * @param answer           the person's answer, verbatim; consecutive turns of one answer joined by a line break
     * @param turnRefs         the question's turn, then the answer's, then every later ask and answer that repeated it
     * @param topic            what it is about, in a few English words, when the model judged it; else null
     * @param classification   INTERNAL, or CONFIDENTIAL when the person said it was confidential or off the record
     * @param askedSequence    the question's turn sequence
     * @param answeredSequence the sequence of the answer's last turn
     * @param askedAgain       how many times the agent asked it again after it was answered
     */
    public record Point(String question, String answer, List<String> turnRefs, String topic, String classification,
                        int askedSequence, int answeredSequence, int askedAgain) {

        public Point {
            turnRefs = turnRefs == null ? List.of() : List.copyOf(turnRefs);
        }

        /** The same point, asked and answered again in the same words. */
        Point repeated(List<String> moreRefs, int answeredAt) {
            return repeated(moreRefs, answeredAt, null);
        }

        /**
         * The same point, asked again and answered again: its turn refs keep every ask and answer, and the person's
         * latest answer stands as its answer (Labeeb, 16 November 2026: a point the person answered again carries
         * their latest words, the history in its turn refs). A blank later answer leaves the answer as it was.
         */
        Point repeated(List<String> moreRefs, int answeredAt, String laterAnswer) {
            var refs = new ArrayList<>(turnRefs);
            moreRefs.stream().filter(r -> !refs.contains(r)).forEach(refs::add);
            var latest = laterAnswer == null || laterAnswer.isBlank() || answeredAt < answeredSequence ? answer
                    : laterAnswer;
            return new Point(question, latest, refs, topic, classification, askedSequence,
                    Math.max(answeredSequence, answeredAt), askedAgain + 1);
        }
    }

    /**
     * Two answers to the same question that differ. Flagged for the agent to ask about once, quoting both, until the
     * person settles it; then it stays on the record, resolved, and is never offered again.
     *
     * @param resolved how the person settled it, or null while it stands open. A digest stored before resolutions
     *                 were kept (24 October 2026) reads every contradiction as open; an open one is stored as it was
     *                 before, so the digest's version does not move for want of a resolution
     */
    public record Contradiction(String question, Point earlier, Point later,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Resolution resolved) {

        public Contradiction(String question, Point earlier, Point later) {
            this(question, earlier, later, null);
        }

        public boolean open() {
            return resolved == null;
        }

        Contradiction resolvedBy(Resolution resolution) {
            return new Contradiction(question, earlier, later, resolution);
        }
    }

    /**
     * How the person settled a contradiction. SES-00001000 and SES-00001001 (21–22 October 2026): Nawaar asked about
     * a contradiction, the person answered, and the same contradiction came back on every sync, because nothing read
     * the answer.
     *
     * @param how      which answer holds: {@link How}
     * @param answer   the person's answer that settled it, verbatim
     * @param turnRefs the agent's question that asked (when it was one) and the person's answer
     * @param sequence the sequence of the answer's last turn
     */
    public record Resolution(How how, String answer, List<String> turnRefs, int sequence) {

        public Resolution {
            turnRefs = turnRefs == null ? List.of() : List.copyOf(turnRefs);
        }
    }

    /**
     * Which answer holds, in the person's words: the earlier one again, the later one again, both («الثنين صح», "both
     * are true", "they don't contradict"), or a new answer that replaces both.
     */
    public enum How { CHOSE_EARLIER, CHOSE_LATER, RECONCILED, NEW_ANSWER }

    /** The agent's question still waiting for the person's answer. */
    public record OpenQuestion(String question, String turnRef, int sequence) {
    }

    /** The point or undecided point the last read turn answered, if the read ended on a person's answer. */
    Point tail() {
        for (var list : List.of(points, undecided)) {
            for (var p : list) {
                if (p.answeredSequence() == lastSequence && lastSequence > 0) {
                    return p;
                }
            }
        }
        return null;
    }
}
