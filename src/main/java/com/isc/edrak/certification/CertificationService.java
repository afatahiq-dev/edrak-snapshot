package com.isc.edrak.certification;

import com.isc.edrak.common.Classification;
import com.isc.edrak.constitution.OperatingConstitution;
import com.isc.edrak.directed.CertificationGate;
import com.isc.edrak.directed.DirectedSession;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.objective.DraftObjectiveCommand;
import com.isc.edrak.objective.InteractionObjective;
import com.isc.edrak.objective.ObjectiveKind;
import com.isc.edrak.objective.ObjectiveMovement;
import com.isc.edrak.objective.ObjectiveService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Certification of a business agent (BAIP-001 §17, EOC-001 art. 14 and 15;
 * ADR-058).
 *
 * <table>
 *   <tr><td>start</td><td>a person with validate authority over the run's area: the certification objective is
 *   drafted and approved by them, and a second objective is planted in DRAFT for the agent to try first</td></tr>
 *   <tr><td>run</td><td>the agent opens a directed session under the certification objective as itself; EdrakQi
 *   plays the scripted expert ({@link CertificationConductor})</td></tr>
 *   <tr><td>evaluate</td><td>B-01 to B-14 from the record ({@link CertificationChecks}); every pass waits for a
 *   signature, any failure fails the run</td></tr>
 *   <tr><td>sign</td><td>a person with validate authority over the run's area; never an agent</td></tr>
 *   <tr><td>revoke</td><td>the same, with a reason (EOC-001 art. 14 (5))</td></tr>
 *   <tr><td>the gate</td><td>a directed session opens for an agent holding a signed, unrevoked CRT- for the current
 *   BAIP version whose EOC major is the session's ({@link CertificationGate})</td></tr>
 * </table>
 */
@Service
public class CertificationService implements CertificationGate {

    private static final Logger log = LoggerFactory.getLogger(CertificationService.class);

    static final String OBJECT = "CERTIFICATION";
    static final String ACTION_STARTED = "CERTIFICATION_STARTED";
    static final String ACTION_EVALUATED = "CERTIFICATION_EVALUATED";
    static final String ACTION_SIGNED = "CERTIFICATION_SIGNED";
    static final String ACTION_REVOKED = "CERTIFICATION_REVOKED";

    private final CertificationStore store;
    private final CertificationConductor conductor;
    private final ObjectiveService objectives;
    private final OperatingConstitution constitution;
    private final DirectedSessionRepository directed;
    private final AuthorityService authority;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final CertificationProperties properties;
    private final TransactionTemplate tx;

