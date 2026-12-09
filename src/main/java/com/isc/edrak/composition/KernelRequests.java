package com.isc.edrak.composition;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.revelation.PainRevelations;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.OriginSession;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * What composition left open becomes a request to Nawaar (ADR-107, B): a kernel request ({@code KRQ-}).
 *
 * <p><strong>What is asked.</strong> For the newest composition about a draft (or, with no draft, a core pain), each
 * of four facets that is open with nothing held for it:
 * <ul>
 *   <li>no business outcome: {@code OUTCOME};</li>
 *   <li>no knowledge: {@code KNOWLEDGE};</li>
 *   <li>no persona at all: {@code PERSONA} (a persona proposed but unconfirmed is a confirmation to make, not a
 *       question to ask);</li>
 *   <li>no transaction pattern at all: {@code TRANSACTION_PATTERN} (likewise).</li>
 * </ul>
 * One open request per facet per subject. A facet filled before an answer comes settles its request. A request
 * answered or lapsed is not asked again.
 *
 * <p><strong>To whom.</strong> The Nawaar session where the core pain was brought, while it is not closed (a
 * suspended session sees it on resume). Otherwise, the newest open session of a business agent whose areas hold the
 * request's area. It is delivered once, as {@code KERNEL_REQUEST}, at most {@code per-session-per-day} to one
 * session. It lapses {@code lapses-after} its delivery (14 days). Labeeb is not asked.
 *
 * <p><strong>The answer.</strong> {@code edrak.propose_knowledge} (KNOWLEDGE, OUTCOME), {@code edrak.propose_persona}
 * (PERSONA) or {@code edrak.propose_transaction_pattern} (TRANSACTION_PATTERN), with {@code answersRequest} and the
 * person's words as evidence (ADR-106's shape). The proposal is in the request's area and is recorded in the session
 * the request was delivered to. The next composition reads it.
 */
@Service
public class KernelRequests {

    private static final Logger log = LoggerFactory.getLogger(KernelRequests.class);

    public static final String OBJECT = "KERNEL_REQUEST";
    public static final String INTERVENTION_TYPE = "KERNEL_REQUEST";
    public static final String ACTION_REQUESTED = "KERNEL_REQUESTED";
    public static final String ACTION_DELIVERED = "KERNEL_REQUEST_DELIVERED";
    public static final String ACTION_ANSWERED = "KERNEL_REQUEST_ANSWERED";
    public static final String ACTION_LAPSED = "KERNEL_REQUEST_LAPSED";
    public static final String ACTION_SETTLED = "KERNEL_REQUEST_SETTLED";
    public static final String ACTION_READ = "KERNEL_REQUESTS_READ";
    public static final String PREFIX = "KRQ-";
    public static final int MAX_LIMIT = 200;

    public static final String KNOWLEDGE = "KNOWLEDGE";
    public static final String PERSONA = "PERSONA";
    public static final String TRANSACTION_PATTERN = "TRANSACTION_PATTERN";
    public static final String OUTCOME = "OUTCOME";
    public static final List<String> STATES = List.of("OPEN", "ANSWERED", "LAPSED", "SETTLED");

    /** Whether a reference names a kernel request, so a propose tool routes the answer here. */
    public static boolean names(String ref) {
        return ref != null && ref.strip().toUpperCase(Locale.ROOT).startsWith(PREFIX);
    }

    /** A request, as it is read. */
    public record Request(String ref, String state, String subject, String composition, String corePain, String area,
                          String facet, String needed, String question, JsonNode held, String classification,
                          String requestedAt,
                          @JsonProperty(required = false) String agentId,
                          @JsonProperty(required = false) String sessionId,
                          @JsonProperty(required = false) String deliveredAt,
                          @JsonProperty(required = false) String lapsesAt,
                          @JsonProperty(required = false) String answeredAt,
                          @JsonProperty(required = false) String answered,
                          @JsonProperty(required = false) Long answeredVersion,
                          @JsonProperty(required = false) String closedAt,
                          @JsonProperty(required = false) List<PainRevelations.Quote> evidence) {

        Request withEvidence(List<PainRevelations.Quote> quotes) {
            return new Request(ref, state, subject, composition, corePain, area, facet, needed, question, held,
                    classification, requestedAt, agentId, sessionId, deliveredAt, lapsesAt, answeredAt, answered,
                    answeredVersion, closedAt, quotes);
        }
    }

