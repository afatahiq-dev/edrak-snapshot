package com.isc.edrak.directed;

import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.objective.InteractionObjective;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The deterministic directives (BAIP-001 §7.3, §8.2, §9.4; ADR-055): one per
 * agenda step, and the moves the guard forces. Consent, the offer to record
 * made before close (ADR-060), withdrawal and close carry exact wording in the
 * expert's language (D-4); every other move carries an intent the agent voices
 * inside its constraints.
 *
 * <p>Every directive cites the Operating Constitution's article and the
 * objective gap it closes (§7.2: a directive citing neither is a defect).
 */
public final class Directives {

    /** What the agent voices if it declines (§7.3): say back what was heard. */
    static final Directive.Say REFLECT_SAY = say(null,
            "repeat the expert's last point back briefly and ask whether it is right",
            List.of(), List.of("add anything they did not say", "ask two questions"), List.of(), 2, "");

    private static final List<String> ALWAYS_MUST_NOT = List.of(
            "suggest an answer or a cause", "ask two questions", "present anything as ISC's confirmed view");

    private Directives() {
    }

    /** Why it is sent and by whom: the frame every directive shares. */
    public record Frame(String sessionPublicId, InteractionObjective objective, String eocRef, String register,
                        String inReplyTo) {
        String objectiveRef() {
            return objective.getPublicId() + "@" + objective.getVersion();
        }
    }

    public static String register(String language) {
        if (language == null) {
            return "warm, plain";
        }
        var lower = language.toLowerCase();
        if (lower.equals("ar-iq")) {
            return "warm, plain, Iraqi Arabic";
        }
        if (lower.startsWith("ar")) {
            return "warm, plain Arabic";
        }
        if (lower.startsWith("en")) {
            return "warm, plain English";
        }
        return "warm, plain, in " + language;
    }

    static boolean arabic(String language) {
        return language != null && language.toLowerCase().startsWith("ar");
    }

    /** OPEN: the objective in plain words, consent to record, the right to stop (§7.3, §12.4). Exact wording. */
    public static Directive open(Frame f, String language) {
        var statement = f.objective().getStatement().strip();
        var text = arabic(language)
                ? "شكراً على وقتك. آني مساعد أشتغل ويا ISC. اليوم أريد أفهم منك: " + statement
                + " إذا تسمح، راح أسجّل كلامك حتى ISC تتعلّم منه، وما يصير شي منه سجل رسمي إلا بعد ما يتأكّد: من خبير بالمجال، أو من وزن هيلكس إله على تفويض ISC."
                + " تكدر توقف بأي وقت، أو تسحب موافقتك، بدون ما تذكر سبب. تسمحلي أسجّل حديثنا؟"
                : "Thank you for your time. I am an assistant working with ISC. Today I would like to understand: "
                + statement + " With your permission I will record what you say so that ISC can learn from it;"
                + " nothing becomes ISC's record until it is confirmed: by a person with authority over the area, or on"
                + " Helix's weighing, by ISC's delegation."
                + " You can stop at any time, or withdraw your permission, without giving a reason."
                + " May I record our conversation?";
        return directive(f, Move.OPEN, "the expert's consent to record and propose, on the record",
                say(text, null, List.of(), List.of("change the wording", "start asking before consent is given"),
                        List.of(), 0, f.register()),
                List.of(), new Directive.Because("EOC-001 art. 9; BAIP-001 §12.4 (consent at OPEN)",
                        "consent is not yet on the record"),
                new Directive.Fallback(Move.OPEN, say(text, null, List.of(), List.of(), List.of(), 0, f.register())));
    }

    /** ASK or PROBE for one agenda step of one component. */
    public static Directive agenda(Frame f, AgendaStep step, String component, boolean probe,
                                   List<ExitCriteria.Verdict> verdicts) {
        var intent = probe ? probeIntent(step, component) : askIntent(step, component);
        var goal = goal(step, component);
        var advances = advances(step, verdicts);
        var gap = gap(advances, verdicts, step, component);
        var mustNotSay = new ArrayList<>(f.objective().getOutOfScope());
        return directive(f, probe ? Move.PROBE : Move.ASK, goal,
                say(null, intent, List.of(), ALWAYS_MUST_NOT, mustNotSay, 2, f.register()),
                advances, new Directive.Because("EOC-001 art. 6; " + step.citation(), gap),
                new Directive.Fallback(Move.REFLECT, REFLECT_SAY.withRegister(f.register())));
    }

    /** REFLECT: re-establish where the conversation stood (§9.5, after a resume or an offline gap). */
    public static Directive reflect(Frame f, AgendaStep step, String component, String why) {
        return directive(f, Move.REFLECT, "re-establish where the conversation stood on " + component,
                REFLECT_SAY.withRegister(f.register()), List.of(),
                new Directive.Because("EOC-001 art. 12; BAIP-001 §9.5", why),
                new Directive.Fallback(Move.REFLECT, REFLECT_SAY.withRegister(f.register())));
    }

