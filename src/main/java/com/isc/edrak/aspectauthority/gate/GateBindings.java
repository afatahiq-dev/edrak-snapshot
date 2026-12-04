package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.alternative.DesignAlternatives;
import com.isc.edrak.aspectauthority.gate.GateVerdict.Binding;
import com.isc.edrak.aspectauthority.gate.GateVerdict.ConstitutionEntry;
import com.isc.edrak.aspectauthority.gate.GateVerdict.BindingStanding;
import com.isc.edrak.aspectauthority.gate.GateVerdict.BindingState;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * What a constitutional-gate verdict is bound to, and whether that still holds (ADR-102 A; Architecture, round two:
 * "the gate should bind to the exact Blueprint version, chosen design, pain version, applicable constitutional version,
 * and relevant evidence").
 *
 * <p>{@link #now} reads, from the record as it stands, what a verdict would be bound to: the design a person chose and
 * its newest comparison round, the pain version that round answers and the pain's confirmed version, the constitution in
 * force (every principle of the Experience Constitution in force, and the vision statements that apply to the
 * experience's areas, each with its version) and the newest blueprint. {@link #standing} compares a stored binding with
 * it: a verdict whose binding moved is STALE and does not count for manufacturing completion.
 *
 * <p>The blueprint is read the other way round: a blueprint cites the verdict on its version, so the newest blueprint
 * keeps a verdict current when it is the one the verdict bound or one issued on that very verdict.
 */
@Component
public class GateBindings {

    private final JdbcTemplate jdbc;
    private final ConstitutionService constitution;
    private final ObjectProvider<VisionStatementReader> vision;
    private final ObjectProvider<DesignAlternatives> designs;
    private final ObjectProvider<com.isc.edrak.pain.AdvisorDisclosure> disclosure;

    public GateBindings(JdbcTemplate jdbc, ConstitutionService constitution, ObjectProvider<VisionStatementReader> vision,
                        ObjectProvider<DesignAlternatives> designs,
                        ObjectProvider<com.isc.edrak.pain.AdvisorDisclosure> disclosure) {
        this.jdbc = jdbc;
        this.disclosure = disclosure;
        this.constitution = constitution;
        this.vision = vision;
        this.designs = designs;
    }

    /**
     * What the record would bind a verdict on {@code experienceVersion} to, now.
     *
     * @param design        the chosen design as its newest round has it; null when none is chosen
     * @param constitution  SHA-256 over {@code entries}
     * @param blueprintRef  the newest blueprint version, and the verdict it was issued on; null when none was issued
     * @param decisionRef   the decision (DEC-) the chosen design's choice is recorded as now; null when none is chosen
     *                      or none was recorded
     */
    public record Now(long experienceVersion, GateInputs.Design design, String constitution, List<ConstitutionEntry> entries,
               String blueprintRef, Long blueprintVersion, String blueprintVerdict, String decisionRef) {

        /** The record with no decision read for the chosen design. */
        public Now(long experienceVersion, GateInputs.Design design, String constitution, List<ConstitutionEntry> entries,
                   String blueprintRef, Long blueprintVersion, String blueprintVerdict) {
            this(experienceVersion, design, constitution, entries, blueprintRef, blueprintVersion, blueprintVerdict, null);
        }
    }

    /**
     * Who approved the chosen design, as the record holds it now (ADR-103 G, audit D-4, decision D5).
     *
     * @param designRef     the DAL- bound
     * @param decisionRef   the DEC- its choice (or its latest re-approval) was recorded as; null when none was
     * @param decisionState that decision's state; null when there is none
     * @param chosenBy      who chose it (or last approved it again)
     * @param confirmedBy   who confirmed the decision; null while it is not confirmed
     */
    public record Approval(String designRef, String decisionRef, String decisionState, String chosenBy,
                           String confirmedBy) {
    }

    /**
     * What, beyond the binding, decides whether a verdict completes manufacturing (ADR-103 G), read by
     * {@link GateStandings}.
     *
     * @param dryRun      the verdict was recorded while the gate was in dry run (audit D-5)
     * @param inputsMoved what the verdict was reached on that is no longer so (audit D-1): empty when the record read
     *                    now hashes as the verdict did
     * @param approval    the chosen design's approval now; null when the verdict binds no design
     * @param pain        the authority over the pain the chosen round answers (goal §5.6; ADR-103 A): null when it was
     *                    not read, which never completes
     * @param secondApproval whether the choice's decision must be CONFIRMED by a person other than the chooser
     *                    ({@code edrak.manufacturing.design-approval.second-person}). Off since the owner's ruling of 9 November
     *                    2026 (ADR-103 amendment 1): the person's choice, recorded as a decision that stands, suffices
     */
    public record Completion(boolean dryRun, List<String> inputsMoved, Approval approval, PainAuthority pain,
                             boolean secondApproval) {

        public Completion {
            inputsMoved = inputsMoved == null ? List.of() : List.copyOf(inputsMoved);
        }

        /** As ADR-103 was first deployed: a second person confirms the choice. */
        public Completion(boolean dryRun, List<String> inputsMoved, Approval approval, PainAuthority pain) {
            this(dryRun, inputsMoved, approval, pain, true);
        }
    }

    /** The states of a choice's decision that still stand when no second person is asked to confirm it. */
    static final java.util.Set<String> CHOICE_STANDS = java.util.Set.of("PROPOSED", "CONFIRMED");

    /**
     * Who stands behind the pain a chosen design answers, as completion reads it (goal §5.6, decision D5): the bound
     * version's state, whether the person who confirmed it is independent of it (neither its proposer, nor whose own
     * agent filed it, nor whose testimony it records — {@code OwnProposals.independentOf}), and the core ruling that
     * counts for that version now, with whether its maker is independent of the pain in the same sense.
     *
     * @param state                 the bound version's state now (CONFIRMED, SUPERSEDED, …); null when not on the record
     * @param confirmedBy           who confirmed it; null when nobody did
     * @param confirmedIndependently the confirmer is independent of the version
     * @param rulingRef             the core ruling (PCR-) that counts for the version now; null when none does
     * @param ruledCore             that ruling says the pain is core
     * @param ruledIndependently    its maker is independent of the version
     * @param openContests          contests (PCT-) on the version still standing (OPEN, RESPONDED, AWAITING_PEER) or
     *                              decided against the pain (OVERTURNED): nothing manufactured on it completes
     *                              (review-1 M3, review-2)
     */
    public record PainAuthority(String painRef, Long painVersion, String state, String confirmedBy,
                                boolean confirmedIndependently, String rulingRef, boolean ruledCore,
                                boolean ruledIndependently, List<String> openContests, String confirmedBasis,
                                String ruledBasis) {

        public PainAuthority {
            openContests = openContests == null ? List.of() : List.copyOf(openContests);
        }

        /** Without the bases (ADR-103 amendment 2): neither is known. */
        public PainAuthority(String painRef, Long painVersion, String state, String confirmedBy,
                             boolean confirmedIndependently, String rulingRef, boolean ruledCore,
                             boolean ruledIndependently, List<String> openContests) {
            this(painRef, painVersion, state, confirmedBy, confirmedIndependently, rulingRef, ruledCore,
                    ruledIndependently, openContests, null, null);
        }

        public PainAuthority(String painRef, Long painVersion, String state, String confirmedBy,
                             boolean confirmedIndependently, String rulingRef, boolean ruledCore,
                             boolean ruledIndependently) {
            this(painRef, painVersion, state, confirmedBy, confirmedIndependently, rulingRef, ruledCore,
                    ruledIndependently, List.of());
        }
    }

    /** The reason a verdict's inputs moved, before the particulars (audit D-1). */
    public static final String INPUTS_MOVED = "what the verdict was reached on changed since: evidence, readiness, "
            + "critic or facets";

    /**
     * As {@link #now(String, long, List, List)}, for the version the gate judges: the confirmed version, else the
     * newest (the readiness's own rule). A verdict is bound to the version it judged, never to a version it was asked
     * about and refused (its {@code version} check), so asking about another version never makes it stale.
     */
    public Now now(String experienceRef) {
        var rows = jdbc.query("SELECT v.version, v.domain_codes, v.principle_codes FROM experience e "
                        + "JOIN experience_version v ON v.experience_id = e.id WHERE e.public_id = ? "
                        + "ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, v.version DESC LIMIT 1",
                (rs, i) -> new Object[]{rs.getLong(1), strings(rs.getArray(2)), strings(rs.getArray(3))}, experienceRef);
        if (rows.isEmpty()) {
            return new Now(0, null, null, List.of(), null, null, null);
        }
        @SuppressWarnings("unchecked") var areas = (List<String>) rows.getFirst()[1];
        @SuppressWarnings("unchecked") var named = (List<String>) rows.getFirst()[2];
        return now(experienceRef, (Long) rows.getFirst()[0], areas, named);
    }

    /**
     * @param areas the experience version's areas: which vision statements apply
     * @param named the principle codes it names: which principles of the constitution it is judged on
     */
    Now now(String experienceRef, long experienceVersion, List<String> areas, List<String> named) {
        var entries = new ArrayList<ConstitutionEntry>();
        var basis = new TreeSet<String>();
        for (var p : constitution.confirmedPrinciplesInScope(ConstitutionService.SCOPE_EXPERIENCE)) {
            var code = p.getPrinciple().getCode();
            entries.add(new ConstitutionEntry(code, p.getPrinciple().getPublicId(), p.getVersion(),
                    ConstitutionService.SCOPE_EXPERIENCE, named != null && named.contains(code)));
            basis.add(ConstitutionService.SCOPE_EXPERIENCE + "|" + code + "|" + p.getPrinciple().getPublicId() + "|"
                    + p.getVersion() + "|" + p.getContentHash());
        }
        var reader = vision.getIfAvailable();
        for (var s : reader == null ? List.<VisionStatementReader.VisionStatement>of()
                : reader.confirmedApplyingTo(areas == null ? List.of() : areas)) {
            var ref = jdbc.queryForList("SELECT public_id FROM constitution_principle WHERE code = ? ORDER BY public_id",
                    String.class, s.code()).stream().findFirst().orElse(null);
            entries.add(new ConstitutionEntry(s.code(), ref, s.version(), ConstitutionService.SCOPE_VISION, true));
            basis.add(ConstitutionService.SCOPE_VISION + "|" + s.code() + "|" + ref + "|" + s.version() + "|"
                    + s.statement() + "|" + s.normativeTest() + "|" + s.areas() + "|" + s.expectsFacets());
        }
        entries.sort(java.util.Comparator.comparing(ConstitutionEntry::scope).thenComparing(ConstitutionEntry::code));

        var blueprint = jdbc.query("SELECT b.public_id, v.version, v.gate_verdict_ref FROM experience_blueprint b "
                        + "JOIN experience_blueprint_version v ON v.blueprint_id = b.id JOIN experience e "
                        + "ON e.id = b.experience_id WHERE e.public_id = ? ORDER BY v.version DESC LIMIT 1",
                (rs, i) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getString(3)}, experienceRef);
        var bp = blueprint.isEmpty() ? null : blueprint.getFirst();
        var design = design(experienceRef);
        var decision = design == null ? null : jdbc.queryForList("SELECT decision_ref FROM design_alternative "
                + "WHERE public_id = ?", String.class, design.ref()).stream().filter(Objects::nonNull).findFirst()
                .orElse(null);
        return new Now(experienceVersion, design, sha256(String.join("\n", basis)), List.copyOf(entries),
                bp == null ? null : (String) bp[0], bp == null ? null : (Long) bp[1], bp == null ? null : (String) bp[2],
                decision);
    }

    /** The approval of {@code designRef} as the record holds it now; null for no design. */
    Approval approval(String designRef) {
        if (designRef == null) {
            return null;
        }
        return jdbc.query("SELECT a.public_id, a.decision_ref, d.state, a.decided_by, d.validated_by "
                        + "FROM design_alternative a LEFT JOIN decision_record d ON d.public_id = a.decision_ref "
                        + "WHERE a.public_id = ?",
                (rs, i) -> new Approval(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), designRef).stream().findFirst()
                .orElse(new Approval(designRef, null, null, null, null));
    }

    /** The design a person chose, as its newest comparison round has it; null when none is chosen. */
    GateInputs.Design design(String experienceRef) {
        var register = designs.getIfAvailable();
        if (register == null) {
            return null;
        }
        var chosen = register.live(experienceRef).stream().filter(a -> "CHOSEN".equals(a.state())).findFirst();
        if (chosen.isEmpty()) {
            return null;
        }
        var a = chosen.get();
        var judged = a.latest();
        var decided = a.decidedOn();
        Long confirmed = null;
        if (judged != null && judged.painRef() != null) {
            confirmed = jdbc.queryForList("SELECT v.version FROM pain p JOIN pain_version v ON v.pain_id = p.id "
                    + "WHERE p.public_id = ? AND v.state = 'CONFIRMED' ORDER BY v.version DESC LIMIT 1", Long.class,
                    judged.painRef()).stream().findFirst().orElse(null);
        }
        var gaps = judged == null ? List.<DesignAlternatives.Gap>of() : judged.gaps();
        var filed = gaps.stream().map(DesignAlternatives.Gap::standing).filter(Objects::nonNull).toArray(String[]::new);
        // A gap a person accepted is a promise (the readiness's own reading); read now, not as the round saw it.
        var decidedGaps = filed.length == 0 ? List.<String>of() : jdbc.queryForList("SELECT capability_ref FROM "
                + "capability_gap WHERE public_id = ANY(?) AND state = 'ACCEPTED' ORDER BY capability_ref", String.class,
                (Object) filed); // ordered: it feeds the inputs hash (review-1 L10)
        return new GateInputs.Design(a.ref(), a.name(), a.description(), a.basis(),
                judged == null ? null : judged.round(), decided == null ? null : decided.round(),
                judged == null ? null : judged.painRef(), judged == null ? null : judged.painVersion(), confirmed,
                judged == null ? null : judged.experienceVersion(),
                judged == null ? List.of() : judged.facetsOpen(), gaps,
                judged == null ? List.of() : judged.constitutional(), judged == null ? null : judged.summary(),
                com.isc.edrak.common.Classification.valueOf(a.classification()), decidedGaps,
                expertWords(a.painRef(), judged == null ? null : judged.painRef()));
    }

    /**
     * EOC-001 Article 11: "Expert words never leave EdrakQi for an outside agent." A design answering a pain an expert
     * spoke to may carry the expert's words (a solution proposed in them). The amendment lets only a confirmed pain's
     * statement go, and a design's name, description and comparison summary are not that statement, so they are
     * withheld from the advising model; its refs and the round's facts still go. Withheld too when the disclosure
     * cannot be asked.
     */
    private boolean expertWords(String... pains) {
        var refs = java.util.Arrays.stream(pains).filter(Objects::nonNull).distinct().toList();
        if (refs.isEmpty()) {
            return false;
        }
        var d = disclosure.getIfAvailable();
        return d == null || !d.expertOrigin(refs).isEmpty();
    }

    /** The binding of a verdict reached now on these inputs. */
    static Binding binding(long experienceVersion, Now now, List<String> evidence) {
        var d = now.design();
        return new Binding(experienceVersion, now.blueprintRef(), now.blueprintVersion(), d == null ? null : d.ref(),
                d == null ? null : d.round(), d == null ? null : d.decidedRound(), d == null ? null : d.painRef(),
                d == null ? null : d.painVersion(), now.constitution(), now.entries(),
                evidence == null ? List.of() : List.copyOf(new TreeSet<>(evidence)), d == null ? null : now.decisionRef());
    }

    /**
     * Whether {@code verdict}'s binding still matches the record: the binding alone. It never says a verdict completes
     * manufacturing — that needs the inputs read again, the dry-run flag and the design's approval
     * ({@link GateStandings}, audit D-1).
     */
    public BindingStanding standing(GateVerdict verdict) {
        return standing(verdict, false);
    }

    /**
     * @param issuingBlueprint a blueprint is being issued on this verdict: the newest blueprint on the record is about
     *                         to be replaced by one that cites it, so it does not make the verdict stale
     */
    public BindingStanding standing(GateVerdict verdict, boolean issuingBlueprint) {
        if (verdict == null) {
            return null;
        }
        var b = verdict.binding();
        if (b == null) {
            return new BindingStanding(BindingState.UNBOUND, false,
                    List.of("reached before the gate was bound to the chosen design (V162)"));
        }
        return standing(verdict.id(), verdict.passed(), b, now(verdict.experienceRef()), issuingBlueprint);
    }

    /**
     * As {@link #standing(GateVerdict)}, against a state of the record already read ({@link #now(String)}): one read
     * for every verdict of an experience (the chain).
     */
    public BindingStanding standing(GateVerdict verdict, Now now) {
        if (verdict == null) {
            return null;
        }
        if (verdict.binding() == null) {
            return new BindingStanding(BindingState.UNBOUND, false,
                    List.of("reached before the gate was bound to the chosen design (V162)"));
        }
        return standing(verdict.id(), verdict.passed(), verdict.binding(), now, false);
    }

    /**
     * The binding compared alone: never completes (audit D-1: a verdict whose inputs were not read again cannot say
     * that nothing it was reached on moved).
     */
    static BindingStanding standing(String verdictId, boolean passed, Binding b, Now now, boolean issuingBlueprint) {
        return standing(verdictId, passed, b, now, issuingBlueprint, null);
    }

    /**
     * The comparison itself: pure, so the rules of staleness and of completion are tested without a database.
     *
     * @param completion what else decides completion (ADR-103 G); null when it was not read, and then nothing completes
     */
    static BindingStanding standing(String verdictId, boolean passed, Binding b, Now now, boolean issuingBlueprint,
                                    Completion completion) {
        var why = new ArrayList<String>();
        if (now.experienceVersion() != b.experienceVersion()) {
            why.add("v" + now.experienceVersion() + " is the confirmed version now, not v" + b.experienceVersion());
        }
        var d = now.design();
        var designNow = d == null ? null : d.ref();
        if (!Objects.equals(designNow, b.designRef())) {
            why.add(designNow == null ? "no design is chosen now; " + b.designRef() + " was"
                    : designNow + " is the chosen design now" + (b.designRef() == null ? "" : ", not " + b.designRef()));
        } else if (d != null && !Objects.equals(d.round(), b.designRound())) {
            why.add(d.ref() + " was compared again: round " + d.round() + " is its newest, not " + b.designRound());
        } else if (d != null && !Objects.equals(d.decidedRound(), b.decidedRound())) {
            // ADR-103 G (audit D-3): a person approved the design again, on another round, since.
            why.add(d.ref() + " was approved again: it is chosen on round " + d.decidedRound() + " now, not "
                    + b.decidedRound());
        }
        // The same design and round answer the same pain: has a newer version of it been confirmed since?
        if (d != null && Objects.equals(d.ref(), b.designRef()) && Objects.equals(d.round(), b.designRound())
                && b.painRef() != null && b.painRef().equals(d.painRef())
                && !Objects.equals(d.painConfirmedVersion(), b.painVersion())) {
            why.add(d.painConfirmedVersion() == null ? b.painRef() + " has no confirmed version now"
                    : b.painRef() + "@" + d.painConfirmedVersion() + " is confirmed now, not @" + b.painVersion());
        }
        if (!Objects.equals(now.constitution(), b.constitution())) {
            var was = new TreeSet<String>();
            var is = new TreeSet<String>();
            nz(b.constitutionEntries()).forEach(e -> was.add(e.code() + "@" + e.version()));
            nz(now.entries()).forEach(e -> is.add(e.code() + "@" + e.version()));
            var added = new TreeSet<>(is);
            added.removeAll(was);
            var gone = new TreeSet<>(was);
            gone.removeAll(is);
            why.add("the constitution in force changed" + (added.isEmpty() ? "" : "; now " + String.join(", ", added))
                    + (gone.isEmpty() ? "" : "; no longer " + String.join(", ", gone))
                    + (added.isEmpty() && gone.isEmpty() ? " (a principle's or statement's content)" : ""));
        }
        if (!issuingBlueprint && now.blueprintRef() != null
                && !(now.blueprintRef().equals(b.blueprintRef()) && Objects.equals(now.blueprintVersion(), b.blueprintVersion()))
                && (verdictId == null || !verdictId.equals(now.blueprintVerdict()))) {
            why.add(now.blueprintRef() + "@" + now.blueprintVersion() + " was issued since, on "
                    + (now.blueprintVerdict() == null ? "no verdict" : now.blueprintVerdict()));
        }
        if (completion != null && b.designRef() != null && Objects.equals(designNow, b.designRef())
                && b.decisionRef() != null && completion.approval() != null
                && !Objects.equals(completion.approval().decisionRef(), b.decisionRef())) {
            why.add(b.designRef() + "'s decision is " + completion.approval().decisionRef() + " now, not "
                    + b.decisionRef());
        }
        if (completion != null && !completion.inputsMoved().isEmpty()) {
            why.add(INPUTS_MOVED);
            why.addAll(completion.inputsMoved());
        }
        if (!why.isEmpty()) {
            return new BindingStanding(BindingState.STALE, false, List.copyOf(why));
        }
        if (b.designRef() == null) {
            return new BindingStanding(BindingState.NO_DESIGN, false,
                    List.of("no design was chosen: a verdict on the experience in principle only"));
        }
        var missing = completionMissing(passed, b, completion);
        return new BindingStanding(BindingState.CURRENT, missing.isEmpty(), List.copyOf(missing));
    }

    /**
     * What a CURRENT verdict on a chosen design lacks to complete manufacturing (goal §6.4; ADR-103 G): empty when it
     * completes. A PASS; not reached in dry run (D-5); judged on the round a person chose on (D-3); and the choice's
     * decision CONFIRMED by a person other than the one who chose (D-4, decision D5 — whatever the own-proposal switch
     * says: nobody's act is refused, completion is only not reached).
     */
    static List<String> completionMissing(boolean passed, Binding b, Completion c) {
        var out = new ArrayList<String>();
        if (!passed) {
            out.add("current, but not a PASS");
        }
        if (c == null) {
            out.add("completion was not read: only the full standing, with the inputs read again, says a verdict "
                    + "completes");
            return out;
        }
        if (c.dryRun()) {
            out.add("reached while the gate was in dry run: a dry-run verdict never completes manufacturing");
        }
        if (!Objects.equals(b.designRound(), b.decidedRound())) {
            out.add("the gate judged " + b.designRef() + " round " + b.designRound() + "; a person chose it on round "
                    + b.decidedRound() + ": it is approved again on round " + b.designRound() + " before it completes");
        }
        var a = c.approval();
        if (a == null || a.decisionRef() == null) {
            out.add("no decision (DEC-) records the choice of " + b.designRef());
        } else if (!c.secondApproval()) {
            // ADR-103 amendment 1 (owner, 9 November 2026): no second person confirms the choice; it stands while its
            // decision is not rejected, withdrawn or superseded.
            if (!CHOICE_STANDS.contains(a.decisionState())) {
                out.add(a.decisionRef() + " (the choice of " + b.designRef() + ") is "
                        + (a.decisionState() == null ? "not on the record" : a.decisionState()) + ": the choice no "
                        + "longer stands");
            }
        } else if (!"CONFIRMED".equals(a.decisionState())) {
            out.add(a.decisionRef() + " (the choice of " + b.designRef() + ") is "
                    + (a.decisionState() == null ? "not on the record" : a.decisionState()) + ", not CONFIRMED");
        } else if (a.confirmedBy() == null || a.confirmedBy().equals(a.chosenBy())) {
            // The chooser is the decision's proposer; whatever the own-proposal switch says (decision D5).
            out.add(a.decisionRef() + " was confirmed by the person who chose " + b.designRef()
                    + ": completion needs a second person's confirmation");
        }
        out.addAll(painAuthorityMissing(b, c.pain()));
        return out;
    }

    /**
     * What the pain a chosen design answers lacks for completion (goal §5.6, decision D5; audit B-1, B-3, B-4): the
     * round answers a pain; that version is CONFIRMED, by a person independent of it; and a person independent of it
     * ruled it core, on a version the ruling still counts for. Nobody's act is refused here: completion is only not
     * reached.
     */
    static List<String> painAuthorityMissing(Binding b, PainAuthority p) {
        var out = new ArrayList<String>();
        if (b.painRef() == null) {
            out.add("the chosen round answers no confirmed pain: manufacturing completes only on a confirmed core pain");
            return out;
        }
        var at = b.painRef() + "@" + b.painVersion();
        if (p == null) {
            out.add("who stands behind " + at + " was not read: completion needs it read");
            return out;
        }
        if (!"CONFIRMED".equals(p.state())) {
            out.add(at + " is " + (p.state() == null ? "not on the record" : p.state()) + ", not CONFIRMED");
        } else if (!p.confirmedIndependently()) {
            out.add(at + " was confirmed by " + (p.confirmedBy() == null ? "nobody named" : "someone who is not independent of it")
                    + " (its proposer, whose own agent filed it, or whose testimony it records): completion needs "
                    + "an independent confirmation");
        }
        if (p.rulingRef() == null) {
            out.add("nobody has ruled " + b.painRef() + " core for this version: neither a person nor Helix's weighing "
                    + "(real and core, ADR-103 amendment 1); Helix's ordering of pains is advice, not a ruling");
        } else if (!p.ruledCore()) {
            out.add(p.rulingRef() + " ruled " + b.painRef() + " not core");
        } else if (!p.ruledIndependently()) {
            out.add(p.rulingRef() + " was made by someone who is not independent of " + at
                    + ": completion needs an independent core ruling");
        }
        if (!p.openContests().isEmpty()) {
            out.add(at + " is contested or a contest against it was upheld (" + String.join(", ", p.openContests())
                    + "): a contest is decided in the pain's favour, or the pain reworded, before anything manufactured "
                    + "on it completes");
        }
        return out;
    }

    /**
     * What a verdict was reached on that the record read now no longer holds (audit D-1): empty when the inputs hash
     * as the verdict's did. Otherwise each particular that can be named — evidence the gate read then and not now, or
     * now and not then, and each check whose outcome or detail moved — or, when none can, that the hash moved. A
     * verdict on a version it refused (its {@code version} check failed) was reached on what was asked, not on what is
     * read now: it is not compared. An experience handed over since, both of its gates still passing, is read as
     * it was before the hand-off: the hand-off is the PASS's consequence, not a change of its inputs.
     */
    static List<String> inputsMoved(GateVerdict verdict, GateInputs now) {
        if (verdict == null || now == null) {
            return List.of();
        }
        if (nz(verdict.checks()).stream().anyMatch(c -> GateRules.VERSION.equals(c.key()) && !c.ok())) {
            return List.of();
        }
        var hash = GateRules.hash(now);
        if (Objects.equals(hash, verdict.inputsHash())) {
            return List.of();
        }
        // WP-T (goal §6.4): handing the experience over is what a completing PASS leads to, not a change of what it
        // judged. The readiness then reads HANDED_OVER where the verdict read BUILD_READY, with both gates passing as
        // before; read that way, nothing it was reached on has moved. Before, EdrakQi's own hand-off on a completing
        // PASS made that very verdict STALE at once, so no live verdict acted on ever completed.
        var unhanded = now.beforeHandOver();
        if (unhanded != null && Objects.equals(GateRules.hash(unhanded), verdict.inputsHash())) {
            return List.of();
        }
        var out = new ArrayList<String>();
        var was = new TreeSet<String>(verdict.binding() == null ? List.of() : nz(verdict.binding().evidence()));
        var is = new TreeSet<String>(now.binding() == null ? List.of() : nz(now.binding().evidence()));
        var gone = new TreeSet<>(was);
        gone.removeAll(is);
        var added = new TreeSet<>(is);
        added.removeAll(was);
        if (!gone.isEmpty()) {
            out.add("evidence no longer read: " + String.join(", ", gone));
        }
        if (!added.isEmpty()) {
            out.add("evidence read now and not then: " + String.join(", ", added));
        }
        var before = new java.util.LinkedHashMap<String, GateVerdict.Check>();
        nz(verdict.checks()).forEach(c -> before.put(c.key(), c));
        for (var c : GateRules.checks(now)) {
            var then = before.get(c.key());
            // Review-1 H2: the record is read again at EdrakQi's clearance, so a check's detail now may name what the
            // reader may not see: the check is named, its detail is not (evaluating the gate again shows it, filtered).
            if (then == null) {
                out.add("check " + c.key() + " applies now and " + (c.ok() ? "holds" : "fails"));
            } else if (then.ok() != c.ok()) {
                out.add("check " + c.key() + " " + (c.ok() ? "holds" : "fails") + " now");
            } else if (!Objects.equals(then.detail(), c.detail())) {
                out.add("check " + c.key() + " reads otherwise now");
            }
        }
        if (out.isEmpty()) {
            out.add("the inputs hash " + abbreviated(hash) + " now, not " + abbreviated(verdict.inputsHash()));
        }
        return out;
    }

    private static String abbreviated(String hash) {
        return hash == null ? "none" : hash.substring(0, Math.min(12, hash.length()));
    }

    /** One verdict as {@code reader} may see its binding and standing ({@link #forReader(List, CallerIdentity)}). */
    public GateVerdict forReader(GateVerdict verdict, com.isc.edrak.security.CallerIdentity reader) {
        return verdict == null ? null : forReader(List.of(verdict), reader).getFirst();
    }

    /**
     * The verdicts as {@code reader} may see what they are bound to: an evidence ref (KN-, DEC-) or the chosen design
     * (DAL-) whose record is classified above the reader's clearance, and a vision statement above it, read
     * {@link GateVerdict#WITHHELD} in the binding, in the standing's reasons and in the checks' details. A ref of a kind not looked up here is
     * withheld too: what cannot be checked is not shown. One read per kind for the whole list.
     */
    public List<GateVerdict> forReader(List<GateVerdict> verdicts, com.isc.edrak.security.CallerIdentity reader) {
        var knowledge = new TreeSet<String>();
        var decisions = new TreeSet<String>();
        var dals = new TreeSet<String>();
        for (var v : verdicts) {
            var b = v.binding();
            if (b == null) {
                continue;
            }
            for (var ref : nz(b.evidence())) {
                (ref.startsWith("KN-") ? knowledge : ref.startsWith("DEC-") ? decisions : new TreeSet<String>()).add(ref);
            }
            if (b.designRef() != null) {
                dals.add(b.designRef());
            }
            if (b.decisionRef() != null) {
                decisions.add(b.decisionRef());
            }
            // Review-1 H2: refs a reason names that the binding does not (evidence read now and not then) are looked up
            // too.
            for (var ref : refsIn(v.standing())) {
                (ref.startsWith("KN-") ? knowledge : ref.startsWith("DEC-") ? decisions
                        : ref.startsWith("DAL-") ? dals : new TreeSet<String>()).add(ref);
            }
        }
        var levels = new java.util.HashMap<String, com.isc.edrak.common.Classification>();
        java.util.function.BiConsumer<String, String> keep = (ref, level) -> {
            com.isc.edrak.common.Classification c;
            try {
                c = com.isc.edrak.common.Classification.valueOf(level);
            } catch (RuntimeException unknown) {
                c = com.isc.edrak.common.Classification.RESTRICTED;
            }
            // The most sensitive version of it decides: a reader who may not read one of them does not see the ref.
            levels.merge(ref, c, (x, y) -> x.isAtLeastAsSensitiveAs(y) ? x : y);
        };
        if (!knowledge.isEmpty()) {
            jdbc.query("SELECT k.public_id, kv.classification FROM knowledge_entry k JOIN knowledge_version kv "
                            + "ON kv.knowledge_id = k.id WHERE k.public_id = ANY(?)",
                    rs -> { keep.accept(rs.getString(1), rs.getString(2)); }, (Object) knowledge.toArray(String[]::new));
        }
        if (!decisions.isEmpty()) {
            jdbc.query("SELECT public_id, classification FROM decision_record WHERE public_id = ANY(?)",
                    rs -> { keep.accept(rs.getString(1), rs.getString(2)); }, (Object) decisions.toArray(String[]::new));
        }
        if (!dals.isEmpty()) {
            jdbc.query("SELECT public_id, classification FROM design_alternative WHERE public_id = ANY(?)",
                    rs -> { keep.accept(rs.getString(1), rs.getString(2)); }, (Object) dals.toArray(String[]::new));
        }
        java.util.function.Predicate<String> readable = ref -> ref != null && levels.containsKey(ref)
                && reader != null && reader.mayRead(levels.get(ref));
        var out = new ArrayList<GateVerdict>();
        for (var v : verdicts) {
            var b = v.binding();
            if (b == null) {
                out.add(v);
                continue;
            }
            var hidden = new TreeSet<String>();
            var evidence = new ArrayList<String>();
            for (var ref : nz(b.evidence())) {
                if (readable.test(ref)) {
                    evidence.add(ref);
                } else {
                    hidden.add(ref);
                    evidence.add(GateVerdict.WITHHELD);
                }
            }
            var design = b.designRef();
            if (design != null && !readable.test(design)) {
                hidden.add(design);
                design = GateVerdict.WITHHELD;
            }
            var decision = b.decisionRef();
            if (decision != null && !readable.test(decision)) {
                hidden.add(decision);
                decision = GateVerdict.WITHHELD;
            }
            // A vision statement above the reader's clearance, as the verdict's visionAddressed classifies it.
            var visionAbove = new java.util.HashSet<String>();
            for (var va : nz(v.visionAddressed())) {
                if (reader == null || !reader.mayRead(va.level())) {
                    visionAbove.add(va.code());
                }
            }
            var entries = new ArrayList<ConstitutionEntry>();
            for (var e : nz(b.constitutionEntries())) {
                if (ConstitutionService.SCOPE_VISION.equals(e.scope()) && visionAbove.contains(e.code())) {
                    hidden.add(e.code());
                    if (e.ref() != null) {
                        hidden.add(e.ref());
                    }
                    entries.add(new ConstitutionEntry(GateVerdict.WITHHELD, null, e.version(), e.scope(), e.judged()));
                } else {
                    entries.add(e);
                }
            }
            // Evidence and decisions a reason names are shown only to a reader cleared for them. Other refs a reason
            // names (the bound pain, its ruling, a blueprint of this experience, a verdict) are of the experience the
            // reader already reads.
            for (var ref : refsIn(v.standing())) {
                if ((ref.startsWith("KN-") || ref.startsWith("DEC-") || ref.startsWith("DAL-")) && !readable.test(ref)) {
                    hidden.add(ref);
                }
            }
            if (hidden.isEmpty()) {
                out.add(v);
                continue;
            }
            var shown = new Binding(b.experienceVersion(), b.blueprintRef(), b.blueprintVersion(), design,
                    b.designRound(), b.decidedRound(), b.painRef(), b.painVersion(), b.constitution(),
                    List.copyOf(entries), List.copyOf(evidence), decision);
            var standing = v.standing();
            if (standing != null) {
                var why = new ArrayList<String>();
                for (var w : nz(standing.why())) {
                    for (var h : hidden) {
                        w = w.replace(h, GateVerdict.WITHHELD);
                    }
                    why.add(w);
                }
                standing = new BindingStanding(standing.state(), standing.completes(), List.copyOf(why));
            }
            // The design checks name the design and the requirements it touches: the same refs are withheld there.
            var checks = new ArrayList<GateVerdict.Check>();
            for (var c : nz(v.checks())) {
                var detail = c.detail();
                for (var h : hidden) {
                    detail = detail == null ? null : detail.replace(h, GateVerdict.WITHHELD);
                }
                checks.add(new GateVerdict.Check(c.key(), c.label(), c.ok(), detail));
            }
            out.add(v.withBinding(shown).withStanding(standing).withChecks(List.copyOf(checks)));
        }
        return out;
    }

    /**
     * Text kept where no reader filter reaches it (a verdict's {@code acted}): the evidence, decision and design refs it
     * names are replaced by their kind (review-2), as any reader may see it.
     */
    static String withoutEvidenceRefs(String text) {
        return text == null ? null : text.replaceAll("\\b(KN|DEC|DAL)-\\d{8,}\\b", "$1-…");
    }

    /** The record refs a standing's reasons name. */
    private static final java.util.regex.Pattern REF = java.util.regex.Pattern.compile("\\b[A-Z]{2,8}-\\d{8,}\\b");

    static java.util.Set<String> refsIn(BindingStanding standing) {
        var out = new TreeSet<String>();
        if (standing == null) {
            return out;
        }
        for (var w : nz(standing.why())) {
            var m = REF.matcher(w == null ? "" : w);
            while (m.find()) {
                out.add(m.group());
            }
        }
        return out;
    }

    private static <T> List<T> nz(List<T> in) {
        return in == null ? List.of() : in;
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