    /** What a propose tool made in answer: its reference and version. */
    public record Made(String ref, Long version) {
    }

    private record Facet(String facet, String needed) {
    }

    private record Asked(String facet, String needed, String question, Map<String, Object> held) {
    }

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ObjectProvider<InterventionService> interventions;
    private final ObjectMapper json;
    private final Clock clock;
    private final Duration lapsesAfter;
    private final int perSessionPerDay;
    private final TransactionTemplate tx;

    public KernelRequests(JdbcTemplate jdbc, AuditService audit, ObjectProvider<InterventionService> interventions,
                          ObjectMapper json, Clock clock, PlatformTransactionManager transactions,
                          @Value("${edrak.kernel-requests.lapses-after:P14D}") Duration lapsesAfter,
                          @Value("${edrak.kernel-requests.per-session-per-day:3}") int perSessionPerDay) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.interventions = interventions;
        this.json = json;
        this.clock = clock;
        this.lapsesAfter = lapsesAfter;
        this.perSessionPerDay = Math.max(1, perSessionPerDay);
        this.tx = new TransactionTemplate(transactions);
    }

    // =================================================================================================================
    // asking
    // =================================================================================================================

    /**
     * Opens what the composition leaves to ask, and settles what it no longer leaves open. Only for the newest
     * composition about its subject; an older one is ignored.
     *
     * @return the requests opened
     */
    @Transactional
    public List<String> openFor(String compositionRef) {
        var rows = jdbc.query("""
                select c.public_id, c.core_pain_ref, c.area_code, c.classification, c.state, c.open_facets::text,
                       c.ingredients::text, c.material ->> 'experience', c.composed_at, c.core_pain_id
                from experience_composition c where c.public_id = ?""", (rs, i) -> new Object[]{rs.getString(1),
                rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getString(8), rs.getTimestamp(9).toInstant(), rs.getObject(10, UUID.class)}, compositionRef);
        if (rows.isEmpty()) {
            return List.of();
        }
        var c = rows.getFirst();
        var state = (String) c[4];
        if (!"OPEN".equals(state) && !"COMPOSED".equals(state)) {
            return List.of();
        }
        var corePain = (String) c[1];
        var area = (String) c[2];
        var draft = (String) c[7];
        var subject = draft != null ? draft : corePain;
        var newest = jdbc.queryForObject("""
                select public_id from experience_composition
                where (material ->> 'experience' = ? or (cast(? as varchar) is null and core_pain_id = ?))
                  and state in ('OPEN', 'COMPOSED')
                order by composed_at desc, public_id desc limit 1""", String.class, draft, draft, c[9]);
        if (!compositionRef.equals(newest)) {
            return List.of();
        }
        var open = new LinkedHashSet<String>(strings(read((String) c[5])));
        var ingredients = read((String) c[6]);
        var statement = jdbc.query("""
                select v.statement from pain p join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                where p.public_id = ? order by v.version desc limit 1""", (rs, i) -> rs.getString(1), corePain)
                .stream().findFirst().orElse("");
        var draftName = draft == null ? null : jdbc.query("""
                select v.name from experience e join experience_version v on v.experience_id = e.id
                where e.public_id = ? order by v.version desc limit 1""", (rs, i) -> rs.getString(1), draft)
                .stream().findFirst().orElse(null);
        var asked = asked(open, ingredients, area, corePain, statement, draft, draftName);
        var askedFacets = asked.stream().map(Asked::facet).toList();

        var now = clock.instant();
        var system = CallerIdentity.system(KernelComposer.COMPOSED_BY);
        // What is no longer open, or is held now, is settled.
        var settled = jdbc.query("""
                update kernel_request set state = 'SETTLED', closed_at = ?
                where subject_ref = ? and state = 'OPEN' and not (facet = any(?)) returning id, public_id, facet""",
                (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)},
                Timestamp.from(now), subject, askedFacets.toArray(String[]::new));
        for (var s : settled) {
            audit.recordAllowed(system, ACTION_SETTLED, OBJECT, (UUID) s[0], (String) s[1], null,
                    Map.of("facet", s[2], "composition", compositionRef));
        }
        var opened = new ArrayList<String>();
        for (var a : asked) {
            // Asked once per facet per subject: an open, answered or lapsed request stands; a settled one may be asked
            // again if the facet opens again.
            var before = jdbc.queryForObject("""
                    select count(*) from kernel_request where subject_ref = ? and facet = ? and state <> 'SETTLED'""",
                    Long.class, subject, a.facet());
            if (before != null && before > 0) {
                continue;
            }
            var id = UUID.randomUUID();
            var ref = PREFIX + "%08d".formatted(jdbc.queryForObject("select nextval('kernel_request_seq')", Long.class));
            jdbc.update("""
                    insert into kernel_request (id, public_id, subject_ref, composition_ref, core_pain_ref, area_code,
                        facet, needed, question, held, classification, state, requested_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'OPEN', ?)""",
                    id, ref, subject, compositionRef, corePain, area, a.facet(), a.needed(), a.question(),
                    json.writeValueAsString(a.held()), c[3], Timestamp.from(now));
            audit.recordAllowed(system, ACTION_REQUESTED, OBJECT, id, ref, null, Map.of("subject", subject,
                    "facet", a.facet(), "needed", a.needed(), "composition", compositionRef));
            opened.add(ref);
        }
        return opened;
    }

    private List<Asked> asked(Set<String> open, JsonNode ingredients, String area, String corePain, String statement,
                              String draft, String draftName) {
        var about = draft == null
                ? "the core pain %s, «%s»".formatted(corePain, statement)
                : "%s (%s), the draft it is felt in, around the core pain %s, «%s»".formatted(
                draftName == null ? draft : draftName, draft, corePain, statement);
        var heldBase = new LinkedHashMap<String, Object>();
        heldBase.put("corePain", Map.of("ref", corePain, "statement", statement));
        if (draft != null) {
            heldBase.put("draft", draftName == null ? Map.of("ref", draft) : Map.of("ref", draft, "name", draftName));
        }
        var out = new ArrayList<Asked>();
        if (open.contains(KernelComposer.OPEN_OUTCOME)) {
            out.add(new Asked(KernelComposer.OPEN_OUTCOME, OUTCOME, ("EdrakQi holds no business outcome for %s, so it "
                    + "cannot propose a design for %s. Ask the expert what the business would count as success once "
                    + "this pain is gone: what result it would measure, and by how much. Bring their words with "
                    + "edrak.propose_knowledge, domains [%s], answersRequest and evidence.").formatted(area, about,
                    area), heldBase));
        }
        if (open.contains(KernelComposer.OPEN_KNOWLEDGE)) {
            var held = new LinkedHashMap<>(heldBase);
            if (ingredients.hasNonNull("knowledgeNote")) {
                held.put("knowledgeNote", ingredients.get("knowledgeNote").asString(""));
            }
            out.add(new Asked(KernelComposer.OPEN_KNOWLEDGE, KNOWLEDGE, ("EdrakQi holds no confirmed knowledge of %s "
                    + "that bears on %s. Ask the expert what is true of how it works today: the rules, the numbers, "
                    + "who does what. Bring their words with edrak.propose_knowledge, domains [%s], answersRequest "
                    + "and evidence.").formatted(area, about, area), held));
        }
        if (open.contains(KernelComposer.OPEN_PERSONAS) && empty(ingredients, "personas")
                && empty(ingredients, "unconfirmedPersonas")) {
            out.add(new Asked(KernelComposer.OPEN_PERSONAS, PERSONA, ("No one is named as feeling %s. Ask the expert "
                    + "who feels it, in the words the business uses for them. Bring them with edrak.propose_persona, "
                    + "domains [%s], answersRequest and evidence.").formatted(about, area), heldBase));
        }
        if (open.contains(KernelComposer.OPEN_PATTERN) && empty(ingredients, "patterns")) {
            out.add(new Asked(KernelComposer.OPEN_PATTERN, TRANSACTION_PATTERN, ("EdrakQi holds no transaction "
                    + "pattern of %s for %s. Ask the expert who gives what to whom, when money moves, how it settles "
                    + "and who carries the risk. Bring it with edrak.propose_transaction_pattern, domainCodes [%s, …], "
                    + "answersRequest and evidence.").formatted(area, about, area), heldBase));
        }
        return out;
    }

    private static boolean empty(JsonNode ingredients, String field) {
        var n = ingredients.get(field);
        return n == null || n.isNull() || (n.isArray() && n.isEmpty());
    }

    // =================================================================================================================
    // delivering
    // =================================================================================================================

    /**
     * Delivers open, undelivered requests: drafts first, then the oldest. At most {@code most} a run.
     *
     * @return how many were delivered
     */
    public int deliver(int most) {
        var waiting = jdbc.query("""
                select r.id, r.public_id, r.core_pain_ref, r.area_code from kernel_request r
                where r.state = 'OPEN' and r.session_public_id is null
                order by (r.subject_ref like 'EXP-%') desc, r.requested_at, r.public_id limit ?""",
                (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4)}, Math.max(1, most) * 5);
        var delivered = 0;
        for (var w : waiting) {
            if (delivered >= most) {
                break;
            }
            var session = sessionFor((String) w[2], (String) w[3]);
            if (session.isEmpty()) {
                continue;
            }
            try {
                var s = session.get();
                if (Boolean.TRUE.equals(tx.execute(t -> deliverTo((UUID) w[0], (String) w[1], s[0], s[1])))) {
                    delivered++;
                }
            } catch (RuntimeException failure) {
                log.warn("{} was not delivered to {}: {}", w[1], session.get()[0], failure.getMessage());
            }
        }
        return delivered;
    }

    /** [session, agent]: the core pain's own session while open, else the newest open business agent's of the area. */
    Optional<String[]> sessionFor(String corePain, String area) {
        var since = Timestamp.from(clock.instant().minus(Duration.ofDays(1)));
        var rows = jdbc.query("""
                select s.public_id, s.agent_id from agent_session s
                where s.agent_class = 'BUSINESS_AGENT' and s.state not in ('CLOSING', 'CLOSED')
                  and s.discarded_at is null
                  and (select count(*) from kernel_request k where k.session_public_id = s.public_id
                       and k.delivered_at > ?) < ?
                  and (s.public_id = (select v.origin_ref from pain p join pain_version v on v.pain_id = p.id
                                      where p.public_id = ? and v.state = 'CONFIRMED'
                                      order by v.version desc limit 1)
                       or ? = any(s.domain_scope))
                order by (s.public_id = (select v.origin_ref from pain p join pain_version v on v.pain_id = p.id
                                         where p.public_id = ? and v.state = 'CONFIRMED'
                                         order by v.version desc limit 1)) desc,
                         s.opened_at desc
                limit 1""", (rs, i) -> new String[]{rs.getString(1), rs.getString(2)}, since, perSessionPerDay,
                corePain, area, corePain);
        return rows.stream().findFirst();
    }

    boolean deliverTo(UUID id, String ref, String session, String agent) {
        var now = clock.instant();
        var n = jdbc.update("""
                update kernel_request set session_public_id = ?, agent_id = ?, delivered_at = ?, lapses_at = ?
                where id = ? and state = 'OPEN' and session_public_id is null""", session, agent,
                Timestamp.from(now), Timestamp.from(now.plus(lapsesAfter)), id);
        if (n == 0) {
            return false;
        }
        var request = find(ref).orElseThrow();
        var service = interventions.getIfAvailable();
        if (service != null) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("request", request.ref());
            detail.put("needed", request.needed());
            detail.put("facet", request.facet());
            detail.put("subject", request.subject());
            detail.put("corePain", request.corePain());
            detail.put("area", request.area());
            detail.put("held", request.held());
            detail.put("lapsesAt", request.lapsesAt());
            detail.put("answerWith", toolFor(request.needed()));
            var message = request.question() + " Name " + request.ref() + " as answersRequest; each quote in evidence "
                    + "carries your turnRef and the sha256 of the whole turn. Unanswered, it lapses in "
                    + lapsesAfter.toDays() + " days.";
            service.raiseOnRecord(session, new InterventionService.Request(INTERVENTION_TYPE,
                    InterventionService.ACTION, "composition left this open; EdrakQi asks Nawaar for it (ADR-107 B)",
                    message, List.of(request.ref(), request.subject()), List.of(request.composition()), "OPEN",
                    "CLARIFY", null, List.of(), now, detail));
        }
        audit.recordAllowed(CallerIdentity.system(KernelComposer.COMPOSED_BY), ACTION_DELIVERED, OBJECT, id, ref,
                null, Map.of("session", session, "agent", agent));
        return true;
    }

    static String toolFor(String needed) {
        return switch (needed) {
            case PERSONA -> "edrak.propose_persona";
            case TRANSACTION_PATTERN -> "edrak.propose_transaction_pattern";
            default -> "edrak.propose_knowledge";
        };
    }

    // =================================================================================================================
    // answering
    // =================================================================================================================

    /** C-15: whether the stage is on. Off, it neither asks, delivers, lapses nor takes an answer. */
    private boolean enabled;

    @org.springframework.beans.factory.annotation.Autowired
    void setEnabled(@Value("${edrak.kernel-requests.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    /** Refused when an answer names a request while the stage is switched off. */
    public static final String OFF = "KERNEL_REQUESTS_OFF";

    /**
     * Answers a request: the request is checked and locked, the proposal is made in the session it was delivered
     * to, and the request is ANSWERED with the person's words. All or nothing. Refused while the stage is switched
     * off (C-15): a request left open from when it was on stays as it is, and nothing is proposed.
     *
     * @param ref     the KRQ- reference the agent named
     * @param kinds   what the calling tool can answer ({@code KNOWLEDGE}/{@code OUTCOME}, {@code PERSONA}, ...)
     * @param domains the proposal's domains: the request's area is among them
     */
    @Transactional
    public <T> T answer(String ref, Set<String> kinds, List<String> domains,
                        List<PainRevelations.Quote> evidence, CallerIdentity caller, Supplier<T> propose,
                        java.util.function.Function<T, Made> made) {
        var key = ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT);
        if (!enabled) {
            throw new RefusedException(OFF, 409, key + " cannot be answered: kernel requests are switched off, so "
                    + "EdrakQi neither asks nor takes answers.", "Propose it without answersRequest; it is matched "
                    + "as any proposal is.", "answersRequest");
        }
        var rows = jdbc.query("""
                select id, state, agent_id, session_public_id, lapses_at, needed, area_code
                from kernel_request where public_id = ? for update""", (rs, i) -> new Object[]{
                rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6),
                rs.getString(7)}, key);
        if (rows.isEmpty() || rows.getFirst()[3] == null || caller.agentId() == null
                || !String.valueOf(rows.getFirst()[2]).equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("REQUEST_NOT_YOURS", 422, key + " is not a kernel request delivered to you.",
                    "Answer a KRQ- request EdrakQi delivered to your session as KERNEL_REQUEST.", "answersRequest");
        }
        var row = rows.getFirst();
        var state = (String) row[1];
        if ("OPEN".equals(state) && !((Instant) row[4]).isAfter(clock.instant())) {
            state = "LAPSED";
        }
        if (!"OPEN".equals(state)) {
            throw new RefusedException("REQUEST_NOT_OPEN", 409, key + " is " + state + ": it was answered, lapsed "
                    + "or settled already.", "Propose it without answersRequest.", "answersRequest");
        }
        var needed = (String) row[5];
        if (!kinds.contains(needed)) {
            throw new RefusedException("REQUEST_ASKS_OTHERWISE", 422, key + " asks for " + needed + ", answered with "
                    + toolFor(needed) + ".", "Answer it with " + toolFor(needed) + ".", "answersRequest");
        }
        var area = (String) row[6];
        if (domains == null || domains.stream().noneMatch(d -> d != null && d.strip().equalsIgnoreCase(area))) {
            throw new RefusedException("REQUEST_AREA", 422, key + " is about " + area + "; the answer names it among "
                    + "its domains.", "Add " + area + " to the domains.", "domains");
        }
        var quotes = PainRevelations.requireQuotes(evidence);
        var session = (String) row[3];
        T result = OriginSession.in(session, propose);
        var m = made.apply(result);
        var now = clock.instant();
        var id = (UUID) row[0];
        jdbc.update("""
                update kernel_request set state = 'ANSWERED', answered_at = ?, answered_ref = ?, answered_version = ?
                where id = ? and state = 'OPEN'""", Timestamp.from(now), m.ref(), m.version(), id);
        var ordinal = 0;
        for (var q : quotes) {
            jdbc.update("""
                    insert into kernel_request_evidence (id, request_id, ordinal, quote, turn_ref, said_at, turn_sha256,
                        recorded_at) values (?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), id, ordinal++,
                    q.quote().strip(), q.turnRef().strip(), q.saidAt() == null || q.saidAt().isBlank() ? null
                            : Timestamp.from(Instant.parse(q.saidAt().strip())), q.turnSha256().strip(),
                    Timestamp.from(now));
        }
        audit.recordAllowed(caller, ACTION_ANSWERED, OBJECT, id, key, null, Map.of("answered", m.ref(),
                "version", m.version() == null ? 0 : m.version(), "quotes", quotes.size()));
        return result;
    }

    /** Delivered requests past their time are LAPSED. @return how many */
    @Transactional
    public int lapse() {
        var now = Timestamp.from(clock.instant());
        var lapsed = jdbc.query("""
                update kernel_request set state = 'LAPSED', closed_at = ?
                where state = 'OPEN' and lapses_at is not null and lapses_at <= ? returning id, public_id""",
                (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}, now, now);
        var system = CallerIdentity.system(KernelComposer.COMPOSED_BY);
        for (var row : lapsed) {
            audit.recordAllowed(system, ACTION_LAPSED, OBJECT, (UUID) row[0], (String) row[1], null,
                    Map.of("after", lapsesAfter.toString()));
        }
        return lapsed.size();
    }

    /** Core pains with an answer newer than their newest composition: they are composed again. */
    public List<String> answeredSinceComposed(int most) {
        return jdbc.queryForList("""
                select distinct k.core_pain_ref from kernel_request k join pain p on p.public_id = k.core_pain_ref
                where k.state = 'ANSWERED'
                  and k.answered_at > coalesce((select max(c.composed_at) from experience_composition c
                                                where c.core_pain_id = p.id), '-infinity'::timestamptz)
                order by k.core_pain_ref limit ?""", String.class, Math.max(1, most));
    }

    // =================================================================================================================
    // reading
    // =================================================================================================================

    /** One request, not audited. */
    public Optional<Request> find(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        return jdbc.query(SELECT + " where r.public_id = ?", this::request, ref.strip().toUpperCase(Locale.ROOT))
                .stream().findFirst();
    }

    /** One request with its evidence, as the caller may read it. */
    public Optional<Request> read(String ref, CallerIdentity caller) {
        var found = find(ref).filter(r -> caller.mayRead(Classification.valueOf(r.classification())));
        found.ifPresent(r -> audit.recordRead(caller, ACTION_READ, OBJECT, null, r.ref(), null, Map.of("of", "one")));
        return found.map(r -> r.withEvidence(jdbc.query("""
                        select e.quote, e.turn_ref, e.said_at, e.turn_sha256 from kernel_request_evidence e
                        join kernel_request k on k.id = e.request_id where k.public_id = ? order by e.ordinal""",
                (rs, i) -> new PainRevelations.Quote(rs.getString(1), rs.getString(2),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant().toString(),
                        rs.getString(4)), r.ref())));
    }

    /** A page of requests, newest first. */
    public List<Request> list(String state, String area, String needed, int limit, long offset, CallerIdentity caller) {
        var where = where(state, area, needed, caller);
        var args = new ArrayList<>(where.args());
        args.add(Math.max(1, Math.min(limit, MAX_LIMIT)));
        args.add(Math.max(0, offset));
        var out = jdbc.query(SELECT + where.sql() + " order by r.requested_at desc, r.public_id desc limit ? offset ?",
                this::request, args.toArray());
        audit.recordRead(caller, ACTION_READ, OBJECT, null, null, null,
                Map.of("state", state == null ? "any" : state, "offset", offset, "returned", out.size()));
        return out;
    }

    public long count(String state, String area, String needed, CallerIdentity caller) {
        var where = where(state, area, needed, caller);
        var n = jdbc.queryForObject("select count(*) from kernel_request r" + where.sql(), Long.class,
                where.args().toArray());
        return n == null ? 0 : n;
    }

    private record Where(String sql, List<Object> args) {
    }

    private static Where where(String state, String area, String needed, CallerIdentity caller) {
        var sql = new StringBuilder(" where r.classification = any(?)");
        var args = new ArrayList<Object>();
        args.add(Arrays.stream(Classification.values()).filter(caller::mayRead).map(Enum::name)
                .toArray(String[]::new));
        if (state != null && !state.isBlank()) {
            var s = state.strip().toUpperCase(Locale.ROOT);
            if (!STATES.contains(s)) {
                throw new IllegalArgumentException("state is one of " + STATES + ", not " + state + ".");
            }
            sql.append(" and r.state = ?");
            args.add(s);
        }
        if (area != null && !area.isBlank()) {
            sql.append(" and r.area_code = ?");
            args.add(area.strip());
        }
        if (needed != null && !needed.isBlank()) {
            var n = needed.strip().toUpperCase(Locale.ROOT);
            if (!List.of(KNOWLEDGE, PERSONA, TRANSACTION_PATTERN, OUTCOME).contains(n)) {
                throw new IllegalArgumentException("needed is KNOWLEDGE, PERSONA, TRANSACTION_PATTERN or OUTCOME.");
            }
            sql.append(" and r.needed = ?");
            args.add(n);
        }
        return new Where(sql.toString(), args);
    }

    private static final String SELECT = """
            select r.public_id, r.state, r.subject_ref, r.composition_ref, r.core_pain_ref, r.area_code, r.facet,
                   r.needed, r.question, r.held::text, r.classification, r.requested_at, r.agent_id,
                   r.session_public_id, r.delivered_at, r.lapses_at, r.answered_at, r.answered_ref,
                   r.answered_version, r.closed_at
            from kernel_request r""";

    private Request request(ResultSet rs, int n) throws SQLException {
        return new Request(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), read(rs.getString(10)),
                rs.getString(11), instant(rs, 12), rs.getString(13), rs.getString(14), instant(rs, 15),
                instant(rs, 16), instant(rs, 17), rs.getString(18), (Long) rs.getObject(19), instant(rs, 20), null);
    }

    private JsonNode read(String text) {
        return json.readTree(text == null ? "null" : text);
    }

    private static List<String> strings(JsonNode node) {
        var out = new ArrayList<String>();
        if (node != null && node.isArray()) {
            node.forEach(n -> out.add(n.asString()));
        }
        return out;
    }

    private static String instant(ResultSet rs, int column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }
}
