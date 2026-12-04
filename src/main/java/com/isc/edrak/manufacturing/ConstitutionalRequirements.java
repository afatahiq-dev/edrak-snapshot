package com.isc.edrak.manufacturing;

import com.isc.edrak.aspectauthority.gate.ConstitutionalEvidence;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import com.isc.edrak.experience.ExperienceVersion;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ruling A5 (Architecture, 1 November 2026): constitutional evidence is manufactured, not inferred. For the version a
 * confirmed experience stands on, each principle it names and each vision statement that applies to its areas needs
 * confirmed evidence bound to that version; each one that has none is a blocker with a task of its own.
 *
 * <p>Asked exactly as the gate asks it ({@link ConstitutionalEvidence#answering}), so the desk and the gate never
 * disagree on what is missing. The critic's finding no violation answers nothing here: it is a diagnostic, not evidence.
 */
@Component
public class ConstitutionalRequirements {

    private final ConstitutionService constitution;
    private final ObjectProvider<VisionStatementReader> vision;
    private final ConstitutionalEvidence evidence;

    public ConstitutionalRequirements(ConstitutionService constitution, ObjectProvider<VisionStatementReader> vision,
                                      ConstitutionalEvidence evidence) {
        this.constitution = constitution;
        this.vision = vision;
        this.evidence = evidence;
    }

    /** One unmet requirement: the blocker, and what a ruling files to meet it (its tag, expected facets, statement). */
    record Unmet(Blockers.Blocker blocker, Map<String, Object> requirement) {
    }

    List<Unmet> unmet(String experienceRef, ExperienceVersion version) {
        var out = new ArrayList<Unmet>();
        var named = version.getPrincipleCodes() == null ? List.<String>of() : version.getPrincipleCodes();
        for (var p : constitution.confirmedPrinciplesInScope(ConstitutionService.SCOPE_EXPERIENCE)) {
            var code = p.getPrinciple().getCode();
            if (!named.contains(code)) {
                continue;
            }
            var tag = "principle:" + code;
            if (evidence.answering(experienceRef, version.getVersion(), tag, List.of()).addressed()) {
                continue;
            }
            var requirement = new LinkedHashMap<String, Object>();
            requirement.put("tag", tag);
            requirement.put("title", p.getTitle());
            requirement.put("statement", p.getInterpretation() == null ? "" : p.getInterpretation());
            requirement.put("expects", List.of());
            out.add(new Unmet(new Blockers.Blocker(Blockers.key(Blockers.PRINCIPLE_EVIDENCE, code),
                    Blockers.PRINCIPLE_EVIDENCE, code, "No confirmed evidence for v" + version.getVersion() + " shows how "
                    + "it answers the principle “" + p.getTitle() + "” (" + tag + ").", false), requirement));
        }
        var reader = vision.getIfAvailable();
        for (var s : reader == null ? List.<VisionStatementReader.VisionStatement>of()
                : reader.confirmedApplyingTo(version.getDomainCodes())) {
            var addressing = evidence.answering(experienceRef, version.getVersion(), s.tag(), s.expectsFacets());
            if (addressing.addressed()) {
                continue;
            }
            var requirement = new LinkedHashMap<String, Object>();
            requirement.put("tag", s.tag());
            requirement.put("title", s.code());
            requirement.put("statement", s.statement());
            requirement.put("expects", s.expectsFacets() == null ? List.of() : List.copyOf(s.expectsFacets()));
            var lacks = addressing.lacks().isEmpty() ? ""
                    : " The evidence tagged for it lacks " + String.join(", ", addressing.lacks().stream()
                    .map(f -> "facet:" + f).toList()) + ".";
            out.add(new Unmet(new Blockers.Blocker(Blockers.key(Blockers.VISION_EVIDENCE, s.code()),
                    Blockers.VISION_EVIDENCE, s.code(), "No confirmed evidence for v" + version.getVersion()
                    + " addresses the vision statement “" + s.statement() + "” (" + s.tag() + ")." + lacks, false),
                    requirement));
        }
        return out;
    }
}
