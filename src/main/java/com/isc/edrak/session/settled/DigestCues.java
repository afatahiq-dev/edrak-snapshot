package com.isc.edrak.session.settled;

import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.Phrases;
import com.isc.edrak.session.settled.ConversationDigest.Contradiction;
import com.isc.edrak.session.settled.ConversationDigest.How;
import com.isc.edrak.session.settled.ConversationDigest.OpenQuestion;
import com.isc.edrak.session.settled.ConversationDigest.Point;
import com.isc.edrak.session.settled.ConversationDigest.Resolution;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The deterministic reading of a conversation's digest, in English and Iraqi Arabic: what EdrakQi does when its model
 * may not, and the frame the model's judgement is placed in when it may.
 *
 * <p><strong>Pairing.</strong> Each AGENT turn that asks something opens a question; the person's next statement turn
 * answers it, and the person's turns that follow at once, before the agent speaks again, belong to the same answer (at
 * most three). A short answer — «نعم», «اي», «لا», "yes" — is attached to the question it answers like any other. An
 * agent turn that asks nothing closes the question: the agent moved on. A person's turn with no question before it is
 * a statement, not an answer, and is not a point.
 *
 * <p><strong>Judging.</strong> An answer is undecided when it says so («مادري», "I don't know", "later") in a few
 * words and no number. A question asked again is the same question when their words mostly agree. The same answer again is a
 * repeat (the point gains the turn refs and an "asked again"); a different answer contradicts the earlier one only
 * when the difference is plain — yes against no, or different numbers — and is otherwise a point of its own. The
 * model judges what the phrases cannot.
 *
 * <p><strong>Settling.</strong> A contradiction stands until the person answers it: asked after it, the same question
 * again or a question naming both answers, their answer settles it — the earlier answer again, the later, both
 * («الثنين صح», "both are true"), or a new one ({@link ConversationDigest.How}). It stays on the record, resolved, and
 * the answer stands as the question's point, never as a contradiction of its own. An "I don't know" settles nothing.
 *
 * <p>Every rule here is one a person can check by reading the turns.
 */
final class DigestCues {

    /** The person leaves the question open. Matched as whole words, in a short answer. */
    static final List<String> UNDECIDED = List.of(
            "ما ادري", "مادري", "ما دري", "ماادري", "ما اعرف", "ماعرف", "ما اعرفه", "لا اعرف", "لا ادري",
            "مو متاكد", "مو متاكدين", "مش متاكد", "غير متاكد", "ما متاكد", "بعدين", "بعدين نشوف", "لاحقا",
            "ما محدد", "مو محدد", "ما مقرر", "مو مقرر", "ما قررنا", "بعد ما قررنا", "الله اعلم", "ما اعرف والله",
            "i don't know", "i dont know", "don't know", "dont know", "i do not know", "not sure", "i'm not sure",
            "no idea", "later", "we'll see", "well see", "not decided", "undecided", "haven't decided",
            "have not decided", "to be decided", "not yet decided", "can't say", "cannot say");
    /** An answer that says it is undecided in more words than this is an answer that also says something. */
    static final int UNDECIDED_WORDS = 6;

    private static final Set<String> YES = Set.of("نعم", "اي", "ايه", "ايوه", "ايوا", "اكيد", "صح", "بلي", "طبعا",
            "yes", "yeah", "yep", "yup", "sure", "correct", "right", "exactly", "indeed", "certainly");
    private static final Set<String> NO = Set.of("لا", "كلا", "ماكو", "مو", "ما", "no", "nope", "not", "never",
            "none", "nothing");
    private static final Set<String> QUESTION_WORDS = Set.of("شنو", "شلون", "ليش", "وين", "متي", "كم", "هل", "منو",
            "اشكد", "شكد", "ياهو", "what", "how", "why", "where", "when", "who", "which", "do", "does", "did",
            "is", "are", "can", "could", "would", "will", "have", "has", "should");
    /** Words too common to say two questions are the same one. */
    private static final Set<String> COMMON = Set.of("هل", "شنو", "عندكم", "عندك", "انت", "انتم", "في", "من", "على",
            "الي", "او", "و", "يا", "the", "a", "an", "is", "are", "do", "does", "you", "your", "what", "how", "to",
            "of", "in", "and", "or", "for", "it", "there");
    private static final Pattern QUESTION = Pattern.compile("[^.!?؟\\n]*[?؟]");
    private static final Pattern NUMBER = Pattern.compile("\\p{Nd}+");

