package com.isc.edrak.session.unrecorded;

import com.isc.edrak.directed.Phrases;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.unrecorded.UnrecordedWords.Kind;
import com.isc.edrak.session.unrecorded.UnrecordedWords.Quote;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The finder's deterministic reading, for when the model is off, fails, is slow, or may not read the words: cue
 * phrases in English and Arabic, Iraqi speech included, and the sentence of the turn that holds one as the quote.
 *
 * <p>A rule a person can check by reading, as the directed guard's phrase lists are ({@link Phrases}): whole words
 * after the same normal form, an Arabic word also with the article or a joined و, ب, ف or ل before it. The sentence
 * is cut from the turn as it was written, so the quote is always an exact span of it.
 *
 * <p>What a sentence carries, in this order: a wish (I wish, أتمنى) is a SOLUTION; money said together with a cost, a
 * loss or a frequency is a PAIN; paying, cash, credit or debt (دين، آجل، تصريف) is a TRANSACTION_PATTERN; a cost, a
 * wait, a delay, running out or a complaint is a PAIN. Knowledge is left to the model: no phrase tells a fact from an
 * opinion.
 */
final class UnrecordedCues {

    static final List<String> WISH = List.of(
            "i wish", "i would love", "i'd love", "i would like", "i want", "we want", "we need a way", "if only",
            "it would be great", "it would be good", "would be nice", "they should be able",
            "أتمنى", "اتمنى", "نتمنى", "ياريت", "يا ريت", "أريد", "اريد", "نريد", "أريدهم", "اريدهم", "نريدهم", "ابي",
            "بودي", "لو يصير", "اذا يصير");

    static final List<String> PAYING = List.of(
            "pay", "pays", "paid", "paying", "payment", "payments", "cash", "on credit", "credit", "owe", "owes", "owed",
            "owing", "debt", "debts", "indebted", "invoice", "invoices", "installment", "installments",
            "دين", "ديون", "مديون", "مديونه", "مديونين", "بالآجل", "بالاجل", "آجل", "على الحساب", "تصريف", "نقد",
            "نقدا", "كاش", "يدفع", "يدفعون", "ندفع", "تدفع", "دفع", "يسدد", "يسددون", "تسديد", "قسط", "اقساط");

    static final List<String> FREQUENCY = List.of(
            "times a month", "times a week", "times a day", "a month", "a week", "every day", "every week",
            "every month", "per month", "per week", "each month", "each week", "times",
            "كل شهر", "كل اسبوع", "كل يوم", "بالشهر", "بالاسبوع", "باليوم", "مرات", "شهريا");

    static final List<String> COST = List.of(
            "cost", "costs", "costing", "lose", "loses", "losing", "loss", "losses", "lost", "margin", "profit",
            "expensive", "waste", "wasted", "emergency",
            "خساره", "اخسر", "نخسر", "يخسر", "خسرت", "يكلف", "تكلف", "يكلفني", "تكلفني", "تكلفه", "كلفه", "ربح",
            "هامش", "غالي", "طوارئ", "طارئ");

    static final List<String> WAITING = List.of(
            "wait", "waits", "waiting", "waited", "late", "delay", "delays", "delayed", "ran out", "run out",
            "runs out", "out of stock", "stockout", "shortage",
            "ينتظر", "ينتظرون", "تنتظر", "ننتظر", "انتظار", "يتاخر", "يتأخر", "تاخير", "تأخير", "متاخر", "نفد", "نفذ",
            "خلصت", "ماكو بضاعه", "نقص");

    static final List<String> COMPLAINT = List.of(
            "problem", "problems", "headache", "frustrating", "annoying", "difficult", "struggle", "struggling",
            "complain", "complains",
            "مشكله", "مشاكل", "صعب", "تعب", "يتعبني", "متعب", "زهكت", "معاناه");

