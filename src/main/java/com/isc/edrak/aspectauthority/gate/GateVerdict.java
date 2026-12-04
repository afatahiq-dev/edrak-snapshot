package com.isc.edrak.aspectauthority.gate;

import java.util.List;
import java.util.Map;

/**
 * EdrakQi's word on whether one version of an experience fulfils the Constitution and the vision of higher
 * management (ADR-068).
 *
 * @param id                 the verdict on the record, {@code CGV-…}; null only before it is stored
 * @param experienceRef      the experience, {@code EXP-…}
 * @param experienceVersion  the version judged
 * @param verdict            PASS, HOLD or FAIL
 * @param reasons            why it is not a PASS, as stable codes ({@code NO_VISION_CONFIRMED},
 *                           {@code ADVICE_UNAVAILABLE}, {@code BLOCKING_CONCERN}, or a failed check's key); empty on
 *                           a PASS
 * @param checks             the deterministic checks, every one required for a PASS
 * @param concerns           what the model raised; BLOCKING holds the gate, NOTE is kept for a person to read
 * @param visionAddressed    each confirmed vision statement that applies, and the evidence that addresses it
 * @param adviceStatus       AVAILABLE, UNAVAILABLE, NOT_ASKED (a check failed, so the model was not asked) or
 *                           REUSED (the inputs are unchanged and the earlier advice is still fresh)
 * @param adviceModel        the provider and model that advised, when one did
 * @param evaluatedAt        when this verdict was first reached
 * @param inputsHash         SHA-256 over everything the verdict was computed from
 * @param acted              what EdrakQi did after a PASS, or would have done in dry-run
 * @param binding            what the verdict was reached on (ADR-102 A): the chosen design and round, the pain version
 *                           it answers, the blueprint, the constitution in force and the evidence read; null on a
 *                           verdict stored before V162 (unbound)
 * @param standing           whether that binding still matches the record, read when the verdict is read; null where
 *                           it was not asked (the verdicts list)
 */