    static final int MAX_ANSWER_TURNS = 3;
    static final int MAX_QUESTION_CHARS = 400;
    static final int MAX_ANSWER_CHARS = 1200;

    private DigestCues() {
    }

    // ── pairing ───────────────────────────────────────────────────────────

    /** One turn as the digest reads it. {@code statement}: a person's turn in their own words. */
    record Heard(int sequence, String turnRef, boolean agent, boolean statement, String text) {
    }

    /**
     * A question with the person's answer, not yet judged.
     *
     * @param continues the answer goes on from the digest's tail (the last read turn was the person answering it)
     * @param asked     the agent's whole turn that asked, when this read saw it: a question about a contradiction
     *                  quotes both answers before it asks "which holds?"; null when the question was asked before
     */
    record Candidate(String question, List<String> turnRefs, int askedSequence, String answer, int answeredSequence,
                     Classification classification, boolean continues, Point tail, String asked) {
    }

    /** What the new turns hold: the answered questions, and the question left open after them. */
    record Pairing(List<Candidate> candidates, OpenQuestion open) {
    }

    static Pairing pair(ConversationDigest before, List<Heard> turns) {
        return pair(before, turns, TopicSpans.whole());
    }

    /**
     * The pairing within the conversation's topics (ADR-079): a question asked under one topic is never answered by
     * a turn under another. In SES-00000995 the turn that moved the conversation, and the first words after it,
     * answered no question of the old topic; a question still open when the topic moves stays unanswered. Within a
     * topic the person's words answer the agent's latest question, never an earlier one.
     */
    static Pairing pair(ConversationDigest before, List<Heard> turns, TopicSpans topics) {
        var candidates = new ArrayList<Candidate>();
        var pending = before.lastOpenQuestion();
        String pendingText = null;
        var tail = before.tail();
        Gathering current = tail == null ? null : Gathering.from(tail);
        for (var turn : turns) {
            if (turn.agent()) {
                if (current != null && current.extended) {
                    candidates.add(current.candidate());
                }
                current = null;
                var asked = questionIn(turn.text());
                pending = asked == null ? null : new OpenQuestion(asked, turn.turnRef(), turn.sequence());
                pendingText = asked == null ? null : clip(turn.text().strip(), MAX_ANSWER_CHARS);
            } else if (turn.statement() && turn.text() != null && !turn.text().isBlank()) {
                if (current != null && !topics.together(current.askedSequence, turn.sequence())) {
                    // The topic moved while the person was answering: the answer ends where the old topic did.
                    if (current.extended) {
                        candidates.add(current.candidate());
                    }
                    current = null;
                }
                if (pending != null && !topics.together(pending.sequence(), turn.sequence())) {
                    pending = null;
                }
                if (current != null) {
                    if (current.turns < MAX_ANSWER_TURNS) {
                        current.add(turn);
                    }
                } else if (pending != null) {
                    current = new Gathering(pending, pendingText, turn);
                    pending = null;
                    pendingText = null;
                }
            }
        }
        if (current != null && current.extended) {
            candidates.add(current.candidate());
        }
        return new Pairing(candidates, pending);
    }

    /** An answer being gathered, turn by turn. */
    private static final class Gathering {
        final String question;
        final List<String> refs = new ArrayList<>();
        final int askedSequence;
        final Point tail;
        final String asked;
        final StringBuilder answer = new StringBuilder();
        int answeredSequence;
        int turns;
        boolean extended;
        boolean confidential;

