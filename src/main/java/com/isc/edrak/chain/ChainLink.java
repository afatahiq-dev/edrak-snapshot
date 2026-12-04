package com.isc.edrak.chain;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One link of an experience's manufacturing chain (ADR-100 part D): one thing that happened on the record, when, what
 * it is, and what caused it — by reference only.
 *
 * <p>{@code causedBy} names what this link rests on, each entry one of:
 * <ul>
 *   <li>a public id ({@code PAIN-00000012}, {@code ENR-…}, {@code SUG-…}, {@code PCT-…}, {@code CHA-…}), optionally
 *       pinned to a version with {@code @n} ({@code PAIN-00000012@2}, {@code EXP-00000059@3});</li>
 *   <li>a place in a session: {@code SES-…/e<sequence>} (an event on its log) or {@code SES-…/t:<turnRef>} (one of
 *       its turns);</li>
 *   <li>{@code RULE:<name>}: EdrakQi's own rule, when nothing outside made the link.</li>
 * </ul>
 * The chain's check resolves each one against the chain itself, then the record; one that resolves nowhere is a broken
 * link.
 *
 * <p>{@code summary} is a short line of codes and states, never anyone's words: no quote, no personal name, at most
 * {@value #SUMMARY_MOST} characters ({@link #safe} enforces the shape for every contributor). A link whose record is
 * classified above the reader's clearance is shown with its references and its summary withheld.
 *
 * @param at             when it happened (null when the record does not say; such a link sorts last)
 * @param kind           what it is, one of the constants below or a contributor's own UPPER_SNAKE kind
 * @param ref            the record it is, or the session place it is ({@code SES-…/e12#2} for an agenda's move)
 * @param version        the record's version, when it has one
 * @param summary        codes and states only
 * @param causedBy       what caused it, as above; empty for a root (a session opened, a first version)
 * @param sessionRef     the session it happened in, when it did
 * @param turn           the turn it happened at, when the record says
 * @param actorType      PERSON, AGENT, HELIX, EDRAKQI or SYSTEM: who acted, never who by name
 * @param classification the record's classification, when it has one; null is read as INTERNAL
 */
public record ChainLink(Instant at, String kind, String ref, Long version, String summary, List<String> causedBy,
                        String sessionRef, String turn, String actorType, Classification classification) {

    public static final int SUMMARY_MOST = 160;

    // ── the kinds contributors write today ──
    public static final String SESSION = "SESSION";
    public static final String SESSION_EVENT = "SESSION_EVENT";
    public static final String TURN = "TURN";
    public static final String MOVE = "MOVE";
    public static final String MOVE_RETIRED = "MOVE_RETIRED";
    public static final String PAIN_VERSION = "PAIN_VERSION";
    public static final String PAIN_CONFIRMED = "PAIN_CONFIRMED";
    public static final String PAIN_LINK = "PAIN_LINK";
    public static final String PAIN_HEARD = "PAIN_HEARD";
    public static final String HELIX_ASK = "HELIX_ASK";
    public static final String HELIX_ANSWER = "HELIX_ANSWER";
    public static final String HELIX_SUGGESTION = "HELIX_SUGGESTION";
    public static final String SUGGESTION_OUTCOME = "SUGGESTION_OUTCOME";
    public static final String CONTEST = "CONTEST";
    public static final String CONTEST_RESPONSE = "CONTEST_RESPONSE";
    public static final String CONTEST_DECISION = "CONTEST_DECISION";
    public static final String CORE_RULING = "CORE_RULING";
    public static final String EXPERIENCE_VERSION = "EXPERIENCE_VERSION";
    public static final String EXPERIENCE_CONFIRMED = "EXPERIENCE_CONFIRMED";
    public static final String DECISION_RECORD = "DECISION_RECORD";
    public static final String DECISION = "DECISION";
    public static final String ASSEMBLY_VERSION = "ASSEMBLY_VERSION";
    public static final String GAP = "GAP";
    public static final String GAP_DECIDED = "GAP_DECIDED";
    public static final String GATE_VERDICT = "GATE_VERDICT";
    public static final String BLUEPRINT_VERSION = "BLUEPRINT_VERSION";
    public static final String BUILD_REQUEST = "BUILD_REQUEST";

    // ── the kinds the parallel parts of ADR-100 contribute at integration (A, B, C) ──
    /** Part A: a Helix challenge (SUG-) checked against memory, CHA-. */
    public static final String CHALLENGE_ASSESSMENT = "CHALLENGE_ASSESSMENT";
    /** Part B: a pain reaffirmed, PRA-. */
    public static final String PAIN_REAFFIRMATION = "PAIN_REAFFIRMATION";
    /** Part C: a design alternative considered, DAL-. */
    public static final String DESIGN_ALTERNATIVE = "DESIGN_ALTERNATIVE";

    /** The kinds a blueprint's provenance takes from contributors whenever they are present. */
    public static final Set<String> PROVENANCE_KINDS = Set.of(CHALLENGE_ASSESSMENT, PAIN_REAFFIRMATION, DESIGN_ALTERNATIVE);

    /** Kinds that may stand without a cause: where a chain begins. */
    public static final Set<String> ROOT_KINDS = Set.of(SESSION);
    /** Kinds whose first version may stand without a cause: a pain or an experience first put on the record. */
    public static final Set<String> FIRST_VERSION_ROOTS = Set.of(PAIN_VERSION, EXPERIENCE_VERSION);

    /** Whether this link may stand without a cause. */
    public boolean root() {
        return ROOT_KINDS.contains(kind) || (FIRST_VERSION_ROOTS.contains(kind) && version != null && version == 1L);
    }

    public static final Set<String> ACTOR_TYPES = Set.of("PERSON", "AGENT", "HELIX", "EDRAKQI", "SYSTEM");

    /** A public id, as every part of ADR-100 writes one. */
    public static final Pattern PUBLIC_ID = Pattern.compile("\\b[A-Z]{2,5}-[0-9]{8}\\b");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|“[^”]*”|«[^»]*»|‘[^’]*’|'[^']{3,}'");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

    public ChainLink {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(ref, "ref");
        causedBy = causedBy == null ? List.of()
                : List.copyOf(new LinkedHashSet<>(causedBy.stream().filter(c -> c != null && !c.isBlank())
                .map(String::strip).toList()));
        summary = safe(summary);
        actorType = actorType == null || !ACTOR_TYPES.contains(actorType) ? "SYSTEM" : actorType;
    }

    /** A link with no session, turn or classification. */
    public static ChainLink of(Instant at, String kind, String ref, Long version, String summary, List<String> causedBy,
                               String actorType) {
        return new ChainLink(at, kind, ref, version, summary, causedBy, null, null, actorType, null);
    }

    /** The same link in a session, at a turn. */
    public ChainLink in(String session, String turnRef) {
        return new ChainLink(at, kind, ref, version, summary, causedBy, session, turnRef, actorType, classification);
    }

    /** The same link, classified. */
    public ChainLink classified(Classification c) {
        return new ChainLink(at, kind, ref, version, summary, causedBy, sessionRef, turn, actorType, c);
    }

    /** {@code ref@version}, or the ref alone. */
    public String key() {
        return version == null ? ref : ref + "@" + version;
    }

    /** {@code PAIN-…@2}: a ref pinned to a version; the ref alone when there is none. */
    public static String pinned(String ref, Number version) {
        return ref == null ? null : version == null ? ref : ref + "@" + version.longValue();
    }

    /** {@code SES-…/e12}: an event on a session's log. */
    public static String event(String session, long sequence) {
        return session + "/e" + sequence;
    }

    /** {@code SES-…/t:<turnRef>}: one of a session's turns. */
    public static String turnOf(String session, String turnRef) {
        return session + "/t:" + turnRef;
    }

    /** {@code RULE:<name>}. */
    public static String rule(String name) {
        return "RULE:" + name;
    }

    /** Every public id in a text (evidence lists, refs arrays), in order, once each. */
    public static List<String> refsIn(Object value) {
        var out = new LinkedHashSet<String>();
        if (value != null) {
            var m = PUBLIC_ID.matcher(String.valueOf(value));
            while (m.find()) {
                out.add(m.group());
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * A summary as a chain shows one: quoted words and addresses taken out, whitespace folded, at most
     * {@value #SUMMARY_MOST} characters.
     */
    public static String safe(String summary) {
        if (summary == null) {
            return null;
        }
        var s = QUOTED.matcher(summary).replaceAll("…");
        s = EMAIL.matcher(s).replaceAll("…");
        s = s.replaceAll("\\s+", " ").strip();
        return s.length() <= SUMMARY_MOST ? s : s.substring(0, SUMMARY_MOST - 1) + "…";
    }
}