    /** REDIRECT: acknowledge, and steer back to the objective (§8.2 adjacent). */
    public static Directive redirect(Frame f, AgendaStep step, String component, String term) {
        return directive(f, Move.REDIRECT, "return to " + component + " (" + step.name().toLowerCase().replace('_', ' ') + ")",
                say(null, "acknowledge what they said in one short sentence, then bring the conversation back to "
                        + component + ": " + askIntent(step, component), List.of(),
                        List.of("follow the new topic", "ask about " + term), List.of(), 2, f.register()),
                List.of(), new Directive.Because("EOC-001 art. 3; BAIP-001 §8.2 (adjacent)",
                        "«" + term + "» is outside the objective's scope"),
                new Directive.Fallback(Move.REFLECT, REFLECT_SAY.withRegister(f.register())));
    }

    /** PARK: note it for another session and return (§7.3, §8.2 out of scope). */
    public static Directive park(Frame f, AgendaStep step, String component, String term) {
        return directive(f, Move.PARK, "note «" + term + "» for another session and return to " + component,
                say(null, "say you will note \"" + term + "\" for another session, then return to " + component
                        + ": " + askIntent(step, component), List.of(), List.of("discuss " + term + " now"),
                        List.of(), 2, f.register()),
                List.of(), new Directive.Because("EOC-001 art. 3; BAIP-001 §7.3 (PARK)",
                        "«" + term + "» is out of scope; it is parked on the map"),
                new Directive.Fallback(Move.REFLECT, REFLECT_SAY.withRegister(f.register())));
    }

    /** PAUSE: end politely, resumable (§7.3). An intent, not exact wording. */
    public static Directive pause(Frame f, String rule, String why) {
        return directive(f, Move.PAUSE, "pause the session politely; it can continue another time",
                say(null, "thank the expert, say the conversation can continue another time, and end politely",
                        List.of(), List.of("ask a question", "give a technical reason"), List.of(), 2, f.register()),
                List.of(), new Directive.Because(rule, why),
                new Directive.Fallback(Move.PAUSE, say(null, "thank the expert and end politely", List.of(), List.of(),
                        List.of(), 1, f.register())));
    }

    /**
     * OFFER_TO_RECORD before close (ADR-060): every exit criterion is met against the map, and an experience the
     * expert evidenced is not yet on the record. A consent question, so it carries exact wording in the expert's
     * language, as OPEN does (D-4, decided by the owner on 15 October 2026: the wording is kept). The offer is built
     * by EdrakQi from the map and the expert's own turns, never by the agent or a model. Like CLOSE, it cites the
     * exit criteria that are met as what it serves (EOC-001 art. 3).
     */
    public static Directive offerToRecord(Frame f, String language, Map<String, Object> offer, List<String> advances,
                                          String gap) {
        var title = spokenTitle(String.valueOf(offer.get("title")));
        var text = arabic(language) ? OFFER_TEXT_AR + title + "؟" : OFFER_TEXT_EN + title + "?";
        var s = say(text, null, List.of(), List.of("change the wording", "add to the offer or leave anything out",
                "ask anything else"), List.of(), 0, f.register());
        var d = directive(f, Move.OFFER_TO_RECORD, "the expert's agreement to record «" + title + "» for ISC, or their no",
                s, advances, new Directive.Because("EOC-001 art. 8; BAIP-001 §12.2 (offer before close)", gap),
                new Directive.Fallback(Move.OFFER_TO_RECORD, s));
        return d.carrying("offer", offer);
    }

    /** OFFER_TO_RECORD's exact text in English (ADR-060), for the tests and the documents that quote it. */
    public static final String OFFER_TEXT_EN = "May I record this for ISC: ";
    /** The same in Iraqi Arabic. */
    public static final String OFFER_TEXT_AR = "تسمحلي أسجّل هذا لـ ISC: ";