        Gathering(OpenQuestion asked, String askedText, Heard first) {
            this.question = asked.question();
            this.askedSequence = asked.sequence();
            this.tail = null;
            this.asked = askedText;
            refs.add(asked.turnRef());
            add(first);
        }

        private Gathering(Point tail) {
            this.question = tail.question();
            this.askedSequence = tail.askedSequence();
            this.tail = tail;
            this.asked = null;
            refs.addAll(tail.turnRefs());
            answer.append(tail.answer());
            answeredSequence = tail.answeredSequence();
            turns = Math.max(1, tail.answer().split("\n").length);
            confidential = Classification.CONFIDENTIAL.name().equals(tail.classification());
        }

        static Gathering from(Point tail) {
            return new Gathering(tail);
        }

        void add(Heard turn) {
            if (!answer.isEmpty()) {
                answer.append('\n');
            }
            answer.append(turn.text().strip());
            refs.add(turn.turnRef());
            answeredSequence = turn.sequence();
            turns++;
            extended = true;
            confidential |= Phrases.firstIn(turn.text(), Phrases.CONFIDENTIAL_MARKERS) != null;
        }

        Candidate candidate() {
            return new Candidate(question, refs, askedSequence, clip(answer.toString(), MAX_ANSWER_CHARS),
                    answeredSequence, confidential ? Classification.CONFIDENTIAL : Classification.INTERNAL,
                    tail != null, tail, asked);
        }
    }

    /** The question an agent's turn asks — its last sentence ending in a question mark — or null when it asks none. */
    static String questionIn(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String last = null;
        var m = QUESTION.matcher(text);
        while (m.find()) {
            var q = m.group().strip();
            if (Phrases.words(q) > 0) {
                last = q;
            }
        }
        if (last != null) {
            return clip(last, MAX_QUESTION_CHARS);
        }
        var words = Phrases.normalise(text).split(" ");
        return words.length > 0 && QUESTION_WORDS.contains(words[0]) ? clip(text.strip(), MAX_QUESTION_CHARS) : null;
    }

    // ── judging ───────────────────────────────────────────────────────────

    enum Status { SETTLED, UNDECIDED, NOT_AN_ANSWER }

    /**
     * How one candidate stands. {@code repeats} and {@code contradicts} name a point by its key ({@code P<n>} for a
     * point the digest held, {@code C<n>} for one the same read added).
     */
    record Judgement(Status status, String topic, String repeats, String contradicts) {
    }

    /** The cues' judgement of the candidate against the points as they stand. */
    static Judgement judge(Candidate c, Map<String, Point> points) {
        if (undecided(c.answer())) {
            return new Judgement(Status.UNDECIDED, null, null, null);
        }
        var keys = new ArrayList<>(points.keySet());
        for (var i = keys.size() - 1; i >= 0; i--) {
            var earlier = points.get(keys.get(i));
            if (!sameQuestion(earlier.question(), c.question())) {
                continue;
            }
            if (sameAnswer(earlier.answer(), c.answer())) {
                return new Judgement(Status.SETTLED, null, keys.get(i), null);
            }
            if (conflicting(earlier.answer(), c.answer())) {
                return new Judgement(Status.SETTLED, null, null, keys.get(i));
            }
            break;
        }
        return new Judgement(Status.SETTLED, null, null, null);
    }

    static boolean undecided(String answer) {
        return Phrases.firstIn(answer, UNDECIDED) != null && Phrases.words(answer) <= UNDECIDED_WORDS
                && numbers(answer).isEmpty();
    }

    /** Whether two questions are the same one: the same words, or most of their telling words shared. */
    static boolean sameQuestion(String a, String b) {
        var na = Phrases.normalise(a);
        var nb = Phrases.normalise(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return false;
        }
        if (na.equals(nb)) {
            return true;
        }
        var ta = telling(na);
        var tb = telling(nb);
        var shared = new HashSet<>(ta);
        shared.retainAll(tb);
        var union = new HashSet<>(ta);
        union.addAll(tb);
        return shared.size() >= 2 && !union.isEmpty() && shared.size() * 10 >= union.size() * 6;
    }

