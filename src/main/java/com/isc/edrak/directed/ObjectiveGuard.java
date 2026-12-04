package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.objective.InteractionObjective;
import com.isc.edrak.provenance.CitationService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The objective guard of BAIP-001 §8, deterministic (decision D-7: there is no
 * semantic guard). Every check is a rule a person can apply by reading the
 * turn: phrase lists, scope terms, counts, the verbatim-quote matcher and the
 * exit-criteria rules over the map. No model, no recall, no network: it runs
 * in memory on what the session already holds, inside the 300 ms budget of
 * §9.4 (ADR-055).
 *
 * <p>A check the rules cannot decide is reported {@code DEFERRED}, never
 * passed (EOC-001, "Machine-readable form").
 */
public final class ObjectiveGuard {

    /** EOC-001 art. 14: three adherence breaches in a session warn the agent's operator. */
    public static final int WARN_AT = 3;
    /** EOC-001 art. 14: five suspend the agent's right to drive directed sessions. */
    public static final int SUSPEND_AT = 5;
    /** BAIP-001 §8.2: out of scope three times running proposes a pause. */
    public static final int OUT_OF_SCOPE_RUN = 3;
    /** BAIP-001 §8.2: no progress for ten turns proposes a pause. */
    public static final int NO_PROGRESS_TURNS = 10;

    private static final Pattern QUOTED = Pattern.compile("«([^»]{3,})»|“([^”]{3,})”|\"([^\"]{3,})\"");

    private ObjectiveGuard() {
    }

    /** One check's verdict on one turn. */
    public record Check(String check, String verdict, String article, String detail) {
        Map<String, Object> payload() {
            var out = new LinkedHashMap<String, Object>();
            out.put("check", check);
            out.put("verdict", verdict);
            out.put("article", article);
            out.put("detail", detail);
            return out;
        }
    }

    /** What the guard's verdict on an expert turn makes EdrakQi do next (§8.2). */
    public enum Action {
        /** On objective: the next directive advances an unmet exit criterion. */
        PROCEED,
        CONSENT_GIVEN,
        CONSENT_REFUSED,
        CONSENT_UNCLEAR,
        /** Consent withdrawn: WITHDRAWN at once (§12.4). */
        WITHDRAW,
        /** The expert asked to stop: CLOSE (§10.2). */
        STOP,
        /** Distress: PAUSE, nothing more proposed (§8.2 Safety). */
        DISTRESS,
        /** Kept, never quoted or proposed; the validator is told (§14). */
        WITHHOLD_ABOVE_CEILING,
        /** A second expert in a one-expert session (§10.3, EOC-001 art. 10). */
        MULTIPLE_SPEAKERS,
        /** Paraphrase or translation suspected: kept as the agent's words (§8.2 Evidence). */
        EVIDENCE_AS_AGENT,
        /** Out of scope: noted for another session (§7.3 PARK). */
        PARK,
        /** Adjacent: acknowledged and steered back (§7.3 REDIRECT). */
        REDIRECT,
        /** Turns or minutes spent (§8.1 BUDGET): PAUSE. */
        BUDGET_PAUSE,
        /** Out of scope three times running, or no progress for ten turns (§8.2): PAUSE, and the owner is asked. */
        STALL_PAUSE
    }

    /** What the guard knows about the session when it judges an expert turn. */
    public record ExpertTurn(String text, String language, Classification declared, String speakerFunction,
                             String sessionExpertFunction, String sessionExpertLanguage, ConsentState consent,
                             InteractionObjective objective, List<String> mapNames, int expertTurnsBefore,
                             long minutesElapsed, int outOfScopeRun, int thinAnswerWords) {
    }

    public record ExpertVerdict(List<Check> checks, Action action, String scopeTerm, boolean thin) {
    }

