package com.isc.edrak.suggestion;

import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.transaction.TransactionPatternRegister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Withdraws the originals V100 copied into the suggestion register (the
 * owner, 18 October 2026): each PAIN-, EXP- or TXP- version automatic enrichment
 * proposed, that is still PROPOSED, becomes REJECTED with the reason "Moved to
 * Helix suggestions as SUG-…", through the registers' own path — validation
 * record, audit, outbox PAIN_REJECTED / EXPERIENCE_REJECTED /
 * TRANSACTION_PATTERN_REJECTED — as the system
 * {@value #ACTOR}. Nothing to undo in the graph: a PROPOSED version was never
 * projected.
 *
 * <p>Runs once the service is ready, every start; idempotent, because it acts
 * only on originals still PROPOSED, and a version a person has decided in the
 * meantime is theirs and left alone. Each withdrawal is its own transaction: one
 * that fails is logged and the rest go on, and the next start tries it again.
 */
@Component
public class LegacyHelixProposalRetirement {

    private static final Logger log = LoggerFactory.getLogger(LegacyHelixProposalRetirement.class);

    /** Who withdraws: EdrakQi itself, as the system. */
    public static final String ACTOR = "edrakqi";

    /** What one run did: the originals withdrawn, and the ones that could not be. */
    public record Run(List<String> withdrawn, List<String> failed) {
    }

    private final JdbcTemplate jdbc;
    private final PainRegister pains;
    private final ExperienceLifecycleService experiences;
    private final TransactionPatternRegister patterns;
    private final KnowledgeLifecycleService knowledge;
    private final boolean enabled;

    public LegacyHelixProposalRetirement(JdbcTemplate jdbc, PainRegister pains, ExperienceLifecycleService experiences,
                                         TransactionPatternRegister patterns, KnowledgeLifecycleService knowledge,
                                         @Value("${edrak.helix.suggestions.retire-legacy-on-start:true}")
                                         boolean enabled) {
        this.jdbc = jdbc;
        this.pains = pains;
        this.experiences = experiences;
        this.patterns = patterns;
        this.knowledge = knowledge;
        this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        if (!enabled) {
            return;
        }
        try {
            var run = retire();
            if (!run.withdrawn().isEmpty() || !run.failed().isEmpty()) {
                log.info("Helix proposals moved to suggestions: {} withdrawn {}, {} not withdrawn {}",
                        run.withdrawn().size(), run.withdrawn(), run.failed().size(), run.failed());
            }
        } catch (RuntimeException failed) {
            // Never a reason not to start: the next start tries again.
            log.warn("Withdrawing the Helix proposals moved to suggestions did not run: {}", failed.getMessage());
        }
    }

    /** Withdraws every moved original still PROPOSED; callable on its own. */
    public Run retire() {
        var caller = CallerIdentity.system(ACTOR);
        var withdrawn = new ArrayList<String>();
        var failed = new ArrayList<String>();
        for (var moved : stillProposed()) {
            var original = moved.ref() + " v" + moved.version();
            try {
                var done = switch (moved.kind()) {
                    case "PAIN" -> pains.withdrawAsSuggestion(moved.ref(), moved.version(), moved.suggestionRef(),
                            caller).isPresent();
                    case "EXPERIENCE" -> experiences.withdrawAsSuggestion(moved.ref(), moved.version(),
                            moved.suggestionRef(), caller).isPresent();
                    case "TRANSACTION_PATTERN" -> patterns.withdrawAsSuggestion(moved.ref(), moved.version(),
                            moved.suggestionRef(), caller).isPresent();
                    case "KNOWLEDGE" -> knowledge.withdrawAsSuggestion(moved.ref(), moved.version(),
                            moved.suggestionRef(), caller).isPresent();
                    default -> false;
                };
                if (done) {
                    withdrawn.add(original + " -> " + moved.suggestionRef());
                }
            } catch (RuntimeException refused) {
                log.warn("{} was not withdrawn into {}: {}", original, moved.suggestionRef(), refused.getMessage());
                failed.add(original);
            }
        }
        return new Run(List.copyOf(withdrawn), List.copyOf(failed));
    }

    private record Moved(String suggestionRef, String kind, String ref, long version) {
    }

    /** The originals V100 copied that are still PROPOSED, oldest first. */
    private List<Moved> stillProposed() {
        return jdbc.query("""
                SELECT h.public_id, h.legacy_object_kind, h.legacy_object_ref, h.legacy_object_version
                  FROM helix_suggestion h
                 WHERE (h.legacy_object_kind = 'PAIN' AND EXISTS (
                           SELECT 1 FROM pain_version v JOIN pain p ON p.id = v.pain_id
                            WHERE p.public_id = h.legacy_object_ref AND v.version = h.legacy_object_version
                              AND v.state = 'PROPOSED'))
                    OR (h.legacy_object_kind = 'EXPERIENCE' AND EXISTS (
                           SELECT 1 FROM experience_version v JOIN experience e ON e.id = v.experience_id
                            WHERE e.public_id = h.legacy_object_ref AND v.version = h.legacy_object_version
                              AND v.state = 'PROPOSED'))
                    OR (h.legacy_object_kind = 'TRANSACTION_PATTERN' AND EXISTS (
                           SELECT 1 FROM transaction_pattern_version v JOIN transaction_pattern t ON t.id = v.pattern_id
                            WHERE t.public_id = h.legacy_object_ref AND v.version = h.legacy_object_version
                              AND v.state = 'PROPOSED'))
                    OR (h.legacy_object_kind = 'KNOWLEDGE' AND EXISTS (
                           SELECT 1 FROM knowledge_version v JOIN knowledge_entry k ON k.id = v.knowledge_id
                            WHERE k.public_id = h.legacy_object_ref AND v.version = h.legacy_object_version
                              AND v.state = 'PROPOSED'))
                 ORDER BY h.created_at, h.public_id
                """, (rs, i) -> new Moved(rs.getString("public_id"), rs.getString("legacy_object_kind"),
                rs.getString("legacy_object_ref"), rs.getLong("legacy_object_version")));
    }
}