    /** A sum: three digits or more, digits in thousands, or a word for thousands or dinars. */
    private static final Pattern MONEY = Pattern.compile(
            "(?:^| )(?:\\p{Nd}{3,}|\\p{Nd}+ \\p{Nd}{3}|\\p{Nd}+ ?k|thousand|thousands|dinar|dinars|iqd"
                    + "|الف|آلاف|الاف|تلاف|دينار|دنانير)(?: |$)");

    /** Where a sentence ends: . ! ? ؟ … ؛ or a line break; never a point between two digits (3.5, 25.000). */
    private static final Pattern SENTENCE_END = Pattern.compile("(?:[!?؟…؛\\n]|(?<!\\p{Nd})\\.|\\.(?!\\p{Nd}))+");

    private static final List<String> ARABIC_PREFIXES = List.of("", "و", "ب", "ف", "ل", "ال", "وال", "بال", "فال", "لل");

    private UnrecordedCues() {
    }

    /** What the cues hear in the turns, one finding per sentence that carries something. */
    static List<UnrecordedWords> find(String sessionRef, List<HeardTurn> turns, String domainCode,
                                      String experienceRef) {
        var found = new ArrayList<UnrecordedWords>();
        for (var turn : turns) {
            for (var sentence : sentences(turn.text())) {
                if (sentence.split("\\s+").length < SpokenWords.MINIMUM_WORDS) {
                    continue;
                }
                var heard = classify(sentence);
                if (heard == null) {
                    continue;
                }
                found.add(new UnrecordedWords(sessionRef, heard.kind(), List.of(new Quote(turn.turnRef(), sentence)),
                        heard.gist(), UnrecordedWordsTools.toolFor(heard.kind()), experienceRef, domainCode));
            }
        }
        return found;
    }

    record Heard(Kind kind, String gist) {
    }

    /** What one sentence carries, or null. */
    static Heard classify(String sentence) {
        var hay = " " + Phrases.normalise(sentence) + " ";
        var wish = first(hay, WISH);
        if (wish != null) {
            return new Heard(Kind.SOLUTION, "The person said what they wish for («" + wish + "»): a solution in their words.");
        }
        var money = MONEY.matcher(hay.strip()).find();
        var cost = first(hay, COST);
        var often = first(hay, FREQUENCY);
        if (money && (cost != null || often != null)) {
            return new Heard(Kind.PAIN, "The person put a price on a pain («" + (cost != null ? cost : often)
                    + "», with the sum they named).");
        }
        var paying = first(hay, PAYING);
        if (paying != null) {
            return new Heard(Kind.TRANSACTION_PATTERN, "The person described how money changes hands («" + paying
                    + "»): a transaction pattern in their words.");
        }
        var felt = cost != null ? cost : first(hay, WAITING);
        felt = felt != null ? felt : first(hay, COMPLAINT);
        if (felt != null) {
            return new Heard(Kind.PAIN, "The person described a pain («" + felt + "»).");
        }
        return null;
    }

    /** The turn's sentences, each exactly as written, trimmed of the spaces around it. */
    static List<String> sentences(String text) {
        var out = new ArrayList<String>();
        if (text == null) {
            return out;
        }
        var m = SENTENCE_END.matcher(text);
        var at = 0;
        while (m.find()) {
            add(out, text.substring(at, m.end()));
            at = m.end();
        }
        add(out, text.substring(at));
        return out;
    }

    private static void add(List<String> out, String piece) {
        var s = piece.strip();
        if (!s.isEmpty()) {
            out.add(s);
        }
    }

    /** The first cue found in the normalised sentence, or null. */
    static String first(String hay, List<String> cues) {
        for (var cue : cues) {
            var needle = Phrases.normalise(cue);
            if (needle.isEmpty()) {
                continue;
            }
            var arabic = needle.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC);
            for (var prefix : arabic ? ARABIC_PREFIXES : List.of("")) {
                if (hay.contains(" " + prefix + needle + " ")) {
                    return cue;
                }
            }
        }
        return null;
    }
}
