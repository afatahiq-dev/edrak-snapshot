package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.aspectauthority.CapabilityAuthorityProperties;
import com.isc.edrak.governance.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * EdrakQi's constitutional gate (ADR-068, owner, 16 October 2026): "EdrakQi should confirm the fulfilment of the
 * constitution and the vision of the higher management, and it is the most critical element."
 *
 * <p>A deterministic floor plus the model's advice. The rules decide ({@link GateRules}): the experience is ready to
 * build, the critic finds no violation on this very version, every principle it names is confirmed, a confirmed
 * vision statement applies and every one that applies is addressed by confirmed evidence, and no aspect rests on
 * proposed evidence alone. Any failure is a FAIL and the model is not asked. Only on a clean floor is the model
 * asked for concerns: a BLOCKING one holds the gate for a person to read, and advice that is required and cannot be
 * had holds it too, until the next evaluation tries again. The model never passes what the rules refuse.
 *
 * <p>Every verdict is stored (V088) and audited {@code CONSTITUTIONAL_GATE_EVALUATED} as SYSTEM edrakqi. An
 * evaluation whose inputs and outcome are unchanged reaffirms the stored verdict rather than writing another, and the
 * model is not asked again on unchanged inputs while its last advice is fresh.
 *
 * <p>When ADR-068 is switched on and the verdict is PASS, EdrakQi acts on it ({@link ConstitutionalAdvance}); in
 * dry-run it records only what it would have done.
 */
@Service
public class ConstitutionalGate {

    public static final String ACTION_EVALUATED = "CONSTITUTIONAL_GATE_EVALUATED";

    private static final Logger log = LoggerFactory.getLogger(ConstitutionalGate.class);

    private final ConstitutionalRecord record;
    private final ConstitutionalAdvisor advisor;
    private final ConstitutionalGateVerdicts verdicts;
    private final ConstitutionalAdvance advance;
    private final CapabilityAuthorityProperties switches;
    private final ConstitutionalGateProperties properties;
    private final AuditService audit;
    private final Clock clock;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final Map<String, Object> locks = new ConcurrentHashMap<>();
    /**
     * The full standing EdrakQi's hand-off reads (ADR-103 G). Absent only where no context wires it (unit tests); then
     * no verdict carries a standing and EdrakQi hands nothing over.
     */
    private GateStandings standings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStandings(GateStandings standings) {
        this.standings = standings;
    }