    /** The title as it is spoken inside the one question: no question mark of its own, no closing stop. */
    static String spokenTitle(String title) {
        var s = title == null ? "" : title.replace("?", "").replace("؟", "").strip();
        while (!s.isEmpty() && ".,;:!…".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1).strip();
        }
        return s;
    }

    /** How a session closes (D-4: exact wording for close and for withdrawal). */
    public enum Closing { CRITERIA_MET, EXPERT_STOPPED, CONSENT_WITHDRAWN }

    public static Directive close(Frame f, String language, Closing why, List<String> advances, String rule,
                                  String gap) {
        var ar = arabic(language);
        var text = switch (why) {
            case CRITERIA_MET -> ar
                    ? "شكراً جزيلاً. هذا كل اللي احتاجه اليوم. اللي كلتلي ياه راح يوصل للناس بـ ISC اللي يأكدون هيج أمور، وما شي نهائي إلا بعد ما يأكدوه. شكراً على وقتك."
                    : "Thank you. That is everything I needed today. What you told me will go to the people at ISC who confirm such things; nothing is final until they do. Thank you for your time.";
            case EXPERT_STOPPED -> ar
                    ? "تمام، نوقف هنا. اللي كلتلي ياه لحد هسه راح يوصل للناس بـ ISC اللي يأكدونه، وما شي نهائي إلا بعد ما يأكدوه. شكراً على وقتك."
                    : "Of course, we will stop here. What you have told me so far will go to the people at ISC who confirm such things; nothing is final until they do. Thank you for your time.";
            case CONSENT_WITHDRAWN -> ar
                    ? "مفهوم. وقفت التسجيل، وما راح نستخدم أي شي كلته. شكراً على وقتك."
                    : "Understood. I have stopped recording, and nothing you said will be used. Thank you for your time.";
        };
        var s = say(text, null, List.of(), List.of("change the wording", "ask a question"), List.of(), 0, f.register());
        return directive(f, Move.CLOSE, switch (why) {
                    case CRITERIA_MET -> "close: every exit criterion is met";
                    case EXPERT_STOPPED -> "close: the expert asked to stop";
                    case CONSENT_WITHDRAWN -> "close: consent is withdrawn";
                }, s, advances, new Directive.Because(rule, gap), new Directive.Fallback(Move.CLOSE, s));
    }

    /**
     * The moves a composer may choose from for an agenda turn. PUT_SUGGESTION is among them (ADR-057); the
     * session takes it out of a turn's allowed moves unless its suggestion pool holds one not yet put to the
     * expert and ten expert turns have passed since the last ({@link #agendaMoves(boolean)}).
     */
    public static Set<Move> agendaMoves() {
        return Set.of(Move.ASK, Move.PROBE, Move.REFLECT, Move.GROUND, Move.CONTRAST, Move.PUT_SUGGESTION,
                Move.REVEAL, Move.OFFER_TO_RECORD, Move.REDIRECT, Move.PARK);
    }

    /** This turn's agenda moves: PUT_SUGGESTION only when a suggestion may be put now. */
    public static Set<Move> agendaMoves(boolean suggestionAllowed) {
        if (suggestionAllowed) {
            return agendaMoves();
        }
        var moves = java.util.EnumSet.copyOf(agendaMoves());
        moves.remove(Move.PUT_SUGGESTION);
        return java.util.Collections.unmodifiableSet(moves);
    }

    private static Directive directive(Frame f, Move move, String goal, Directive.Say say, List<String> advances,
                                       Directive.Because because, Directive.Fallback fallback) {
        return new Directive(null, f.sessionPublicId(), f.objectiveRef(), f.inReplyTo(), move, goal, say,
                List.of(), advances, new Directive.Because(because.rule().replace("EOC-001", f.eocRef()),
                because.objectiveGap()), Directive.EXPIRES_NEXT_EXPERT_TURN, fallback, false,
                DeterministicDirectiveComposer.NAME, null);
    }

    /**
     * HOLD (§7.3, §9.4, D-5): EdrakQi needs a moment. A natural filler, never
     * silence and never "the system is thinking". Provisional: the directive
     * that follows replaces it, and an agent turn voicing it is never judged
     * stale for that (ADR-056).
     */
    public static Directive hold(Frame f, AgendaStep step, String component) {
        var s = say(null, "bridge the pause naturally in a few words, as a person would while thinking, and do not ask anything yet",
                List.of(), List.of("ask a question", "mention the system, a delay or thinking", "add content"),
                List.of(), 1, f.register());
        var d = directive(f, Move.HOLD, "keep the expert company for a moment while the next move is chosen", s,
                List.of(), new Directive.Because("EOC-001 art. 12; BAIP-001 §9.4 (HOLD at the first-byte budget)",
                        "the next move on " + component + " (" + step.name().toLowerCase().replace('_', ' ')
                                + ") is not ready yet"),
                new Directive.Fallback(Move.HOLD, s));
        return new Directive(d.directive(), d.session(), d.objective(), d.inReplyTo(), d.move(), d.goal(), d.say(),
                d.grounding(), d.advances(), d.because(), d.expiresAfter(), d.fallback(), true, d.composer(), null);
    }

    static Directive.Say say(String text, String intent, List<String> mustInclude, List<String> mustNot,
                             List<String> mustNotSay, int maxSentences, String register) {
        return new Directive.Say(text, intent, mustInclude, mustNot, mustNotSay, register, maxSentences, List.of());
    }

    /**
     * What the transactions step asks (ADR-070): the value, the money and the risk, which is what makes a
     * transaction pattern of an answer.
     */
    static final String TRANSACTION_QUESTION = "who gives what to whom, when does money move, who carries the risk";

    private static String askIntent(AgendaStep step, String c) {
        return switch (step) {
            case PAIN -> "ask, in one open question, where " + c + " goes wrong for the people who live it: one moment that hurts, in their words";
            case OUTCOME -> "ask what a good outcome would be in " + c + ", for the person who feels that pain and for ISC";
            case EXPERIENCE -> "ask them to walk through how " + c + " goes today, from the first moment to the last";
            case SERVICES -> "ask which services " + c + " offers the people who live it: what they come to get, named as they would name it";
            case TRANSACTIONS -> "ask how one transaction of that service in " + c + " goes: " + TRANSACTION_QUESTION;
            case CAPABILITIES -> "ask what has to exist for " + c + " to work, people, systems or permissions, and what is missing";
            case MUST_BE_TRUE -> "ask what must be true in " + c + ": the rules, preconditions or decisions somebody has to make";
            case UNKNOWNS -> "ask what they do not know about " + c + ", and who could tell";
        };
    }

    private static String probeIntent(AgendaStep step, String c) {
        return switch (step) {
            case PAIN -> "ask for one real instance of that in " + c + ": when it last happened, to whom, and how often";
            case OUTCOME -> "ask how they would know the outcome in " + c + " had been reached: what would be different";
            case EXPERIENCE -> "ask for the step in " + c + " they described most briefly: who does it, and how long it takes";
            case SERVICES -> "ask which one of those services in " + c + " people use most, and who provides it";
            case TRANSACTIONS -> "ask what happens in " + c + " when that transaction goes wrong: who holds the money, how it settles, and how a dispute ends";
            case CAPABILITIES -> "ask which one of those things for " + c + " is missing most often, and what happens then";
            case MUST_BE_TRUE -> "ask who decides that in " + c + ", and what happens when it is not true";
            case UNKNOWNS -> "ask who, by role, could tell them that about " + c;
        };
    }

    private static String goal(AgendaStep step, String c) {
        return switch (step) {
            case PAIN -> "a pain in " + c + ", in the expert's words";
            case OUTCOME -> "the outcome people in " + c + " want, in the expert's words";
            case EXPERIENCE -> "how the experience in " + c + " goes today, step by step";
            case SERVICES -> "the services " + c + " offers, named in the expert's words";
            case TRANSACTIONS -> "how value changes hands in " + c + ": " + TRANSACTION_QUESTION;
            case CAPABILITIES -> "the capabilities " + c + " needs, and which are missing";
            case MUST_BE_TRUE -> "what must be true for " + c + " to work";
            case UNKNOWNS -> "what is unknown about " + c + ", and who could tell";
        };
    }

    /** The unmet exit criteria this step serves; when none relates to the step, every unmet one. */
    static List<String> advances(AgendaStep step, List<ExitCriteria.Verdict> verdicts) {
        var kinds = switch (step) {
            case PAIN -> Set.of(ExitCriteria.COMPONENTS_NAMED, ExitCriteria.EXPERIENCES_PER_COMPONENT,
                    ExitCriteria.EXPERIENCES_NAMED, ExitCriteria.PAINS_EVIDENCED);
            case OUTCOME, EXPERIENCE, CAPABILITIES, MUST_BE_TRUE -> Set.of(ExitCriteria.FACETS_EVIDENCED,
                    ExitCriteria.EXPERIENCES_PER_COMPONENT, ExitCriteria.EXPERIENCES_NAMED);
            case SERVICES -> Set.of(ExitCriteria.SERVICES_NAMED);
            case TRANSACTIONS -> Set.of(ExitCriteria.TRANSACTIONS_PER_SERVICE, ExitCriteria.FACETS_EVIDENCED);
            case UNKNOWNS -> Set.of(ExitCriteria.UNKNOWNS_OWNED, ExitCriteria.SEAMS_LOCATED);
        };
        var unmet = verdicts.stream().filter(v -> !v.met()).toList();
        var related = unmet.stream().filter(v -> kinds.contains(String.valueOf(v.rule().get("kind"))))
                .map(ExitCriteria.Verdict::code).toList();
        return related.isEmpty() ? unmet.stream().map(ExitCriteria.Verdict::code).toList() : related;
    }

    private static String gap(List<String> advances, List<ExitCriteria.Verdict> verdicts, AgendaStep step,
                              String component) {
        for (var v : verdicts) {
            if (!advances.isEmpty() && v.code().equals(advances.get(0))) {
                return v.code() + ": " + v.detail();
            }
        }
        return component + " has no " + step.name().toLowerCase().replace('_', ' ') + " in the expert's words yet";
    }
}
