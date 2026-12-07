package com.isc.edrak.session.area;

import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.directed.DirectiveModel;
import com.isc.edrak.domain.DomainKind;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionOpened;
import com.isc.edrak.session.AgentSessionResumed;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.intervention.InterventionService;
import com.isc.edrak.session.intervention.SuggestedProbe;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * As a conversation opens, sees whether the business areas the agent declared cover what it says the conversation is
 * about, before anything is offered in an area's name (owner, 7 November 2026).
 *
 * <p>Labeeb declared {@code merchant} for «حفلتي», a platform for booking event halls, because ISC governs no area for
 * events and merchant is what it declares when nothing fits. EdrakQi then offered merchant's Helix suggestions —
 * on validating a startup idea — as what "people in merchant may meet". Now, per declared business area:
 * <ul>
 *   <li>it fits, or the model could not judge, or the area is a system or cross-domain scope or not governed at all:
 *       Helix's suggestions for it are offered as before ({@link SuggestedProbe});</li>
 *   <li>it does not fit: one {@value #TYPE} notice instead — INFO, never blocking — naming the areas that do fit, or
 *       saying none governed does, and that what was packaged for the declared area at open is to be set aside.
 *       Helix's suggestions landing in that area later are not brought to this conversation either.</li>
 * </ul>
 *
 * <p>A conversation opened before its areas were ever judged is judged on its next resume, once (Labeeb resumed
 * SES-00000995 and SES-00001264, both filed under merchant, the evening the check went live): a misfit is told as on
 * open; a fitting area is left as it is, its suggestions having been offered when it opened. Every judgement is
 * audited ({@link AreaMisfits#JUDGED}), which is what keeps a later resume from judging it again.
 *
 * <p>The judgement is EdrakQi's reading of what the session states, never a ruling: the agent may still act in the
 * area it declared, and only a person defines an area.
 *
 * <p>Off the request's thread when a model is configured, so opening is not slowed; on it when none is, so a
 * deployment without a model behaves exactly as before.
 */
@Component
public class AreaFitOnOpen {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    /** C-10: the ceiling the conversation model is held to. Null in a unit test: ISC's own model answers. */
    private com.isc.edrak.common.ModelCeiling ceiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCeiling(com.isc.edrak.common.ModelCeiling ceiling) {
        this.ceiling = ceiling;
    }

    private static final Logger log = LoggerFactory.getLogger(AreaFitOnOpen.class);

    public static final String TYPE = "AREA_MISFIT";
    public static final String AREA = "area:";
    static final String STANDING = "READING";
    private static final Set<AgentClass> TOLD = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.HUMAN_MEDIATED_AGENT,
            AgentClass.BUSINESS_AGENT);
    /** What the session states, read from its opening context. */
    static final List<String> STATED_KEYS = List.of("business_objective", "intended_outcome",
            "current_pain_hypothesis", "domain_context");

    private final ObjectProvider<DirectiveModel> models;
    private final DomainRegistryService registry;
    private final AgentSessionRepository sessions;
    private final DirectedSessionRepository directed;
    private final SuggestedProbe probe;
    private final InterventionService interventions;
    private final AreaMisfits misfits;
    private final AuditService audit;
    private final TransactionTemplate readOnly;
    private final TransactionTemplate writing;
    /** Sessions being judged on a resume now: a burst of resumes asks once. */
    private final Set<String> judging = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ObjectMapper json;
    private final Clock clock;
    private final boolean enabled;
    private final long timeoutMillis;
    private final ExecutorService judges = Executors.newFixedThreadPool(2, daemon("edrak-area-fit-judge"));
    private final ExecutorService work = Executors.newFixedThreadPool(2, daemon("edrak-area-fit"));

    public AreaFitOnOpen(ObjectProvider<DirectiveModel> models, DomainRegistryService registry,
                         AgentSessionRepository sessions, DirectedSessionRepository directed, SuggestedProbe probe,
                         InterventionService interventions, AreaMisfits misfits, AuditService audit,
                         PlatformTransactionManager transactions, ObjectMapper json,
                         Clock clock,
                         @Value("${edrak.session.area-fit.enabled:true}") boolean enabled,
                         @Value("${edrak.session.area-fit.timeout-millis:30000}") long timeoutMillis) {
        this.models = models;
        this.registry = registry;
        this.sessions = sessions;
        this.directed = directed;
        this.probe = probe;
        this.interventions = interventions;
        this.misfits = misfits;
        this.audit = audit;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.writing = new TransactionTemplate(transactions);
        this.json = json;
        this.clock = clock;
        this.enabled = enabled;
        this.timeoutMillis = timeoutMillis;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOpened(AgentSessionOpened opened) {
        if (!TOLD.contains(opened.agentClass()) || opened.domainScope() == null || opened.domainScope().isEmpty()
                || (reading != null && reading.offForAgent(opened.agentId()))) {
            return;
        }
        var declared = List.copyOf(new LinkedHashSet<>(opened.domainScope()));
        var model = enabled ? models.getIfAvailable() : null;
        if (model == null || !model.configured()) {
            declared.forEach(area -> offer(opened.sessionPublicId(), area));
            return;
        }
        try {
            work.submit(() -> settle(opened.sessionPublicId(), declared, model));
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            declared.forEach(area -> offer(opened.sessionPublicId(), area));
        }
    }

    /** A conversation whose areas were never judged is judged once, on a resume; nothing is offered again. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onResumed(AgentSessionResumed resumed) {
        if (!enabled || !TOLD.contains(resumed.agentClass()) || resumed.domainScope() == null
                || resumed.domainScope().isEmpty() || (reading != null && reading.offForAgent(resumed.agentId()))) {
            return;
        }
        var model = models.getIfAvailable();
        if (model == null || !model.configured() || !judging.add(resumed.sessionPublicId())) {
            return;
        }
        var declared = List.copyOf(new LinkedHashSet<>(resumed.domainScope()));
        try {
            work.submit(() -> {
                try {
                    if (!misfits.judged(resumed.sessionPublicId())) {
                        settle(resumed.sessionPublicId(), declared, model, false);
                    }
                } finally {
                    judging.remove(resumed.sessionPublicId());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            judging.remove(resumed.sessionPublicId());
        }
    }

    /** Judges, then offers or tells, area by area. Never throws. */
    void settle(String sessionPublicId, List<String> declared, DirectiveModel model) {
        settle(sessionPublicId, declared, model, true);
    }

    /** As {@link #settle(String, List, DirectiveModel)}; {@code offering} false on a resume, where only a misfit is told. */
    void settle(String sessionPublicId, List<String> declared, DirectiveModel model, boolean offering) {
        try {
            var snapshot = readOnly.execute(status -> snapshot(sessionPublicId, declared));
            // C-10: under a model outside ISC, words marked confidential are not sent to be judged.
            if (snapshot == null || snapshot.judged().isEmpty() || snapshot.stated().isBlank()
                    || (ceiling != null && !ceiling.admitsWords(snapshot.stated()))) {
                if (snapshot != null) {
                    judged(sessionPublicId, snapshot, declared, null);
                }
                if (offering) {
                    declared.forEach(area -> offer(sessionPublicId, area));
                }
                return;
            }
            var verdict = AreaFitJudge.ask(model, judges, sessionPublicId, snapshot.stated(), snapshot.areas(),
                    timeoutMillis, json);
            for (var area : declared) {
                if (verdict.judged() && snapshot.judged().contains(area) && !verdict.fits().contains(area)) {
                    tell(sessionPublicId, area, snapshot, verdict);
                } else if (offering) {
                    offer(sessionPublicId, area);
                }
            }
            if (verdict.judged()) {
                judged(sessionPublicId, snapshot, declared, verdict);
            }
        } catch (RuntimeException failure) {
            log.warn("{}: the areas were not judged ({}); Helix's suggestions are offered as before", sessionPublicId,
                    failure.getMessage());
            if (offering) {
                declared.forEach(area -> offer(sessionPublicId, area));
            }
        }
    }

    /** Audits that the areas were judged (or that there was nothing to judge), so a resume does not ask again. */
    private void judged(String sessionPublicId, Snapshot snapshot, List<String> declared, AreaFitJudge.Verdict verdict) {
        try {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("declared", declared);
            detail.put("judgeable", List.copyOf(snapshot.judged()));
            detail.put("fits", verdict == null ? List.of() : List.copyOf(verdict.fits()));
            detail.put("why", verdict == null || verdict.why() == null ? "nothing to judge" : verdict.why());
            writing.executeWithoutResult(status -> audit.recordAllowed(CallerIdentity.system(JUDGE), AreaMisfits.JUDGED,
                    "AGENT_SESSION", snapshot.sessionId(), sessionPublicId, null, detail));
        } catch (RuntimeException failure) {
            log.warn("{}: that its areas were judged was not recorded: {}", sessionPublicId, failure.getMessage());
        }
    }

    static final String JUDGE = "edrakqi-area-fit";

    /** What the session states, the governed business areas, and which declared ones may be judged. */
    record Snapshot(java.util.UUID sessionId, String stated, List<AreaFitJudge.Area> areas, Set<String> judged) {
    }

    private Snapshot snapshot(String sessionPublicId, List<String> declared) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || directed.findBySessionPublicId(sessionPublicId).isPresent()) {
            return null;
        }
        var areas = new ArrayList<AreaFitJudge.Area>();
        for (var version : registry.confirmedDomains()) {
            if (version.getKind() != DomainKind.BUSINESS
                    || (ceiling != null && !ceiling.admits(version.getClassification()))) {
                continue;
            }
            areas.add(new AreaFitJudge.Area(version.getDomain().getCode(), version.getName(),
                    version.getDescription(), version.getAliases() == null ? List.of() : List.copyOf(version.getAliases())));
        }
        var codes = areas.stream().map(AreaFitJudge.Area::code).toList();
        var judged = new LinkedHashSet<String>();
        declared.stream().filter(codes::contains).forEach(judged::add);
        return new Snapshot(session.getId(), stated(session), List.copyOf(areas), Set.copyOf(judged));
    }

    /** The purpose and the opening context's statements of intent, one per line. */
    static String stated(AgentSession session) {
        var lines = new ArrayList<String>();
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            lines.add(session.getPurpose().strip());
        }
        var context = session.getContext();
        if (context != null) {
            for (var key : STATED_KEYS) {
                if (context.get(key) instanceof String value && !value.isBlank()) {
                    lines.add(key + ": " + value.strip());
                }
            }
        }
        return String.join("\n", lines);
    }

    private void offer(String sessionPublicId, String area) {
        try {
            probe.probe(sessionPublicId, area);
        } catch (RuntimeException failure) {
            log.warn("{}: Helix's suggestions in {} were not offered: {}", sessionPublicId, area, failure.getMessage());
        }
    }

    private void tell(String sessionPublicId, String area, Snapshot snapshot, AreaFitJudge.Verdict verdict) {
        var fitting = snapshot.areas().stream().filter(a -> verdict.fits().contains(a.code())).toList();
        interventions.raise(sessionPublicId, new InterventionService.Request(TYPE, InterventionService.INFO,
                "the business area an agent declared does not cover what its conversation states (owner, 7 November "
                        + "2026): EdrakQi says so, and offers nothing in that area's name",
                message(area, fitting), List.of(AREA + area), List.of(), STANDING, "NONE", null, List.of(),
                clock.instant(), detail(area, fitting, verdict.why())));
        log.info("{}: declared area {} does not cover what the session states; fits {}", sessionPublicId, area,
                verdict.fits());
    }

    static String message(String area, List<AreaFitJudge.Area> fitting) {
        var said = new StringBuilder("What this conversation is about is not ").append(area)
                .append(", the area you declared: EdrakQi reads what you stated against the area's governed "
                        + "description, and it does not cover it. What was packaged for ").append(area)
                .append(" as this conversation opened (its closest experiences, its knowledge, Helix's suggestions) "
                        + "was chosen for that area, not for this conversation: set it aside, and do not offer it to "
                        + "the person. ");
        if (fitting.isEmpty()) {
            said.append("No area ISC governs covers it yet. Carry on without an area's precedents: ask the person in "
                    + "their words, and recall by meaning (edrak.recall, edrak.find_similar_experiences) when they "
                    + "name a pain. Defining a new area is a person's decision at ISC, not yours.");
        } else {
            said.append("It reads as ");
            for (int i = 0; i < fitting.size(); i++) {
                if (i > 0) {
                    said.append(i == fitting.size() - 1 ? " and " : ", ");
                }
                said.append(fitting.get(i).code()).append(" (").append(fitting.get(i).name()).append(')');
            }
            said.append(": open the conversation in ").append(fitting.size() == 1 ? "that area" : "those areas")
                    .append(" next time.");
        }
        return said.append(" This is EdrakQi's reading, not a ruling.").toString();
    }

    static Map<String, Object> detail(String area, List<AreaFitJudge.Area> fitting, String why) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("declared", area);
        var fits = new ArrayList<Map<String, Object>>();
        for (var a : fitting) {
            fits.add(Map.of("code", a.code(), "name", a.name() == null ? "" : a.name()));
        }
        detail.put("fits", fits);
        detail.put("why", why);
        detail.put("standing", "EdrakQi's reading of what the session states, not a ruling; only a person defines an area");
        return detail;
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return runnable -> {
            var thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    void shutdown() {
        work.shutdownNow();
        judges.shutdownNow();
    }
}
