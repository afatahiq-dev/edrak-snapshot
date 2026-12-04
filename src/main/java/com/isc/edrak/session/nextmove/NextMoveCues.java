package com.isc.edrak.session.nextmove;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * What a person's words cue, by a fixed list in Arabic (Iraqi and standard) and English — no model, so it can run on
 * every sync. These cues:
 *
 * <ul>
 *   <li><b>winding down</b>: the person asks what happens now, when they will hear back, whether they are done (SES-
 *       00000638: "you keep repeating, when will you finish??"). The agent owes them the truthful next step.</li>
 *   <li><b>undecided</b>: the person says they do not know. SES-00000638 again: Labeeb invented a policy each time.
 *       What they did not decide is recorded as undecided, never filled in for them.</li>
 *   <li><b>closing the scope</b>: the person draws the line under what they have described — «خل نوقف هنا هذا
 *       MVP», "that's the MVP, phase two later" (SES-00000995: nothing of 88 turns on the new topic was filed, and
 *       the agent repeated the scope three times). What they described is proposed before the conversation ends.</li>
 *   <li><b>goodbye</b> and <b>agreeing</b>: the agent takes its leave and the person answers «صح», «باي». A
 *       conversation ending that way has closed its scope too.</li>
 * </ul>
 *
 * The last three lists are the built-in defaults of {@link NextMoveProperties}; a deployment replaces them there.
 *
 * <p>A cue only sets EdrakQi's next move; it is never evidence and never quoted as anything but the person's words.
 */
final class NextMoveCues {

    private static final List<String> WINDING_DOWN = List.of(
            // Arabic: when, what next, are we done, when will you reply/finish
            "متى تخلص", "متى راح تخلص", "متى تخلصون", "متى ترد", "متى تردون", "متى يردون", "متى راح ترد",
            "متى اعرف", "متى أعرف", "متى نعرف", "شنو بعد", "شنو الخطوة", "شنو الخطوه", "شنو راح يصير",
            "شراح يصير", "شيصير بعد", "شلون راح نكمل", "وين صار", "وين وصل", "خلصنا", "هل انتهينا",
            "ماذا بعد", "ما هي الخطوة", "ما الخطوة التالية", "متى سيتم", "متى ستردون", "متى سترد", "متى ينتهي",
            "متى تنتهي", "الى متى", "إلى متى", "متى الموافقة", "متى يصير",
            // English
            "what happens now", "what happens next", "what's next", "what is next", "what now",
            "when will you reply", "when will you finish", "when will i hear", "when do i hear", "when will we hear",
            "how long will it take", "how long will this take", "are we done", "is that all", "when will it be ready",
            "when will you get back");

    private static final List<String> UNDECIDED = List.of(
            "مادري", "ما ادري", "ما أدري", "مدري", "ما اعرف", "ما أعرف", "لا اعرف", "لا أعرف", "ما عندي فكرة",
            "ما عرف", "لا أدري", "لا ادري", "مو متأكد", "مو متاكد", "ما متأكد", "غير متأكد", "بعدين نقرر",
            "ما مقرر", "ما قررنا", "ما محدد", "مو محدد",
            "i don't know", "i dont know", "i do not know", "not sure", "no idea", "haven't decided",
            "have not decided", "not decided", "undecided", "we'll see", "dunno");

    /** The person closes the scope: they stop here, this is the MVP, the rest is a later phase. */
    static final List<String> CLOSING_SCOPE = List.of(
            "خل نوقف هنا", "خلي نوقف هنا", "خلّي نوقف هنا", "نوقف هنا", "خل نكتفي", "نكتفي بهذا", "نكتفي بهذا القدر",
            "هذا MVP", "هذا ال MVP", "هذا الـ MVP", "هذا الMVP", "هاي MVP", "النسخة الاولى", "مرحلة ثانية",
            "المرحلة الثانية", "مرحلة ثانيه", "بعدين نسوي", "هذا يكفي حاليا", "كافي هسه", "هذا كافي",
            "let's stop here", "lets stop here", "let us stop here", "we can stop here", "stop here for now",
            "that's the mvp", "thats the mvp", "this is the mvp", "that is the mvp", "mvp is this",
            "phase two later", "phase 2 later", "second phase later", "in a second phase", "that's enough for now",
            "thats enough for now", "that is enough for now", "enough for now");