    public ConstitutionalGate(ConstitutionalRecord record, ConstitutionalAdvisor advisor,
                              ConstitutionalGateVerdicts verdicts, ConstitutionalAdvance advance,
                              CapabilityAuthorityProperties switches, ConstitutionalGateProperties properties,
                              AuditService audit, Clock clock,
                              org.springframework.transaction.PlatformTransactionManager transactions) {
        this.tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        this.record = record;
        this.advisor = advisor;
        this.verdicts = verdicts;
        this.advance = advance;
        this.switches = switches;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** Evaluate now, as asked: always recorded. */
    public GateVerdict evaluate(String experienceRef, Long version) {
        return evaluate(experienceRef, version, "asked", false).orElseThrow();
    }

    /**
     * @param because   why it was evaluated, kept on the verdict
     * @param automatic an evaluation EdrakQi started itself (trigger or sweep). Outside dry run it records a verdict
     *                  only for an experience that is ready to build or already has one. In dry run (ADR-089, step 3
     *                  part 3) it records one for every confirmed experience, so the dry-run review reads a verdict,
     *                  with its reasons, for each; a failing floor never asks the model, and unchanged inputs
     *                  reaffirm the stored verdict instead of writing another. "What needs you" shows only verdicts
     *                  on experiences whose readiness passed, so these failures are read on the verdicts list
     * @return the verdict, or empty when an automatic evaluation had nothing to record
     */
    public Optional<GateVerdict> evaluate(String experienceRef, Long version, String because, boolean automatic) {
        if (experienceRef == null || experienceRef.startsWith(com.isc.edrak.review.ExperienceJourneyService.REVEAL_REF)) {
            throw new IllegalArgumentException("only an experience on the record passes the constitutional gate");
        }
        synchronized (locks.computeIfAbsent(experienceRef, k -> new Object())) {
            var inputs = record.read(experienceRef, version);
            var last = verdicts.latestStored(inputs.experienceRef());
            // A verdict recorded in dry run (V132) does not make the experience already judged once dry run is off:
            // otherwise every confirmed experience, judged in dry run, would keep collecting automatic verdicts.
            var judged = last.isPresent() && (everyConfirmed() || !last.get().dryRun());
            if (automatic && !judged && !"BUILD_READY".equals(inputs.readinessState()) && !everyConfirmed()) {
                return Optional.empty();
            }
            var checks = GateRules.checks(inputs);
            // Review-2: a re-evaluation after the hand-off a completing PASS caused hashes the record as it stood
            // before it (GateInputs.beforeHandOver), so it reaffirms that verdict instead of writing another.
            var hash = GateRules.hash(inputs.beforeHandOver() == null ? inputs : inputs.beforeHandOver());
            var now = clock.instant();

            ConstitutionalAdvisor.Advice advice = null;
            GateVerdict.AdviceStatus status;
            java.time.Instant advisedAt = null;
            if (!GateRules.failures(checks).isEmpty()) {
                status = GateVerdict.AdviceStatus.NOT_ASKED;
            } else if (last.isPresent() && fresh(last.get(), hash, now)) {
                var prior = last.get().verdict();
                advice = ConstitutionalAdvisor.Advice.of(prior.adviceModel(), prior.concerns());
                status = prior.adviceStatus();
                advisedAt = last.get().advisedAt();
            } else {
                var tooSensitive = aboveAdviceCeiling(inputs);
                // Never sent: what is above the ceiling does not leave the boundary, and absent advice holds the gate.
                advice = tooSensitive != null ? ConstitutionalAdvisor.Advice.unavailable(tooSensitive)
                        : advisor.advise(inputs.pkg());
                status = advice.available() ? GateVerdict.AdviceStatus.AVAILABLE : GateVerdict.AdviceStatus.UNAVAILABLE;
                advisedAt = advice.available() ? now : null;
                if (!advice.available()) {
                    log.info("Constitutional advice on {} unavailable: {}", experienceRef, advice.why());
                }
            }
            var decision = GateRules.decide(checks, advice, switches.requireAdvice());
            var candidate = new GateVerdict(null, inputs.experienceRef(), inputs.version(), decision.verdict(),
                    decision.reasons(), checks, advice == null ? java.util.List.of() : advice.concerns(),
                    GateRules.visionAddressed(inputs), status, advice == null ? null : advice.model(), null, hash,
                    Map.of()).withBinding(inputs.binding());

            ConstitutionalGateVerdicts.Stored stored;
            if (last.isPresent() && same(last.get().verdict(), candidate)) {
                verdicts.reaffirm(last.get().id(), now);
                if (last.get().dryRun() && !everyConfirmed()) {
                    verdicts.markLive(last.get().id());
                }
                stored = last.get();
            } else {
                var advised = advisedAt;
                // The verdict and its audit row commit together.
                stored = tx.execute(s -> {
                    var written = verdicts.insert(inputs.versionId(), candidate, now, advised, because);
                    if (everyConfirmed()) {
                        verdicts.markDryRun(written.id());
                    }
                    var detail = new LinkedHashMap<String, Object>();
                    detail.put("gateVerdict", written.verdict().id());
                    detail.put("verdict", candidate.verdict().name());
                    detail.put("reasons", candidate.reasons());
                    detail.put("adviceStatus", status.name());
                    detail.put("concerns", candidate.concerns().size());
                    detail.put("inputsHash", hash);
                    // ADR-102 A: what it was reached on.
                    var b = inputs.binding();
                    detail.put("design", b == null || b.designAt() == null ? "" : b.designAt());
                    detail.put("pain", b == null || b.painAt() == null ? "" : b.painAt());
                    detail.put("constitution", b == null || b.constitution() == null ? "" : b.constitution());
                    // Audit item 8: what the readiness rests on, recorded beside the verdict; no rule reads it.
                    detail.put("readyOn", inputs.readyOn() == null ? "" : inputs.readyOn());
                    detail.put("because", because == null ? "" : because);
                    audit.recordAllowed(ConstitutionalRecord.EDRAKQI, ACTION_EVALUATED, AuditService.OBJECT_EXPERIENCE_VERSION,
                            inputs.versionId(), inputs.experienceRef(), inputs.version(), detail);
                    return written;
                });
            }

            var verdict = stored.verdict();
            if (verdict.passed() && switches.on()) {
                // The model may have taken up to adviceTimeout; what the PASS was reached on must still hold now,
                // or EdrakQi acts on nothing and the next evaluation judges what changed (ADR-068 s4.4).
                var reread = record.read(experienceRef, version);
                var current = GateRules.hash(reread.beforeHandOver() == null ? reread : reread.beforeHandOver());
                if (!current.equals(verdict.inputsHash())) {
                    var held = new LinkedHashMap<String, Object>(verdict.acted() == null ? Map.of() : verdict.acted());
                    held.put("inputsChanged", "the record changed after this PASS was reached; nothing was acted on");
                    held.put("at", now.toString());
                    verdicts.acted(stored.id(), held);
                    return Optional.of(verdict.stored(verdict.id(), verdict.evaluatedAt(), held));
                }
                // ADR-103 G (audit D-2): EdrakQi hands over only on a verdict whose full standing completes
                // manufacturing; the advance reads it off the verdict. In dry run it is read as though live, so what
                // EdrakQi would do is what it will do once live.
                var standing = standings == null ? null
                        : standings.standing(verdict, reread, false, switches.dryRun());
                var acted = new LinkedHashMap<String, Object>(advance.act(
                        standing == null ? verdict : verdict.withStanding(standing), switches.dryRun()));
                // What was qualified or issued under this verdict before stays on it.
                var before = verdict.acted() == null ? Map.<String, Object>of() : verdict.acted();
                for (var key : java.util.List.of("qualified", "handedOver")) {
                    if (before.get(key) != null && acted.get(key) == null) {
                        acted.put(key, before.get(key));
                    }
                }
                acted.put("at", now.toString());
                verdicts.acted(stored.id(), acted);
                verdict = verdict.stored(verdict.id(), verdict.evaluatedAt(), acted);
            }
            return Optional.of(verdict);
        }
    }

    /** Dry run (ADR-089): every confirmed experience gets a verdict, not only the build-ready ones. */
    boolean everyConfirmed() {
        return switches.on() && switches.dryRun();
    }

    /** The latest verdict on the experience, or empty when the gate never evaluated it. */
    public Optional<GateVerdict> latest(String experienceRef) {
        return verdicts.latest(experienceRef);
    }

    /** Why the package may not be sent to the model, or null: the experience or a vision statement above the ceiling. */
    private String aboveAdviceCeiling(GateInputs inputs) {
        var ceiling = properties.adviceCeiling();
        var above = new java.util.ArrayList<String>();
        if (!ceiling.isAtLeastAsSensitiveAs(inputs.pkg().classification())) {
            above.add(inputs.experienceRef() + " (" + inputs.pkg().classification() + ")");
        }
        inputs.vision().stream().filter(v -> !ceiling.isAtLeastAsSensitiveAs(v.classification()))
                .forEach(v -> above.add(v.tag() + " (" + v.classification() + ")"));
        // ADR-102 A: the chosen design is filed at the most sensitive of the experience's and its sources'
        // classifications; a CONFIDENTIAL source behind an INTERNAL experience makes it CONFIDENTIAL. The model judges
        // this realization or nothing: above the ceiling it is not asked, and absent advice holds as it always has.
        var design = inputs.pkg().design();
        if (design != null && design.classification() != null
                && !ceiling.isAtLeastAsSensitiveAs(design.classification())) {
            above.add(design.ref() + " (" + design.classification() + ")");
        }
        return above.isEmpty() ? null : "not sent to the model: " + String.join(", ", above)
                + " is above the advice ceiling " + ceiling;
    }

    /** Unchanged inputs, advice that was had, and recent enough to stand: the model is not asked again. */
    private boolean fresh(ConstitutionalGateVerdicts.Stored last, String hash, java.time.Instant now) {
        var prior = last.verdict();
        return hash.equals(prior.inputsHash()) && last.advisedAt() != null
                && (prior.adviceStatus() == GateVerdict.AdviceStatus.AVAILABLE
                || prior.adviceStatus() == GateVerdict.AdviceStatus.REUSED)
                && Duration.between(last.advisedAt(), now).compareTo(properties.adviceFreshFor()) < 0;
    }

    private static boolean same(GateVerdict a, GateVerdict b) {
        return a.experienceVersion() == b.experienceVersion() && a.verdict() == b.verdict()
                && Objects.equals(a.inputsHash(), b.inputsHash()) && Objects.equals(a.reasons(), b.reasons())
                && Objects.equals(a.checks(), b.checks()) && Objects.equals(a.concerns(), b.concerns())
                && a.adviceStatus() == b.adviceStatus();
    }
}
