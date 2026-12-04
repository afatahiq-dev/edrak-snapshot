package com.isc.edrak.manufacturing;

import com.isc.edrak.accounts.ConsoleAccounts;
import com.isc.edrak.acquisition.AcquisitionRequest;
import com.isc.edrak.acquisition.AcquisitionRequestService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The two gap registers close together (ADR-093 amendment 2). EdrakQi keeps two lists of what an experience lacks: the
 * manufacturing tasks ({@code FACET:<code>}, ADR-093) and the acquisition requests (ACQ-, ruling B §5). Until 3 November
 * 2026 nothing tied them: EXP-00000059's facet tasks were DONE and it was handed over, while ACQ-00000632 to 639 for
 * the same facets still stood OPEN, asking the enterprise for what the record already held.
 *
 * <ul>
 *   <li>When the engine closes a {@code FACET:<code>} task because the record shows the facet COVERED, every OPEN or
 *       PROPOSED request for the same experience and facet closes with it (CLOSED), the reason citing the MFT- and the
 *       covering evidence ({@link #closeWithTask}).</li>
 *   <li>The other way needs nothing new: a request closed by its confirmed answer is evidence the readiness reads, the
 *       facet reads COVERED, and the engine's next walk closes the task.</li>
 *   <li>An administrator may close, once, the requests whose facet the record already shows COVERED
 *       ({@link #reconcile}): idempotent, never one whose facet is not covered, never run on its own.</li>
 * </ul>
 */
@Service
public class GapRegisters {

    private static final Logger log = LoggerFactory.getLogger(GapRegisters.class);

    public static final String ACTION_RECONCILED = "ACQUISITIONS_RECONCILED";
    public static final String OBJECT = "ACQUISITION_REQUEST";

    /** One request closed, and why. */
    public record Closed(String acquisition, String experience, String facet, String was, String because) {
    }

    /** What a reconciliation did: the live facet requests it read, those it closed, and those it left. */
    public record Reconciliation(int examined, int closed, int left, List<Closed> closures) {

        public Reconciliation {
            closures = closures == null ? List.of() : List.copyOf(closures);
        }
    }

    private final ExperienceJourneyService journeys;
    private final ManufacturingTasks tasks;
    private final AuditService audit;
    private final ObjectProvider<AcquisitionRequestService> acquisitions;
    private final TransactionTemplate tx;

    public GapRegisters(ExperienceJourneyService journeys, ManufacturingTasks tasks, AuditService audit,
                        ObjectProvider<AcquisitionRequestService> acquisitions, PlatformTransactionManager transactions) {
        this.journeys = journeys;
        this.tasks = tasks;
        this.audit = audit;
        this.acquisitions = acquisitions;
        this.tx = new TransactionTemplate(transactions);
    }

    /**
     * The engine closed a FACET task because the record no longer shows its blocker: if the facet now reads COVERED,
     * the requests for it close too. A facet closed for any other reason (the experience lost its confirmed version)
     * leaves the requests as they stand.
     */
    List<Closed> closeWithTask(ManufacturingTasks.Task task, ExperienceJourneyService.Readiness readiness,
                               CallerIdentity caller) {
        var service = acquisitions.getIfAvailable();
        if (service == null || readiness == null || !Blockers.FACET.equals(task.kind()) || task.subject() == null) {
            return List.of();
        }
        var facet = readiness.facets().stream().filter(f -> task.subject().equals(f.code())).findFirst().orElse(null);
        if (facet == null || !"COVERED".equals(facet.status())) {
            return List.of();
        }
        var reason = task.publicId() + " is done (the record no longer shows " + task.blocker() + "): "
                + covering(facet) + ".";
        return closed(service.closeCoveredByRecord(task.experienceRef(), facet.code(), reason, caller),
                task.experienceRef(), facet.code(), reason);
    }

    /**
     * Closes every OPEN or PROPOSED facet request whose facet the record already shows COVERED, reading each
     * experience's readiness as the review page does. Idempotent: a second run finds nothing left to close. Never
     * closes one whose facet is missing, proposed or contradicted. An administrator's act (edrak.admin), never an
     * agent's; audited with what it closed.
     */
    public Reconciliation reconcile(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(ConsoleAccounts.SCOPE_ADMIN)) {
            tx.executeWithoutResult(status -> audit.recordDenied(caller, ACTION_RECONCILED, OBJECT, null, null, null,
                    Map.of("reason", "not an administrator")));
            throw new NotAuthorizedException("Closing acquisition requests the record already answers is an "
                    + "administrator's act: a person holding " + ConsoleAccounts.SCOPE_ADMIN + ".");
        }
        var service = acquisitions.getIfAvailable();
        if (service == null) {
            return new Reconciliation(0, 0, 0, List.of());
        }
        var byExperience = new LinkedHashMap<String, List<AcquisitionRequest>>();
        for (var r : service.live()) {
            if (r.getFacetCode() != null && !r.getFacetCode().isBlank()) {
                byExperience.computeIfAbsent(r.getForCycle(), k -> new ArrayList<>()).add(r);
            }
        }
        var examined = byExperience.values().stream().mapToInt(List::size).sum();
        var closures = new ArrayList<Closed>();
        for (var entry : byExperience.entrySet()) {
            var ref = entry.getKey();
            ExperienceJourneyService.Readiness readiness;
            try {
                readiness = journeys.journeyAsRecorded(ref, ManufacturingEngine.system()).readiness();
            } catch (RuntimeException unreadable) {
                log.warn("Reconciliation could not read {}: {}", ref, unreadable.getMessage());
                continue;
            }
            if (readiness == null) {
                continue;
            }
            var codes = entry.getValue().stream().map(AcquisitionRequest::getFacetCode).distinct().toList();
            for (var code : codes) {
                var facet = readiness.facets().stream().filter(f -> code.equals(f.code())).findFirst().orElse(null);
                if (facet == null || !"COVERED".equals(facet.status())) {
                    continue;
                }
                var task = tasks.done(ref, 200).stream()
                        .filter(t -> Blockers.key(Blockers.FACET, code).equals(t.blocker())).findFirst()
                        .map(t -> " (" + t.publicId() + " done)").orElse("");
                var reason = "the record shows " + code + " of " + ref + " covered" + task + ": " + covering(facet)
                        + "; closed by an administrator's reconciliation.";
                closures.addAll(closed(service.closeCoveredByRecord(ref, code, reason, caller), ref, code, reason));
            }
        }
        tx.executeWithoutResult(status -> audit.recordAllowed(caller, ACTION_RECONCILED, OBJECT, null, null, null,
                Map.of("examined", examined, "closed", closures.stream().map(Closed::acquisition).toList())));
        return new Reconciliation(examined, closures.size(), examined - closures.size(), closures);
    }

    /** "covered by KN-…, DEC-…": the confirmed evidence the facet rests on. */
    static String covering(ExperienceJourneyService.FacetCoverage facet) {
        var refs = facet.evidence().stream().filter(i -> "CONFIRMED".equals(i.state()) && i.id() != null)
                .map(ExperienceJourneyService.Item::id).distinct().toList();
        return "covered by " + (refs.isEmpty() ? "the record's own fields" : String.join(", ", refs));
    }

    private static List<Closed> closed(List<AcquisitionRequest> requests, String ref, String code, String reason) {
        return requests.stream().map(r -> new Closed(r.getPublicId(), ref, code,
                r.getProposedPublicId() == null ? "OPEN" : "PROPOSED", reason)).toList();
    }
}
