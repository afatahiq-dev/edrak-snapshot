package com.isc.edrak.session.topic;

import com.isc.edrak.directed.Phrases;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * How EdrakQi tells that a conversation moved to another topic, in English and Iraqi Arabic, with no model: cheap
 * enough for every sync, and every rule one a person can check by reading the turns (ADR-079).
 *
 * <p>Precision comes before recall. A false shift hides everything the conversation settled and stops its moves, while
 * a missed one is corrected by the judgements (b) or by the person saying it again. So (a) moves the topic only when
 * the person turns away from what is being discussed as a whole and names something new.
 *
 * <p><strong>(a) The person says so</strong> ({@link #explicitShift}). One of three shapes, matched as whole words in
 * the guard's normal form ({@link Phrases#normalise}: case, punctuation, diacritics and the hamza forms folded):
 *
 * <ol>
 *   <li><em>Turning the topic down, then naming another</em>: a {@code rejecting} cue — «ما اريد هذا», «خلّي نترك
 *       هذا», "I don't want this", "forget this" — whose demonstrative stands bare (nothing follows it in the sentence
 *       but the next cue or a connector: «ما اريد هذا السعر» turns down a price, not the topic), followed later in the
 *       turn by a {@code wanting} or {@code talkingAbout} cue naming what they want.</li>
 *   <li><em>Changing the subject</em>: a {@code changing} cue — «نغير الموضوع», «موضوع ثاني», «مشروع ثاني», "a
 *       different project" — followed by a {@code wanting} or {@code talkingAbout} cue naming the new one.</li>
 *   <li><em>Naming the subject</em>: a {@code talkingAbout} cue alone — «خلّي نحچي عن», "let's talk about". People
 *       say this about a part of what they are discussing ("let's discuss pricing"), so it moves the topic only when
 *       what it names is new to the whole conversation: every subject it had and every topic the digest labelled so
 *       far, not only the current topic.</li>
 * </ol>
 *
 * The new subject is the person's own words after the naming cue, to the end of the sentence or the first comma, at
 * most {@value #SUBJECT_WORDS} words. It must tell a topic: at least two telling words ({@link #words}), or one that
 * is a known area's name. And it must be new: fewer than half of its telling words are already in what the current
 * topic holds (its subject, the person's words on it, the agent's question just before).
 *
 * <p>Never a shift: a bare «لا» answering a yes/no question (it names nothing); "no, I want the 3 doctors we said"
 * (it names what was already said); "I want X instead of Y" or «اريد ادفع كاش بدل البطاقة» (a replacement within the
 * topic: the {@code instead} cue only ends a subject); and a {@code clarifying} cue anywhere in the turn — «مو هذا
 * قصدي»، "that's not what I meant" — which corrects how the agent read them, on the same topic.
 *
 * <p><strong>(b) The digest's judgements</strong> ({@link #judgedShift}). EdrakQi's digest model labels what each
 * answered question is about ({@code topic}, a few English words). When the last {@code window} (at least
 * {@value #MIN_WINDOW}) judged answers under the current topic share a telling word that neither the current subject,
 * nor any earlier judged answer, nor any earlier topic of the conversation has, the conversation has moved there. As
 * many judged answers must stand under the current topic before them, so the first answers of a conversation (or of a
 * new topic) never move it.
 *
 * <p><strong>(c)</strong> Neither: the topic is unchanged.
 */
public final class TopicCues {

    /** The most words of the person's taken as a subject. */
    static final int SUBJECT_WORDS = 8;
    static final int SUBJECT_CHARS = 120;
    /** A subject needs this many telling words, unless it is a known area's name: one word rarely names a topic. */
    static final int SUBJECT_TELLING_WORDS = 2;
    /** The fewest judged answers that move a topic: three shared one sub-aspect's word too often to tell a move. */
    public static final int MIN_WINDOW = 4;

    /**
     * Turning the whole topic down. The demonstrative must stand bare. A bare «مو هذا» / "not this" is not here: it
     * turns down an option far more often than a topic ("not this one, the blue one").
     */
    public static final List<String> REJECTING = List.of(
            "ما اريد هذا", "ما اريد هاي", "ما اريد هذي", "ما اريد هيچ", "ما اريد هيج", "ما ابي هذا", "ما ابي هاي",
            "ما ابغي هذا", "ما نريد هذا", "مو هذا اللي اريده", "مو هذا اللي ابيه", "مو هذا الموضوع",
            "ما اريد هذا الموضوع", "ما اريد هالموضوع", "لا اريد هذا", "لا أريد هذا", "لست اريد هذا",
            "انسى هذا", "انسى الموضوع", "خلي هذا", "اترك هذا", "نترك هذا", "خلي نترك هذا", "خلينا نترك هذا",
            "خل نترك هذا", "نترك هذا الموضوع", "خلي نترك هذا الموضوع",
            "i don't want this", "i dont want this", "i do not want this", "i don't want that",
            "i dont want that", "that's not what i want", "thats not what i want", "this is not what i want",
            "forget this", "forget that", "forget about this", "forget about that", "forget it", "never mind this",
            "drop this", "leave this", "let's leave this", "lets leave this");
    /** What the person wants: the words after it name the new subject. */
    public static final List<String> WANTING = List.of(
            "اريد", "ابي", "ابغي", "نريد", "نبي", "بدي", "احتاج", "محتاج", "نحتاج", "اريد اسوي", "اريد اعمل",
            "i want", "i want to", "we want", "i need", "we need", "i'd like", "id like", "i would like", "what i want is");
    /**
     * In place of what was being discussed. It only ends a subject («اريد X بدل هذا»): a want with an "instead" names
     * a replacement within the topic far more often than a new topic ("SMS notifications instead of email").
     */
    public static final List<String> INSTEAD = List.of(
            "بدل", "بدال", "بدل هذا", "بدال هذا", "بدلا من هذا", "بدلا عن هذا", "عوض هذا",
            "instead", "instead of this", "instead of that", "rather than this", "rather than that");
    /** The person names the subject. The words after it name the new subject. */
    public static final List<String> TALKING_ABOUT = List.of(
            "خلي نحچي عن", "خلي نحجي عن", "خلينا نحچي عن", "خلينا نحجي عن", "خل نحچي عن", "خل نحجي عن",
            "خلي نحكي عن", "خلينا نحكي عن", "خلي نتكلم عن", "خلينا نتكلم عن", "خلي نتحدث عن", "خلينا نتحدث عن",
            "اريد احچي عن", "اريد احجي عن", "اريد احكي عن", "اريد اتكلم عن", "اريد اتحدث عن", "نريد نحچي عن",
            "دعنا نتحدث عن", "لنتحدث عن", "خلي نحچي ب", "خلينا نحچي ب",
            "let's talk about", "lets talk about", "let us talk about", "i want to talk about", "i'd like to talk about",
            "id like to talk about", "i would like to talk about", "let's discuss", "lets discuss");
    /** The person changes the subject; a naming cue after it says to what. */
    public static final List<String> CHANGING = List.of(
            "نغير الموضوع", "خلي نغير الموضوع", "خلينا نغير الموضوع", "موضوع ثاني", "موضوع اخر", "موضوع غير",
            "غير موضوع", "تحدي ثاني", "تحدي اخر", "مشروع ثاني", "مشروع اخر",
            "change the subject", "change of subject", "another topic", "a different topic", "new topic",
            "a different subject", "another subject", "a different project", "another project",
            "a different challenge", "another challenge");
    /**
     * The person corrects how they were understood, on the same topic: never a shift, whatever follows. «مو هذا
     * قصدي، اريد التقارير الشهرية» asks for the monthly reports of what is being discussed.
     */
    public static final List<String> CLARIFYING = List.of(
            "مو هذا قصدي", "مو قصدي", "ما قصدي", "قصدي", "اقصد", "ما قصدت", "مو هيچ قصدي", "مو هيج قصدي",
            "that's not what i meant", "thats not what i meant", "not what i meant", "i didn't mean", "i didnt mean",
            "i did not mean", "what i meant", "i meant");
    /**
     * Naming cues that only follow a turn-down or a change: «خلّي نترك هذا ونحچي عن …», "forget this and talk about
     * …". Alone they report what was said («كنا نحچي عن الأسعار»), so they never name a subject by themselves.
     */
    private static final List<String> CONTINUING = List.of(
            "نحچي عن", "ونحچي عن", "نحجي عن", "ونحجي عن", "نحكي عن", "ونحكي عن", "نتكلم عن", "ونتكلم عن",
            "نتحدث عن", "ونتحدث عن", "and talk about", "and discuss");
    /**
     * Going on with, or back to, a piece of work. Only before a {@link #WORK} word («نكمل على تحدي فائض الأكل»):
     * alone, "let's continue" goes on with whatever is being discussed.
     */
    public static final List<String> RESUMING = List.of(
            "نكمل على", "نكمل علي", "نكمل ب", "نكمل", "خلي نكمل على", "خلينا نكمل على", "خل نكمل على", "نرجع على",
            "نرجع الى", "نرجع", "نشتغل على", "خلي نشتغل على", "نبدي ب", "نبدا ب",
            "continue with", "continue on", "continue", "let's continue with", "lets continue with", "go back to",
            "back to", "work on");
    /** A piece of work the person names: the words after it name it («تحدي فائض الأكل والمواد»). */
    public static final List<String> WORK = List.of("تحدي", "التحدي", "مشروع", "المشروع", "فكره", "الفكره",
            "challenge", "the challenge", "project", "the project");
    /**
     * The person announces new work without naming it yet: «عندي الم جديد», "I have a new challenge". The words after
     * it name the work when they tell a topic; otherwise the topic opens unnamed and is named in the person's words when
     * they say what it is (SES-00000995, 23 October 2026: «عندي الم جديد» left the conversation on food surplus).
     */
    public static final List<String> NEW_WORK = List.of(
            "عندي الم جديد", "عندي الم ثاني", "الم جديد", "عندي تحدي جديد", "تحدي جديد", "عندي مشكله جديده",
            "مشكله جديده", "عندي فكره جديده", "فكره جديده", "عندي مشروع جديد", "مشروع جديد", "عندي موضوع جديد",
            "موضوع جديد", "عندي شي جديد",
            "i have a new pain", "a new pain", "new pain", "i have a new challenge", "a new challenge", "new challenge",
            "i have a new problem", "a new problem", "new problem", "i have a new idea", "a new idea",
            "a new project", "something new");
    /** How many words may stand between a resuming cue and the work word («نكمل على نفس تحدي …»). */
    private static final int WORK_GAP = 2;
    /** Words that may follow a bare demonstrative: the turn goes on to say what they want instead. */
    private static final Set<String> CONNECTORS = Set.of("و", "بل", "بس", "انا", "احنا", "لا", "يعني", "اريد",
            "ابي", "but", "i", "we", "instead", "rather", "please", "no", "actually", "اصلا", "بالعكس", "هسه", "and");
    /** Words too common to tell one topic from another. */
    private static final Set<String> COMMON = Set.of(
            "هذا", "هذه", "هاي", "هذي", "ذلك", "تلك", "اللي", "الي", "التي", "الذي", "الذين", "عن", "على", "علي", "من",
            "في", "الى", "مع", "او", "بس", "شي", "شيء", "كل", "كلش", "هم", "هو", "هي", "انا", "احنا", "نحن", "انت",
            "انتم", "اريد", "ابي", "نريد", "عندي", "عندنا", "ماكو", "اكو", "نعم", "مو", "يعني", "حتي", "لان",
            "اذا", "كان", "يكون", "صار", "راح", "بعد", "قبل", "هسه", "هواي", "وايد", "الله", "شنو", "شلون", "ليش", "وين",
            "متي", "كيف", "ماذا", "اي", "ايضا", "هيچ", "هيج", "جدا", "كثير", "مال", "مالت", "نوع", "حاجه",
            "the", "and", "for", "with", "about", "this", "that", "these", "those", "are", "was", "were", "you", "they",
            "our", "your", "their", "want", "would", "like", "need", "not", "yes", "does", "did", "don", "dont", "lets",
            "talk", "instead", "please", "really", "just", "some", "something", "thing", "things", "more", "very",
            "what", "how", "why", "when", "where", "who", "which", "can", "could", "will", "have", "has", "had",
            "from", "into", "then", "than", "them", "its", "also", "all", "any", "one", "get", "make", "use", "way");
    private static final Pattern SENTENCE = Pattern.compile("[.!?؟\\n…;؛]+");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[\\p{P}\\p{S}]+|[\\p{P}\\p{S}]+$");

    private final List<List<String>> rejecting;
    private final List<List<String>> wanting;
    private final List<List<String>> instead;
    private final List<List<String>> talkingAbout;
    private final List<List<String>> changing;
    private final List<List<String>> clarifying;
    private final List<List<String>> continuing;
    private final List<List<String>> resuming = cues(RESUMING);
    private final List<List<String>> work = cues(WORK);
    private final List<List<String>> newWork = cues(NEW_WORK);

    public TopicCues(TopicProperties properties) {
        this.rejecting = cues(properties.rejecting());
        this.wanting = cues(properties.wanting());
        this.instead = cues(properties.instead());
        this.talkingAbout = cues(properties.talkingAbout());
        this.changing = cues(properties.changing());
        this.clarifying = cues(properties.clarifying());
        // The continuing forms, and the talking cues themselves, may follow a turn-down or a change.
        var after = new ArrayList<String>(CONTINUING);
        after.addAll(properties.talkingAbout());
        this.continuing = cues(after);
    }

    public static TopicCues defaults() {
        return new TopicCues(TopicProperties.defaults());
    }

    private static List<List<String>> cues(Collection<String> phrases) {
        var out = new ArrayList<List<String>>();
        for (var p : phrases) {
            var n = Phrases.normalise(p);
            if (!n.isEmpty()) {
                out.add(List.of(SPACE.split(n)));
            }
        }
        // Longest first: at one position the longest cue wins («اريد احچي عن» over «اريد»).
        out.sort(Comparator.comparingInt((List<String> c) -> c.size()).reversed());
        return List.copyOf(out);
    }

    // ── (a) the person says so ────────────────────────────────────────────

    /**
     * A shift the person said.
     *
     * @param subject the person's words naming the new topic, as they wrote them
     * @param cue     which shape it was ({@code REJECTED}, {@code CHANGED}, {@code TALK_ABOUT}) and the cue phrases
     *                matched, for the log and the audit
     */
    public record Shift(String subject, String cue) {
    }

    private static final String TALK_ABOUT = "TALK_ABOUT";

    /**
     * {@link #explicitShift(String, Collection, Supplier, Collection)} with nothing known of the conversation beyond
     * the current topic, and no area names.
     */
    public Shift explicitShift(String said, Collection<String> current) {
        return explicitShift(said, current, null, List.of());
    }

    /**
     * Whether the person's turn moves the conversation to another topic, and to what; null when it does not.
     *
     * @param said         the person's turn, as synced
     * @param current      what the current topic holds: its subject, the person's words on it, the agent's question
     *                     just before this turn. A subject mostly made of these words is not a new topic
     * @param conversation what the whole conversation has been about: every subject it had and the digest's topic
     *                     labels so far. Read only when a bare "let's talk about X" names something new to the current
     *                     topic, so the sync pays for it only then; null when nothing more is known
     * @param areas        the names of the known areas: a one-word subject that names one tells a topic
     */
    public Shift explicitShift(String said, Collection<String> current,
                               Supplier<? extends Collection<String>> conversation, Collection<String> areas) {
        if (said == null || said.isBlank()) {
            return null;
        }
        var tokens = tokens(said);
        if (tokens.isEmpty() || first(tokens, clarifying, 0) != null) {
            // «مو هذا قصدي …» corrects how the person was read: the same topic, whatever they name after it.
            return null;
        }
        var known = new HashSet<String>();
        if (current != null) {
            current.forEach(text -> known.addAll(words(text)));
        }
        Set<String> whole = null;
        for (var candidate : candidates(tokens)) {
            if (!tells(candidate.subject(), areas) || !novel(candidate.subject(), known)) {
                continue;
            }
            if (candidate.cue().startsWith(TALK_ABOUT)) {
                if (whole == null) {
                    whole = new HashSet<>(known);
                    var earlier = conversation == null ? null : conversation.get();
                    if (earlier != null) {
                        for (var text : earlier) {
                            whole.addAll(words(text));
                        }
                    }
                }
                if (!novel(candidate.subject(), whole)) {
                    // "Let's discuss the delivery" in a conversation that spoke of delivery before: a part of it.
                    continue;
                }
            }
            return candidate;
        }
        return null;
    }

    /** At least {@value #SUBJECT_TELLING_WORDS} telling words, or exactly a known area's name. */
    static boolean tells(String subject, Collection<String> areas) {
        var said = words(subject);
        if (said.size() >= SUBJECT_TELLING_WORDS) {
            return true;
        }
        if (said.isEmpty() || areas == null) {
            return false;
        }
        for (var area : areas) {
            if (said.equals(words(area))) {
                return true;
            }
        }
        return false;
    }

    private List<Shift> candidates(List<Token> tokens) {
        var out = new ArrayList<Shift>();
        // 1. Turning the topic down, then naming another.
        for (var from = 0; from < tokens.size(); ) {
            var reject = first(tokens, rejecting, from);
            if (reject == null) {
                break;
            }
            from = reject.start() + 1;
            if (!bare(tokens, reject)) {
                continue;
            }
            var naming = firstNaming(tokens, reject.end(), true);
            if (naming != null) {
                var subject = subjectAfter(tokens, naming);
                if (subject != null) {
                    out.add(new Shift(subject, "REJECTED: " + reject.phrase() + " … " + naming.phrase()));
                }
            }
        }
        // 2. Changing the subject, then naming the new one.
        var change = first(tokens, changing, 0);
        if (change != null) {
            var naming = firstNaming(tokens, change.end(), true);
            if (naming != null) {
                var subject = subjectAfter(tokens, naming);
                if (subject != null) {
                    out.add(new Shift(subject, "CHANGED: " + change.phrase() + " … " + naming.phrase()));
                }
            }
        }
        // 4. Going on with a piece of work it names: «نكمل على تحدي فائض الأكل والمواد». Held, like a turn-down, to
        // what the current topic holds: a work named is a topic, whatever else the conversation once said of it.
        var resumed = resumedWork(tokens, 0);
        if (resumed != null) {
            var subject = subjectAfter(tokens, resumed);
            if (subject != null) {
                out.add(new Shift(subject, "RESUMED: " + resumed.phrase()));
            }
        }
        // 3. Naming the subject, alone: held to the whole conversation by explicitShift.
        for (var talk = first(tokens, talkingAbout, 0); talk != null; talk = first(tokens, talkingAbout, talk.end())) {
            var subject = subjectAfter(tokens, talk);
            if (subject != null) {
                out.add(new Shift(subject, TALK_ABOUT + ": " + talk.phrase()));
            }
        }
        return out;
    }

    /** Nothing follows the rejected demonstrative in its sentence but a connector or the next cue. */
    private boolean bare(List<Token> tokens, Match reject) {
        var next = reject.end();
        if (next >= tokens.size() || tokens.get(next).sentence() != reject.sentence()) {
            return true;
        }
        if (CONNECTORS.contains(tokens.get(next).norm())) {
            return true;
        }
        return at(tokens, wanting, next) != null || at(tokens, continuing, next) != null
                || at(tokens, instead, next) != null || at(tokens, rejecting, next) != null;
    }

    /** The work word of the first "go on with the work …" at or after {@code from}, in one sentence; null when none. */
    private Match resumedWork(List<Token> tokens, int from) {
        for (var r = first(tokens, resuming, from); r != null; r = first(tokens, resuming, r.end())) {
            for (var i = r.end(); i <= r.end() + WORK_GAP && i < tokens.size()
                    && tokens.get(i).sentence() == r.sentence(); i++) {
                var w = at(tokens, work, i);
                if (w != null) {
                    return w;
                }
            }
        }
        return null;
    }

    /**
     * What the person's turn names as the subject in their own words, or null: the words after "I want …", "let's
     * talk about …" or "let's go on with the challenge …», when they tell a topic. A turn correcting how they were
     * read names nothing.
     */
    public String named(String said, Collection<String> areas) {
        if (said == null || said.isBlank()) {
            return null;
        }
        var tokens = tokens(said);
        if (tokens.isEmpty() || first(tokens, clarifying, 0) != null) {
            return null;
        }
        var resumed = resumedWork(tokens, 0);
        if (resumed != null) {
            var subject = subjectAfter(tokens, resumed);
            if (subject != null && tells(subject, areas)) {
                return subject;
            }
        }
        var want = firstNaming(tokens, 0, false);
        if (want != null) {
            var subject = subjectAfter(tokens, want);
            if (subject != null && tells(subject, areas)) {
                return subject;
            }
        }
        return null;
    }

    /**
     * A turn that leaves the current topic without naming the next one: new work announced («عندي الم جديد»), the
     * whole topic turned down («اترك هذا وخل نكمل على رقم ٢»), or the subject changed ("another challenge"). Read only
     * when {@link #explicitShift} found nothing. {@code subject} is the person's words after the announcement when
     * they tell a topic ({@code named}); otherwise the announcement's own words stand in until the person names it.
     * Null when the turn stays on the topic, and when it corrects how the person was read.
     */
    public Opened openedUnnamed(String said, Collection<String> areas) {
        if (said == null || said.isBlank()) {
            return null;
        }
        var tokens = tokens(said);
        if (tokens.isEmpty() || first(tokens, clarifying, 0) != null) {
            return null;
        }
        var announced = first(tokens, newWork, 0);
        if (announced != null) {
            var subject = subjectAfter(tokens, announced);
            if (subject != null && tells(subject, areas)) {
                return new Opened(subject, true, "NEW_WORK: " + announced.phrase());
            }
            return new Opened(said(tokens, announced), false, "NEW_WORK: " + announced.phrase());
        }
        for (var from = 0; from < tokens.size(); ) {
            var reject = first(tokens, rejecting, from);
            if (reject == null) {
                break;
            }
            from = reject.start() + 1;
            if (bare(tokens, reject) || joined(tokens, reject)) {
                return new Opened(said(tokens, reject), false, "REJECTED: " + reject.phrase());
            }
        }
        var change = first(tokens, changing, 0);
        if (change != null) {
            return new Opened(said(tokens, change), false, "CHANGED: " + change.phrase());
        }
        return null;
    }

    /** The turn-down goes on with «و…» in its sentence: «اترك هذا وخل نكمل على رقم ٢». */
    private static boolean joined(List<Token> tokens, Match reject) {
        var next = reject.end();
        return next < tokens.size() && tokens.get(next).sentence() == reject.sentence()
                && tokens.get(next).norm().length() > 1 && tokens.get(next).norm().startsWith("و");
    }

    /** A topic opened by {@link #openedUnnamed}: its subject, whether the person named it, and the cue. */
    public record Opened(String subject, boolean named, String cue) {
    }

    /** The original words of a cue as the person said them. */
    private static String said(List<Token> tokens, Match cue) {
        var out = new StringBuilder();
        var parts = new LinkedHashSet<Integer>();
        for (var i = cue.start(); i < cue.end() && i < tokens.size(); i++) {
            var t = tokens.get(i);
            if (parts.add(t.word()) && !t.original().isEmpty()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(t.original());
            }
        }
        return out.isEmpty() ? cue.phrase() : out.toString();
    }

    /**
     * The person's own words for a topic the digest's model labelled, or null: the latest turn of {@code said} (the
     * person's turns, oldest first) that {@link #named names} one. Never the model's label.
     */
    public String namedIn(List<String> said, Collection<String> areas) {
        if (said == null) {
            return null;
        }
        for (var i = said.size() - 1; i >= 0; i--) {
            var subject = named(said.get(i), areas);
            if (subject != null) {
                return subject;
            }
        }
        return null;
    }

    /** Whether the subject is the person's words: it stands, as written, in one of their turns. */
    public static boolean saidBy(String subject, Collection<String> said) {
        if (subject == null || said == null) {
            return false;
        }
        var s = Phrases.normalise(subject);
        if (s.isEmpty()) {
            return false;
        }
        for (var text : said) {
            if (text != null && Phrases.normalise(text).contains(s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The earliest naming cue at or after {@code from}: a want or a talking cue, and, after a turn-down or a change,
     * a continuing one. At one position the longer phrase wins: «اريد احچي عن» is a talking cue, not a want.
     */
    private Match firstNaming(List<Token> tokens, int from, boolean afterTurning) {
        Match best = null;
        for (var found : List.of(Optional.ofNullable(first(tokens, wanting, from)),
                Optional.ofNullable(first(tokens, afterTurning ? continuing : talkingAbout, from)))) {
            var m = found.orElse(null);
            if (m != null && (best == null || m.start() < best.start()
                    || m.start() == best.start() && m.end() > best.end())) {
                best = m;
            }
        }
        return best;
    }

    /** The person's words after the cue, to the end of its sentence or the first comma, or null when none tell. */
    private String subjectAfter(List<Token> tokens, Match cue) {
        var end = cue.end();
        while (end < tokens.size() && tokens.get(end).sentence() == cue.sentence()
                && end - cue.end() < SUBJECT_WORDS) {
            var t = tokens.get(end);
            end++;
            if (t.commaAfter()) {
                break;
            }
            // "I want X instead": the subject stops at the instead.
            if (end < tokens.size() && at(tokens, instead, end) != null) {
                break;
            }
        }
        return words(tokens, cue.end(), end);
    }

    /** The original words of tokens [from, to), or null when none tells a topic. */
    private static String words(List<Token> tokens, int from, int to) {
        var parts = new LinkedHashSet<Integer>();
        var out = new StringBuilder();
        for (var i = from; i < to && i < tokens.size(); i++) {
            var t = tokens.get(i);
            if (parts.add(t.word()) && !t.original().isEmpty()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(t.original());
            }
        }
        var subject = out.toString().strip();
        if (subject.length() > SUBJECT_CHARS) {
            subject = subject.substring(0, SUBJECT_CHARS).strip() + "…";
        }
        return words(subject).isEmpty() ? null : subject;
    }

    /** Fewer than half of the subject's telling words are already the current topic's. */
    static boolean novel(String subject, Set<String> known) {
        var said = words(subject);
        if (said.isEmpty()) {
            return false;
        }
        var shared = new HashSet<>(said);
        shared.retainAll(known);
        return shared.size() * 2 < said.size();
    }

    // ── (b) the digest's judgements ───────────────────────────────────────

    /**
     * One answer the digest judged settled, under the current topic.
     *
     * @param topic            the digest model's label, a few English words
     * @param askedSequence    the agent's question's turn sequence
     * @param answeredSequence the sequence of the answer's last turn
     * @param answer           the person's answer, verbatim
     * @param answerTurnRef    the answer's first turn ref, or null
     */
    public record Judged(String topic, int askedSequence, int answeredSequence, String answer, String answerTurnRef) {
    }

    /**
     * A shift the judgements show.
     *
     * @param subject         the new subject: the person's words after "I want …" in the first answers of it, else
     *                        the judgement label that holds most of the shared words
     * @param since           the question's turn sequence of the first answer of the new topic
     * @param evidenceTurnRef that answer's turn ref
     * @param cue             {@code JUDGEMENTS: <shared words>}, for the log and the audit
     */
    public record JudgedShift(String subject, int since, String evidenceTurnRef, String cue) {
    }

    /** {@link #judgedShift(List, String, Collection, int)} with no earlier topic known. */
    public JudgedShift judgedShift(List<Judged> judged, String subject, int window) {
        return judgedShift(judged, subject, List.of(), window);
    }

    /**
     * Whether the latest judged answers moved the conversation; null when they do not.
     *
     * @param judged  the settled answers under the current topic that the model labelled, in any order
     * @param subject the current subject
     * @param earlier what the conversation was about before the current topic: the subjects it had and the labels of
     *                the answers judged under them. A word any of them holds is not a new topic: four "pricing …"
     *                answers late in a conversation that priced things before are a return to a part of it
     * @param window  how many latest answers must share the new topic; at least {@value #MIN_WINDOW}
     */
    public JudgedShift judgedShift(List<Judged> judged, String subject, Collection<String> earlier, int window) {
        return judgedShift(judged, subject, earlier, window, since -> List.of());
    }

    /**
     * {@link #judgedShift(List, String, Collection, int)}, naming the new topic from the person's words just before
     * it too.
     *
     * @param lead the person's turns just before the new topic's first question (given its turn sequence), oldest
     *             first, after the current topic began: «نكمل على تحدي فائض الأكل والمواد» is said before the agent's
     *             first question on it, and names it better than any label
     */
    public JudgedShift judgedShift(List<Judged> judged, String subject, Collection<String> earlier, int window,
                                   java.util.function.IntFunction<List<String>> lead) {
        window = Math.max(MIN_WINDOW, window);
        var points = judged.stream().filter(j -> j.topic() != null && !j.topic().isBlank())
                .sorted(Comparator.comparingInt(Judged::answeredSequence)).toList();
        var before = new HashSet<>(words(subject));
        if (earlier != null) {
            earlier.forEach(text -> before.addAll(words(text)));
        }
        for (var end = 2 * window - 1; end < points.size(); end++) {
            var first = end - window + 1;
            Set<String> family = null;
            for (var i = first; i <= end; i++) {
                var w = words(points.get(i).topic());
                if (family == null) {
                    family = new HashSet<>(w);
                } else {
                    family.retainAll(w);
                }
            }
            if (family == null || family.isEmpty()) {
                continue;
            }
            var known = new HashSet<>(before);
            for (var i = 0; i < first; i++) {
                known.addAll(words(points.get(i).topic()));
            }
            var shared = new HashSet<>(family);
            shared.retainAll(known);
            if (!shared.isEmpty()) {
                continue;
            }
            var opening = points.get(first);
            var span = points.subList(first, end + 1);
            return new JudgedShift(subjectOf(span, family, lead.apply(opening.askedSequence())),
                    opening.askedSequence(), opening.answerTurnRef(),
                    "JUDGEMENTS: " + String.join(" ", family.stream().sorted().toList()));
        }
        return null;
    }

    private String subjectOf(List<Judged> span, Set<String> family, List<String> lead) {
        // The person's words before the topic's first question, when they name it: «نكمل على تحدي فائض الأكل».
        var named = namedIn(lead, null);
        if (named != null) {
            return named;
        }
        // The labels are English: in a conversation held in Arabic, the person's own words name it when they can.
        for (var j : arabic(span) ? span : List.<Judged>of()) {
            var tokens = tokens(j.answer());
            var want = firstNaming(tokens, 0, false);
            if (want != null) {
                var subject = subjectAfter(tokens, want);
                if (subject != null) {
                    return subject;
                }
            }
        }
        return span.stream().max(Comparator.comparingInt((Judged j) -> {
            var w = words(j.topic());
            w.retainAll(family);
            return w.size();
        })).map(Judged::topic).orElseThrow().strip();
    }

    /** Whether the answers are mostly in Arabic script. */
    private static boolean arabic(List<Judged> span) {
        long arabic = 0;
        long latin = 0;
        for (var j : span) {
            var text = j.answer() == null ? "" : j.answer();
            arabic += text.codePoints().filter(c -> c >= 0x0600 && c <= 0x06FF).count();
            latin += text.codePoints().filter(c -> c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z').count();
        }
        return arabic > 0 && arabic >= latin;
    }

    // ── words ─────────────────────────────────────────────────────────────

    /**
     * The telling words of a text, as topics are compared: the guard's normal form ({@link Phrases#normalise}, which
     * folds the Arabic spellings as {@code enrichment.Wording} does), without the words too common to tell a topic,
     * the Arabic article and its joined prepositions (ال، وال، بال، لل), an English plural {@code s}, and anything
     * shorter than three letters.
     */
    public static Set<String> words(String text) {
        var out = new HashSet<String>();
        var n = Phrases.normalise(text);
        if (n.isEmpty()) {
            return out;
        }
        for (var w : SPACE.split(n)) {
            if (COMMON.contains(w)) {
                continue;
            }
            var stem = stem(w);
            if (stem.length() >= 3 && !COMMON.contains(stem)) {
                out.add(stem);
            }
        }
        return out;
    }

    private static String stem(String w) {
        for (var prefix : List.of("وال", "بال", "فال", "كال", "لل", "ال")) {
            if (w.startsWith(prefix) && w.length() - prefix.length() >= 3) {
                return w.substring(prefix.length());
            }
        }
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is")
                && w.chars().allMatch(c -> c < 128)) {
            return w.substring(0, w.length() - 1);
        }
        return w;
    }

    // ── matching ──────────────────────────────────────────────────────────

    /**
     * One normalised word, with the original word it came from.
     *
     * @param word      the index of the original word
     * @param commaAfter the original word ended in a comma
     */
    private record Token(String norm, String original, int word, int sentence, boolean commaAfter) {
    }

    private record Match(int start, int end, int sentence, String phrase) {
    }

    private static List<Token> tokens(String text) {
        var out = new ArrayList<Token>();
        if (text == null) {
            return out;
        }
        var sentence = 0;
        var word = 0;
        for (var piece : SENTENCE.split(text)) {
            if (piece.isBlank()) {
                continue;
            }
            for (var raw : SPACE.split(piece.strip())) {
                var original = EDGE_PUNCTUATION.matcher(raw).replaceAll("");
                var comma = raw.endsWith(",") || raw.endsWith("،");
                var norm = Phrases.normalise(raw);
                if (!norm.isEmpty()) {
                    var parts = SPACE.split(norm);
                    for (var i = 0; i < parts.length; i++) {
                        out.add(new Token(parts[i], original, word, sentence, comma && i == parts.length - 1));
                    }
                }
                word++;
            }
            sentence++;
        }
        return out;
    }

    /** The earliest cue at or after {@code from}; the longest at that position. */
    private static Match first(List<Token> tokens, List<List<String>> cues, int from) {
        for (var i = Math.max(0, from); i < tokens.size(); i++) {
            var m = at(tokens, cues, i);
            if (m != null) {
                return m;
            }
        }
        return null;
    }

    /** The longest cue starting at {@code i} within one sentence, or null. */
    private static Match at(List<Token> tokens, List<List<String>> cues, int i) {
        var sentence = tokens.get(i).sentence();
        for (var cue : cues) {
            if (i + cue.size() > tokens.size()) {
                continue;
            }
            var ok = true;
            for (var k = 0; k < cue.size() && ok; k++) {
                var t = tokens.get(i + k);
                ok = t.sentence() == sentence && t.norm().equals(cue.get(k));
            }
            if (ok) {
                return new Match(i, i + cue.size(), sentence, String.join(" ", cue));
            }
        }
        return null;
    }
}
