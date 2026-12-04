package com.isc.edrak.alternative;

import com.isc.edrak.common.Classification;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.decision.RecordDecisionCommand;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.OwnProposals;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * An experience's design alternatives, compared on the record (V159; ADR-100 part C; Architecture's required
 * demonstration, step 7: "EdrakQi develops the desired human outcome and compares experience-design alternatives").
 *
 * <p>Each alternative ({@code DAL-}) is one named design option — "announce surplus and lock up", "scheduled pickup" —
 * with the outcome it targets, the records it rests on (SOL-, TXP-, ASM-), the capabilities it needs (each marked
 * registered in ISC's register or not), and what caused it (SUG- ALTERNATIVE suggestions, pain versions, KN-…).
 * Its comparisons are append-only rounds: which confirmed pain version it answers, which facets it covers and leaves
 * open, the gaps it would create, the constitutional requirements it touches. When new evidence changes the pain, a new
 * round says so; the earlier one stays as it was.
 *
 * <p>EdrakQi, an agent or a person files an alternative; only a person chooses one or sets it aside, with a reason,
 * with authority over the experience's areas and never over their own proposal. Choosing is recorded as a decision
 * (DEC-) naming the options set aside. Only the one who filed an alternative withdraws it, while it is PROPOSED: so
 * EdrakQi takes back its own stale drafts and never anyone else's.
 */
@Service
public class DesignAlternatives {

    public static final String OBJECT = "DESIGN_ALTERNATIVE";
    public static final String ACTION_PROPOSED = "DESIGN_ALTERNATIVE_PROPOSED";
    public static final String ACTION_COMPARED = "DESIGN_ALTERNATIVE_COMPARED";
    public static final String ACTION_CHOSEN = "DESIGN_ALTERNATIVE_CHOSEN";
    public static final String ACTION_SET_ASIDE = "DESIGN_ALTERNATIVE_SET_ASIDE";
    /** ADR-103 G: a CHOSEN design approved again on its newest comparison round. */
    public static final String ACTION_REAPPROVED = "DESIGN_ALTERNATIVE_REAPPROVED";
    public static final String ACTION_WITHDRAWN = "DESIGN_ALTERNATIVE_WITHDRAWN";

    public static final String TITLE_PREFIX = "Design chosen: ";
    static final Set<String> BASES = Set.of("ASSEMBLY", "SOLUTION", "HELIX_ALTERNATIVE", "PERSON");
    static final Set<String> LIVE = Set.of("PROPOSED", "CHOSEN");

    /**
     * A capability the design needs (audit C-1, goal §6.3). {@code registered} is true only when it is <em>available</em>:
     * a register row a person of ISC confirmed (an ISC capability, or a builder block ISC confirmed) and not retired,
     * {@code CapabilityStandings.Status#guaranteed}. A row only proposed, a builder's announcement, a retired row, a
     * declared gap or an unknown reference is not available, whatever the register holds. {@code status} is how the
     * register stands on it ({@code CapabilityStandings.Status}); null on an alternative filed before V167.
     */
    public record Capability(String ref, boolean registered, String status) {

        public Capability(String ref, boolean registered) {
            this(ref, registered, null);
        }
    }

    /** A gap ISC holds a promise for: an ACCEPTED GAP-, or a builder's announcement of the block (C-1). */
    public static final String PROMISED = "PROMISED";
    /** A gap nothing answers: no capability that stands, no accepted GAP-, no announcement (C-1). */
    public static final String MISSING = "MISSING";

    /**
     * A gap the option would bring: the capability, the GAP- filed for it in the experience (open or accepted), if
     * any; whether it is {@link #PROMISED} or {@link #MISSING}; and how the register stands on it. A promise is never
     * an available capability (goal §6.3): it is a gap, named as a promise. {@code kind} and {@code status} are null
     * on a round written before V167.
     */
    public record Gap(String capability, String standing, String kind, String status) {

        public Gap(String capability, String standing) {
            this(capability, standing, null, null);
        }
    }

    /**
     * A constitutional requirement the option touches, whether confirmed evidence meets it for the version, and the
     * facets the requirement expects that this option leaves open (C-6): the evidence is the experience's, what the
     * option leaves open is its own. {@code leavesOpen} is null on a round written before V167.
     */
    public record Requirement(String tag, boolean met, List<String> leavesOpen) {

        public Requirement(String tag, boolean met) {
            this(tag, met, null);
        }
    }

    /**
     * The comparison dimensions of one option (C-7; goal §6.2 "cost, complexity, and experience friction",
     * "uncertainty and unresolved risks", "expected human outcomes"). Each value is derived from the option's own
     * record; where the record gives no basis it is null and the note says {@value #NOT_ASSESSED} and why. Nothing
     * is estimated.
     */
    public record Dimensions(Friction friction, Complexity complexity, Uncertainty uncertainty, OutcomeFit outcome,
                             PrimaryPain primaryPain) {
    }

    /** The steps a person goes through, the parties taking part, and the deliberate actions the steps cost. */
    public record Friction(Integer steps, Integer parties, Integer interactionCost, String note) {
    }

    /** The capabilities it composes, the gaps among them, and how many of those gaps are promises. */
    public record Complexity(Integer capabilities, Integer gaps, Integer promised, String note) {
    }

    /** The facets it leaves open, and the promises it rests on that nothing has resolved yet, named. */
    public record Uncertainty(Integer openFacets, Integer unresolvedPromises, List<String> promises, String note) {
    }

    /** The outcome (OUT-) it targets, by the confirmed link (OPL-) to the pain version it answers. */
    public record OutcomeFit(String outcomeRef, String linkRef, String note) {
    }

    /**
     * The pain the option answers and why that one (C-9): {@code basis} is {@link #CORE_RULING} when a person ruled it
     * core ({@code ruling} is the PCR-), else {@link #NO_CORE_RULING}.
     */
    public record PrimaryPain(String painRef, Long painVersion, String basis, String ruling) {
    }

    public static final String CORE_RULING = "CORE_RULING";
    public static final String NO_CORE_RULING = "NO_CORE_RULING";
    public static final String NOT_ASSESSED = "not assessed";

    /**
     * @param capabilitiesAssessed whether the option's capabilities were assessed at all (C-4): false for a design that
     *                             names none by its nature (a Helix alternative); null for a round before V167
     * @param dimensions           its comparison dimensions (C-7); null for a round before V167
     */
    public record Comparison(int round, String painRef, Long painVersion, long experienceVersion,
                             List<String> facetsCovered, List<String> facetsOpen, List<Gap> gaps,
                             List<Requirement> constitutional, String summary, List<String> causedBy,
                             String comparedBy, Instant comparedAt, Boolean capabilitiesAssessed,
                             Dimensions dimensions) {
    }

    /**
     * Whether a design of {@code basis} carries capabilities that can be assessed (C-4). A Helix alternative is an
     * explanation of the pain, not a design: it names no capability, so "it needs no capability ISC lacks" would be
     * true of it only because nothing was asked. The gate's DESIGN_GAPS check reads the same rule.
     */
    public static boolean capabilitiesAssessed(String basis) {
        return !"HELIX_ALTERNATIVE".equals(basis);
    }

    /** Whether an alternative's newest comparison answers its pain as confirmed now, and if not, why (C-10). */
    public record Currency(boolean current, String why) {
    }

    /**
     * C-10: the newest comparison of an alternative against the version of its pain confirmed now. A round answering
     * an older wording, or none while one is confirmed now, is not current: a person choosing on it decides on facts
     * that have moved. A pain with no confirmed version now is no newer wording, so it does not make a round stale.
     */
    public static Currency currency(Comparison latest, Long confirmedNow) {
        if (latest == null) {
            return new Currency(false, "it was never compared");
        }
        if (latest.painRef() == null || confirmedNow == null) {
            return new Currency(true, latest.painRef() == null ? "it answers no pain"
                    : latest.painRef() + " has no confirmed version now");
        }
        if (latest.painVersion() == null) {
            return new Currency(false, "round " + latest.round() + " was compared before " + latest.painRef() + "@"
                    + confirmedNow + " was confirmed");
        }
        if (!latest.painVersion().equals(confirmedNow)) {
            return new Currency(false, "round " + latest.round() + " answers " + latest.painRef() + "@"
                    + latest.painVersion() + "; " + latest.painRef() + "@" + confirmedNow + " is confirmed now");
        }
        return new Currency(true, "round " + latest.round() + " answers " + latest.painRef() + "@" + confirmedNow);
    }

    public record Alternative(String ref, String experienceRef, String name, String description, String basis,
                              String basisKey, String outcomeRef, String outcomeText, String painRef,
                              List<String> restsOn, List<Capability> capabilities, List<String> causedBy,
                              List<String> areaCodes, String classification, String state, String proposedBy,
                              String proposedByType, Instant proposedAt, String decidedBy, Instant decidedAt,
                              String decisionReason, String decisionRef, List<Comparison> comparisons) {

        /** The newest comparison; null when none was made. */
        public Comparison latest() {
            return comparisons == null || comparisons.isEmpty() ? null : comparisons.getLast();
        }

        /**
         * The comparison round a person decided on: the last one made at or before the decision. The engine keeps
         * comparing a CHOSEN alternative as the pain is worded anew; those later rounds are not what was chosen.
         * Undecided, the newest round; null when none was made.
         */
        public Comparison decidedOn() {
            Comparison on = null;
            for (var c : comparisons == null ? List.<Comparison>of() : comparisons) {
                if (madeBy(c.comparedAt(), decidedAt)) {
                    on = c;
                }
            }
            return on;
        }

        public boolean live() {
            return LIVE.contains(state);
        }
    }

    /**
     * One alternative to file. {@code classification} is the most sensitive of its sources (the solution, the Helix
     * suggestion, the assembly it copies words from); null when it has none of its own. It is filed at the most
     * sensitive of that and the experience's.
     */
    public record NewAlternative(String name, String description, String basis, String basisKey, String outcomeRef,
                                 String outcomeText, String painRef, List<String> restsOn, List<Capability> capabilities,
                                 List<String> causedBy, Classification classification) {

        public NewAlternative(String name, String description, String basis, String basisKey, String outcomeRef,
                              String outcomeText, String painRef, List<String> restsOn, List<Capability> capabilities,
                              List<String> causedBy) {
            this(name, description, basis, basisKey, outcomeRef, outcomeText, painRef, restsOn, capabilities, causedBy,
                    null);
        }
    }

    /**
     * Whether a comparison made at {@code comparedAt} stands at a decision made at {@code decidedAt}: made at or
     * before it, or nothing is decided yet. The blueprint and the manufacturing chain both read the round decided on
     * with it.
     */
    public static boolean madeBy(Instant comparedAt, Instant decidedAt) {
        return decidedAt == null || comparedAt == null || !comparedAt.isAfter(decidedAt);
    }

    /** The more sensitive of two classifications; a null one is ignored. */
    public static Classification mostSensitive(Classification a, Classification b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAtLeastAsSensitiveAs(b) ? a : b;
    }

    /**
     * Whether {@code caller} may read the alternative: cleared for its classification, and — unless the caller reads
     * proposals — only a person's decision (CHOSEN or SET_ASIDE), never a draft still PROPOSED or one withdrawn.
     */
    public static boolean readableBy(Alternative a, CallerIdentity caller) {
        return caller.mayRead(Classification.valueOf(a.classification()))
                && ("CHOSEN".equals(a.state()) || "SET_ASIDE".equals(a.state()) || caller.mayReadProposals());
    }

    public record NewComparison(String painRef, Long painVersion, long experienceVersion, List<String> facetsCovered,
                                List<String> facetsOpen, List<Gap> gaps, List<Requirement> constitutional,
                                String summary, List<String> causedBy, Boolean capabilitiesAssessed,
                                Dimensions dimensions) {

        /** A round that says nothing of its assessment or dimensions (as a person's own comparison did before V167). */
        public NewComparison(String painRef, Long painVersion, long experienceVersion, List<String> facetsCovered,
                             List<String> facetsOpen, List<Gap> gaps, List<Requirement> constitutional,
                             String summary, List<String> causedBy) {
            this(painRef, painVersion, experienceVersion, facetsCovered, facetsOpen, gaps, constitutional, summary,
                    causedBy, null, null);
        }
    }

    /** One experience's alternatives, live first, each with its comparisons in order. */
    public record OfExperience(String experienceRef, String chosen, List<Alternative> alternatives) {
    }

    private final JdbcTemplate jdbc;
    private final AuthorityService authority;
    private final AuditService audit;
    private final Clock clock;
    private final ObjectMapper json;
    private final ObjectProvider<OwnProposals> ownProposals;
    private final ObjectProvider<DecisionService> decisions;

    public DesignAlternatives(JdbcTemplate jdbc, AuthorityService authority, AuditService audit, Clock clock,
                              ObjectMapper json, ObjectProvider<OwnProposals> ownProposals,
                              ObjectProvider<DecisionService> decisions) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
        this.ownProposals = ownProposals;
        this.decisions = decisions;
    }

    // ── filing and comparing ──────────────────────────────────────────────

    /**
     * Files one alternative for the experience with its first comparison. Idempotent on the basis: while one live
     * alternative of the experience stands on the same basis key it is returned unchanged.
     */
    @Transactional
    public Alternative file(String experienceRef, NewAlternative a, NewComparison first, CallerIdentity caller) {
        requirePropose(caller, ACTION_PROPOSED);
        if (a == null || a.name() == null || a.name().isBlank()) {
            throw new IllegalArgumentException("An alternative needs a name: what the design option is called.");
        }
        var basis = a.basis() == null ? "PERSON" : a.basis().strip().toUpperCase(Locale.ROOT);
        if (!BASES.contains(basis)) {
            throw new IllegalArgumentException("basis is one of " + BASES + ".");
        }
        var causes = Refs.causes(a.causedBy());
        var experience = experience(experienceRef);
        var key = a.basisKey() == null || a.basisKey().isBlank() ? basis + ":" + a.name().strip() : a.basisKey().strip();
        var standing = jdbc.queryForList("SELECT public_id FROM design_alternative WHERE experience_id = ? "
                + "AND basis_key = ? AND state IN ('PROPOSED', 'CHOSEN')", String.class, experience.id(), key);
        if (!standing.isEmpty()) {
            return require(standing.getFirst());
        }
        // Its name and description may carry its sources' words: it is never filed below them.
        var classification = mostSensitive(Classification.valueOf(experience.classification()), a.classification());
        var id = UUID.randomUUID();
        var ref = Refs.next(jdbc, "DAL", "design_alternative_public_id_seq");
        var now = clock.instant();
        jdbc.update("INSERT INTO design_alternative (id, public_id, experience_id, experience_ref, name, description, "
                        + "basis, basis_key, outcome_ref, outcome_text, pain_ref, rests_on, capabilities, caused_by, "
                        + "area_codes, classification, state, proposed_by, proposed_by_type, proposed_at) VALUES "
                        + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, 'PROPOSED', ?, ?, ?)",
                id, ref, experience.id(), experience.ref(), a.name().strip(),
                a.description() == null ? "" : a.description().strip(), basis, key, a.outcomeRef(), a.outcomeText(),
                a.painRef(), arr(a.restsOn()), json.writeValueAsString(a.capabilities() == null ? List.of()
                        : a.capabilities()), causes.toArray(String[]::new), experience.areas().toArray(String[]::new),
                classification.name(), caller.subject(), OutcomePainLinks.type(caller), Timestamp.from(now));
        audit.recordAllowed(caller, ACTION_PROPOSED, OBJECT, id, ref, null, OutcomePainLinks.detail(
                "experience", experience.ref(), "name", a.name().strip(), "basis", basis, "basisKey", key,
                "restsOn", a.restsOn(), "causedBy", causes, "classification", classification.name()));
        if (first != null) {
            appendComparison(id, ref, first, caller);
        }
        return require(ref);
    }

    /** A new comparison round of the alternative: never an overwrite of the one before. */
    @Transactional
    public Alternative compare(String ref, NewComparison c, CallerIdentity caller) {
        requirePropose(caller, ACTION_COMPARED);
        var id = idOf(ref);
        appendComparison(id, ref.strip().toUpperCase(Locale.ROOT), c, caller);
        return require(ref);
    }

    private void appendComparison(UUID id, String ref, NewComparison c, CallerIdentity caller) {
        var causes = Refs.causes(c.causedBy());
        var round = jdbc.queryForObject("SELECT coalesce(max(round), 0) + 1 FROM design_alternative_comparison "
                + "WHERE alternative_id = ?", Integer.class, id);
        jdbc.update("INSERT INTO design_alternative_comparison (id, alternative_id, round, pain_ref, pain_version, "
                        + "experience_version, facets_covered, facets_open, gaps, constitutional, summary, caused_by, "
                        + "compared_by, compared_at, capabilities_assessed, dimensions) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb)",
                UUID.randomUUID(), id, round, c.painRef(), c.painVersion(), c.experienceVersion(),
                arr(c.facetsCovered()), arr(c.facetsOpen()),
                json.writeValueAsString(c.gaps() == null ? List.of() : c.gaps()),
                json.writeValueAsString(c.constitutional() == null ? List.of() : c.constitutional()),
                c.summary() == null ? "" : c.summary(), causes.toArray(String[]::new), caller.subject(),
                Timestamp.from(clock.instant()), c.capabilitiesAssessed(),
                c.dimensions() == null ? "{}" : json.writeValueAsString(c.dimensions()));
        audit.recordAllowed(caller, ACTION_COMPARED, OBJECT, id, ref, null, OutcomePainLinks.detail("round", round,
                "pain", c.painRef(), "painVersion", c.painVersion(), "experienceVersion", c.experienceVersion(),
                "causedBy", causes));
    }

    // ── a person's acts ───────────────────────────────────────────────────

    /**
     * PROPOSED → CHOSEN by a person with authority over the experience's areas, with a reason. The alternative chosen
     * before, if any, is set aside by the same act; the choice is recorded as a decision (DEC-) naming the options not
     * chosen.
     */
    @Transactional
    public Alternative choose(String ref, String reason, CallerIdentity caller) {
        // The experience's alternatives are locked before anything is read or written: a concurrent withdrawal, or a
        // second choice, waits — and is then refused here — instead of leaving a decision with nothing chosen.
        lockExperienceOf(ref);
        var alt = decidable(ref, ACTION_CHOSEN, reason, caller);
        if (!"PROPOSED".equals(alt.state())) {
            throw new IllegalStateException(alt.ref() + " is " + alt.state() + "; only a PROPOSED alternative is "
                    + "chosen.");
        }
        refuseStaleComparison(alt);
        var now = Timestamp.from(clock.instant());
        var others = live(alt.experienceRef()).stream().filter(o -> !o.ref().equals(alt.ref())).toList();
        for (var o : others) {
            if ("CHOSEN".equals(o.state())) {
                jdbc.update("UPDATE design_alternative SET state = 'SET_ASIDE', decided_by = ?, decided_by_function = ?, "
                                + "decided_at = ?, decision_reason = ? WHERE public_id = ? AND state = 'CHOSEN'",
                        caller.subject(), caller.function(), now, alt.ref() + " was chosen instead: " + reason.strip(),
                        o.ref());
                audit.recordAllowed(caller, ACTION_SET_ASIDE, OBJECT, idOf(o.ref()), o.ref(), null,
                        Map.of("reason", alt.ref() + " was chosen instead", "experience", alt.experienceRef()));
            }
        }
        String decisionRef = null;
        var service = decisions.getIfAvailable();
        if (service != null) {
            var alternatives = new ArrayList<Map<String, Object>>();
            for (var o : others) {
                var m = new LinkedHashMap<String, Object>();
                m.put("option", o.name() + " (" + o.ref() + ")");
                m.put("reason", "not chosen: " + reason.strip());
                alternatives.add(m);
            }
            var c = alt.latest();
            var context = "The design alternatives of " + alt.experienceRef() + " compared on the record"
                    + (c == null || c.painRef() == null ? "" : ", against " + c.painRef()
                    + (c.painVersion() == null ? "" : " v" + c.painVersion())) + ": "
                    + String.join("; ", live(alt.experienceRef()).stream().map(o -> o.ref() + " " + o.name()).toList())
                    + ".";
            var decision = service.record(new RecordDecisionCommand(TITLE_PREFIX + alt.name(), context,
                    "Build " + alt.experienceRef() + " as " + alt.ref() + " “" + alt.name() + "”.",
                    reason.strip(), alternatives, c == null ? null : "Leaves open: "
                    + (c.facetsOpen().isEmpty() ? "nothing" : String.join(", ", c.facetsOpen())) + ".",
                    alt.experienceRef(), List.of(), alt.areaCodes(), Classification.valueOf(alt.classification()),
                    caller.function(), LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC), null), caller);
            decisionRef = decision.getPublicId();
        }
        var chosen = jdbc.update("UPDATE design_alternative SET state = 'CHOSEN', decided_by = ?, "
                        + "decided_by_function = ?, decided_at = ?, decision_reason = ?, decision_ref = ? "
                        + "WHERE public_id = ? AND state = 'PROPOSED'",
                caller.subject(), caller.function(), now, reason.strip(), decisionRef, alt.ref());
        if (chosen != 1) {
            // Unreachable while the row is locked; if it ever is, nothing of this act stands.
            throw new IllegalStateException(alt.ref() + " is no longer PROPOSED; nothing was chosen.");
        }
        audit.recordAllowed(caller, ACTION_CHOSEN, OBJECT, idOf(alt.ref()), alt.ref(), null, OutcomePainLinks.detail(
                "experience", alt.experienceRef(), "reason", reason.strip(), "decision", decisionRef,
                "over", others.stream().map(Alternative::ref).toList()));
        return require(alt.ref());
    }

    /**
     * A CHOSEN design approved again on its newest comparison round, by a person with authority over the experience's
     * areas, with a reason (ADR-103 G, audit D-3). The engine compares a chosen design again as the pain is worded
     * anew; the gate judges that newest round, and manufacturing completes only when a person chose the design on the
     * round judged. This is how a person does: the decision is recorded anew (a PROPOSED DEC- for this round, which
     * supersedes the one before and which a second person confirms, as every decision), and the round decided on
     * becomes the newest. Refused when the newest round is already the one decided on, or the design was never
     * compared.
     */
    @Transactional
    public Alternative reapprove(String ref, String reason, CallerIdentity caller) {
        lockExperienceOf(ref);
        var alt = decidable(ref, ACTION_REAPPROVED, reason, caller);
        if (!"CHOSEN".equals(alt.state())) {
            throw new IllegalStateException(alt.ref() + " is " + alt.state() + "; only a CHOSEN alternative is approved "
                    + "again. Choose it instead.");
        }
        var newest = alt.latest();
        if (newest == null) {
            throw new IllegalStateException(alt.ref() + " was never compared; there is no round to approve it on.");
        }
        refuseStaleComparison(alt);
        var on = alt.decidedOn();
        if (on != null && on.round() == newest.round()) {
            throw new IllegalStateException(alt.ref() + " is already chosen on round " + newest.round()
                    + ", its newest; nothing to approve again.");
        }
        var now = clock.instant();
        String decisionRef = null;
        var service = decisions.getIfAvailable();
        if (service != null) {
            var context = "Design " + alt.ref() + " of " + alt.experienceRef() + " was chosen on round "
                    + (on == null ? "none" : on.round()) + (alt.decisionRef() == null ? "" : " (" + alt.decisionRef() + ")")
                    + "; EdrakQi compared it again as round " + newest.round()
                    + (newest.painRef() == null ? "" : ", against " + newest.painRef()
                    + (newest.painVersion() == null ? "" : " v" + newest.painVersion())) + ".";
            String supersedes = null;
            if (alt.decisionRef() != null && jdbc.queryForObject("SELECT count(*) FROM decision_record "
                    + "WHERE public_id = ?", Long.class, alt.decisionRef()) > 0) {
                supersedes = alt.decisionRef();
            }
            var decision = service.record(new RecordDecisionCommand(TITLE_PREFIX + alt.name() + " (round "
                    + newest.round() + ")", context,
                    "Build " + alt.experienceRef() + " as " + alt.ref() + " “" + alt.name() + "”, as compared in round "
                    + newest.round() + ".", reason.strip(), List.of(), "Leaves open: "
                    + (newest.facetsOpen().isEmpty() ? "nothing" : String.join(", ", newest.facetsOpen())) + ".",
                    alt.experienceRef(), List.of(), alt.areaCodes(), Classification.valueOf(alt.classification()),
                    caller.function(), LocalDate.ofInstant(now, ZoneOffset.UTC), supersedes), caller);
            decisionRef = decision.getPublicId();
        }
        // The round decided on is the last one made at or before the decision: deciding now makes it the newest.
        var n = jdbc.update("UPDATE design_alternative SET decided_by = ?, decided_by_function = ?, decided_at = ?, "
                        + "decision_reason = ?, decision_ref = ? WHERE public_id = ? AND state = 'CHOSEN'",
                caller.subject(), caller.function(), Timestamp.from(now), reason.strip(), decisionRef, alt.ref());
        if (n != 1) {
            throw new IllegalStateException(alt.ref() + " is no longer CHOSEN; nothing was approved again.");
        }
        audit.recordAllowed(caller, ACTION_REAPPROVED, OBJECT, idOf(alt.ref()), alt.ref(), null, OutcomePainLinks.detail(
                "experience", alt.experienceRef(), "reason", reason.strip(), "round", newest.round(),
                "previousRound", on == null ? null : on.round(), "decision", decisionRef,
                "previousDecision", alt.decisionRef(), "previouslyDecidedBy", alt.decidedBy()));
        return require(alt.ref());
    }

    /** PROPOSED or CHOSEN → SET_ASIDE by a person with authority over the experience's areas, with a reason. */
    @Transactional
    public Alternative setAside(String ref, String reason, CallerIdentity caller) {
        lockExperienceOf(ref);
        var alt = decidable(ref, ACTION_SET_ASIDE, reason, caller);
        if (!alt.live()) {
            throw new IllegalStateException(alt.ref() + " is " + alt.state() + "; only a live alternative is set aside.");
        }
        jdbc.update("UPDATE design_alternative SET state = 'SET_ASIDE', decided_by = ?, decided_by_function = ?, "
                        + "decided_at = ?, decision_reason = ? WHERE public_id = ? AND state IN ('PROPOSED', 'CHOSEN')",
                caller.subject(), caller.function(), Timestamp.from(clock.instant()), reason.strip(), alt.ref());
        audit.recordAllowed(caller, ACTION_SET_ASIDE, OBJECT, idOf(alt.ref()), alt.ref(), null,
                Map.of("reason", reason.strip(), "experience", alt.experienceRef()));
        return require(alt.ref());
    }

    /**
     * PROPOSED → WITHDRAWN by the one who filed it, with a reason: how EdrakQi takes back a draft whose basis no
     * longer stands. Empty when it is not theirs or no longer PROPOSED: nothing a person decided is touched.
     */
    @Transactional
    public java.util.Optional<Alternative> withdrawOwn(String ref, String reason, CallerIdentity caller) {
        var alt = require(ref);
        if (!"PROPOSED".equals(alt.state()) || !caller.subject().equals(alt.proposedBy())) {
            return java.util.Optional.empty();
        }
        var n = jdbc.update("UPDATE design_alternative SET state = 'WITHDRAWN', decided_by = ?, decided_by_function = ?, "
                        + "decided_at = ?, decision_reason = ? WHERE public_id = ? AND state = 'PROPOSED' "
                        + "AND proposed_by = ?", caller.subject(), caller.function(), Timestamp.from(clock.instant()),
                reason, alt.ref(), caller.subject());
        if (n == 0) {
            return java.util.Optional.empty();
        }
        audit.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT, idOf(alt.ref()), alt.ref(), null,
                Map.of("reason", String.valueOf(reason), "experience", alt.experienceRef()));
        return java.util.Optional.of(require(alt.ref()));
    }

    /**
     * Locks every alternative of the experience {@code ref} belongs to (SELECT … FOR UPDATE, in id order), for the
     * rest of the transaction. A ref that names nothing locks nothing (the read after it answers 404).
     */
    private void lockExperienceOf(String ref) {
        var key = ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT);
        jdbc.query("SELECT a.id FROM design_alternative a WHERE a.experience_id = (SELECT b.experience_id "
                + "FROM design_alternative b WHERE b.public_id = ?) ORDER BY a.id FOR UPDATE", rs -> { }, key);
    }

    /**
     * Audit C-10 (with ADR-103 G): a person decides on the newest comparison round only while it answers the pain as
     * now confirmed ({@link #currencyOf}). A round answering a superseded wording, or a design never compared, is
     * refused with why; EdrakQi compares the design again first. A round answering no pain, or a pain with no
     * confirmed version now, is current.
     */
    private void refuseStaleComparison(Alternative alt) {
        var c = currencyOf(alt);
        if (!c.current()) {
            throw new IllegalStateException(alt.ref() + ": " + c.why() + ". It is compared against the pain as now "
                    + "confirmed before a person decides on it.");
        }
    }

    private Alternative decidable(String ref, String action, String reason, CallerIdentity caller) {
        var alt = require(ref);
        var id = idOf(alt.ref());
        if (caller.actorType() != ActorType.HUMAN) {
            audit.recordDenied(caller, action, OBJECT, id, alt.ref(), null, Map.of("reason", "not a person"));
            throw new NotAuthorizedException("Only a person chooses a design or sets one aside; EdrakQi and the "
                    + "agents propose and compare.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Choosing a design, or setting one aside, needs a reason.");
        }
        if (!authority.canValidate(caller, alt.areaCodes())) {
            audit.recordDenied(caller, action, OBJECT, id, alt.ref(), null,
                    Map.of("function", String.valueOf(caller.function()), "areas", alt.areaCodes()));
            throw new NotAuthorizedException("Function %s holds no validation authority over %s."
                    .formatted(caller.function(), alt.areaCodes()));
        }
        var own = ownProposals.getIfAvailable();
        if (own != null) {
            own.refuseOwn(caller, action, OBJECT, id, alt.ref(), null, alt.proposedBy(), alt.areaCodes());
        }
        return alt;
    }

    private void requirePropose(CallerIdentity caller, String action) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, action, OBJECT, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    // ── reads ─────────────────────────────────────────────────────────────

    /**
     * C-10: whether the alternative's newest comparison answers its pain as confirmed now ({@link #currency}). For the
     * one who chooses: a round older than the pain version now confirmed is no basis for a person's choice.
     */
    @Transactional(readOnly = true)
    public boolean isCurrent(Alternative alternative) {
        return currencyOf(alternative).current();
    }

    /** {@link #isCurrent}, with why. */
    @Transactional(readOnly = true)
    public Currency currencyOf(Alternative alternative) {
        var latest = alternative == null ? null : alternative.latest();
        Long confirmed = null;
        if (latest != null && latest.painRef() != null) {
            confirmed = jdbc.queryForList("SELECT v.version FROM pain p JOIN pain_version v ON v.pain_id = p.id "
                    + "WHERE p.public_id = ? AND v.state = 'CONFIRMED' ORDER BY v.version DESC LIMIT 1", Long.class,
                    latest.painRef()).stream().findFirst().orElse(null);
        }
        return currency(latest, confirmed);
    }

    @Transactional(readOnly = true)
    public Alternative require(String ref) {
        var key = ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT);
        var found = query("WHERE a.public_id = ?", key);
        if (found.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No design alternative " + ref + ".");
        }
        return found.getFirst();
    }

    /**
     * The experience's alternatives as {@code caller} may read them ({@link #readableBy}): live first, each with its
     * comparison history.
     */
    @Transactional(readOnly = true)
    public OfExperience forExperience(String experienceRef, CallerIdentity caller) {
        var experience = experience(experienceRef);
        var all = query("WHERE a.experience_id = ?", experience.id()).stream()
                .filter(a -> readableBy(a, caller))
                .toList();
        var chosen = all.stream().filter(a -> "CHOSEN".equals(a.state())).map(Alternative::ref).findFirst()
                .orElse(null);
        return new OfExperience(experience.ref(), chosen, all);
    }

    /** The live (PROPOSED or CHOSEN) alternatives of the experience. */
    @Transactional(readOnly = true)
    public List<Alternative> live(String experienceRef) {
        var experience = experience(experienceRef);
        return query("WHERE a.experience_id = ? AND a.state IN ('PROPOSED', 'CHOSEN')", experience.id());
    }

    /**
     * The experiences in an area with alternatives waiting for a person's judgement (PROPOSED, two or more, none
     * chosen), within {@code clearance}: for the move that puts them to the area's expert. Newest first.
     */
    public static List<Waiting> waitingIn(JdbcTemplate jdbc, String area, Classification clearance, int most) {
        var readable = new ArrayList<String>();
        for (var c : Classification.values()) {
            if (clearance != null && clearance.isAtLeastAsSensitiveAs(c)) {
                readable.add(c.name());
            }
        }
        if (area == null || readable.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT a.experience_ref, array_agg(a.public_id ORDER BY a.public_id) AS refs, "
                        + "max(a.proposed_at) AS at FROM design_alternative a WHERE a.state = 'PROPOSED' "
                        + "AND a.area_codes @> ARRAY[?]::text[] AND a.classification = ANY(?) "
                        + "AND NOT EXISTS (SELECT 1 FROM design_alternative c WHERE c.experience_id = a.experience_id "
                        + "AND c.state = 'CHOSEN') GROUP BY a.experience_ref HAVING count(*) >= 2 ORDER BY at DESC LIMIT ?",
                (rs, i) -> new Waiting(rs.getString("experience_ref"), Refs.array(rs.getArray("refs"))),
                area, readable.toArray(String[]::new), most);
    }

    /** An experience whose alternatives wait for the expert's judgement. */
    public record Waiting(String experienceRef, List<String> alternatives) {
    }

    private List<Alternative> query(String where, Object... args) {
        var rows = jdbc.query("SELECT a.* FROM design_alternative a " + where
                + " ORDER BY CASE a.state WHEN 'CHOSEN' THEN 0 WHEN 'PROPOSED' THEN 1 WHEN 'SET_ASIDE' THEN 2 ELSE 3 END, "
                + "a.public_id", this::row, args);
        if (rows.isEmpty()) {
            return rows;
        }
        var byId = new LinkedHashMap<String, List<Comparison>>();
        rows.forEach(r -> byId.put(r.ref(), new ArrayList<>()));
        jdbc.query("SELECT a.public_id AS ref, c.* FROM design_alternative_comparison c JOIN design_alternative a "
                        + "ON a.id = c.alternative_id WHERE a.public_id = ANY(?) ORDER BY c.round",
                rs -> {
                    byId.get(rs.getString("ref")).add(comparison(rs));
                }, (Object) byId.keySet().toArray(String[]::new));
        return rows.stream().map(r -> new Alternative(r.ref(), r.experienceRef(), r.name(), r.description(),
                r.basis(), r.basisKey(), r.outcomeRef(), r.outcomeText(), r.painRef(), r.restsOn(), r.capabilities(),
                r.causedBy(), r.areaCodes(), r.classification(), r.state(), r.proposedBy(), r.proposedByType(),
                r.proposedAt(), r.decidedBy(), r.decidedAt(), r.decisionReason(), r.decisionRef(),
                List.copyOf(byId.get(r.ref())))).toList();
    }

    private Alternative row(ResultSet rs, int i) throws SQLException {
        return new Alternative(rs.getString("public_id"), rs.getString("experience_ref"), rs.getString("name"),
                rs.getString("description"), rs.getString("basis"), rs.getString("basis_key"),
                rs.getString("outcome_ref"), rs.getString("outcome_text"), rs.getString("pain_ref"),
                Refs.array(rs.getArray("rests_on")),
                json.readValue(rs.getString("capabilities"), new TypeReference<List<Capability>>() { }),
                Refs.array(rs.getArray("caused_by")), Refs.array(rs.getArray("area_codes")),
                rs.getString("classification"), rs.getString("state"), rs.getString("proposed_by"),
                rs.getString("proposed_by_type"), OutcomePainLinks.instant(rs, "proposed_at"),
                rs.getString("decided_by"), OutcomePainLinks.instant(rs, "decided_at"),
                rs.getString("decision_reason"), rs.getString("decision_ref"), List.of());
    }

    private Comparison comparison(ResultSet rs) throws SQLException {
        var version = rs.getObject("pain_version");
        return new Comparison(rs.getInt("round"), rs.getString("pain_ref"),
                version == null ? null : ((Number) version).longValue(), rs.getLong("experience_version"),
                Refs.array(rs.getArray("facets_covered")), Refs.array(rs.getArray("facets_open")),
                json.readValue(rs.getString("gaps"), new TypeReference<List<Gap>>() { }),
                json.readValue(rs.getString("constitutional"), new TypeReference<List<Requirement>>() { }),
                rs.getString("summary"), Refs.array(rs.getArray("caused_by")), rs.getString("compared_by"),
                OutcomePainLinks.instant(rs, "compared_at"), (Boolean) rs.getObject("capabilities_assessed"),
                dimensions(rs.getString("dimensions")));
    }

    /** A round's dimensions; null for a round written before V167 ('{}'). */
    private Dimensions dimensions(String stored) {
        if (stored == null || stored.isBlank() || "{}".equals(stored.strip())) {
            return null;
        }
        return json.readValue(stored, Dimensions.class);
    }

    private UUID idOf(String ref) {
        return jdbc.query("SELECT id FROM design_alternative WHERE public_id = ?",
                        (rs, i) -> rs.getObject("id", UUID.class), ref.strip().toUpperCase(Locale.ROOT))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No design alternative " + ref + "."));
    }

    record ExperienceAt(UUID id, String ref, List<String> areas, String classification) {
    }

    /** The experience, its areas and classification as its confirmed version holds them, else its newest. */
    private ExperienceAt experience(String reference) {
        var ref = reference == null ? "" : reference.strip();
        return jdbc.query("SELECT e.id, e.public_id, v.domain_codes, v.classification FROM experience e "
                        + "JOIN experience_version v ON v.experience_id = e.id WHERE e.public_id = ? OR e.code = ? "
                        + "ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, v.version DESC LIMIT 1",
                (rs, i) -> new ExperienceAt(rs.getObject("id", UUID.class), rs.getString("public_id"),
                        Refs.array(rs.getArray("domain_codes")), rs.getString("classification")),
                ref.toUpperCase(Locale.ROOT), ref).stream().findFirst()
                .orElseThrow(() -> new ExperienceNotFoundException(reference));
    }

    private static String[] arr(List<String> l) {
        return l == null ? new String[0] : l.stream().filter(s -> s != null && !s.isBlank()).distinct()
                .toArray(String[]::new);
    }
}
