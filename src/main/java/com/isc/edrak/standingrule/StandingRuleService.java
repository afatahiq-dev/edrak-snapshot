package com.isc.edrak.standingrule;

import com.isc.edrak.common.Classification;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.PersistentAuthorityService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Standing rules as governed records (ADR-075; the owner, 18 October 2026: "I don't [want] manually to confirm
 * knowledge when it arrives — let us see how to automate this").
 *
 * <p>A rule is proposed by a person or by EdrakQi, never by an agent. A person with validate authority over its area
 * confirms it, once; from then on knowledge in that area that meets every condition is confirmed by EdrakQi under the
 * rule, in that person's name and the rule's ({@link KnowledgeLifecycleService#confirmUnderRule}). The same authority
 * suspends or retires it. The areas kept manual are a list a person with root authority keeps, and no rule is
 * proposed or confirmed for one of them. What a rule confirmed, any person with authority over the knowledge may
 * undo, which archives it.
 *
 * <p>Knowledge only. Nothing here touches pains, experiences, personas or the Constitution.
 */
@Service
public class StandingRuleService {

    public static final String OBJECT_RULE = "STANDING_RULE_VERSION";
    public static final String OBJECT_VERDICT = "STANDING_RULE_VERDICT";
    static final String ACTION_PROPOSE = "STANDING_RULE_PROPOSED";
    static final String ACTION_CONFIRM = "STANDING_RULE_CONFIRMED";
    static final String ACTION_SUSPEND = "STANDING_RULE_SUSPENDED";
    static final String ACTION_RETIRE = "STANDING_RULE_RETIRED";
    static final String ACTION_EXCLUDE = "STANDING_RULE_AREA_KEPT_MANUAL";
    static final String ACTION_INCLUDE = "STANDING_RULE_AREA_RELEASED";
    static final String ACTION_UNDO = "STANDING_RULE_VERDICT_UNDONE";

    /** The owner's defaults: two people (or one and a confirmed source), at most INTERNAL, twenty a day. */
    public static final int DEFAULT_MIN_DISTINCT_PEOPLE = 2;
    public static final int DEFAULT_DAILY_CAP = 20;

    /**
     * @param minDistinctPeople                 at least two; null for the default
     * @param allowOnePersonPlusConfirmedSource null for the default (true)
     * @param ceiling                           PUBLIC or INTERNAL; null for INTERNAL
     * @param dailyCap                          1 to 1000; null for the default
     */
    public record ProposeRule(String domainCode, Integer minDistinctPeople, Boolean allowOnePersonPlusConfirmedSource,
                              Classification ceiling, Integer dailyCap, String note) {
    }

    /** One day of what the rules did: the counts, then every verdict. */
    public record Digest(LocalDate day, boolean enabled, boolean dryRun, long confirmed, long wouldConfirm, long asked,
                         long undone, List<StandingRuleRecords.VerdictView> items) {
    }

    private final StandingRuleRecords records;
    private final KnowledgeLifecycleService knowledge;
    private final AuthorityService authority;
    private final PersistentAuthorityService rootAuthority;
    private final DomainGuard domainGuard;
    private final ValidationRecordRepository validations;
    private final AuditService audit;
    private final OutboxRecorder outbox;
    private final StandingRuleProperties properties;
    /** Flushed before the verdict is read back, so the knowledge's state it reports is the one just archived. */
    private final jakarta.persistence.EntityManager entityManager;
    private final Clock clock;

    public StandingRuleService(StandingRuleRecords records, KnowledgeLifecycleService knowledge,
                               AuthorityService authority, PersistentAuthorityService rootAuthority,
                               DomainGuard domainGuard, ValidationRecordRepository validations, AuditService audit,
                               OutboxRecorder outbox, StandingRuleProperties properties,
                               jakarta.persistence.EntityManager entityManager, Clock clock) {
        this.records = records;
        this.knowledge = knowledge;
        this.authority = authority;
        this.rootAuthority = rootAuthority;
        this.domainGuard = domainGuard;
        this.validations = validations;
        this.audit = audit;
        this.outbox = outbox;
        this.properties = properties;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    public StandingRuleProperties properties() {
        return properties;
    }

    // ------------------------------------------------------------------ rules

    @Transactional(readOnly = true)
    public List<StandingRuleRecords.RuleView> rules(CallerIdentity caller) {
        requireRead(caller);
        return records.all();
    }

    @Transactional(readOnly = true)
    public List<StandingRuleRecords.RuleView> history(String ref, CallerIdentity caller) {
        requireRead(caller);
        var history = records.history(ref);
        if (history.isEmpty()) {
            throw notFound(ref);
        }
        return history;
    }

    /**
     * Proposes a rule for an area, or a new version of the area's rule. A person or EdrakQi proposes; an agent never
     * does, since a rule is what lets EdrakQi confirm without a person looking at each item.
     */
    @Transactional
    public StandingRuleRecords.RuleView propose(ProposeRule command, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_PROPOSE, OBJECT_RULE, null, null, null,
                    Map.of("actorType", caller.actorType().name(), "function", String.valueOf(caller.function())));
            throw new NotAuthorizedException(caller.isAgent()
                    ? "An agent never proposes a standing rule (ADR-075): a rule is a person's or EdrakQi's proposal."
                    : "Proposing a standing rule takes the propose scope.");
        }
        var domain = area(command.domainCode());
        domainGuard.requireGoverned(List.of(domain));
        requireNotKeptManual(domain, caller, ACTION_PROPOSE, null, null, null);
        var people = command.minDistinctPeople() == null ? DEFAULT_MIN_DISTINCT_PEOPLE : command.minDistinctPeople();
        if (people < 2) {
            throw new IllegalArgumentException("A standing rule rests on at least two distinct people; one person "
                    + "suffices only beside a confirmed source (allowOnePersonPlusConfirmedSource).");
        }
        var ceiling = command.ceiling() == null ? Classification.INTERNAL : command.ceiling();
        if (ceiling.isAtLeastAsSensitiveAs(Classification.CONFIDENTIAL)) {
            throw new IllegalArgumentException("A standing rule confirms nothing above INTERNAL; " + ceiling
                    + " stays a person's decision.");
        }
        var cap = command.dailyCap() == null ? DEFAULT_DAILY_CAP : command.dailyCap();
        if (cap < 1 || cap > 1000) {
            throw new IllegalArgumentException("A standing rule's daily cap is between 1 and 1000, not " + cap + ".");
        }
        var onePlusSource = command.allowOnePersonPlusConfirmedSource() == null
                || command.allowOnePersonPlusConfirmedSource();

        var now = clock.instant();
        var ruleId = records.ruleIdFor(domain).orElse(null);
        if (ruleId != null) {
            var ref = records.publicIdOf(ruleId);
            var pending = records.history(ref).stream().filter(v -> v.state() == StandingRuleState.PROPOSED).findFirst();
            if (pending.isPresent()) {
                throw new RefusedException("RULE_PROPOSAL_PENDING", 409,
                        "%s already awaits a decision for %s.".formatted(pending.get().citation(), domain),
                        "Confirm or retire %s first (POST /api/v1/standing-rules/%s/versions/%d/confirm or …/retire)."
                                .formatted(pending.get().citation(), ref, pending.get().version()));
            }
        } else {
            ruleId = records.insertRule(caller.subject(), now);
        }
        var version = records.highestVersion(ruleId) + 1;
        var versionId = records.insertVersion(ruleId, version, domain, people, onePlusSource, ceiling, cap,
                blankToNull(command.note()), caller.subject(), now);
        var ref = records.publicIdOf(ruleId);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("domain", domain);
        detail.put("minDistinctPeople", people);
        detail.put("allowOnePersonPlusConfirmedSource", onePlusSource);
        detail.put("ceiling", ceiling.name());
        detail.put("dailyCap", cap);
        audit.recordAllowed(caller, ACTION_PROPOSE, OBJECT_RULE, versionId, ref, version, detail);
        event(EventType.STANDING_RULE_PROPOSED, ruleId, ref, version, StandingRuleState.PROPOSED, domain);
        return records.find(ref, version).orElseThrow();
    }

    /**
     * Confirms a proposed (or suspended) rule. Takes a person, never an agent and never EdrakQi, with validate
     * authority over the rule's area: every confirmation under the rule is in that person's name. An area's
     * previously confirmed rule is retired in the same transaction, so one rule applies to an area at a time.
     */
    @Transactional
    public StandingRuleRecords.RuleView confirm(String ref, long version, String reason, CallerIdentity caller) {
        var stored = require(ref, version);
        var rule = stored.view();
        requireAreaAuthority(caller, stored, ACTION_CONFIRM);
        requireNotKeptManual(rule.domainCode(), caller, ACTION_CONFIRM, stored.versionId(), ref, version);
        if (rule.state() != StandingRuleState.PROPOSED && rule.state() != StandingRuleState.SUSPENDED) {
            throw new RefusedException("RULE_NOT_CONFIRMABLE", 409,
                    "%s is %s; only a proposed or suspended rule is confirmed.".formatted(rule.citation(), rule.state()),
                    "Propose a new version of the area's rule (POST /api/v1/standing-rules).");
        }
        var now = clock.instant();
        for (var live : records.liveIn(rule.domainCode())) {
            if (live.view().state() == StandingRuleState.CONFIRMED && !live.versionId().equals(stored.versionId())) {
                retire(live, "Replaced by " + rule.citation() + ".", caller, now);
            }
        }
        records.markConfirmed(stored.versionId(), caller.subject(), caller.function(), reason, now);
        validations.save(new ValidationRecord(stored.versionId(), OBJECT_RULE, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authority.authorityLevelOf(caller), now, CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_CONFIRM, OBJECT_RULE, stored.versionId(), ref, version,
                Map.of("domain", rule.domainCode(), "reason", String.valueOf(reason)));
        event(EventType.STANDING_RULE_CONFIRMED, stored.ruleId(), ref, version, StandingRuleState.CONFIRMED,
                rule.domainCode());
        return records.find(ref, version).orElseThrow();
    }

    /** Stops a confirmed rule from confirming anything until a person with authority confirms it again. */
    @Transactional
    public StandingRuleRecords.RuleView suspend(String ref, long version, String reason, CallerIdentity caller) {
        var stored = require(ref, version);
        requireAreaAuthority(caller, stored, ACTION_SUSPEND);
        if (stored.view().state() != StandingRuleState.CONFIRMED) {
            throw new RefusedException("RULE_NOT_CONFIRMED", 409,
                    "%s is %s; only a confirmed rule is suspended.".formatted(stored.view().citation(),
                            stored.view().state()), "Retire it instead, if it should never apply.");
        }
        suspend(stored, reason, caller, clock.instant());
        return records.find(ref, version).orElseThrow();
    }

    /** Ends a rule version for good: proposed, confirmed or suspended. A retired version is never confirmed again. */
    @Transactional
    public StandingRuleRecords.RuleView retire(String ref, long version, String reason, CallerIdentity caller) {
        var stored = require(ref, version);
        requireAreaAuthority(caller, stored, ACTION_RETIRE);
        if (stored.view().state() == StandingRuleState.RETIRED) {
            throw new RefusedException("RULE_RETIRED", 409, stored.view().citation() + " is already retired.",
                    "Propose a new version of the area's rule (POST /api/v1/standing-rules).");
        }
        retire(stored, reason, caller, clock.instant());
        return records.find(ref, version).orElseThrow();
    }

    private void suspend(StandingRuleRecords.Stored stored, String reason, CallerIdentity caller, java.time.Instant now) {
        var rule = stored.view();
        records.markSuspended(stored.versionId(), caller.subject(), reason, now);
        audit.recordAllowed(caller, ACTION_SUSPEND, OBJECT_RULE, stored.versionId(), rule.ref(), rule.version(),
                Map.of("domain", rule.domainCode(), "reason", String.valueOf(reason)));
        event(EventType.STANDING_RULE_SUSPENDED, stored.ruleId(), rule.ref(), rule.version(),
                StandingRuleState.SUSPENDED, rule.domainCode());
    }

    private void retire(StandingRuleRecords.Stored stored, String reason, CallerIdentity caller, java.time.Instant now) {
        var rule = stored.view();
        records.markRetired(stored.versionId(), caller.subject(), reason, now);
        validations.save(new ValidationRecord(stored.versionId(), OBJECT_RULE, ValidationDecision.ARCHIVE, reason,
                caller.subject(), caller.function(), authority.authorityLevelOf(caller), now, CorrelationId.current()));
        audit.recordAllowed(caller, ACTION_RETIRE, OBJECT_RULE, stored.versionId(), rule.ref(), rule.version(),
                Map.of("domain", rule.domainCode(), "reason", String.valueOf(reason)));
        event(EventType.STANDING_RULE_RETIRED, stored.ruleId(), rule.ref(), rule.version(), StandingRuleState.RETIRED,
                rule.domainCode());
    }

    // ------------------------------------------------------------- exclusions

    @Transactional(readOnly = true)
    public List<StandingRuleRecords.Exclusion> exclusions(CallerIdentity caller) {
        requireRead(caller);
        return records.exclusions();
    }

    /**
     * Keeps an area manual. A person with root authority does this; the area's confirmed rule is suspended and a
     * proposed one retired in the same transaction, so nothing goes on confirming there.
     */
    @Transactional
    public StandingRuleRecords.Exclusion keepManual(String domainCode, String reason, CallerIdentity caller) {
        requireRoot(caller, ACTION_EXCLUDE);
        var domain = area(domainCode);
        var now = clock.instant();
        if (!records.addExclusion(domain, reason, caller.subject(), now)) {
            throw new RefusedException("AREA_ALREADY_KEPT_MANUAL", 409, domain + " is already kept manual.",
                    "GET /api/v1/standing-rules/exclusions lists the areas and why.");
        }
        var because = "Area " + domain + " kept manual: " + reason;
        for (var live : records.liveIn(domain)) {
            switch (live.view().state()) {
                case CONFIRMED -> suspend(live, because, caller, now);
                case PROPOSED -> retire(live, because, caller, now);
                default -> { }
            }
        }
        audit.recordAllowed(caller, ACTION_EXCLUDE, OBJECT_RULE, null, null, null,
                Map.of("domain", domain, "reason", String.valueOf(reason)));
        return records.exclusions().stream().filter(e -> e.domainCode().equals(domain)).findFirst().orElseThrow();
    }

    /**
     * Releases an area from the list, so a rule may be proposed for it. Nothing is confirmed by this alone: a rule
     * for the area is still proposed and confirmed by a person with authority over it.
     */
    @Transactional
    public StandingRuleRecords.Exclusion release(String domainCode, String reason, CallerIdentity caller) {
        requireRoot(caller, ACTION_INCLUDE);
        var domain = area(domainCode);
        var removed = records.removeExclusion(domain).orElseThrow(() -> new RefusedException("AREA_NOT_KEPT_MANUAL",
                404, domain + " is not kept manual.", "GET /api/v1/standing-rules/exclusions lists the areas."));
        audit.recordAllowed(caller, ACTION_INCLUDE, OBJECT_RULE, null, null, null,
                Map.of("domain", domain, "reason", String.valueOf(reason), "wasKeptBecause", removed.reason()));
        return removed;
    }

    // --------------------------------------------------------------- verdicts

    @Transactional(readOnly = true)
    public List<StandingRuleRecords.VerdictView> verdicts(String ruleRef, RuleVerdict verdict, LocalDate day,
                                                          CallerIdentity caller) {
        requireProposalReader(caller);
        return records.verdicts(ruleRef, verdict, day, 500).stream()
                .filter(v -> caller.mayRead(v.classification())).toList();
    }

    @Transactional(readOnly = true)
    public StandingRuleRecords.VerdictView verdict(String verdictRef, CallerIdentity caller) {
        requireProposalReader(caller);
        return records.verdict(verdictRef).filter(v -> caller.mayRead(v.classification()))
                .orElseThrow(() -> verdictNotFound(verdictRef));
    }

    /** The day's digest (UTC): how many were confirmed, would have been (dry run), were asked about and undone. */
    @Transactional(readOnly = true)
    public Digest digest(LocalDate day, CallerIdentity caller) {
        var date = day == null ? LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC) : day;
        var items = verdicts(null, null, date, caller);
        return new Digest(date, properties.enabled(), properties.dryRun(), count(items, RuleVerdict.CONFIRMED),
                count(items, RuleVerdict.WOULD_CONFIRM), count(items, RuleVerdict.ASK), count(items, RuleVerdict.UNDONE),
                items);
    }

    /**
     * Undoes what a rule confirmed: the knowledge is archived by the person undoing it, through the ordinary
     * archive and its authority gate (validate authority over every one of the knowledge's areas), with the reason
     * naming the rule. The verdict becomes UNDONE and says who, when and why.
     */
    @Transactional
    public StandingRuleRecords.VerdictView undo(String verdictRef, String reason, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN) {
            audit.recordDenied(caller, ACTION_UNDO, OBJECT_VERDICT, null, verdictRef, null,
                    Map.of("actorType", caller.actorType().name()));
            throw new NotAuthorizedException("Undoing what a standing rule confirmed takes a person with authority "
                    + "over the knowledge; " + (caller.isAgent() ? "an agent never does." : "EdrakQi never does."));
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("An undo says why.");
        }
        var stored = records.lockVerdict(verdictRef).orElseThrow(() -> verdictNotFound(verdictRef));
        var v = stored.view();
        if (!caller.mayRead(v.classification())) {
            throw verdictNotFound(verdictRef);
        }
        if (v.verdict() != RuleVerdict.CONFIRMED) {
            throw new RefusedException("VERDICT_NOT_CONFIRMED", 409,
                    "%s is %s; only what a rule confirmed is undone.".formatted(verdictRef, v.verdict()),
                    "A proposal a rule only would confirm, or asked about, is decided as any proposal is.");
        }
        if (!LifecycleState.CONFIRMED.name().equals(v.knowledgeState())) {
            throw new RefusedException("KNOWLEDGE_NOT_CONFIRMED", 409,
                    "%s v%d is %s now, no longer the confirmed version a rule made it.".formatted(v.knowledgeRef(),
                            v.knowledgeVersion(), v.knowledgeState()),
                    "Decide the knowledge as it stands (GET /api/v1/knowledge/%s).".formatted(v.knowledgeRef()));
        }
        var archiveReason = "Undone: auto-confirmed under %s v%d. %s".formatted(v.ruleRef(), v.ruleVersion(),
                reason.strip());
        knowledge.archive(v.knowledgeRef(), v.knowledgeVersion(), archiveReason, caller);
        entityManager.flush();
        var now = clock.instant();
        var acted = new LinkedHashMap<String, Object>(v.acted() == null ? Map.of() : v.acted());
        acted.put("undone", Map.of("by", caller.subject(), "function", String.valueOf(caller.function()),
                "at", now.toString(), "reason", reason.strip()));
        records.markUndone(stored.id(), acted);
        audit.recordAllowed(caller, ACTION_UNDO, OBJECT_VERDICT, stored.id(), verdictRef, null,
                Map.of("knowledge", v.knowledgeRef(), "knowledgeVersion", v.knowledgeVersion(),
                        "rule", v.ruleRef(), "ruleVersion", v.ruleVersion(), "reason", reason.strip()));
        return records.verdict(verdictRef).orElseThrow();
    }

    // ----------------------------------------------------------------- gates

    private StandingRuleRecords.Stored require(String ref, long version) {
        return records.stored(ref, version).orElseThrow(() -> notFound(ref + " v" + version));
    }

    /**
     * A person (never an agent, never EdrakQi) with the validate scope and authority over the rule's area. EdrakQi is
     * refused in so many words: it confirms under a rule and must never confirm the rule it confirms under.
     */
    private void requireAreaAuthority(CallerIdentity caller, StandingRuleRecords.Stored stored, String action) {
        var rule = stored.view();
        if (caller.actorType() == ActorType.HUMAN && authority.canValidate(caller, List.of(rule.domainCode()))) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_RULE, stored.versionId(), rule.ref(), rule.version(),
                Map.of("actorType", caller.actorType().name(), "function", String.valueOf(caller.function()),
                        "domain", rule.domainCode()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException("An agent never decides a standing rule (ADR-075; EOC-001 Article 8).");
        }
        if (caller.actorType() == ActorType.SYSTEM) {
            throw new NotAuthorizedException("EdrakQi confirms knowledge under a standing rule, never the rule itself: "
                    + "a person with authority over the area does.");
        }
        throw new NotAuthorizedException("Deciding a standing rule for %s takes validate authority over %s; function "
                .formatted(rule.domainCode(), rule.domainCode()) + caller.function() + " holds none.");
    }

    private void requireRoot(CallerIdentity caller, String action) {
        if (caller.actorType() == ActorType.HUMAN && rootAuthority.holdsRootAuthority(caller)) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_RULE, null, null, null,
                Map.of("actorType", caller.actorType().name(), "function", String.valueOf(caller.function())));
        throw new NotAuthorizedException("Which areas are kept manual is decided by a person with root authority "
                + "(authority over every area).");
    }

    private void requireNotKeptManual(String domain, CallerIdentity caller, String action, UUID objectId,
                                      String ref, Long version) {
        if (!records.excluded(domain)) {
            return;
        }
        audit.recordDenied(caller, action, OBJECT_RULE, objectId, ref, version,
                Map.of("domain", domain, "reason", "area kept manual"));
        throw new RefusedException("AREA_KEPT_MANUAL", 409,
                "Area %s is kept manual: a person confirms its knowledge, and no standing rule covers it.".formatted(domain),
                "A person with root authority may release the area (DELETE /api/v1/standing-rules/exclusions/%s)."
                        .formatted(domain));
    }

    private static void requireRead(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading standing rules takes the read scope.");
        }
    }

    /** Verdicts name proposals, so reading them is reading proposals. */
    private static void requireProposalReader(CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            throw new NotAuthorizedException("Standing-rule verdicts name proposals; reading them takes the propose "
                    + "or validate scope.");
        }
    }

    private void event(EventType type, UUID ruleId, String ref, long version, StandingRuleState state, String domain) {
        outbox.record(type, OutboxRecorder.AGGREGATE_STANDING_RULE, ruleId, ref, version,
                Map.of("state", state.name(), "domain", domain));
    }

    private static String area(String domainCode) {
        if (domainCode == null || domainCode.isBlank()) {
            throw new IllegalArgumentException("A standing rule names its area (a domain code).");
        }
        return domainCode.trim().toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static long count(List<StandingRuleRecords.VerdictView> items, RuleVerdict verdict) {
        return items.stream().filter(v -> v.verdict() == verdict).count();
    }

    private static RefusedException notFound(String what) {
        return new RefusedException("STANDING_RULE_NOT_FOUND", 404, "No standing rule " + what + ".",
                "GET /api/v1/standing-rules lists them.");
    }

    private static RefusedException verdictNotFound(String ref) {
        return new RefusedException("VERDICT_NOT_FOUND", 404, "No standing-rule verdict " + ref + ".",
                "GET /api/v1/standing-rules/verdicts lists them.");
    }
}
