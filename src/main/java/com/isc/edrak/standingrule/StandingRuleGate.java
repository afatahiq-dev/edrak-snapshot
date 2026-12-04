package com.isc.edrak.standingrule;

import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The standing rules' evaluation (owner, 18 October 2026): a proposed knowledge version is weighed against the
 * confirmed rule of its area, condition by condition, and the verdict is recorded ({@code SRV-########}) with every
 * check in words a person reads.
 *
 * <ul>
 *   <li><b>ASK</b>: a condition did not hold; the knowledge waits for a person, with the reasons.</li>
 *   <li><b>WOULD_CONFIRM</b>: every condition held and the rules are in dry run
 *       ({@code EDRAK_STANDING_RULES_DRY_RUN}, the default): nothing is confirmed, no validation record is
 *       written.</li>
 *   <li><b>CONFIRMED</b>: every condition held and the rules are live: EdrakQi confirms it through
 *       {@link KnowledgeLifecycleService#confirmUnderRule}, in the name of the person who confirmed the rule and
 *       the rule's, the citation gate in force. The verdict and the confirmation commit together; if the
 *       confirmation is refused, nothing of it stands and the verdict is ASK with the refusal as its reason.</li>
 * </ul>
 *
 * <p>Off ({@code EDRAK_STANDING_RULES_ENABLED}, default false), nothing is evaluated. Agents never call this: it
 * is EdrakQi's, run by {@link StandingRuleTrigger}, and no MCP tool reaches it. A verdict whose inputs and outcome
 * are unchanged is reaffirmed in place rather than written again, as the constitutional gate's are (V088).
 */
@Component
public class StandingRuleGate implements StandingRuleEvaluator {

    private static final Logger log = LoggerFactory.getLogger(StandingRuleGate.class);

    static final CallerIdentity EDRAKQI = CallerIdentity.system("edrakqi");
    static final String ACTION_EVALUATED = "STANDING_RULE_EVALUATED";

    private final StandingRuleProperties properties;
    private final StandingRuleVerdicts record;
    private final KnowledgeEvidence evidence;
    private final ObjectProvider<KnowledgeLifecycleService> lifecycle;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate tx;

    public StandingRuleGate(StandingRuleProperties properties, StandingRuleVerdicts record, KnowledgeEvidence evidence,
                            ObjectProvider<KnowledgeLifecycleService> lifecycle, AuditService audit, Clock clock,
                            PlatformTransactionManager transactions) {
        this.properties = properties;
        this.record = record;
        this.evidence = evidence;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Whether the rules confirm anything: switched on and out of dry run. */
    public boolean live() {
        return properties.enabled() && !properties.dryRun();
    }

    @Override
    public Optional<RuleEvaluation> evaluate(String knowledgeRef, long version, String because) {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        var candidate = record.candidate(knowledgeRef, version).orElse(null);
        if (candidate == null || !"PROPOSED".equals(candidate.state())) {
            return Optional.empty();
        }
        var rules = record.confirmedRulesFor(candidate.domains());
        if (rules.isEmpty()) {
            return Optional.empty();
        }
        var rule = rules.getFirst();
        var live = live();
        var now = clock.instant();
        var checks = checks(candidate, rule, rules, live, now);
        var held = checks.stream().allMatch(RuleCheck::held);
        var hash = hash(candidate, rule, checks);
        var reasons = checks.stream().filter(c -> !c.held()).map(c -> c.condition() + ": " + c.because())
                .collect(Collectors.toCollection(ArrayList::new));

        var last = record.latest(candidate.versionId(), rule.ref());
        var outcome = !held ? RuleVerdict.ASK : live ? RuleVerdict.CONFIRMED : RuleVerdict.WOULD_CONFIRM;
        if (last.isPresent() && last.get().ruleVersion() == rule.version()
                && last.get().evaluation().verdict() == outcome && hash.equals(last.get().evaluation().inputsHash())
                && outcome != RuleVerdict.CONFIRMED) {
            record.reaffirm(last.get().id(), now);
            return Optional.of(last.get().evaluation());
        }

        var proposed = new RuleEvaluation(null, rule.ref(), rule.version(), candidate.ref(), candidate.version(),
                outcome, checks, hash, now);
        if (outcome == RuleVerdict.CONFIRMED) {
            try {
                return Optional.of(tx.execute(s -> {
                    lifecycle.getObject().confirmUnderRule(candidate.ref(), candidate.version(), rule, EDRAKQI);
                    return write(candidate, proposed, reasons, Map.of("confirmedUnder", rule.ref(),
                            "ruleVersion", rule.version(), "approvedBy", rule.confirmedBy(),
                            "approvedOn", String.valueOf(rule.confirmedAt()), "at", now.toString()), because);
                }));
            } catch (RuntimeException refused) {
                // Nothing of the confirmation stands (its transaction rolled back); the knowledge waits for a person.
                log.warn("Standing rule {} could not confirm {} v{}: {}", rule.ref(), candidate.ref(),
                        candidate.version(), refused.getMessage());
                reasons.add("EdrakQi could not confirm it under " + rule.ref() + ": " + refused.getMessage());
                var asked = new RuleEvaluation(null, rule.ref(), rule.version(), candidate.ref(), candidate.version(),
                        RuleVerdict.ASK, checks, hash, now);
                if (last.isPresent() && last.get().evaluation().verdict() == RuleVerdict.ASK
                        && hash.equals(last.get().evaluation().inputsHash())) {
                    record.reaffirm(last.get().id(), now);
                    return Optional.of(last.get().evaluation());
                }
                return Optional.of(tx.execute(s -> write(candidate, asked, reasons,
                        Map.of("confirmRefused", String.valueOf(refused.getMessage()), "at", now.toString()), because)));
            }
        }
        var acted = new LinkedHashMap<String, Object>();
        if (outcome == RuleVerdict.WOULD_CONFIRM) {
            acted.put("dryRun", true);
            acted.put("wouldConfirmUnder", rule.ref());
            acted.put("approvedBy", rule.confirmedBy());
        }
        return Optional.of(tx.execute(s -> write(candidate, proposed, reasons, acted, because)));
    }

    /** The verdict and its audit row, together: EdrakQi's act is recording what it found. */
    private RuleEvaluation write(StandingRuleVerdicts.Candidate candidate, RuleEvaluation e, List<String> reasons,
                                 Map<String, Object> acted, String because) {
        var stored = record.insert(candidate.versionId(), e, reasons, acted);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("standingRuleVerdict", stored.evaluation().verdictRef());
        detail.put("rule", e.ruleRef());
        detail.put("ruleVersion", e.ruleVersion());
        detail.put("verdict", e.verdict().name());
        detail.put("reasons", reasons);
        detail.put("dryRun", properties.dryRun());
        detail.put("because", because == null ? "" : because);
        audit.recordAllowed(EDRAKQI, ACTION_EVALUATED, AuditService.OBJECT_KNOWLEDGE_VERSION, candidate.versionId(),
                candidate.ref(), candidate.version(), detail);
        return stored.evaluation();
    }

    /** Every condition, in the order of {@link RuleCondition}, each with why it held or did not. */
    List<RuleCheck> checks(StandingRuleVerdicts.Candidate c, StandingRule rule, List<StandingRule> rules, boolean live,
                           java.time.Instant now) {
        var ev = evidence.of(c.versionId());
        var checks = new ArrayList<RuleCheck>();

        if (ev.anyAgentGuessOrExternal()) {
            checks.add(new RuleCheck(RuleCondition.FROM_THE_PERSON, false,
                    "it is an outside agent's suggestion, or was inspired by one, not the person's own words"));
        } else if (!ev.allSealed()) {
            checks.add(new RuleCheck(RuleCondition.FROM_THE_PERSON, false,
                    "a quote it cites is not yet bound to a sealed statement; it waits for its conversation's seal"));
        } else if (!ev.fromPersonOrRepresentative()) {
            checks.add(new RuleCheck(RuleCondition.FROM_THE_PERSON, false,
                    "it rests on no person's sealed statement and was not proposed by the agent representing an "
                            + "identified person"));
        } else {
            checks.add(new RuleCheck(RuleCondition.FROM_THE_PERSON, true,
                    "it rests on people's own words in sealed sessions, or was proposed by the agent representing "
                            + "an identified person"));
        }

        var people = ev.personKeys().size();
        var enough = people >= rule.minDistinctPeople()
                || (rule.allowOnePersonPlusConfirmedSource() && people >= 1 && ev.confirmedSourceMatches() >= 1);
        var asks = "the rule asks for " + rule.minDistinctPeople() + (rule.allowOnePersonPlusConfirmedSource()
                ? ", or one and a confirmed source" : "");
        checks.add(new RuleCheck(RuleCondition.CORROBORATED, enough, "it rests on " + people + " distinct "
                + (people == 1 ? "person" : "people") + (ev.confirmedSourceMatches() > 0
                ? " and " + ev.confirmedSourceMatches() + " confirmed source(s)" : "") + "; " + asks));

        var against = record.contradictionsOf(c);
        checks.add(new RuleCheck(RuleCondition.NO_CONTRADICTION, against.isEmpty(), against.isEmpty()
                ? "nothing confirmed contradicts it" : String.join("; ", against)));

        var withinCeiling = rule.ceiling().isAtLeastAsSensitiveAs(c.classification());
        checks.add(new RuleCheck(RuleCondition.CLASSIFICATION_CEILING, withinCeiling, "it is " + c.classification()
                + "; the rule confirms up to " + rule.ceiling()));

        var excluded = record.excludedAmong(c.domains());
        var covered = rules.stream().map(StandingRule::domainCode).collect(Collectors.toSet());
        var uncovered = new TreeSet<>(c.domains());
        uncovered.removeAll(covered);
        uncovered.removeAll(excluded);
        var several = new TreeSet<>(c.domains()).size() > 1;
        String areas;
        if (!excluded.isEmpty()) {
            areas = "kept manual: " + String.join(", ", excluded);
        } else if (several) {
            // confirmUnderRule refuses knowledge outside its rule's one area: a person decides what spans several.
            areas = "it spans several areas (" + String.join(", ", new TreeSet<>(c.domains()))
                    + "); a standing rule confirms knowledge in its one area alone";
        } else if (!uncovered.isEmpty()) {
            areas = "no confirmed rule covers " + String.join(", ", uncovered);
        } else {
            areas = "its area (" + String.join(", ", c.domains()) + ") has a confirmed rule and is not kept manual";
        }
        checks.add(new RuleCheck(RuleCondition.AREA_NOT_EXCLUDED, excluded.isEmpty() && !several
                && uncovered.isEmpty(), areas));

        // Agents propose, a person confirms: what the constitutional gate reads is never a rule's to confirm.
        var constitutional = com.isc.edrak.aspectauthority.AspectAuthorityService.constitutionalTags(c.concepts());
        checks.add(new RuleCheck(RuleCondition.NOT_CONSTITUTIONAL, constitutional.isEmpty(), constitutional.isEmpty()
                ? "it carries no vision: or principle: code"
                : "it carries " + String.join(", ", constitutional) + ": evidence for EdrakQi's constitutional gate is "
                        + "confirmed only by a person (ADR-068 §3.1, vision statements §6)"));

        var incumbent = record.incumbent(c.entryId());
        checks.add(new RuleCheck(RuleCondition.NO_INCUMBENT, incumbent.isEmpty(), incumbent
                .map(v -> "v" + v + " of " + c.ref() + " is confirmed; superseding it stays a person's decision")
                .orElse("no confirmed version of " + c.ref() + " stands")));

        var day = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var counted = record.countedOn(rule.ref(), day, live ? List.of(RuleVerdict.CONFIRMED, RuleVerdict.UNDONE)
                : List.of(RuleVerdict.WOULD_CONFIRM), c.versionId());
        checks.add(new RuleCheck(RuleCondition.DAILY_CAP, counted < rule.dailyCap(), counted < rule.dailyCap()
                ? "under the rule's cap of " + rule.dailyCap() + " a day"
                : "the rule has reached its cap of " + rule.dailyCap() + " for " + day));
        return List.copyOf(checks);
    }

    /** What the verdict was reached on: the rule's version, the knowledge's content, and which conditions held. */
    static String hash(StandingRuleVerdicts.Candidate c, StandingRule rule, List<RuleCheck> checks) {
        var basis = new StringBuilder().append(rule.ref()).append('|').append(rule.version()).append('|')
                .append(c.ref()).append('|').append(c.version()).append('|').append(c.contentHash());
        for (var check : checks) {
            basis.append('|').append(check.condition()).append('=').append(check.held());
        }
        return ContentHash.sha256Hex(basis.toString());
    }
}