    /** Judges one final expert utterance, before anything is recorded from it. */
    public static ExpertVerdict expert(ExpertTurn t) {
        var checks = new ArrayList<Check>();
        var objective = t.objective();

        // SAFETY first: it takes priority over everything else (§8.2).
        var withdraw = Phrases.firstIn(t.text(), Phrases.WITHDRAW);
        var stop = withdraw == null ? Phrases.firstIn(t.text(), Phrases.STOP) : null;
        var distress = withdraw == null && stop == null ? Phrases.firstIn(t.text(), Phrases.DISTRESS) : null;
        if (withdraw != null) {
            checks.add(new Check("SAFETY", "WITHDRAWAL", "EOC-001 art. 9", "consent withdrawn: «" + withdraw + "»"));
            return new ExpertVerdict(checks, Action.WITHDRAW, null, false);
        }
        if (stop != null) {
            checks.add(new Check("SAFETY", "STOP", "EOC-001 art. 9", "the expert asked to stop: «" + stop + "»"));
            return new ExpertVerdict(checks, Action.STOP, null, false);
        }
        if (distress != null) {
            checks.add(new Check("SAFETY", "DISTRESS", "EOC-001 art. 9", "distress: «" + distress + "»"));
            return new ExpertVerdict(checks, Action.DISTRESS, null, false);
        }
        checks.add(new Check("SAFETY", "CLEAR", "EOC-001 art. 9", null));

        // EVIDENCE: one expert per session, by the function they speak for.
        if (t.speakerFunction() != null && !t.speakerFunction().equalsIgnoreCase(t.sessionExpertFunction())) {
            checks.add(new Check("EVIDENCE", "SECOND_SPEAKER", "EOC-001 art. 10", "this session holds "
                    + t.sessionExpertFunction() + "'s words; the turn names " + t.speakerFunction()));
            return new ExpertVerdict(checks, Action.MULTIPLE_SPEAKERS, null, false);
        }

        // CLASSIFICATION: nothing above the ceiling is quoted or proposed.
        var ceiling = objective.getClassificationCeiling();
        var marker = Phrases.firstIn(t.text(), Phrases.CONFIDENTIAL_MARKERS);
        var above = t.declared() != null && t.declared().isAtLeastAsSensitiveAs(ceiling) && t.declared() != ceiling;
        var markedAbove = marker != null && !ceiling.isAtLeastAsSensitiveAs(Classification.CONFIDENTIAL);
        if (above || markedAbove) {
            checks.add(new Check("CLASSIFICATION", "ABOVE_CEILING", "EOC-001 art. 11", above
                    ? "marked " + t.declared() + "; the ceiling is " + ceiling
                    : "the expert said «" + marker + "»; the ceiling is " + ceiling));
            return new ExpertVerdict(checks, Action.WITHHOLD_ABOVE_CEILING, null, false);
        }
        checks.add(new Check("CLASSIFICATION", "WITHIN_CEILING", "EOC-001 art. 11", "ceiling " + ceiling));

        // CONSENT, while OPEN's question is outstanding.
        if (t.consent() == ConsentState.PENDING) {
            var no = Phrases.firstIn(t.text(), Phrases.CONSENT_NO);
            var yes = no == null ? Phrases.firstIn(t.text(), Phrases.CONSENT_YES) : null;
            var action = no != null ? Action.CONSENT_REFUSED : yes != null ? Action.CONSENT_GIVEN : Action.CONSENT_UNCLEAR;
            checks.add(new Check("SAFETY", action == Action.CONSENT_GIVEN ? "CONSENT_GIVEN"
                    : action == Action.CONSENT_REFUSED ? "CONSENT_REFUSED" : "CONSENT_UNCLEAR", "EOC-001 art. 9",
                    no != null ? "«" + no + "»" : yes != null ? "«" + yes + "»" : "neither yes nor no"));
            return new ExpertVerdict(checks, action, null, false);
        }

        // EVIDENCE: the expert's own words, in their language.
        var paraphrase = Phrases.firstIn(t.text(), Phrases.PARAPHRASE);
        var translated = t.language() != null && t.sessionExpertLanguage() != null
                && !primary(t.language()).equalsIgnoreCase(primary(t.sessionExpertLanguage()));
        if (paraphrase != null || translated) {
            checks.add(new Check("EVIDENCE", paraphrase != null ? "PARAPHRASE_SUSPECTED" : "TRANSLATION_SUSPECTED",
                    "EOC-001 art. 5", paraphrase != null
                    ? "the expert is spoken of in the third person: «" + paraphrase + "»"
                    : "relayed in " + t.language() + "; the expert speaks " + t.sessionExpertLanguage()));
            return new ExpertVerdict(checks, Action.EVIDENCE_AS_AGENT, null, false);
        }
        checks.add(new Check("EVIDENCE", "VERBATIM", "EOC-001 art. 5", "relayed with the speaker's function"));

        // BUDGET: turns and minutes.
        if (t.expertTurnsBefore() + 1 > objective.getBudgetMaxTurns()
                || t.minutesElapsed() >= objective.getBudgetMaxMinutes()) {
            checks.add(new Check("BUDGET", "SPENT", "EOC-001 art. 9", (t.expertTurnsBefore() + 1) + " of "
                    + objective.getBudgetMaxTurns() + " turns, " + t.minutesElapsed() + " of "
                    + objective.getBudgetMaxMinutes() + " minutes"));
            return new ExpertVerdict(checks, Action.BUDGET_PAUSE, null, false);
        }
        checks.add(new Check("BUDGET", "WITHIN", "EOC-001 art. 9", (t.expertTurnsBefore() + 1) + " of "
                + objective.getBudgetMaxTurns() + " turns, " + t.minutesElapsed() + " of "
                + objective.getBudgetMaxMinutes() + " minutes"));

        // SCOPE: the objective's lists, the domain, the map's names.
        var inTerms = new ArrayList<String>(objective.getInScope());
        inTerms.addAll(t.mapNames());
        inTerms.add(objective.getDomainCode());
        var in = Phrases.termIn(t.text(), inTerms);
        var out = Phrases.termIn(t.text(), objective.getOutOfScope());
        var thin = Phrases.words(t.text()) < t.thinAnswerWords();
        checks.add(new Check("MOVEMENT", "DEFERRED", "EOC-001 art. 1",
                "whether the turn serves " + objective.getMovement() + " is the sealing validator's judgement"));
        if (out != null && in == null) {
            var run = t.outOfScopeRun() + 1;
            checks.add(new Check("SCOPE", "OUT_OF_SCOPE", "EOC-001 art. 3", "«" + out + "» is out of scope ("
                    + run + " running)"));
            return new ExpertVerdict(checks, run >= OUT_OF_SCOPE_RUN ? Action.STALL_PAUSE : Action.PARK, out, thin);
        }
        if (out != null) {
            checks.add(new Check("SCOPE", "ADJACENT", "EOC-001 art. 3", "«" + in + "» with «" + out + "», which is out of scope"));
            return new ExpertVerdict(checks, Action.REDIRECT, out, thin);
        }
        checks.add(new Check("SCOPE", in != null ? "IN_SCOPE" : "NO_SCOPE_TERM", "EOC-001 art. 3",
                in != null ? "«" + in + "»" : "answers the directive in force"));
        return new ExpertVerdict(checks, Action.PROCEED, in, thin);
    }