    private static Set<String> telling(String normalised) {
        var out = new HashSet<String>();
        for (var w : normalised.split(" ")) {
            if (w.length() > 1 && !COMMON.contains(w)) {
                out.add(w);
            }
        }
        return out;
    }

    static boolean sameAnswer(String a, String b) {
        var na = Phrases.normalise(a);
        var nb = Phrases.normalise(b);
        if (na.equals(nb)) {
            return true;
        }
        var pa = polarity(a);
        return pa != null && pa.equals(polarity(b)) && numbers(a).equals(numbers(b)) && Phrases.words(a) <= 3
                && Phrases.words(b) <= 3;
    }

    /** A plain difference: yes against no, or numbers that share none. */
    static boolean conflicting(String a, String b) {
        var pa = polarity(a);
        var pb = polarity(b);
        if (pa != null && pb != null && !pa.equals(pb)) {
            return true;
        }
        var xa = numbers(a);
        var xb = numbers(b);
        if (xa.isEmpty() || xb.isEmpty()) {
            return false;
        }
        var shared = new HashSet<>(xa);
        shared.retainAll(xb);
        return shared.isEmpty();
    }

    /** YES or NO when the answer opens with one, else null. */
    static String polarity(String answer) {
        var words = Phrases.normalise(answer).split(" ");
        if (words.length == 0 || words[0].isEmpty()) {
            return null;
        }
        return YES.contains(words[0]) ? "YES" : NO.contains(words[0]) ? "NO" : null;
    }

    /** The numbers the answer names, in ASCII digits whatever script they were written in. */
    static Set<String> numbers(String answer) {
        var out = new HashSet<String>();
        var m = NUMBER.matcher(answer == null ? "" : answer);
        while (m.find()) {
            var ascii = new StringBuilder();
            m.group().codePoints().forEach(cp -> ascii.append(Character.digit(cp, 10)));
            out.add(ascii.toString().replaceFirst("^0+(?=.)", ""));
        }
        return out;
    }

    // ── settling a contradiction ──────────────────────────────────────────

    /**
     * The person says both answers hold: they do not contradict each other. Matched as whole words, in the answer to
     * a contradiction only.
     */
    static final List<String> RECONCILING = List.of(
            "الثنين صح", "الاثنين صح", "الثنين صحيح", "الاثنين صحيح", "الاثنين صحيحين", "الثنين صحيحين",
            "كلاهما صحيح", "كلاهما صح", "كلهم صح", "كلشي صح", "الجوابين صح", "مو ضد بعض", "مو عكس بعض",
            "ما يتعارضن", "ما يتعارضون", "ما متعارضين", "مو متعارضين", "ما متناقضين", "مو متناقضين", "مو تناقض",
            "ما بيهم تناقض", "ماكو تناقض", "لا تناقض", "الثنين", "الاثنين", "كلاهما",
            "both", "both are true", "both are right", "both are correct", "both true", "both hold", "both of them",
            "they don't contradict", "they dont contradict", "they do not contradict", "no contradiction",
            "not a contradiction", "it's not a contradiction", "each is right", "it's both", "its both");

    /**
     * The open contradiction the candidate answers, the newest, or -1: asked after both answers stood, under the same
     * topic, and either the same question again or a question about the contradiction itself — one that names both
     * answers (their words, or their numbers), as «قلت ٣ ساعات وبعدين ٥، أيهما الصحيح؟» does. Until 24 October 2026
     * nothing read the person's answer to it, and in SES-00001000 the same contradictions came back on every sync.
     */
    static int settles(List<Contradiction> contradictions, Candidate c, TopicSpans topics) {
        for (var k = contradictions.size() - 1; k >= 0; k--) {
            var x = contradictions.get(k);
            if (!x.open() || x.earlier() == null || x.later() == null
                    || c.askedSequence() <= x.later().answeredSequence()
                    || !topics.together(x.later().askedSequence(), c.askedSequence())) {
                continue;
            }
            if (sameQuestion(x.question(), c.question())
                    || asksAbout(c.asked() == null ? c.question() : c.asked(), x)) {
                return k;
            }
        }
        return -1;
    }

