package com.isc.edrak.acquisition;

import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Turning what an experience lacks into what the enterprise is asked for
 * (ruling B §4, the experience-cycle checklist).
 *
 * <p>ECD-001 names sixteen facets an experience must cover before ISC calls it
 * whole — pain, outcome, personas, journey, capabilities, operations,
 * money-flow, business-model, cost-owners, compliance, data-consent, trust,
 * dispute, feedback, boundaries, principles. Which of them a given experience
 * covers is read from its own record and its own evidence: a fact, not a
 * judgement, which is why ruling B placed this in Phase 1.
 *
 * <p>This class is the join. It reads the readiness EdrakQi already computes,
 * takes the facets marked MISSING, and asks the enterprise for each — once,
 * and once only, until something changes.
 */
@Service
public class ExperienceCycleCommissioner {

    private static final Logger log = LoggerFactory.getLogger(ExperienceCycleCommissioner.class);

    /** A facet with nothing on the record behind it. STATED is not covered: saying it is not evidencing it. */
    private static final String MISSING = "MISSING";

    private final ExperienceJourneyService journeys;
    private final AcquisitionRequestService requests;
    private final AcquisitionDelegation delegation;
    private final com.isc.edrak.experience.ExperienceVersionRepository versions;

    public ExperienceCycleCommissioner(ExperienceJourneyService journeys, AcquisitionRequestService requests,
                                       AcquisitionDelegation delegation,
                                       com.isc.edrak.experience.ExperienceVersionRepository versions) {
        this.journeys = journeys;
        this.requests = requests;
        this.delegation = delegation;
        this.versions = versions;
    }

    /**
     * Stands the cycle's questions down when the cycle itself is rejected.
     *
     * <p>The symmetry commissioning was missing. EdrakQi asks the enterprise
     * for what an experience lacks the moment it is proposed; nothing unasked
     * when the experience was rejected, so the questions outlived the thing
     * they were asked for and the standing notice kept re-announcing them to
     * Labeeb on every session open.
     *
     * <p>Only when <em>nothing</em> of the experience still stands. A rejected
     * version beside a live one is an ordinary redraft, and the questions
     * belong to the experience rather than to any one version of it.
     *
     * @return how many requests stood down
     */
    @Transactional
    public int standDown(String experienceReference, String reason, CallerIdentity caller) {
        var stillStanding = versions.findByExperiencePublicId(experienceReference).stream()
                .anyMatch(v -> v.getState() == com.isc.edrak.governance.LifecycleState.PROPOSED
                        || v.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED);
        if (stillStanding) {
            return 0;
        }
        return requests.withdrawForCycle(experienceReference, reason, caller);
    }

    /**
     * Commission the evidence one experience still lacks.
     *
     * @param dueBy optional; a request without one never expires, which is
     *              right for a facet nobody is waiting on and wrong for one
     *              blocking a build
     * @return the requests now standing for this cycle, whether opened here or
     *         already open from a previous pass
     */
    @Transactional
    public List<AcquisitionRequest> commission(String experienceReference, LocalDate dueBy, CallerIdentity caller) {
        return commission(experienceReference, dueBy, caller, null);
    }

    /**
     * The same, knowing the conversation the experience was proposed in: that
     * conversation is about it by definition, and is the first place its
     * questions may be offered (ADR-065).
     */
    @Transactional
    public List<AcquisitionRequest> commission(String experienceReference, LocalDate dueBy, CallerIdentity caller,
                                               String originSessionPublicId) {
        var journey = journeys.journey(experienceReference, caller);
        var readiness = journey.readiness();
        if (readiness == null) {
            return List.of();
        }
        var opened = new ArrayList<AcquisitionRequest>();
        for (var facet : readiness.facets()) {
            if (!MISSING.equals(facet.status())) {
                continue;
            }
            opened.add(requests.requestFacet(journey.publicId(), journey.version(), facet.code(),
                    domainsOf(journey), dueBy, caller));
        }
        // One ask per cycle, not one per facet. The requests are separate
        // governed objects; the interruption is not, and the interruption is
        // the thing worth rationing.
        delegation.deliverForCycle(journey.publicId(), opened, originSessionPublicId);
        log.info("Experience {} covers {} of {} facets; {} acquisition request(s) stand against the rest.",
                journey.publicId(), readiness.covered(), readiness.of(), opened.size());
        return opened;
    }

    /**
     * The experience's domains decide who confirms what comes back, and which
     * enterprise conversation is addressed. Where it carries none the request
     * is domain-less and reaches any enterprise conversation, which is the
     * honest behaviour for an experience nobody has filed yet.
     *
     * <p>Reads the codes, not the caption. Until 5 October 2026 this returned
     * {@code List.of(journey.area())}, and {@code area} is the domains joined
     * with commas for a person to read. A one-domain experience therefore
     * yielded the valid code {@code merchant} and everything worked; a
     * two-domain one yielded {@code "merchant, fmcg-distribution"}, which is
     * not a domain, matches no authority grant under
     * {@code AuthorityAssignment.covers}, and leaves every request of that
     * cycle unaddressable however many grants a validator makes. Fourteen
     * requests on staging stood in exactly that state, and the fault was
     * invisible for as long as experiences had one domain each.
     */
    private static List<String> domainsOf(ExperienceJourneyService.Journey journey) {
        var codes = journey.domainCodes();
        return codes == null ? List.of() : codes.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();
    }
}