    /** The agent takes its leave of the person. */
    static final List<String> GOODBYE = List.of(
            "مع السلامة", "مع السلامه", "في امان الله", "بأمان الله", "باي", "نشوفك", "نتواصل وياك", "اشوفك",
            "شكرا على وقتك", "شكراً على وقتك", "تسلم على وقتك", "الله وياك",
            "goodbye", "good bye", "bye", "see you", "talk soon", "take care", "thanks for your time",
            "thank you for your time");

    /** The person's short answer: yes, right, fine, bye. Read only on a short turn, word by word. */
    static final List<String> AGREEING = List.of(
            "صح", "صحيح", "اي", "ايه", "إي", "نعم", "تمام", "اوكي", "اوك", "ماشي", "زين", "باي", "مع السلامة",
            "شكرا", "شكراً", "الله وياك", "يب",
            "yes", "yeah", "yep", "right", "correct", "ok", "okay", "fine", "sure", "bye", "goodbye", "thanks",
            "thank you");

    /** The most words an agreeing turn has: a longer one says something of its own. */
    private static final int AGREEING_WORDS = 5;

    private NextMoveCues() {
    }

    /** The person asks what happens now, or when it ends: the agent owes them the truthful next step. */
    static boolean windingDown(String text) {
        return holdsAny(text, WINDING_DOWN);
    }

    /** The person says they do not know, or have not decided. */
    static boolean undecided(String text) {
        return holdsAny(text, UNDECIDED);
    }

    /** The person closes the scope of what they described ({@link #CLOSING_SCOPE}, or the deployment's list). */
    static boolean closesScope(String text, List<String> cues) {
        return holdsAny(text, cues);
    }

    /** The agent takes its leave ({@link #GOODBYE}, or the deployment's list). */
    static boolean saysGoodbye(String text, List<String> cues) {
        return holdsAny(text, cues);
    }

    /**
     * The person's turn is a short yes, or a goodbye back ({@link #AGREEING}): at most five words, one of them a cue
     * whole. Whole words, so «صح» is not heard in «صحة».
     */
    static boolean agrees(String text, List<String> cues) {
        if (text == null || text.isBlank()) {
            return false;
        }
        var said = folded(text);
        var words = List.of(said.split(" "));
        if (words.size() > AGREEING_WORDS) {
            return false;
        }
        var padded = " " + said + " ";
        return cues.stream().map(NextMoveCues::folded).filter(c -> !c.isEmpty())
                .anyMatch(c -> padded.contains(" " + c + " "));
    }

    /** Whether the words are mostly Arabic: EdrakQi then says its turn in Arabic. */
    static boolean arabic(String text) {
        if (text == null) {
            return false;
        }
        long arabic = text.codePoints().filter(c -> c >= 0x0600 && c <= 0x06FF).count();
        long latin = text.codePoints().filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')).count();
        return arabic > 0 && arabic >= latin;
    }

    private static boolean holdsAny(String text, List<String> cues) {
        if (text == null || text.isBlank()) {
            return false;
        }
        var said = folded(text);
        return cues.stream().map(NextMoveCues::folded).anyMatch(said::contains);
    }

    /** Lower case, one space, curly apostrophes straight, Arabic hamza forms and taa marbuta folded. */
    static String folded(String text) {
        var s = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('‘', '\'')
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
                .replaceAll("[\\u064B-\\u0652\\u0640]", "")
                .replaceAll("[؟?!.,،]+", " ");
        return s.replaceAll("\\s+", " ").strip();
    }
}