    /** Whether the agent's words name both answers of the contradiction: their words, or numbers of each. */
    static boolean asksAbout(String asked, Contradiction x) {
        if (asked == null || asked.isBlank()) {
            return false;
        }
        var hay = " " + Phrases.normalise(asked) + " ";
        var earlier = Phrases.normalise(x.earlier().answer());
        var later = Phrases.normalise(x.later().answer());
        // Whole words: a short "yes" or «لا» is named only as a word of its own ("you said yes, later no").
        if (earlier.length() >= 2 && later.length() >= 2 && hay.contains(" " + clipWords(earlier) + " ")
                && hay.contains(" " + clipWords(later) + " ")) {
            return true;
        }
        var said = numbers(asked);
        var e = numbers(x.earlier().answer());
        var l = numbers(x.later().answer());
        return !e.isEmpty() && !l.isEmpty() && said.stream().anyMatch(e::contains) && said.stream().anyMatch(l::contains);
    }

    /** The first six words: an agent quotes a long answer by its opening. */
    private static String clipWords(String normalised) {
        var words = normalised.split(" ");
        return words.length <= 6 ? normalised : String.join(" ", List.of(words).subList(0, 6));
    }

    /**
     * Which answer the person's answer to a contradiction keeps: both («الثنين صح», "both are true"), the earlier or
     * the later — the same words again, or the side whose yes-or-no or numbers it repeats and the other's it does not
     * — or else a new answer of its own.
     */
    static How how(Contradiction x, String answer) {
        if (Phrases.firstIn(answer, RECONCILING) != null) {
            return How.RECONCILED;
        }
        var earlier = x.earlier().answer();
        var later = x.later().answer();
        if (sameAnswer(later, answer)) {
            return How.CHOSE_LATER;
        }
        if (sameAnswer(earlier, answer)) {
            return How.CHOSE_EARLIER;
        }
        var side = side(answer, earlier, later);
        return side < 0 ? How.CHOSE_EARLIER : side > 0 ? How.CHOSE_LATER : How.NEW_ANSWER;
    }

    /** -1 when the answer takes the earlier's side alone, 1 the later's alone, else 0. */
    private static int side(String answer, String earlier, String later) {
        var p = polarity(answer);
        if (p != null) {
            var pe = p.equals(polarity(earlier));
            var pl = p.equals(polarity(later));
            if (pe != pl) {
                return pe ? -1 : 1;
            }
        }
        var n = numbers(answer);
        if (!n.isEmpty()) {
            var ne = n.stream().anyMatch(numbers(earlier)::contains);
            var nl = n.stream().anyMatch(numbers(later)::contains);
            if (ne != nl) {
                return ne ? -1 : 1;
            }
        }
        var hay = " " + Phrases.normalise(answer) + " ";
        var we = Phrases.normalise(earlier);
        var wl = Phrases.normalise(later);
        var he = we.length() >= 3 && hay.contains(" " + clipWords(we) + " ");
        var hl = wl.length() >= 3 && hay.contains(" " + clipWords(wl) + " ");
        return he == hl ? 0 : he ? -1 : 1;
    }

    // ── applying ──────────────────────────────────────────────────────────

    /** Judges one candidate; given the points as they stand at that moment, keyed. */
    interface Judge {
        Judgement judge(int index, Candidate candidate, Map<String, Point> points);
    }

