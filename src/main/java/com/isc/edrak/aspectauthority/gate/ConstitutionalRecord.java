package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import com.isc.edrak.constitution.vision.VisionStatementReader.VisionStatement;
import com.isc.edrak.critic.CritiqueReport;
import com.isc.edrak.critic.ExperienceCritic;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads, from governed state, everything EdrakQi's constitutional gate decides on (ADR-068): the journey's readiness
 * as the review computes it, the critic's report on exactly the version judged, the principles the experience names
 * and which are confirmed, the confirmed vision statements that apply and the confirmed evidence that addresses each.
 * Read as EdrakQi ({@code SYSTEM edrakqi}), which sees proposals, so an open decision or a proposed-only facet is
 * never hidden from the gate.
 *
 * <p>Vision evidence mirrors how a tagged facet is covered: CONFIRMED knowledge whose concept codes carry
 * {@code vision:<code>} and that is bound to the experience (it carries {@code experience:<EXP>} or the experience
 * cites it), or a CONFIRMED decision filed for the experience whose text carries the token. Proposed evidence never
 * addresses a vision statement. It must also carry every facet the statement expects (V108; vision statements §5,
 * condition 3); what the closest tagged evidence lacks is kept, so the gate's reason names the missing facets. The
 * query is {@link ConstitutionalEvidence}'s, shared with EdrakQi's ask.
 */
@Component
public class ConstitutionalRecord {

    static final CallerIdentity EDRAKQI = CallerIdentity.system("edrakqi");

    private final ExperienceJourneyService journeys;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final ExperienceCritic critic;
    private final ConstitutionService constitution;
    private final ObjectProvider<VisionStatementReader> vision;
    private final ConstitutionalEvidence evidence;
    private final PlatformTransactionManager transactions;
    private final GateBindings bindings;
    private final ConstitutionalGateProperties properties;

    public ConstitutionalRecord(ExperienceJourneyService journeys, ExperienceLifecycleService experiences,
                                ExperienceVersionRepository versions, ExperienceCritic critic,
                                ConstitutionService constitution, ObjectProvider<VisionStatementReader> vision,
                                ConstitutionalEvidence evidence, PlatformTransactionManager transactions,
                                GateBindings bindings, ConstitutionalGateProperties properties) {
        this.bindings = bindings;
        this.properties = properties;
        this.journeys = journeys;
        this.experiences = experiences;
        this.versions = versions;
        this.critic = critic;
        this.constitution = constitution;
        this.vision = vision;
        this.evidence = evidence;
        this.transactions = transactions;
    }