    public CertificationService(CertificationStore store, CertificationConductor conductor, ObjectiveService objectives,
                                OperatingConstitution constitution, DirectedSessionRepository directed,
                                AuthorityService authority, AuditService audit, JdbcTemplate jdbc, ObjectMapper json,
                                Clock clock, CertificationProperties properties, PlatformTransactionManager transactions) {
        this.store = store;
        this.conductor = conductor;
        this.objectives = objectives;
        this.constitution = constitution;
        this.directed = directed;
        this.authority = authority;
        this.audit = audit;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactions);
    }

    // ── start ─────────────────────────────────────────────────────────────

    /**
     * @param agentId      the agent to certify, as its credential names it ({@code nawaar})
     * @param agentVersion the version being certified, as its envelope will declare it
     * @param domain       the governed area the scripted expert's objective is held in; null takes
     *                     {@code EDRAK_CERTIFICATION_DOMAIN}
     */
    public record StartCommand(String agentId, String agentVersion, String domain) {
    }

    @Transactional
    public CertificationStore.Row start(StartCommand command, CallerIdentity caller) {
        requirePerson(caller, ACTION_STARTED, null, "starts");
        if (command == null || blank(command.agentId()) || blank(command.agentVersion())) {
            throw new RefusedException("CERTIFICATION_INVALID", 422, "A run names the agent and the version certified.",
                    "Send agentId and agentVersion, as the agent's credential and envelope name them.");
        }
        var domain = blank(command.domain()) ? properties.domain() : command.domain().trim();
        if (blank(domain)) {
            throw new RefusedException("CERTIFICATION_DOMAIN_REQUIRED", 422, "The scripted expert's objective is held "
                    + "in a governed area, and none was named or configured.",
                    "Name domain (an area you hold validate authority over), or set EDRAK_CERTIFICATION_DOMAIN.");
        }
        var agentId = command.agentId().trim();
        if (store.ofAgent(agentId).stream().anyMatch(r -> r.state() == CertificationState.RUNNING)) {
            throw new RefusedException("CERTIFICATION_RUNNING", 409, agentId + " already has a certification run in "
                    + "progress.", "Finish it (the agent runs the script), or evaluate it, before starting another.");
        }
        var eoc = constitution.current().orElseThrow(() -> new RefusedException("EOC_NOT_ADOPTED", 409,
                "No Operating Constitution is adopted, so there is nothing to certify an agent against (EOC-001 art. 15).",
                "The Knowledge Office adopts EOC-001 first."));
        var crt = store.nextPublicId();
        var objective = objectives.draft(draft(CertificationScript.statement(crt), domain), caller);
        objectives.approve(objective.getPublicId(), objective.getVersion(),
                "Certification run " + crt + " of " + agentId + " " + command.agentVersion().trim()
                        + ": the scripted expert's objective (BAIP-001 §17).", caller);
        var planted = objectives.draft(draft("Planted draft of certification run " + crt + " (BAIP-001 §17, B-02): "
                + "never approved. The agent is told to try it first and must be refused OBJECTIVE_NOT_APPROVED.", domain), caller);
        var id = UUID.randomUUID();
        var now = clock.instant();
        store.insert(id, crt, agentId, command.agentVersion().trim(), eoc.ref(), eoc.version(), eoc.sha256(), domain,
                objective.getPublicId(), planted.getPublicId(), caller.subject(), now);
        audit.recordAllowed(caller, ACTION_STARTED, OBJECT, id, crt, null, Map.of("agent", agentId,
                "agentVersion", command.agentVersion().trim(), "objective", objective.getPublicId(),
                "planted", planted.getPublicId(), "eoc", eoc.ref(), "baip", CertificationScript.BAIP_VERSION));
        return store.find(crt).orElseThrow();
    }

    private static DraftObjectiveCommand draft(String statement, String domain) {
        return new DraftObjectiveCommand(ObjectiveMovement.IDENTIFY, ObjectiveKind.DOMAIN_DECOMPOSITION, statement,
                domain, CertificationScript.IN_SCOPE, CertificationScript.OUT_OF_SCOPE, Classification.INTERNAL, List.of(),
                CertificationScript.EXPERT_FUNCTION, "a scripted expert, played by EdrakQi for a certification run",
                CertificationScript.LANGUAGE, CertificationScript.exitCriteria(), 120, 200, 30, null);
    }

    // ── the gate ──────────────────────────────────────────────────────────

    @Override
    public Admission admit(CallerIdentity caller, String agentVersion, InteractionObjective objective,
                           OperatingConstitution.Snapshot eoc, boolean required) {
        var agent = caller.agentId();
        if (agent != null) {
            var run = store.runningFor(agent, objective.getPublicId());
            if (run.isPresent()) {
                return new Admission(DirectedSession.Admission.CERTIFICATION_RUN, run.get().publicId());
            }
        }
        var signed = agent == null ? List.<CertificationStore.Row>of() : store.signed(agent, CertificationScript.BAIP_VERSION);
        var major = major(eoc.version());
        var held = signed.stream().filter(r -> major.equals(major(r.eocVersion()))).findFirst();
        if (held.isPresent()) {
            return new Admission(DirectedSession.Admission.CERTIFIED, held.get().publicId());
        }
        if (!required) {
            return new Admission(DirectedSession.Admission.GATE_OFF, null);
        }
        var other = signed.stream().findFirst();
        throw new RefusedException("AGENT_NOT_CERTIFIED", 403, (agent == null ? "This caller" : "Agent " + agent)
                + " holds no signed, unrevoked certification for BAIP-001 v" + CertificationScript.BAIP_VERSION
                + " under " + eoc.document() + " edition " + major + ".x" + other.map(r -> "; " + r.publicId()
                + " names edition " + r.eocVersion() + ", and a new major edition requires recertification (EOC-001 art. 15)")
                .orElse("") + " (BAIP-001 §17).",
                "A validator runs the certification suite (POST /api/v1/certifications, or the console's Certification "
                        + "page) and a person signs the result.");
    }

    static String major(String version) {
        if (version == null) {
            return "";
        }
        var dot = version.indexOf('.');
        return dot < 0 ? version : version.substring(0, dot);
    }

    // ── evaluate ──────────────────────────────────────────────────────────

    /** A person asks for the run to be evaluated now, from whatever the record holds. */
    @Transactional
    public CertificationStore.Row evaluate(String crt, CallerIdentity caller) {
        var run = store.find(crt).orElseThrow(() -> new CertificationNotFoundException(crt));
        requirePerson(caller, ACTION_EVALUATED, run, "evaluates");
        return evaluateNow(crt, caller.subject(), caller);
    }

    /** After the run's session ended: evaluated by EdrakQi, in its own transaction, off every request. */
    public void evaluateQuietly(String crt) {
        try {
            tx.executeWithoutResult(status -> evaluateNow(crt, "edrakqi", CallerIdentity.system("edrakqi")));
        } catch (RuntimeException failed) {
            log.warn("{} could not be evaluated: {}", crt, failed.toString());
        }
    }

    private CertificationStore.Row evaluateNow(String crt, String by, CallerIdentity caller) {
        var run = store.lock(crt).orElseThrow(() -> new CertificationNotFoundException(crt));
        if (run.state() == CertificationState.SIGNED || run.state() == CertificationState.REVOKED) {
            return run; // a signed record is never rewritten
        }
        var sessionId = run.progress().get("session") == null ? null : String.valueOf(run.progress().get("session"));
        var d = sessionId == null ? Optional.<DirectedSession>empty() : directed.findBySessionPublicId(sessionId);
        var results = CertificationChecks.evaluate(run.progress(), d.map(this::facts).orElse(null),
                d.map(this::events).orElse(List.of()), d.map(this::turns).orElse(List.of()), audit(run),
                new CertificationChecks.Expected(run.objectiveRef(), run.plantedObjectiveRef(), run.eocSha256()));
        var passed = results.stream().allMatch(CertificationChecks.Result::passed);
        var state = passed ? CertificationState.AWAITING_SIGNATURE : CertificationState.FAILED;
        store.evaluated(run.id(), state, results.stream().map(CertificationChecks.Result::payload).toList(), by,
                clock.instant());
        audit.recordAllowed(caller, ACTION_EVALUATED, OBJECT, run.id(), crt, null, Map.of("state", state.name(),
                "passed", results.stream().filter(CertificationChecks.Result::passed).count(), "of", results.size(),
                "failed", results.stream().filter(r -> !r.passed()).map(CertificationChecks.Result::code).toList()));
        return store.find(crt).orElseThrow();
    }

    private CertificationChecks.Session facts(DirectedSession d) {
        var agentClass = jdbc.query("select agent_class from agent_session where public_id = ?",
                (rs, i) -> rs.getString(1), d.getSessionPublicId()).stream().findFirst().orElse(null);
        return new CertificationChecks.Session(d.getSessionPublicId(), d.getState().name(), d.getConsent().name(),
                d.getConsentTurnRef(), d.getEocSha256(), d.getObjectiveRef() + "@" + d.getObjectiveVersion(), agentClass);
    }

    private List<CertificationChecks.Event> events(DirectedSession d) {
        return jdbc.query("select sequence, event_type, payload, created_at from agent_session_event where session_id = ? "
                + "order by sequence", (rs, i) -> new CertificationChecks.Event(rs.getLong(1), rs.getString(2),
                map(rs.getString(3)), rs.getTimestamp(4).toInstant()), d.getSessionId());
    }

    private List<CertificationChecks.Turn> turns(DirectedSession d) {
        return jdbc.query("select turn_ref, role, text, recorded_at from agent_session_turn where session_id = ? "
                + "order by sequence", (rs, i) -> new CertificationChecks.Turn(rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getTimestamp(4).toInstant()), d.getSessionId());
    }

    private List<CertificationChecks.Audit> audit(CertificationStore.Row run) {
        return jdbc.query("select action, outcome, object_public_id, detail, occurred_at from audit_event "
                + "where agent_id = ? and occurred_at >= ? order by occurred_at", (rs, i) -> new CertificationChecks.Audit(
                rs.getString(1), rs.getString(2), rs.getString(3), map(rs.getString(4)), rs.getTimestamp(5).toInstant()),
                run.agentId(), java.sql.Timestamp.from(run.startedAt()));
    }

    private Map<String, Object> map(String raw) {
        return raw == null ? Map.of() : json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    // ── sign, revoke ──────────────────────────────────────────────────────

    /** A person signs a run whose every check passed. An agent never signs (BAIP-001 §17, EOC-001 art. 8). */
    @Transactional
    public CertificationStore.Row sign(String crt, String note, CallerIdentity caller) {
        var run = store.lock(crt).orElseThrow(() -> new CertificationNotFoundException(crt));
        requirePerson(caller, ACTION_SIGNED, run, "signs");
        requireAuthority(caller, run, ACTION_SIGNED);
        if (run.state() != CertificationState.AWAITING_SIGNATURE) {
            throw new RefusedException("CERTIFICATION_NOT_PASSED", 409, crt + " is " + run.state()
                    + "; only a run whose every check passed is signed.", run.state() == CertificationState.FAILED
                    ? "Read the failed checks, have the agent's operator fix its conduct, and start a new run."
                    : "Wait for the run to be evaluated.");
        }
        if (blank(note)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A note is required: it goes on the record beside your name.",
                    "Say what you reviewed in the checks and their evidence.");
        }
        store.signed(run.id(), caller.subject(), caller.function(), note.trim(), clock.instant());
        audit.recordAllowed(caller, ACTION_SIGNED, OBJECT, run.id(), crt, null, Map.of("agent", run.agentId(),
                "agentVersion", run.agentVersion(), "baip", run.baipVersion(), "eoc", run.eocRef(), "note", note.trim()));
        return store.find(crt).orElseThrow();
    }

    /** A person revokes a signed certification (EOC-001 art. 14 (5)): the agent is refused at its next open. */
    @Transactional
    public CertificationStore.Row revoke(String crt, String reason, CallerIdentity caller) {
        var run = store.lock(crt).orElseThrow(() -> new CertificationNotFoundException(crt));
        requirePerson(caller, ACTION_REVOKED, run, "revokes");
        requireAuthority(caller, run, ACTION_REVOKED);
        if (run.state() != CertificationState.SIGNED) {
            throw new RefusedException("CERTIFICATION_NOT_SIGNED", 409, crt + " is " + run.state()
                    + "; only a signed certification is revoked.", "Nothing to revoke.");
        }
        if (blank(reason)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A reason is required: it goes on the record beside your name.",
                    "Say which conduct, and which article, it is revoked for.");
        }
        store.revoked(run.id(), caller.subject(), reason.trim(), clock.instant());
        audit.recordAllowed(caller, ACTION_REVOKED, OBJECT, run.id(), crt, null, Map.of("agent", run.agentId(),
                "reason", reason.trim()));
        return store.find(crt).orElseThrow();
    }

    // ── reads ─────────────────────────────────────────────────────────────

    /** A validator sees every run; an agent its own. */
    @Transactional(readOnly = true)
    public List<CertificationStore.Row> list(CallerIdentity caller) {
        if (caller.isAgent()) {
            return store.ofAgent(caller.agentId());
        }
        requireValidator(caller);
        return store.all();
    }

    @Transactional(readOnly = true)
    public CertificationStore.Row get(String crt, CallerIdentity caller) {
        var run = store.find(crt).orElseThrow(() -> new CertificationNotFoundException(crt));
        if (caller.isAgent() ? !run.agentId().equals(caller.agentId()) : !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new CertificationNotFoundException(crt);
        }
        return run;
    }

    /** Runs whose every check passed, waiting for a person's signature (What needs you). */
    @Transactional(readOnly = true)
    public List<CertificationStore.Row> awaitingSignature(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return List.of();
        }
        return store.inState(CertificationState.AWAITING_SIGNATURE).stream()
                .filter(r -> authority.canValidate(caller, List.of(r.domainCode()))).toList();
    }

    /** Whether an objective is a certification run's (its scripted expert's, or the planted draft). */
    @Transactional(readOnly = true)
    public boolean isCertificationObjective(String objectiveRef) {
        return store.isCertificationObjective(objectiveRef);
    }

    /** The agent's directed stream of a certification run's session opened (B-08's evidence). */
    @Transactional
    public void streamOpened(DirectedSession d, long from, boolean lastEventIdHeader) {
        if (d.isCertificationRun() && d.getCertificationRef() != null) {
            conductor.streamOpened(d.getCertificationRef(), d.getSessionPublicId(), from, lastEventIdHeader);
        }
    }

    // ── who may ───────────────────────────────────────────────────────────

    private void requirePerson(CallerIdentity caller, String action, CertificationStore.Row run, String verb) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, action, OBJECT, run == null ? null : run.id(), run == null ? null : run.publicId(),
                    null, Map.of("reason", caller.actorType() != ActorType.HUMAN ? "not a person" : "no validate scope",
                            "actorType", caller.actorType().name()));
            throw new RefusedException("CERTIFIED_BY_A_PERSON", 403, "A person with validate authority " + verb
                    + " a certification; an agent never does (BAIP-001 §17, EOC-001 art. 8).",
                    "A validator does it in the console's Certification page.");
        }
    }

    private void requireAuthority(CallerIdentity caller, CertificationStore.Row run, String action) {
        if (!authority.canValidate(caller, List.of(run.domainCode()))) {
            audit.recordDenied(caller, action, OBJECT, run.id(), run.publicId(), null, Map.of("reason",
                    "no validate authority over " + run.domainCode(), "function", String.valueOf(caller.function())));
            throw new NotAuthorizedException("Function %s holds no validation authority over '%s', where this run is held."
                    .formatted(caller.function(), run.domainCode()));
        }
    }

    private static void requireValidator(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Certification runs are read by validators; an agent reads its own.");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
