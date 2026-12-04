package com.isc.edrak.challenge;

import com.isc.edrak.pain.PainContests;
import com.isc.edrak.suggestion.HelixSuggestionsLanded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

/**
 * Each alternative, challenge and experiment Helix offers on a weighed pain is checked against memory as it lands
 * (ADR-100 part A), and — behind {@code edrak.pain.contest.from-challenge}, default off — a challenge whose check
 * found a contradicting confirmed record opens a contest on a confirmed pain.
 *
 * <p>Heard after the suggestions' commit ({@link HelixSuggestionsLanded}). A check that fails is logged and never
 * undoes the weighing; the next sync simply has no INVESTIGATE move for that suggestion.
 *
 * <p>ADR-102 part B: once a check is recorded, the model is asked about its related records on its own thread
 * ({@link StanceJudging#submit}); and only validated stances call for a contest — the rule's open recorded
 * contradictions as before, a model's CONTRADICTING only once a person with authority validated it (heard after that
 * commit, {@link EvidenceStances.Decided}).
 */
@Component
public class ChallengeChecks {

    private static final Logger log = LoggerFactory.getLogger(ChallengeChecks.class);

    private final ChallengeAssessments assessments;
    private final PainContests contests;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final boolean contestFromChallenge;
    private ObjectProvider<StanceJudging> judging;

    public ChallengeChecks(ChallengeAssessments assessments, PainContests contests, JdbcTemplate jdbc,
                           PlatformTransactionManager transactions,
                           @Value("${edrak.pain.contest.from-challenge:false}") boolean contestFromChallenge) {
        this.assessments = assessments;
        this.contests = contests;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.contestFromChallenge = contestFromChallenge;
    }

    @Autowired(required = false)
    public void setJudging(ObjectProvider<StanceJudging> judging) {
        this.judging = judging;
    }

    /** Whether a challenge's check may open a contest. */
    public boolean contestFromChallenge() {
        return contestFromChallenge;
    }

    /** After the register's commit; it may publish with no transaction open, hence the fallback. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLanded(HelixSuggestionsLanded landed) {
        if (landed == null || landed.refs() == null || landed.refs().isEmpty()) {
            return;
        }
        // Only the kinds about a pain are checked; the rest of the answer is not read again.
        var about = jdbc.queryForList("""
                select public_id from helix_suggestion where public_id = any(?)
                   and kind in ('ALTERNATIVE', 'CHALLENGE', 'EXPERIMENT') order by public_id""", String.class,
                (Object) landed.refs().toArray(String[]::new));
        for (var ref : about) {
            check(ref);
        }
    }

    /** Checks one suggestion and, when the switch is on, opens the contest its check calls for. */
    public Optional<ChallengeAssessments.Assessment> check(String suggestionRef) {
        try {
            var assessed = assessments.assess(suggestionRef);
            assessed.ifPresent(this::contestIfCalledFor);
            var judge = judging == null ? null : judging.getIfAvailable();
            if (judge != null) {
                assessed.ifPresent(a -> judge.submit(a.ref()));
            }
            return assessed;
        } catch (RuntimeException failure) {
            log.warn("{}: Helix's suggestion was not checked against memory: {}", suggestionRef, failure.getMessage());
            return Optional.empty();
        }
    }

    /**
     * A person decided a stance: when it leaves a validated CONTRADICTING toward the pain version, the contest the
     * challenge calls for is opened (switch permitting), as for the rule's.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onDecided(EvidenceStances.Decided decided) {
        if (!contestFromChallenge || decided == null || decided.stance() != EvidenceStance.Stance.CONTRADICTING
                || decided.validation() != EvidenceStance.Validation.VALIDATED) {
            return;
        }
        try {
            assessments.find(decided.assessmentRef()).ifPresent(this::contestIfCalledFor);
        } catch (RuntimeException failure) {
            log.warn("{}: the contest a validated stance calls for was not considered: {}", decided.assessmentRef(),
                    failure.getMessage());
        }
    }

    private void contestIfCalledFor(ChallengeAssessments.Assessment a) {
        if (!contestFromChallenge || !"CHALLENGE".equals(a.suggestionKind()) || a.contradictingRefs().isEmpty()
                || a.contestRef() != null) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> contests.openFromChallenge(a.ref())
                    .ifPresent(c -> assessments.contested(a.ref(), c.ref())));
        } catch (RuntimeException failure) {
            log.warn("{}: the contest the challenge {} calls for was not opened: {}", a.ref(), a.suggestionRef(),
                    failure.getMessage());
        }
    }
}