    /** The digest after the candidates, judged one by one in the order they were answered. */
    static ConversationDigest apply(ConversationDigest before, Pairing pairing, Judge judge, int lastSequence) {
        return apply(before, pairing, judge, lastSequence, TopicSpans.whole());
    }

    /**
     * The same, each candidate judged only against the points of its own topic (ADR-079): an answer about surplus
     * food never repeats, contradicts or settles a question about game codes. Every point stays kept, whatever its
     * topic, under the key it had; a judgement naming a point of another topic is the cues' to make again.
     */
    static ConversationDigest apply(ConversationDigest before, Pairing pairing, Judge judge, int lastSequence,
                                    TopicSpans topics) {
        var points = new LinkedHashMap<String, Point>();
        for (var i = 0; i < before.points().size(); i++) {
            points.put("P" + (i + 1), before.points().get(i));
        }
        var undecided = new ArrayList<>(before.undecided());
        var contradictions = new ArrayList<>(before.contradictions());
        var candidates = pairing.candidates();
        for (var i = 0; i < candidates.size(); i++) {
            var c = candidates.get(i);
            if (c.continues()) {
                // The answer went on: the point it extends is judged again whole.
                points.values().removeIf(p -> p.equals(c.tail()));
                undecided.remove(c.tail());
            }
            var ofTopic = new LinkedHashMap<String, Point>();
            points.forEach((key, p) -> {
                if (topics.together(p.askedSequence(), c.askedSequence())) {
                    ofTopic.put(key, p);
                }
            });
            var given = judge.judge(i, c, ofTopic);
            if (given != null && (given.repeats() != null && !ofTopic.containsKey(given.repeats())
                    || given.contradicts() != null && !ofTopic.containsKey(given.contradicts()))) {
                given = null;
            }
            var j = given == null ? judge(c, ofTopic) : given;
            var point = new Point(c.question(), c.answer(), c.turnRefs(), j.topic(), c.classification().name(),
                    c.askedSequence(), c.answeredSequence(), 0);
            switch (j.status()) {
                case NOT_AN_ANSWER -> { }
                case UNDECIDED -> undecided.add(point);
                case SETTLED -> {
                    // An answer to a question the person had left open settles it.
                    undecided.removeIf(u -> topics.together(u.askedSequence(), c.askedSequence())
                            && (sameQuestion(u.question(), c.question())
                            || j.topic() != null && j.topic().equalsIgnoreCase(u.topic())));
                    var repeated = j.repeats() == null ? null : points.get(j.repeats());
                    var contradicted = j.contradicts() == null ? null : points.get(j.contradicts());
                    var settling = settles(contradictions, c, topics);
                    if (settling >= 0) {
                        // The person answered the contradiction: it is settled in their words, and their answer
                        // stands for the question, never a contradiction of its own.
                        var open = contradictions.get(settling);
                        contradictions.set(settling, open.resolvedBy(new Resolution(how(open, c.answer()),
                                c.answer(), c.turnRefs(), c.answeredSequence())));
                        if (repeated != null) {
                            points.put(j.repeats(), repeated.repeated(c.turnRefs(), c.answeredSequence(), c.answer()));
                        } else {
                            if (contradicted != null) {
                                points.remove(j.contradicts());
                            }
                            points.put("C" + (i + 1), point);
                        }
                    } else if (repeated != null) {
                        points.put(j.repeats(), repeated.repeated(c.turnRefs(), c.answeredSequence(), c.answer()));
                    } else if (contradicted != null) {
                        contradictions.add(new Contradiction(c.question(), contradicted, point));
                        points.remove(j.contradicts());
                        points.put("C" + (i + 1), point);
                    } else {
                        points.put("C" + (i + 1), point);
                    }
                }
            }
        }
        var kept = new ArrayList<>(points.values());
        while (kept.size() > ConversationDigest.KEPT) {
            kept.removeFirst();
        }
        return new ConversationDigest(kept, undecided, contradictions, pairing.open(), lastSequence);
    }

    static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