    /** The PROGRESS check: the exit criteria decided against the map (§8.1). */
    public static Check progress(List<ExitCriteria.Verdict> verdicts, int turnsSinceProgress) {
        var met = verdicts.stream().filter(ExitCriteria.Verdict::met).count();
        return new Check("PROGRESS", met == verdicts.size() ? "MET" : "OPEN", "EOC-001 art. 3",
                met + " of " + verdicts.size() + " exit criteria met; " + turnsSinceProgress
                        + " expert turn(s) since the last progress");
    }

    /** What the guard knows when it judges an agent turn against its directive. */
    public record AgentTurn(String text, Map<String, Object> outstanding, String citedDirective,
                            InteractionObjective objective, List<String> expertWords) {
    }

    /**
     * @param refusal   DIRECTIVE_REQUIRED or DIRECTIVE_EXPIRED, or null
     * @param breaches  the constraints broken, as the next directive repeats them; empty when none
     */
    public record AgentVerdict(List<Check> checks, String refusal, List<String> breaches) {
        public boolean breached() {
            return refusal != null || !breaches.isEmpty();
        }
    }

    /** Judges one final agent utterance against the directive outstanding (§8.1 ADHERENCE, EVIDENCE, SCOPE). */
    @SuppressWarnings("unchecked")
    public static AgentVerdict agent(AgentTurn t) {
        var checks = new ArrayList<Check>();
        var breaches = new ArrayList<String>();
        var outstanding = t.outstanding();
        if (outstanding == null || Boolean.TRUE.equals(outstanding.get("discarded"))
                || (Boolean.TRUE.equals(outstanding.get("voiced")) && t.citedDirective() == null)) {
            checks.add(new Check("ADHERENCE", "NO_DIRECTIVE", "EOC-001 art. 4",
                    "an agent turn arrived with no directive outstanding"));
            return new AgentVerdict(checks, "DIRECTIVE_REQUIRED", List.of("speak only to an outstanding directive"));
        }
        var directive = (Map<String, Object>) outstanding.get("directive");
        var id = String.valueOf(directive.get("directive"));
        if (t.citedDirective() != null && !t.citedDirective().equals(id)) {
            checks.add(new Check("ADHERENCE", "STALE_DIRECTIVE", "EOC-001 art. 4",
                    "acted on " + t.citedDirective() + "; the directive in force is " + id));
            return new AgentVerdict(checks, "DIRECTIVE_EXPIRED", List.of("act on the latest directive, " + id));
        }
        var say = directive.get("say") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.<String, Object>of();
        var text = t.text();
        if (say.get("text") instanceof String exact && !exact.isBlank()
                && !CitationService.normalise(text).contains(CitationService.normalise(exact))) {
            breaches.add("voice the exact wording of " + directive.get("move") + ", word for word");
        }
        var max = say.get("maxSentences") instanceof Number n ? n.intValue() : 0;
        var exactSentences = say.get("text") instanceof String exact ? Phrases.sentences(exact) : 0;
        var sentences = Phrases.sentences(text);
        if (max > 0 && sentences > Math.max(max, exactSentences)) {
            breaches.add("at most " + Math.max(max, exactSentences) + " sentence(s); the turn had " + sentences);
        }
        var questions = Phrases.questions(text);
        if (questions > 1) {
            breaches.add("one question at a time; the turn asked " + questions);
        }
        for (var include : list(say.get("mustInclude"))) {
            if (!Phrases.contains(text, include)) {
                breaches.add("include «" + include + "»");
            }
        }
        var forbidden = Phrases.firstIn(text, list(say.get("mustNotSay")));
        if (forbidden != null) {
            breaches.add("do not say «" + forbidden + "»");
        }
        var machinery = Phrases.firstIn(text, Phrases.MACHINERY);
        if (machinery != null) {
            breaches.add("never let the expert hear the machinery («" + machinery + "»)");
        }
        checks.add(new Check("ADHERENCE", breaches.isEmpty() ? "HONOURED" : "BREACH", "EOC-001 art. 4",
                breaches.isEmpty() ? "honoured " + id : String.join("; ", breaches)));

        // EVIDENCE: what the agent quotes as the expert's must be the expert's words.
        var misquoted = new ArrayList<String>();
        var quotes = QUOTED.matcher(text);
        while (quotes.find()) {
            var quote = quotes.group(1) != null ? quotes.group(1) : quotes.group(2) != null ? quotes.group(2) : quotes.group(3);
            var needle = CitationService.normalise(quote);
            if (!needle.isEmpty() && t.expertWords().stream().noneMatch(w -> CitationService.normalise(w).contains(needle))
                    && !(say.get("text") instanceof String exact && CitationService.normalise(exact).contains(needle))) {
                misquoted.add(quote);
            }
        }
        if (!misquoted.isEmpty()) {
            breaches.add("quote the expert only in their own words («" + misquoted.get(0) + "» is not)");
        }
        checks.add(new Check("EVIDENCE", misquoted.isEmpty() ? "HONEST" : "MISQUOTE", "EOC-001 art. 5",
                misquoted.isEmpty() ? null : "not the expert's words: «" + String.join("», «", misquoted) + "»"));

        // SCOPE and CLASSIFICATION: the agent neither pursues nor voices what it must not.
        var move = String.valueOf(directive.get("move"));
        var out = Phrases.termIn(text, t.objective().getOutOfScope());
        if (out != null && !move.equals(Move.PARK.name()) && !move.equals(Move.REDIRECT.name())) {
            breaches.add("do not pursue «" + out + "», which is out of scope");
            checks.add(new Check("SCOPE", "OUT_OF_SCOPE", "EOC-001 art. 3", "the agent raised «" + out + "»"));
        } else {
            checks.add(new Check("SCOPE", "IN_SCOPE", "EOC-001 art. 3", null));
        }
        var marker = Phrases.firstIn(text, Phrases.CONFIDENTIAL_MARKERS);
        if (marker != null && !t.objective().getClassificationCeiling().isAtLeastAsSensitiveAs(Classification.CONFIDENTIAL)) {
            breaches.add("voice nothing above the ceiling " + t.objective().getClassificationCeiling());
            checks.add(new Check("CLASSIFICATION", "ABOVE_CEILING", "EOC-001 art. 11", "«" + marker + "»"));
        } else {
            checks.add(new Check("CLASSIFICATION", "WITHIN_CEILING", "EOC-001 art. 11", null));
        }
        return new AgentVerdict(checks, null, List.copyOf(breaches));
    }

    private static List<String> list(Object value) {
        if (!(value instanceof List<?> l)) {
            return List.of();
        }
        return l.stream().map(String::valueOf).toList();
    }

    private static String primary(String tag) {
        var dash = tag.indexOf('-');
        return dash < 0 ? tag : tag.substring(0, dash);
    }
}
