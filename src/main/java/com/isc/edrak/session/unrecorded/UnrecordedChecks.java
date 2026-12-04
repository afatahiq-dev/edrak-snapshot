package com.isc.edrak.session.unrecorded;

import com.isc.edrak.directed.Phrases;
import com.isc.edrak.session.unrecorded.UnrecordedWords.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The deterministic checks every finding passes, the model's and the cues' alike, after three readings went wrong on
 * the live wire in SES-00000995 (22 October 2026). Each is a rule a person can check by reading the words:
 *
 * <ol>
 *   <li><strong>A remark about the conversation is not a finding.</strong> «انت ما عندك اتصال بإدراكي» ("don't you
 *       have a connection to EdrakQi?") was heard as KNOWLEDGE. A short quote that names the assistant or the system
 *       itself, or asks for a question again, is dropped.</li>
 *   <li><strong>A gist never says who the speaker is unless they did.</strong> «خبير سلامة الغذاء و أحياناً هي الجهة
 *       المصنعة», said of who sets food-safety limits, got the gist "They are a food safety expert". A gist that
 *       gives the speaker an identity or a role, when none of the quotes says «أنا…» or "I am…", is replaced by a
 *       plain one.</li>
 *   <li><strong>A rule for the system being designed is a SOLUTION, not a PAIN.</strong> «شغله ما ينتظر» ("its work
 *       doesn't wait") was heard as a PAIN. A PAIN whose words say the thing does not wait, or carries on, or must do
 *       something, is what the person wants of the system: a SOLUTION, with its tool.</li>
 * </ol>
 */
final class UnrecordedChecks {

    /** The assistant, EdrakQi and its agents, the call: words about the conversation, not about the trade. */
    static final List<String> ABOUT_THE_CONVERSATION = List.of(
            "edrakqi", "edrak", "ادراكي", "ادراك كيو", "labeeb", "لبيب", "nawaar", "نوار", "chatgpt", "the assistant",
            "the bot", "the ai", "البوت", "the call", "this call", "المكالمه", "repeat the question",
            "say that again", "what do you mean", "i didn't understand", "i did not understand", "can you hear me",
            "عيد السؤال", "اعيد السؤال", "عيدلي السؤال", "اعد السؤال", "ما فهمت السؤال", "شنو قصدك", "شتقصد",
            "شنو تقصد", "تسمعني", "تسمعوني");
    /** Past this many words a quote says more than a remark about the conversation. */
    static final int REMARK_WORDS = 12;

    /** The speaker naming themselves: only then may a gist say who they are. */
    static final List<String> SELF = List.of("انا", "اني", "احنا", "نحن", "i am", "im", "we are", "my job",
            "my work", "شغلي", "وظيفتي");

    /** A gist that says what the speaker is: "They are a …", "The person is the …", "He works as …". */
    private static final Pattern IDENTITY = Pattern.compile("(?i)\\b(they|the person|the speaker|the customer|"
            + "the expert|the interviewee|he|she)\\s+(is|are|was|were|works as|work as|is working as)\\s+(a|an|the)\\b");

    /** The thing does not wait or stop: a rule set for the system, not a hurt. Negated waiting is never a wait. */
    static final List<String> RULE = List.of(
            "ما ينتظر", "ما تنتظر", "لا ينتظر", "لا تنتظر", "ما يوقف", "ما يتوقف", "لا يتوقف", "ما يتاخر", "لا يتاخر",
            "بدون انتظار", "بلا انتظار", "doesnt wait", "does not wait", "wont wait", "never waits",
            "without waiting", "no waiting", "doesnt stop", "does not stop", "never stops");
    /**
     * The system, said with what it must do or that it carries on. Its words alone are not enough: «النظام ما يشتغل»
     * ("the system doesn't work") is a pain with the system they have.
     */
    static final List<String> THE_SYSTEM = List.of("النظام", "المنصه", "التطبيق", "البرنامج", "the system",
            "the platform", "the app");
    static final List<String> MUST = List.of("لازم", "يجب", "must", "should", "has to", "needs to");
    static final List<String> CARRIES_ON = List.of("يكمل", "يستمر", "يكمل شغله", "carries on", "keeps going",
            "keeps working", "continues");
    static final List<String> NOT = List.of("ما", "لا", "مو", "مش", "not", "doesnt", "dont", "cant", "never");

    private UnrecordedChecks() {
    }

    /** The findings, each checked: remarks dropped, identities taken out of gists, rules for the system made SOLUTIONs. */
    static List<UnrecordedWords> checked(List<UnrecordedWords> found) {
        var out = new ArrayList<UnrecordedWords>();
        for (var w : found) {
            if (w.quotes().isEmpty() || w.quotes().stream().allMatch(q -> remark(q.text()))) {
                continue;
            }
            var kind = w.kind() == Kind.PAIN && w.quotes().stream().allMatch(q -> rule(q.text())) ? Kind.SOLUTION
                    : w.kind();
            var gist = kind != w.kind() ? plain(kind)
                    : attributesIdentity(w.gist(), w.quotes()) ? plain(kind) : w.gist();
            out.add(kind == w.kind() && gist == w.gist() ? w : new UnrecordedWords(w.sessionPublicId(), kind,
                    w.quotes(), gist, kind == w.kind() ? w.tool() : UnrecordedWordsTools.toolFor(kind),
                    w.experienceRef(), w.domainCode()));
        }
        return out;
    }

    /** A short quote about the conversation or the system itself, not about the person's trade. */
    static boolean remark(String quote) {
        return quote != null && Phrases.words(quote) <= REMARK_WORDS
                && UnrecordedCues.first(" " + Phrases.normalise(quote) + " ", ABOUT_THE_CONVERSATION) != null;
    }

    /** A rule the person sets for what they are designing: it does not wait, carries on, or must. */
    static boolean rule(String quote) {
        if (quote == null) {
            return false;
        }
        var hay = " " + Phrases.normalise(quote) + " ";
        if (UnrecordedCues.first(hay, UnrecordedCues.COST) != null) {
            return false;
        }
        if (UnrecordedCues.first(hay, RULE) != null) {
            return true;
        }
        return UnrecordedCues.first(hay, THE_SYSTEM) != null && (UnrecordedCues.first(hay, MUST) != null
                || UnrecordedCues.first(hay, CARRIES_ON) != null && UnrecordedCues.first(hay, NOT) == null);
    }

    /** Whether the gist says who the speaker is while no quote has them say so of themselves. */
    static boolean attributesIdentity(String gist, List<UnrecordedWords.Quote> quotes) {
        if (gist == null || !IDENTITY.matcher(gist).find()) {
            return false;
        }
        return quotes.stream().noneMatch(q -> UnrecordedCues.first(" " + Phrases.normalise(q.text()) + " ", SELF)
                != null);
    }

    /** A gist that says only what kind of thing the words carry. */
    static String plain(Kind kind) {
        return switch (kind) {
            case PAIN -> "The person described something that goes wrong or hurts, in their words.";
            case TRANSACTION_PATTERN -> "The person described how value changes hands, in their words.";
            case SOLUTION -> "The person said how they want it to work: a requirement, in their words.";
            case KNOWLEDGE -> "The person said how something in their trade or area works, in their words.";
        };
    }
}
