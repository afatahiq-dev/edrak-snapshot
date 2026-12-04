package com.isc.edrak.knowledge;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.provenance.UnresolvedEvidenceException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Many decisions in one request (owner, 18 Oct 2026: "tick several and confirm
 * or reject them together with one reason. The owner still makes every
 * decision.").
 *
 * <p>A batch is only many single decisions. Each item goes through
 * {@link KnowledgeLifecycleService#confirm} or {@link KnowledgeLifecycleService#reject}
 * exactly as the single endpoints call them, in its own transaction — so each
 * keeps its own authority check, citation gate, validation record, audit rows
 * and outbox event, and one refused or failed item never undoes or stops the
 * rest. Nothing here decides on its own: no item is chosen for the person, and
 * the citation gate's second press is honoured only when the person sent it,
 * as the single confirm honours it.
 *
 * <p>Deliberately not {@code @Transactional}: a transaction around the loop
 * would make the items one decision, and a refusal anywhere would roll back
 * every other.
 *
 * <p>Agents are refused before anything is read (ADR-004). Besides each item's
 * own rows, the batch leaves one {@value #ACTION_BATCH} row with its counts, so
 * the record shows the decisions were taken together and under which reason.
 */
@Service
public class KnowledgeBatchDecider {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(KnowledgeBatchDecider.class);

    public static final String ACTION_BATCH = "KNOWLEDGE_DECISIONS_BATCH";
    public static final int MAX_ITEMS = 200;

    public enum Decision { CONFIRM, REJECT }

    public record Target(String ref, long version) {
    }

    public record DecidedItem(String ref, long version, String state) {
    }

    public record RefusedItem(String ref, long version, String code, String message) {
    }

    public record DecisionsOutcome(List<DecidedItem> decided, List<RefusedItem> refused) {
    }

    private final KnowledgeLifecycleService lifecycle;
    private final KnowledgeEntryRepository entryRepository;
    private final KnowledgeVersionRepository versionRepository;
    private final AuditService auditService;
    private final TransactionTemplate transactions;

    public KnowledgeBatchDecider(KnowledgeLifecycleService lifecycle, KnowledgeEntryRepository entryRepository,
                                 KnowledgeVersionRepository versionRepository, AuditService auditService,
                                 PlatformTransactionManager transactionManager) {
        this.lifecycle = lifecycle;
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.auditService = auditService;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * Decides each item in turn. The same item named twice is decided once.
     *
     * @throws IllegalArgumentException no decision, a blank reason, or not 1 to {@value #MAX_ITEMS} items
     * @throws NotAuthorizedException   an agent, or a caller without the validate scope
     */
    public DecisionsOutcome decide(Decision decision, String reason, boolean acceptUnresolvedEvidence, List<Target> items,
                          CallerIdentity caller) {
        if (decision == null) {
            throw new IllegalArgumentException("decision must be CONFIRM or REJECT.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Every decision carries a reason (section 6.1); reason is blank.");
        }
        if (items == null || items.isEmpty() || items.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("A batch decides 1 to %d items; this one names %d."
                    .formatted(MAX_ITEMS, items == null ? 0 : items.size()));
        }
        requireValidator(caller, decision, items.size());

        var unique = new LinkedHashSet<Target>(items);
        var decided = new ArrayList<DecidedItem>();
        var refused = new ArrayList<RefusedItem>();
        for (var item : unique) {
            if (item == null || item.ref() == null || item.ref().isBlank()) {
                refused.add(new RefusedItem(item == null ? null : item.ref(), item == null ? 0 : item.version(),
                        "NOT_FOUND", "An item names no knowledge."));
                continue;
            }
            var ref = item.ref().strip();
            var refusal = precheck(ref, item.version(), caller);
            if (refusal != null) {
                refused.add(refusal);
                continue;
            }
            try {
                var result = decision == Decision.CONFIRM
                        ? lifecycle.confirm(ref, item.version(), reason, acceptUnresolvedEvidence, caller)
                        : lifecycle.reject(ref, item.version(), reason, caller);
                decided.add(new DecidedItem(ref, item.version(), result.getState().name()));
            } catch (UnresolvedEvidenceException gate) {
                refused.add(new RefusedItem(ref, item.version(), "EVIDENCE_UNRESOLVED", gate.getMessage()));
            } catch (NotAuthorizedException denied) {
                refused.add(new RefusedItem(ref, item.version(), "NOT_AUTHORIZED", denied.getMessage()));
            } catch (com.isc.edrak.governance.RefusedException coded) {
                // A coded refusal keeps its code (OWN_PROPOSAL: the person proposed it themselves).
                refused.add(new RefusedItem(ref, item.version(), coded.code(), coded.getMessage()));
            } catch (KnowledgeNotFoundException missing) {
                refused.add(new RefusedItem(ref, item.version(), "NOT_FOUND", missing.getMessage()));
            } catch (IllegalLifecycleTransitionException moved) {
                refused.add(new RefusedItem(ref, item.version(), "NOT_PROPOSED", moved.getMessage()));
            } catch (OptimisticLockingFailureException raced) {
                refused.add(new RefusedItem(ref, item.version(), "CONFLICT",
                        "Someone else changed %s v%d while this was deciding it; read it again."
                                .formatted(ref, item.version())));
            } catch (RuntimeException failed) {
                // Said per item rather than thrown: the items already decided
                // stand, and the person must learn which ones did not.
                log.warn("Batch {} of {} v{} failed: {}", decision, ref, item.version(), failed.toString());
                refused.add(new RefusedItem(ref, item.version(), "FAILED",
                        "%s v%d could not be decided: %s".formatted(ref, item.version(), failed.getMessage())));
            }
        }

        var byCode = new TreeMap<String, Integer>();
        refused.forEach(r -> byCode.merge(r.code(), 1, Integer::sum));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("decision", decision.name());
        detail.put("reason", reason);
        detail.put("acceptUnresolvedEvidence", acceptUnresolvedEvidence);
        detail.put("requested", items.size());
        detail.put("decided", decided.size());
        detail.put("refused", refused.size());
        detail.put("refusedByCode", byCode);
        transactions.executeWithoutResult(status -> auditService.recordAllowed(caller, ACTION_BATCH,
                AuditService.OBJECT_KNOWLEDGE_VERSION, null, null, null, detail));
        return new DecisionsOutcome(List.copyOf(decided), List.copyOf(refused));
    }

    /**
     * What can be said before the lifecycle is asked, without deciding
     * anything: an item that does not exist, one the caller is not cleared to
     * read (refused as not found, so a batch cannot be used to learn that a
     * classified id exists), and one that is no longer a proposal.
     */
    private RefusedItem precheck(String ref, long version, CallerIdentity caller) {
        var entry = entryRepository.findByPublicId(ref);
        var found = entry.flatMap(e -> versionRepository.findByEntryIdAndVersion(e.getId(), version));
        if (found.isEmpty() || !caller.mayRead(found.get().getClassification())) {
            return new RefusedItem(ref, version, "NOT_FOUND", "No knowledge %s v%d.".formatted(ref, version));
        }
        var state = found.get().getState();
        if (state != LifecycleState.PROPOSED) {
            return new RefusedItem(ref, version, "NOT_PROPOSED",
                    "%s v%d is %s; only a proposal can be confirmed or rejected.".formatted(ref, version, state));
        }
        return null;
    }

    private void requireValidator(CallerIdentity caller, Decision decision, int size) {
        if (!caller.isAgent() && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return;
        }
        auditService.recordDenied(caller, ACTION_BATCH, AuditService.OBJECT_KNOWLEDGE_VERSION, null, null, null,
                Map.of("decision", decision.name(), "requested", size,
                        "actorType", caller.actorType().name(),
                        "reason", caller.isAgent() ? "agent-write-mode is PROPOSE_ONLY"
                                : "missing scope " + CallerIdentity.SCOPE_VALIDATE));
        throw new NotAuthorizedException(caller.isAgent()
                ? "Agent callers may propose knowledge but never validate it (agent-write-mode is PROPOSE_ONLY)."
                : "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE));
    }
}