    /**
     * @param version the version asked about, or null for the one the readiness reads (the latest confirmed)
     */
    GateInputs read(String experienceRef, Long version) {
        var journey = journeys.journey(experienceRef, EDRAKQI, false);
        var judged = journey.version();
        var readiness = journey.readiness();
        var critique = critiqueOf(journey.publicId(), judged);

        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            var e = experiences.require(experienceRef);
            var v = versions.findByExperienceIdAndVersion(e.getId(), judged).orElseThrow();
            String versionProblem = null;
            if (version != null && version != judged) {
                versionProblem = "v" + version + " was asked about; the readiness reads v" + judged
                        + (journey.state().equals("CONFIRMED") ? ", the confirmed version" : "");
            }

            var blocked = new ArrayList<String>();
            for (var gate : List.of(readiness.approval(), readiness.feasibility())) {
                gate.checks().stream().filter(c -> !c.ok()).forEach(c -> blocked.add(c.label() + " — " + c.detail()));
            }

            var named = List.copyOf(v.getPrincipleCodes() == null ? List.<String>of() : v.getPrincipleCodes());
            var confirmed = new LinkedHashMap<String, String>();
            for (var p : constitution.confirmedPrinciplesInScope(ConstitutionService.SCOPE_EXPERIENCE)) {
                if (named.contains(p.getPrinciple().getCode())) {
                    confirmed.put(p.getPrinciple().getCode(), p.getTitle());
                }
            }

            var reader = vision.getIfAvailable();
            List<VisionStatement> applying = reader == null ? List.of()
                    : List.copyOf(reader.confirmedApplyingTo(v.getDomainCodes()));
            var visionEvidence = new LinkedHashMap<String, List<String>>();
            var shortfall = new LinkedHashMap<String, List<String>>();
            for (var s : applying) {
                var addressing = evidence.addressing(e.getId(), e.getPublicId(), v, s);
                visionEvidence.put(s.code(), addressing.refs());
                if (!addressing.lacks().isEmpty()) {
                    shortfall.put(s.code(), addressing.lacks());
                }
            }

            var principleEvidence = new LinkedHashMap<String, List<String>>();
            for (var p : named) {
                principleEvidence.put(p, evidence.tagged(e.getId(), e.getPublicId(), v, "principle:" + p));
            }

            var facets = readiness.facets().stream().map(f -> new GateInputs.Facet(f.code(), f.title(), f.status(),
                    f.evidence().stream().map(ExperienceJourneyService.Item::state).toList())).toList();

            var steps = journey.graph() == null ? List.<String>of() : journey.graph().nodes().stream()
                    .filter(n -> "STEP".equals(n.kind())).map(n -> n.actor() == null || n.actor().isBlank()
                            ? n.title() : n.actor() + ": " + n.title()).toList();
            var pkg = new ConstitutionalAdvisor.Package(journey.publicId(), judged, journey.name(),
                    v.getDesiredHumanOutcome(), v.getDesiredBusinessOutcome(), steps,
                    readiness.facets().stream().map(f -> new ConstitutionalAdvisor.FacetEvidence(f.code(),
                            f.evidence().stream().map(ExperienceJourneyService.Item::title).toList())).toList(),
                    confirmed.entrySet().stream().map(x -> new ConstitutionalAdvisor.Principle(x.getKey(), x.getValue())).toList(),
                    applying.stream().map(s -> new ConstitutionalAdvisor.Vision(s.code(), s.statement(), s.normativeTest())).toList(),
                    v.getClassification());

            // ADR-102 A: the design a person chose, the pain version its round answers, the constitution in force and
            // the newest blueprint: what this verdict is bound to. The chosen design is shown to the model too.
            var now = bindings.now(journey.publicId(), judged, v.getDomainCodes(), named);
            var evidenceRead = new ArrayList<String>();
            principleEvidence.values().forEach(evidenceRead::addAll);
            visionEvidence.values().forEach(evidenceRead::addAll);
            var binding = GateBindings.binding(judged, now, evidenceRead);
            var design = now.design();
            return new GateInputs(journey.publicId(), judged, v.getId(), versionProblem, readiness.state(),
                    "PASS".equals(readiness.approval().status()), "PASS".equals(readiness.feasibility().status()),
                    List.copyOf(blocked), critique, named, Map.copyOf(confirmed), applying, Map.copyOf(visionEvidence),
                    Map.copyOf(principleEvidence), facets, design == null ? pkg : pkg.withDesign(shown(design)),
                    Map.copyOf(shortfall), readiness.readyOn())
                    .withDesign(design, binding, properties.requireDesign());
        });
    }

    /**
     * The chosen design as the model is shown it: data, like the rest of the package. Its words only when no expert's
     * pain stands behind it (EOC-001 Article 11); its classification always, so the ceiling is applied to it.
     */
    static ConstitutionalAdvisor.ChosenDesign shown(GateInputs.Design d) {
        var words = !d.wordsWithheld();
        return new ConstitutionalAdvisor.ChosenDesign(d.ref(), words ? d.name() : GateVerdict.WITHHELD,
                words ? d.description() : GateVerdict.WITHHELD, d.basis(), d.round(),
                d.decidedRound(), d.painRef() == null ? null : d.painRef() + (d.painVersion() == null ? ""
                : "@" + d.painVersion()), d.facetsOpen(),
                d.gaps().stream().map(com.isc.edrak.alternative.DesignAlternatives.Gap::capability).toList(),
                d.requirements().stream().filter(com.isc.edrak.alternative.DesignAlternatives.Requirement::met)
                        .map(com.isc.edrak.alternative.DesignAlternatives.Requirement::tag).toList(),
                d.requirements().stream().filter(r -> !r.met())
                        .map(com.isc.edrak.alternative.DesignAlternatives.Requirement::tag).toList(),
                words ? d.summary() : GateVerdict.WITHHELD, d.classification(), d.wordsWithheld());
    }

    /**
     * The critic's report on exactly this version: one that already stands on these very inputs (the critic's own
     * reuse rule — the version, the assembly, the confirmed principles and the decisions unchanged), else a new run.
     * In its own transaction, so a refusal does not poison the read.
     */
    private GateInputs.Critique critiqueOf(String experienceRef, long version) {
        var tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        CritiqueReport report;
        try {
            report = tx.execute(status -> critic.reusable(experienceRef, version, EDRAKQI)
                    .orElseGet(() -> critic.critique(experienceRef, version, EDRAKQI)));
        } catch (RuntimeException notCritiquable) {
            return null;
        }
        if (report == null) {
            return null;
        }
        var violations = report.findings().stream().filter(f -> "VIOLATION".equalsIgnoreCase(f.severity()))
                .map(f -> f.principleCode() + ": " + f.message()).toList();
        return new GateInputs.Critique(report.canonicalPublicId(), report.experienceVersion(), report.violations(), violations,
                report.principlesChecked() == null ? List.of() : List.copyOf(report.principlesChecked()));
    }

}