public record GateVerdict(String id, String experienceRef, long experienceVersion, Verdict verdict,
                          List<String> reasons, List<Check> checks, List<Concern> concerns,
                          List<VisionAddressed> visionAddressed, AdviceStatus adviceStatus, String adviceModel,
                          String evaluatedAt, String inputsHash, Map<String, Object> acted, Binding binding,
                          BindingStanding standing) {

    /** A verdict with no binding: one stored before V162, or built where none applies. */
    public GateVerdict(String id, String experienceRef, long experienceVersion, Verdict verdict,
                       List<String> reasons, List<Check> checks, List<Concern> concerns,
                       List<VisionAddressed> visionAddressed, AdviceStatus adviceStatus, String adviceModel,
                       String evaluatedAt, String inputsHash, Map<String, Object> acted) {
        this(id, experienceRef, experienceVersion, verdict, reasons, checks, concerns, visionAddressed, adviceStatus,
                adviceModel, evaluatedAt, inputsHash, acted, null, null);
    }

    public enum Verdict {
        PASS, HOLD, FAIL
    }

    public enum AdviceStatus {
        AVAILABLE, UNAVAILABLE, NOT_ASKED, REUSED
    }

    public enum Severity {
        BLOCKING, NOTE
    }

    /** No confirmed vision statement applies to the experience's areas: the gate never passes on an absent vision. */
    public static final String NO_VISION_CONFIRMED = "NO_VISION_CONFIRMED";
    /** The model's advice was required and could not be had; retried at the next evaluation. */
    public static final String ADVICE_UNAVAILABLE = "ADVICE_UNAVAILABLE";
    /** The model raised a concern it called blocking; a person reviews it. */
    public static final String BLOCKING_CONCERN = "BLOCKING_CONCERN";
    /**
     * No design was chosen (ADR-102 A): a verdict in principle only. A failed check's reason only where the gate is
     * set to require a design; otherwise the standing a verdict with no design reads.
     */
    public static final String NO_DESIGN = "NO_DESIGN";

    /**
     * What one verdict was reached on (ADR-102 A, V162).
     *
     * @param experienceVersion   the version judged
     * @param blueprintRef        the newest blueprint when the gate evaluated; null when none was issued yet
     * @param blueprintVersion    its version
     * @param designRef           the design a person CHOSE; null when none was
     * @param designRound         the comparison round of it the gate judged: its newest
     * @param decidedRound        the round the person chose on ({@code decidedOn()}), as the blueprint names it
     * @param painRef             the pain the judged round answers; null when it answers none
     * @param painVersion         the version of it the round answers
     * @param constitution        SHA-256 over {@code constitutionEntries}: the constitutional version in force
     * @param constitutionEntries each principle in force and each vision statement that applied, with its version
     * @param evidence            the evidence refs the gate read, sorted
     * @param decisionRef         the decision (DEC-) the chosen design's choice was recorded as, when the verdict was
     *                            reached (ADR-103 G, audit D-4); null when none was chosen or none was recorded, and
     *                            on a verdict bound before it. Not part of the inputs hash: its state is read on every
     *                            standing, and a re-approval moves the decided round, which is
     */
    public record Binding(long experienceVersion, String blueprintRef, Long blueprintVersion, String designRef,
                          Integer designRound, Integer decidedRound, String painRef, Long painVersion,
                          String constitution, List<ConstitutionEntry> constitutionEntries, List<String> evidence,
                          String decisionRef) {

        /** A binding with no decision recorded on it: one bound before ADR-103 G. */
        public Binding(long experienceVersion, String blueprintRef, Long blueprintVersion, String designRef,
                       Integer designRound, Integer decidedRound, String painRef, Long painVersion,
                       String constitution, List<ConstitutionEntry> constitutionEntries, List<String> evidence) {
            this(experienceVersion, blueprintRef, blueprintVersion, designRef, designRound, decidedRound, painRef,
                    painVersion, constitution, constitutionEntries, evidence, null);
        }

        /** The design as a chain cause, {@code DAL-…@round}; null when none was chosen. */
        public String designAt() {
            return designRef == null ? null : designRound == null ? designRef : designRef + "@" + designRound;
        }

        /** The pain as a chain cause, {@code PAIN-…@n}; null when the round answers none. */
        public String painAt() {
            return painRef == null ? null : painVersion == null ? painRef : painRef + "@" + painVersion;
        }
    }

    /**
     * One principle or vision statement of the constitution in force.
     *
     * @param ref    its {@code PRN-}, when the record holds one
     * @param scope  {@code experience} or {@code vision}
     * @param judged named by the experience (a principle) or applying to its areas (a vision statement)
     */
    public record ConstitutionEntry(String code, String ref, long version, String scope, boolean judged) {

        public String at() {
            return ref == null ? null : ref + "@" + version;
        }
    }

    /** Whether the verdict's binding still describes the record. */
    public enum BindingState {
        /** Bound, and nothing of it moved. */
        CURRENT,
        /** Bound, and something of it moved since: it does not count. */
        STALE,
        /** Bound, with no design chosen then or now: a verdict in principle only. */
        NO_DESIGN,
        /** Stored before V162. */
        UNBOUND
    }

    /**
     * @param completes whether this verdict satisfies manufacturing completion (goal §6.4; ADR-103 G): a PASS, not
     *                  reached in dry run, that is CURRENT — its binding and every input it was reached on unchanged —
     *                  on a chosen design judged on the round a person chose, whose decision (DEC-) is CONFIRMED by a
     *                  person other than the one who chose. Only the full standing ({@link GateStandings}) says true
     * @param why       what moved, when STALE; what is missing, otherwise
     */
    public record BindingStanding(BindingState state, boolean completes, List<String> why) {
    }

    /** One deterministic check: its key, what it asks, whether it holds, and what the record shows. */
    public record Check(String key, String label, boolean ok, String detail) {
    }

    /**
     * One concern the model raised.
     *
     * @param cites the principle code or {@code vision:<code>} it rests on, when it named one
     */
    public record Concern(String statement, Severity severity, String cites) {
    }

    /**
     * @param code       the vision statement's principle code
     * @param version    its confirmed version
     * @param statement  as management wrote it
     * @param addressed  whether confirmed evidence bound to the experience carries {@code vision:<code>}
     * @param evidence   the knowledge entries and decisions that do
     */
    public record VisionAddressed(String code, int version, String statement, boolean addressed, List<String> evidence,
                                  String classification) {

        /** Recorded before vision statements carried their classification: INTERNAL. */
        public VisionAddressed(String code, int version, String statement, boolean addressed, List<String> evidence) {
            this(code, version, statement, addressed, evidence, null);
        }

        com.isc.edrak.common.Classification level() {
            try {
                return classification == null ? com.isc.edrak.common.Classification.INTERNAL
                        : com.isc.edrak.common.Classification.valueOf(classification);
            } catch (IllegalArgumentException unknown) {
                return com.isc.edrak.common.Classification.RESTRICTED;
            }
        }
    }

    /** What a statement's text reads as for a reader not cleared for its classification. */
    public static final String WITHHELD = "withheld";

    /**
     * This verdict as {@code reader} may see it: a vision statement above their clearance keeps its code and loses its
     * text ({@link #WITHHELD}).
     */
    public GateVerdict forReader(com.isc.edrak.security.CallerIdentity reader) {
        if (visionAddressed == null || visionAddressed.stream().allMatch(v -> reader != null && reader.mayRead(v.level()))) {
            return this;
        }
        var shown = visionAddressed.stream().map(v -> reader != null && reader.mayRead(v.level()) ? v
                : new VisionAddressed(v.code(), v.version(), WITHHELD, v.addressed(), v.evidence(), v.classification()))
                .toList();
        return new GateVerdict(id, experienceRef, experienceVersion, verdict, reasons, checks, concerns, shown,
                adviceStatus, adviceModel, evaluatedAt, inputsHash, acted, binding, standing);
    }

    public boolean passed() {
        return verdict == Verdict.PASS;
    }

    GateVerdict stored(String publicId, String at, Map<String, Object> actedNow) {
        return new GateVerdict(publicId, experienceRef, experienceVersion, verdict, reasons, checks, concerns,
                visionAddressed, adviceStatus, adviceModel, at, inputsHash, actedNow, binding, standing);
    }

    /** This verdict with its standing read. */
    public GateVerdict withStanding(BindingStanding now) {
        return new GateVerdict(id, experienceRef, experienceVersion, verdict, reasons, checks, concerns,
                visionAddressed, adviceStatus, adviceModel, evaluatedAt, inputsHash, acted, binding, now);
    }

    GateVerdict withChecks(List<Check> shown) {
        return new GateVerdict(id, experienceRef, experienceVersion, verdict, reasons, shown, concerns,
                visionAddressed, adviceStatus, adviceModel, evaluatedAt, inputsHash, acted, binding, standing);
    }

    GateVerdict withBinding(Binding b) {
        return new GateVerdict(id, experienceRef, experienceVersion, verdict, reasons, checks, concerns,
                visionAddressed, adviceStatus, adviceModel, evaluatedAt, inputsHash, acted, b, standing);
    }
}
