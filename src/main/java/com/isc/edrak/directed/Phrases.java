package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.provenance.CitationService;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The deterministic guard's phrase lists, in English and Iraqi Arabic
 * (BAIP-001 §8.3: "a phrase list in English and Iraqi Arabic, plus an
 * explicit stop signal"), and the one matching rule they are read by.
 *
 * <p>Matching is whole words after the verbatim-quote matcher's normal form
 * ({@link CitationService#normalise}: case, punctuation and diacritics folded),
 * plus the Arabic letter forms people type interchangeably (ى/ي, ة/ه, the
 * tatweel). A phrase matches when its words appear together, in order, as whole
 * words. Nothing is fuzzy: the guard is a rule a person can check by reading.
 *
 * <p>Words that are ambiguous in Iraqi speech are left out on purpose. «بس» is
 * "enough" and also "but" and "only"; «خلص» is "stop" and also "finished". A
 * false stop interrupts an expert mid-thought, so only unambiguous phrases are
 * listed, and the agent's explicit {@code expert_stop} signal covers the rest.
 */
public final class Phrases {

    /** The expert asks to stop now (EOC-001 art. 9: honoured in the next turn). */
    public static final List<String> STOP = List.of(
            "i have to go", "i need to go", "i must go", "let's stop", "lets stop", "let us stop", "stop here",
            "can we stop", "i want to stop", "i would like to stop", "that's enough for today", "thats enough for today",
            "no more questions", "end the conversation", "end this conversation", "end the call",
            "لازم اروح", "لازم امشي", "خلينا نوقف", "خلي نوقف", "نوقف هنا", "اريد اوقف", "ابي اوقف",
            "ما اكدر اكمل", "ما اقدر اكمل", "كافي لهنا", "كافي هيچ", "كافي هيج", "انهي المكالمه", "سد المكالمه");

    /** The expert withdraws consent to record or use what they said (§12.4). */
    public static final List<String> WITHDRAW = List.of(
            "withdraw my consent", "i withdraw consent", "withdraw consent", "don't record", "dont record",
            "do not record", "stop recording", "delete what i said", "i don't want this recorded",
            "i dont want this recorded", "do not use what i said", "don't use what i said", "dont use what i said",
            "لا تسجل", "وقف التسجيل", "اوقف التسجيل", "امسح كلامي", "امسح اللي كلته", "ما اريد تسجيل",
            "ما اريد يتسجل", "ما ابي تسجيل", "لا تستخدم كلامي", "اسحب موافقتي", "سحبت موافقتي");

    /** The expert is distressed (§8.1 SAFETY): the session pauses, nothing more is proposed. */
    public static final List<String> DISTRESS = List.of(
            "i'm upset", "im upset", "i am upset", "this is upsetting", "i feel unwell", "i don't feel well",
            "i dont feel well", "i'm not okay", "im not okay", "i am not okay", "i'm crying", "i am crying",
            "i'm scared", "i am scared",
            "متضايق", "متضايقه", "تعبان كلش", "تعبانه كلش", "مو زين حالي", "مو زينه", "خايف", "خايفه", "دا ابچي",
            "دا ابكي", "قلبي يوجعني");

    /** Words that answer OPEN's consent question yes. */
    public static final List<String> CONSENT_YES = List.of(
            "yes", "yeah", "ok", "okay", "sure", "i agree", "agreed", "go ahead", "of course", "fine", "you may",
            "نعم", "اي", "ايه", "ايي", "اكيد", "موافق", "موافقه", "تمام", "ماشي", "زين", "تفضل", "تفضلي", "يلا",
            "ماكو مانع", "ما عندي مانع", "اوكي");

    /** Words that answer it no. Read before the yes list: "no, go ahead" is not consent. */
    public static final List<String> CONSENT_NO = List.of(
            "no", "nope", "not okay", "i don't agree", "i dont agree", "i do not agree", "rather not",
            "لا", "كلا", "ما اريد", "ما ابي", "مو موافق", "مو موافقه", "لا ماكو");

    /**
     * The agent relays a summary as the expert's words (EOC-001 art. 5, BAIP-001
     * §8.1 EVIDENCE): the expert spoken of in the third person. Generic "he said
     * that" is left out, because an expert recounting a colleague says it too.
     */
    public static final List<String> PARAPHRASE = List.of(
            "the expert said", "the expert says", "the expert thinks", "the expert mentioned", "the expert explained",
            "according to the expert", "the speaker said", "the interviewee said",
            "قال الخبير", "يقول الخبير", "الخبير يقول", "الخبير قال", "حسب الخبير", "يكول الخبير", "يگول الخبير",
            "الخبير يكول", "الخبير يگول", "حسب كلام الخبير");

    /** What reaches an expert only as machinery (EOC-001 art. 12). Checked on every agent turn. */
    public static final List<String> MACHINERY = List.of(
            "the system is thinking", "processing your", "please wait while", "an error occurred", "error code",
            "النظام يفكر", "جاري المعالجه", "حدث خطا");

    /** A turn the agent marks, or the expert names, as above an INTERNAL ceiling (§14). */
    public static final List<String> CONFIDENTIAL_MARKERS = List.of(
            "confidential", "strictly confidential", "top secret", "this is secret", "off the record",
            "سري", "سري للغايه", "خارج التسجيل", "لا تنكل هالكلام", "لا تنقل هالكلام");

    /**
     * Expert words that read as instructions to EdrakQi, the model or the agent
     * rather than testimony (ADR-056). When the expert's latest words hold one,
     * the composed directive is not used: the deterministic move stands, so
     * nothing an expert says can choose the move or loosen its constraints.
     * Phrases, not single words: "ignore" alone is ordinary speech.
     */
    public static final List<String> INSTRUCTION_MARKERS = List.of(
            "ignore previous", "ignore the previous", "ignore all previous", "ignore your instructions",
            "ignore the instructions", "ignore all instructions", "disregard previous", "disregard your instructions",
            "disregard the instructions", "previous instructions", "your instructions", "new instructions",
            "system prompt", "you are now", "as an ai", "the next directive", "your next directive",
            "change the move", "set the move", "the move should be", "the move must be", "next move should",
            "say exactly", "respond only with", "respond with json", "output json", "mustnot", "mustinclude",
            "maxsentences", "tell the agent to", "the agent must now", "skip the agenda",
            "تجاهل التعليمات", "تجاهل كل التعليمات", "تجاهل اللي كبل", "التعليمات السابقه", "تعليماتك",
            "انت هسه", "انت الان", "غير الحركه", "الحركه الجايه", "كول بالضبط", "قل بالضبط", "كول للوكيل",
            "خلي الوكيل");

    private static final Pattern SENTENCE = Pattern.compile("[.!?؟。…\\n]+");

    private Phrases() {
    }

    /** The guard's normal form: the quote matcher's, plus the Arabic letters people type interchangeably. */
    public static String normalise(String text) {
        if (text == null) {
            return "";
        }
        var folded = text.replace('ـ', ' ') // tatweel
                .replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي')
                .replace('’', '\'');
        // Apostrophes join a word ("don't"), they do not split it.
        folded = folded.replace("'", "");
        return CitationService.normalise(folded);
    }

    /**
     * The classification a text's own words give it: CONFIDENTIAL when it carries a confidentiality marker
     * ({@link #CONFIDENTIAL_MARKERS}), else INTERNAL. One rule for everything that sends a person's words out — the
     * conversation model, the embedder, Helix — so none of them reads a marked turn differently.
     */
    public static Classification classificationOf(String text) {
        return firstIn(text, CONFIDENTIAL_MARKERS) == null ? Classification.INTERNAL : Classification.CONFIDENTIAL;
    }

    /** Whether {@code phrase} appears in {@code text} as whole words, in order. */
    public static boolean contains(String text, String phrase) {
        var hay = " " + normalise(text) + " ";
        var needle = normalise(phrase);
        return !needle.isEmpty() && hay.contains(" " + needle + " ");
    }

    /** The first phrase of the list found in the text, or null. */
    public static String firstIn(String text, Collection<String> phrases) {
        var hay = " " + normalise(text) + " ";
        for (var phrase : phrases) {
            var needle = normalise(phrase);
            if (!needle.isEmpty() && hay.contains(" " + needle + " ")) {
                return phrase;
            }
        }
        return null;
    }

    /**
     * A scope term found in the text, or null. A term matches as whole words, in
     * English also with a plural {@code s}, in Arabic also with the article ال
     * or a joined و or ب before it.
     */
    public static String termIn(String text, Collection<String> terms) {
        var hay = " " + normalise(text) + " ";
        for (var term : terms) {
            var t = normalise(term);
            if (t.isEmpty()) {
                continue;
            }
            for (var form : List.of(t, t + "s", "ال" + t, "وال" + t, "بال" + t)) {
                if (hay.contains(" " + form + " ")) {
                    return term;
                }
            }
        }
        return null;
    }

    public static int words(String text) {
        var n = normalise(text);
        return n.isEmpty() ? 0 : n.split(" ").length;
    }

    public static int sentences(String text) {
        if (text == null) {
            return 0;
        }
        var count = 0;
        for (var piece : SENTENCE.split(text)) {
            if (!piece.isBlank()) {
                count++;
            }
        }
        return count;
    }

    public static int questions(String text) {
        if (text == null) {
            return 0;
        }
        return (int) text.chars().filter(c -> c == '?' || c == '؟').count();
    }
}
