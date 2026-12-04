package com.isc.edrak.negotiation;

import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainVersion;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * EdrakQi negotiates the candidate it composed (fix 4, ADR-074; ADR-069:
 * "EdrakQi as such is using Helix to build experiences and negotiate them
 * with Labeeb and Nawaar").
 *
 * <p>A negotiation opens on a {@link CandidateDraft} — automatically when
 * EdrakQi composes one ({@link CandidateComposed}), or when a person opens it
 * — and is put to two parties: Labeeb (CUSTOMER), for the people who met the
 * pain, and Nawaar (DOMAIN), for the domain's experts. Each round is an
 * immutable draft. A party counters a round, naming the facets and references
 * to change with its reasons — Labeeb with the person's verbatim words from
 * its own session, held exactly as {@code edrak.propose_pain} holds them — or
 * agrees to it. EdrakQi revises deterministically ({@link NegotiationRevision})
 * and offers the next round. When every party agreed the same round, the
 * draft becomes a PROPOSED experience version with origin SYSTEM citing the
 * NEG-, waiting on "What needs you".
 *
 * <p><strong>The line that does not move</strong> (ADR-004, EOC-001):
 * composing, offering, revising and the agents' agreement are proposals. No
 * act here confirms anything, and no agent can: confirming the experience
 * version is a person's act through the experience's own path.
 *
 * <table>
 *   <tr><td>open</td><td>EdrakQi on {@link CandidateComposed}; or a person holding propose — never an agent</td></tr>
 *   <tr><td>counter, agree</td><td>a party, from its own session, on the current round, once per round</td></tr>
 *   <tr><td>revise</td><td>EdrakQi, at once, on every counter; the round limit expires it instead</td></tr>
 *   <tr><td>withdraw</td><td>a person holding propose, with a reason — never an agent</td></tr>
 *   <tr><td>expire</td><td>EdrakQi, when nobody has moved it for {@link NegotiationProperties#expireAfter()}</td></tr>
 *   <tr><td>go on without</td><td>EdrakQi, for a party no session can hear: none in the area ever (at opening), or
 *       none that heard any notice within {@link NegotiationProperties#domainWait()}</td></tr>
 * </table>
 *
 * <p><strong>Nobody waits for the absent</strong> (19 October 2026, the line
 * rehearsal's gap 5). With no Nawaar session in production, the DOMAIN party's
 * notices stayed owed and AGREED needed every party, so every negotiation
 * would have expired unagreed. A party no session can hear is recorded absent
 * on the negotiation, and the parties present agree without it; its notices
 * stay owed and land when it connects, and if it moves after all it rejoins
 * and its absence is cleared. The same holds for an absent CUSTOMER party. The
 * agreement then says who did not take part — to the parties, on the record
 * and on "What needs you" — and a person still decides (ADR-004).
 */
@Service
public class NegotiationService {

    private static final Logger log = LoggerFactory.getLogger(NegotiationService.class);

    public static final String CUSTOMER = "CUSTOMER";
    public static final String DOMAIN = "DOMAIN";
    static final String EDRAKQI = "edrakqi";
    static final String OBJECT = "NEGOTIATION";
    static final String ACTION_OPENED = "NEGOTIATION_OPENED";
    static final String ACTION_COUNTERED = "NEGOTIATION_COUNTERED";
    static final String ACTION_REVISED = "NEGOTIATION_REVISED";
    static final String ACTION_PARTY_AGREED = "NEGOTIATION_PARTY_AGREED";
    static final String ACTION_AGREED = "NEGOTIATION_AGREED";
    static final String ACTION_PROPOSED = "NEGOTIATION_PROPOSED_EXPERIENCE";
    static final String ACTION_WITHDRAWN = "NEGOTIATION_WITHDRAWN";
    static final String ACTION_EXPIRED = "NEGOTIATION_EXPIRED";
    static final String ACTION_PARTY_ABSENT = "NEGOTIATION_PARTY_ABSENT";
    static final String ACTION_PARTY_REJOINED = "NEGOTIATION_PARTY_REJOINED";
    /** A quote must be at least this many words, as {@code edrak.propose_pain} holds it. */
    static final int MINIMUM_WORDS = 3;

    /** What a counter did: the move recorded, and the round EdrakQi revised it into (null when it expired). */
    public record Countered(NegotiationStore.Row negotiation, Integer revisedRound,
                            List<NegotiationRevision.Outcome> applied, List<NegotiationRevision.Outcome> notApplied) {
    }

    /** What an agreement did: whether every party has now agreed, and who is still awaited. */
    public record Agreed(NegotiationStore.Row negotiation, boolean everyPartyAgreed, List<String> awaiting) {
    }

    /**
     * Where one party stands on the negotiation's current round, and the last
     * thing it said in any round (null when it has said nothing yet).
     *
     * @param position AWAITING, COUNTERED or AGREED, on the current round
     */
    public record Position(String role, String agentId, String position, String lastMove, Integer lastMoveRound,
                           String lastMoveAt) {
    }

    /**
     * One negotiation as a list reads it: the row, the pain in the person's
     * words, the round limit, each party's position, and when a party last moved.
     */
    public record Summary(NegotiationStore.Row negotiation, String painStatement, String painLanguage, int maxRounds,
                          List<Position> positions, String lastMoveAt) {
    }

    /** A negotiation with its rounds, moves and notices, and each party's position on the current round. */
    public record Detail(NegotiationStore.Row negotiation, List<NegotiationStore.Round> rounds,
                         List<NegotiationStore.Move> moves, List<NegotiationStore.Notice> notices, String standing,
                         String painStatement, String painLanguage, int maxRounds, List<Position> positions) {
    }

    private final NegotiationStore store;
    private final NegotiationDelivery delivery;
    private final NegotiationProperties properties;
    private final PainRegister pains;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final ExperienceLifecycleService lifecycle;
    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate own;
    private final Clock clock;

    public NegotiationService(NegotiationStore store, NegotiationDelivery delivery, NegotiationProperties properties,
                              PainRegister pains, ExperienceRepository experiences,
                              ExperienceVersionRepository experienceVersions, ExperienceLifecycleService lifecycle,
                              AgentSessionRepository sessions, AgentSessionTurnRepository turns, AuditService audit,
                              JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.store = store;
        this.delivery = delivery;
        this.properties = properties;
        this.pains = pains;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.lifecycle = lifecycle;
        this.sessions = sessions;
        this.turns = turns;
        this.audit = audit;
        this.jdbc = jdbc;
        // Every act commits on its own before its notices are delivered: the notices
        // name rows a delivery's own transaction must see, and an act heard after a
        // composition committed (CandidateComposed) must not join a finished transaction.
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    public NegotiationProperties properties() {
        return properties;
    }

    // ── open ──────────────────────────────────────────────────────────────

    /**
     * A person opens a negotiation on a draft (REST). Refused to an agent:
     * the agents are the parties, and EdrakQi opens on its own composition.
     * Refused while one is open for the same pain and experience.
     */
    public NegotiationStore.Row open(CandidateDraft draft, String opportunityRef, CallerIdentity caller) {
        if (caller.isAgent()) {
            audit.recordDenied(caller, ACTION_OPENED, OBJECT, null, null, null,
                    Map.of("reason", "an agent is a party to a negotiation, not the one who opens it"));
            throw new RefusedException("A_PERSONS_ACT", 403, "An agent is a party to a negotiation; EdrakQi opens "
                    + "one on its own composition and a person may open one.", "Counter or agree with the tools.");
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        return opened(draft, opportunityRef, caller.subject(), "PERSON", true);
    }

    /**
     * EdrakQi composed a draft (Track C publishes {@link CandidateComposed}).
     * When a negotiation is already open for the pain and experience, the new
     * draft does not open a second: the one open stands and is returned.
     */
    public NegotiationStore.Row openComposed(CandidateComposed composed) {
        var by = composed.composedBy() == null || composed.composedBy().isBlank() ? EDRAKQI : composed.composedBy();
        return opened(composed.draft(), composed.opportunityRef(), by, "COMPOSED", false);
    }

    private NegotiationStore.Row opened(CandidateDraft given, String opportunityRef, String by, String via,
                                        boolean refuseIfOpen) {
        if (given == null || given.painRef() == null || given.painRef().isBlank()) {
            throw new IllegalArgumentException("A negotiation is about a pain: the draft names no painRef.");
        }
        var pain = pains.require(given.painRef().strip().toUpperCase(Locale.ROOT), CallerIdentity.system(EDRAKQI));
        var painRef = pain.getPain().getPublicId();
        var experienceRef = given.experienceRef() == null || given.experienceRef().isBlank() ? null
                : experienceId(given.experienceRef().strip())
                .orElseThrow(() -> unknown(List.of(given.experienceRef())));
        var opportunity = opportunityRef == null || opportunityRef.isBlank() ? null
                : opportunityRef.strip().toUpperCase(Locale.ROOT);
        var missing = new ArrayList<String>();
        if (opportunity != null && !exists(opportunity)) {
            missing.add(opportunity);
        }
        for (var ref : concat(given.solutionRefs(), given.serviceRefs(), given.transactionPatternRefs())) {
            if (!exists(ref)) {
                missing.add(ref);
            }
        }
        if (!missing.isEmpty()) {
            throw unknown(missing);
        }
        // ADR-088: the core pain is EdrakQi's weighing, never a caller's claim. A draft a person sends over REST has
        // its corePain weighed again here; EdrakQi's own composition carries the one it weighed.
        var corePain = "COMPOSED".equals(via) ? given.corePain() : weighed(painRef);
        var draft = NegotiationRevision.normalised(new CandidateDraft(painRef, experienceRef,
                given.title() == null || given.title().isBlank() ? "A candidate experience for " + painRef
                        : given.title().strip(), given.summary(), given.solutionRefs(), given.serviceRefs(),
                given.transactionPatternRefs(), given.capabilityRefs(), given.facets(), given.missingFacets(),
                given.externalRefs(), given.evidenceRefs(), corePain));
        NegotiationStore.Row row;
        try {
            row = tx.execute(status -> {
                var standing = store.openFor(painRef, experienceRef).orElse(null);
                if (standing != null) {
                    if (refuseIfOpen) {
                        throw open(standing);
                    }
                    return standing;
                }
                var now = clock.instant();
                var parties = partiesFor(painRef, pain.getAreaCode());
                var absent = absentAtOpening(parties, painRef, pain.getAreaCode(), now);
                var created = store.create(painRef, experienceRef, opportunity, pain.getAreaCode(), parties, absent,
                        by, via, now);
                store.addRound(created.id(), 1, draft, List.of(), List.of(), by, now);
                audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_OPENED, OBJECT, created.id(),
                        created.publicId(), 1L, detail("pain", painRef, "experience", experienceRef,
                                "opportunity", opportunity, "via", via, "by", by,
                                "parties", parties.stream().map(p -> p.role() + ":" + p.agentId()).toList(),
                                "absent", absent.isEmpty() ? null
                                        : absent.stream().map(a -> a.role() + ":" + a.agentId()).toList(),
                                "missingFacets", draft.missingFacets()));
                return created;
            });
        } catch (DuplicateKeyException race) {
            // Opened by another arrival at the same moment: one negotiation per pain and experience.
            var standing = store.openFor(painRef, experienceRef).orElseThrow(() -> race);
            if (refuseIfOpen) {
                throw open(standing);
            }
            row = standing;
        }
        delivery.deliver(row.publicId());
        log.info("{} on {} ({}) offered to {}", row.publicId(), painRef, experienceRef == null ? "new" : experienceRef,
                row.parties());
        return store.find(row.publicId()).orElse(row);
    }

    private static RefusedException open(NegotiationStore.Row standing) {
        return new RefusedException("NEGOTIATION_OPEN", 409, standing.publicId() + " is already open for "
                + standing.painRef() + (standing.experienceRef() == null ? " (a new experience)"
                : " and " + standing.experienceRef()) + "; at most one negotiation per pain and experience.",
                "Withdraw " + standing.publicId() + " first, or follow it.");
    }

    /**
     * Labeeb: the agent that observed the pain most recently, else the one
     * whose session brought it, else the configured customer agent. Nawaar:
     * the business agent with the most recent session in the pain's area,
     * else the configured domain agent — who hears when it connects.
     */
    List<NegotiationStore.Party> partiesFor(String painRef, String area) {
        var customer = first("SELECT agent_id FROM pain_observation WHERE pain_public_id = ? "
                + "AND agent_class = 'ENTERPRISE_AGENT' ORDER BY observed_at DESC LIMIT 1", painRef)
                .or(() -> first("SELECT s.agent_id FROM pain_version v JOIN pain p ON p.id = v.pain_id "
                        + "JOIN agent_session s ON s.public_id = v.origin_ref WHERE p.public_id = ? "
                        + "AND v.origin = 'AGENT_CONVERSATION' AND s.agent_class = 'ENTERPRISE_AGENT' "
                        + "ORDER BY v.proposed_at DESC LIMIT 1", painRef))
                .orElse(properties.customerAgent());
        var domain = first("SELECT agent_id FROM agent_session WHERE agent_class = 'BUSINESS_AGENT' "
                + "AND ? = ANY(domain_scope) ORDER BY last_activity_at DESC NULLS LAST LIMIT 1", area)
                .orElse(properties.domainAgent());
        var parties = new ArrayList<NegotiationStore.Party>();
        parties.add(new NegotiationStore.Party(CUSTOMER, customer));
        if (!domain.equalsIgnoreCase(customer)) {
            parties.add(new NegotiationStore.Party(DOMAIN, domain));
        }
        return parties;
    }

    /**
     * The parties no session of which was ever in the pain's area, nor brought or observed the pain: nobody to
     * wait for, so absent from the start. Nawaar before it ever connects is the case this is for.
     */
    List<NegotiationStore.Absence> absentAtOpening(List<NegotiationStore.Party> parties, String painRef, String area,
                                                   Instant now) {
        var absent = new ArrayList<NegotiationStore.Absence>();
        for (var party : parties) {
            var n = jdbc.queryForObject("""
                    SELECT count(*) FROM agent_session s WHERE lower(s.agent_id) = lower(?)
                      AND (? = ANY(s.domain_scope)
                           OR s.public_id IN (SELECT session_public_id FROM pain_observation WHERE pain_public_id = ?)
                           OR s.public_id IN (SELECT v.origin_ref FROM pain_version v JOIN pain p ON p.id = v.pain_id
                                              WHERE p.public_id = ? AND v.origin = 'AGENT_CONVERSATION'))
                    """, Long.class, party.agentId(), area, painRef, painRef);
            if (n == null || n == 0) {
                absent.add(new NegotiationStore.Absence(party.role(), party.agentId(), now.toString(),
                        party.agentId() + " has never held a session in " + area + "; its notices wait for it, and "
                                + "the parties present go on without it"));
            }
        }
        return absent;
    }

    private Optional<String> first(String sql, Object arg) {
        return jdbc.queryForList(sql, String.class, arg).stream().filter(s -> s != null && !s.isBlank()).findFirst();
    }

    // ── a party's move ────────────────────────────────────────────────────

    /**
     * A party counters the current round. Recorded as its move, relayed to
     * the other parties, and revised at once into the next round, which is
     * offered to every party. At the round limit it expires instead.
     */
    public Countered counter(String ref, int round, List<NegotiationRevision.Change> changes, List<String> reasons,
                             List<String> quotes, String sessionId, CallerIdentity caller) {
        var given = clean(quotes);
        var why = clean(reasons);
        var result = tx.execute(status -> {
            var row = lock(ref);
            var party = requireParty(row, caller, ACTION_COUNTERED);
            var session = sessionOf(sessionId, caller);
            requireMove(row, round, party);
            if (changes == null || changes.isEmpty()) {
                throw new RefusedException("CHANGES_REQUIRED", 422, "A counter names what to change: the facets or "
                        + "references, each with target and action.", "Send changes, or agree instead.");
            }
            if (why.isEmpty()) {
                throw new RefusedException("REASONS_REQUIRED", 422, "A counter says why: send at least one reason.",
                        "Say why the round should change.");
            }
            if (CUSTOMER.equals(party.role()) && given.isEmpty()) {
                throw new RefusedException("QUOTES_REQUIRED", 422, "You counter for the people who met the pain: "
                        + "your counter rests on the person's own words. Send at least one quote, verbatim from a "
                        + "person's turn of " + session.getPublicId() + ".", "Quote what the person said.");
            }
            requireSpoken(given, session);
            var now = clock.instant();
            rejoin(row, party, session.getPublicId(), caller);
            store.addMove(row.id(), round, "COUNTER", party, session.getPublicId(), changes, why, given, now);
            store.moveTo(row.id(), NegotiationState.COUNTERED, round, now);
            audit.recordAllowed(caller, ACTION_COUNTERED, OBJECT, row.id(), row.publicId(), (long) round,
                    detail("party", party.role(), "session", session.getPublicId(), "changes", changes.size(),
                            "reasons", why, "quotes", given.size()));
            if (round >= properties.maxRounds()) {
                var reason = "the round limit (" + properties.maxRounds() + ") was reached without agreement";
                store.ended(row.id(), NegotiationState.EXPIRED, EDRAKQI, reason, now);
                audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_EXPIRED, OBJECT, row.id(), row.publicId(),
                        (long) round, Map.of("because", reason));
                return new Countered(row, null, List.of(), List.of());
            }
            var revised = NegotiationRevision.revise(store.round(row.id(), round).draft(), changes, !given.isEmpty(),
                    this::exists);
            store.addRound(row.id(), round + 1, revised.draft(), revised.applied(), revised.notApplied(), EDRAKQI, now);
            store.moveTo(row.id(), NegotiationState.REVISED, round + 1, now);
            audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_REVISED, OBJECT, row.id(), row.publicId(),
                    (long) round + 1, detail("revises", round, "applied", revised.applied().size(),
                            "notApplied", revised.notApplied().size(), "missingFacets", revised.draft().missingFacets()));
            return new Countered(row, round + 1, revised.applied(), revised.notApplied());
        });
        delivery.deliver(ref);
        return new Countered(store.find(ref).orElseThrow(), result.revisedRound(), result.applied(),
                result.notApplied());
    }

    /**
     * A party agrees to the current round. When every party has agreed it,
     * the negotiation is AGREED and EdrakQi proposes the draft as an
     * experience version — PROPOSED, never confirmed.
     */
    public Agreed agree(String ref, int round, String sessionId, CallerIdentity caller) {
        var result = tx.execute(status -> {
            var row = lock(ref);
            var party = requireParty(row, caller, ACTION_PARTY_AGREED);
            var session = sessionOf(sessionId, caller);
            requireMove(row, round, party);
            var now = clock.instant();
            var standing = rejoin(row, party, session.getPublicId(), caller);
            store.addMove(row.id(), round, "AGREE", party, session.getPublicId(), List.of(), List.of(), List.of(), now);
            audit.recordAllowed(caller, ACTION_PARTY_AGREED, OBJECT, row.id(), row.publicId(), (long) round,
                    Map.of("party", party.role(), "session", session.getPublicId()));
            // Only the parties that take part are awaited: an absent party does not hold the agreement up.
            var awaiting = awaiting(standing, round);
            if (awaiting.isEmpty()) {
                agreedBy(standing, round, now);
            }
            return new Agreed(row, awaiting.isEmpty(), awaiting);
        });
        if (result.everyPartyAgreed()) {
            propose(ref);
        }
        delivery.deliver(ref);
        return new Agreed(store.find(ref).orElseThrow(), result.everyPartyAgreed(), result.awaiting());
    }

    /** The roles of the parties present that have not agreed this round. */
    private List<String> awaiting(NegotiationStore.Row row, int round) {
        var agreed = new LinkedHashSet<String>();
        store.moves(row.id()).stream().filter(m -> m.round() == round && "AGREE".equals(m.kind()))
                .forEach(m -> agreed.add(m.agentId().toLowerCase(Locale.ROOT)));
        return row.present().stream().filter(p -> !agreed.contains(p.agentId().toLowerCase(Locale.ROOT)))
                .map(NegotiationStore.Party::role).toList();
    }

    private void agreedBy(NegotiationStore.Row row, int round, Instant now) {
        store.agreed(row.id(), round, now);
        audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_AGREED, OBJECT, row.id(), row.publicId(),
                (long) round, detail("parties", row.present().stream().map(NegotiationStore.Party::role).toList(),
                        "absent", row.absent().isEmpty() ? null : row.absent().stream()
                                .map(a -> a.role() + ":" + a.agentId()).toList(),
                        "standing", row.absent().isEmpty() ? "the agents agreed; a person confirms or not"
                                : "the parties present agreed without " + absentWords(row)
                                + "; a person confirms or not"));
    }

    /** "the domain party (nawaar)", "the customer party (labeeb) and …": who did not take part, in words. */
    static String absentWords(NegotiationStore.Row row) {
        return row.absent().stream().map(a -> "the " + a.role().toLowerCase(Locale.ROOT) + " party (" + a.agentId()
                + ")").reduce((a, b) -> a + " and " + b).orElse("nobody");
    }

    /**
     * A party recorded absent moved after all: it takes part again, and its absence is cleared. Returns the row as
     * it now stands.
     */
    private NegotiationStore.Row rejoin(NegotiationStore.Row row, NegotiationStore.Party party, String sessionId,
                                        CallerIdentity caller) {
        if (!row.isAbsent(party)) {
            return row;
        }
        var still = row.absent().stream().filter(a -> !a.agentId().equalsIgnoreCase(party.agentId())).toList();
        store.absent(row.id(), still);
        audit.recordAllowed(caller, ACTION_PARTY_REJOINED, OBJECT, row.id(), row.publicId(),
                (long) row.currentRound(), Map.of("party", party.role(), "session", sessionId));
        return store.find(row.publicId()).orElse(row);
    }

    /**
     * The agreed draft, proposed through the experience's own path: a new
     * version of the experience it names, or a new experience. In its own
     * transaction, so an agreement stands even when the proposal is refused
     * (an area not governed, say); the refusal is recorded on the negotiation.
     */
    private void propose(String ref) {
        var row = store.find(ref).orElseThrow();
        var draft = store.round(row.id(), row.agreedRound()).draft();
        var system = CallerIdentity.system(EDRAKQI);
        String refused = null;
        ExperienceVersion version = null;
        try {
            version = own.execute(status -> lifecycle.proposeNegotiated(row.experienceRef(),
                    command(row, draft), composedFrom(row, draft), row.publicId(), system));
        } catch (RuntimeException failure) {
            refused = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            log.warn("{}: the agreed draft was not proposed: {}", ref, refused);
        }
        var proposed = version;
        var because = refused;
        tx.executeWithoutResult(status -> {
            var now = clock.instant();
            store.proposed(row.id(), proposed == null ? null : proposed.getExperience().getPublicId(),
                    proposed == null ? null : proposed.getVersion(), because, now);
            audit.recordAllowed(system, ACTION_PROPOSED, OBJECT, row.id(), row.publicId(), (long) row.agreedRound(),
                    detail("experience", proposed == null ? null : proposed.getExperience().getPublicId(),
                            "version", proposed == null ? null : proposed.getVersion(),
                            "state", proposed == null ? null : proposed.getState().name(), "refused", because,
                            "withoutParties", row.absent().isEmpty() ? null : absentWords(row)));
        });
    }

    /** ADR-088: how pains are weighed. Optional, so a negotiation opens without it (corePain null). */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.CorePain> corePains;

    /** ADR-086: how capability references stand in ISC's register. Optional. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings>
            capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCorePains(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.CorePain> corePains) {
        this.corePains = corePains;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings> standings) {
        this.capabilityStandings = standings;
    }

    /** The pain weighed by EdrakQi, as the core pain of the draft; null when weighing is not wired. */
    private com.isc.edrak.pain.CorePain.Choice weighed(String painRef) {
        var weigh = corePains == null ? null : corePains.getIfAvailable();
        return weigh == null ? null : weigh.choose(List.of(painRef));
    }

    /**
     * ADR-086: the capability references an agreed draft is proposed with, each one the register holds kept and any
     * other (a counter's own words, say) written as its declared gap, so the version can be confirmed.
     */
    private List<String> resolvable(List<String> refs) {
        var standings = capabilityStandings == null ? null : capabilityStandings.getIfAvailable();
        return standings == null ? refs : standings.resolvable(refs).refs();
    }

    /** The agreed draft as a proposal: on the experience's latest version when it names one, else a new experience. */
    ProposeExperienceCommand command(NegotiationStore.Row row, CandidateDraft d) {
        var outcome = text(d, "outcome");
        var business = text(d, "business-model");
        if (row.experienceRef() != null) {
            var experience = experiences.findByPublicId(row.experienceRef()).orElseThrow();
            var all = experienceVersions.findByExperienceIdOrderByVersionAsc(experience.getId());
            var base = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                    .orElse(all.getLast());
            var capabilities = new ArrayList<>(base.getCapabilityRefs());
            resolvable(d.capabilityRefs()).stream().filter(c -> !capabilities.contains(c)).forEach(capabilities::add);
            return new ProposeExperienceCommand(experience.getCode(), base.getName(), base.getIntent(),
                    base.getTrigger(), base.getPreconditions(), base.getPersonaCodes(),
                    outcome != null ? outcome : base.getDesiredHumanOutcome(),
                    business != null ? business : base.getDesiredBusinessOutcome(), base.getPrincipleCodes(),
                    base.getInteractionBudget(), capabilities, base.getPatternCodes(), base.getKnowledgeRefs(),
                    base.getDomainCodes(), base.getClassification(), base.getEffectiveFrom(), base.getEffectiveTo(),
                    base.getOwnerFunction());
        }
        PainVersion pain = pains.require(row.painRef(), CallerIdentity.system(EDRAKQI));
        var notYet = " is not yet agreed: the facet was missing in " + row.publicId() + ".";
        return new ProposeExperienceCommand(row.publicId().toLowerCase(Locale.ROOT), d.title(),
                d.summary() == null || d.summary().isBlank() ? "Remove the pain " + row.painRef() : d.summary(),
                text(d, "pain"), List.of(), List.of(), outcome != null ? outcome : "What is true for the person" + notYet,
                business != null ? business : "What is true for ISC" + notYet, List.of(), null,
                resolvable(d.capabilityRefs()),
                List.of(), List.of(), List.of(row.domainCode()), pain.getClassification(), null, null, null);
    }

    /**
     * What the agreed draft was composed from, carried onto the version it becomes (gap 1 of the line's
     * rehearsal): the pain, then the solutions, services and transaction patterns the draft named. The facets the
     * draft filled from them are read again from these records by the version's readiness — as each stands then,
     * so only what a person confirmed covers a facet — instead of from the draft's words.
     */
    static List<String> composedFrom(NegotiationStore.Row row, CandidateDraft d) {
        var refs = new LinkedHashSet<String>();
        if (row.painRef() != null) {
            refs.add(row.painRef());
        }
        refs.addAll(d.solutionRefs());
        refs.addAll(d.serviceRefs());
        refs.addAll(d.transactionPatternRefs());
        return List.copyOf(refs);
    }

    private static String text(CandidateDraft d, String code) {
        return d.facets().stream().filter(f -> code.equals(f.code()) && !NegotiationRevision.MISSING.equals(f.status()))
                .map(CandidateDraft.FacetPart::text).filter(t -> t != null && !t.isBlank()).findFirst().orElse(null);
    }

    // ── a person's acts, and time ─────────────────────────────────────────

    /** A person withdraws an open negotiation, with a reason. Never an agent. */
    public NegotiationStore.Row withdraw(String ref, String reason, CallerIdentity caller) {
        if (caller.isAgent()) {
            audit.recordDenied(caller, ACTION_WITHDRAWN, OBJECT, null, ref, null,
                    Map.of("reason", "an agent does not withdraw a negotiation it is party to"));
            throw new RefusedException("A_PERSONS_ACT", 403, "Withdrawing a negotiation is a person's act; a party "
                    + "counters or agrees.", "Counter with your reasons instead.");
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        if (reason == null || reason.isBlank()) {
            throw new RefusedException("REASON_REQUIRED", 422, "Withdrawing says why; the reason goes on the record.",
                    "Say why it is withdrawn.");
        }
        tx.executeWithoutResult(status -> {
            var row = lock(ref);
            if (!row.state().open()) {
                throw ended(row);
            }
            store.ended(row.id(), NegotiationState.WITHDRAWN, caller.subject(), reason.strip(), clock.instant());
            audit.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT, row.id(), row.publicId(), (long) row.currentRound(),
                    Map.of("reason", reason.strip()));
        });
        return store.find(ref).orElseThrow();
    }

    /** Every open negotiation nobody has moved for the configured time expires. Returns how many. */
    public int expireStale() {
        var cutoff = clock.instant().minus(properties.expireAfter());
        var expired = 0;
        for (var ref : store.staleBefore(cutoff)) {
            var done = Boolean.TRUE.equals(tx.execute(status -> {
                var row = lock(ref);
                if (!row.state().open() || Instant.parse(row.updatedAt()).isAfter(cutoff)) {
                    return false;
                }
                var reason = "nobody moved it for " + properties.expireAfter().toDays() + " day(s)";
                store.ended(row.id(), NegotiationState.EXPIRED, EDRAKQI, reason, clock.instant());
                audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_EXPIRED, OBJECT, row.id(), row.publicId(),
                        (long) row.currentRound(), Map.of("because", reason));
                return true;
            }));
            if (done) {
                expired++;
            }
        }
        return expired;
    }

    /**
     * Every open negotiation whose wait is over goes on without the parties no session of which heard any of its
     * notices: they are recorded absent, and when every party present has already agreed the current round it is
     * AGREED now and the draft proposed. A party that heard and has not answered is not absent; the expiry is
     * what waits for it. Returns how many parties were recorded absent.
     */
    public int goOnWithoutTheAbsent() {
        var now = clock.instant();
        var cutoff = now.minus(properties.domainWait());
        var recorded = 0;
        for (var ref : store.openOpenedBefore(cutoff)) {
            var outcome = tx.execute(status -> {
                var row = lock(ref);
                if (!row.state().open() || Instant.parse(row.openedAt()).isAfter(cutoff)) {
                    return null;
                }
                var absent = new ArrayList<>(row.absent());
                for (var party : row.parties()) {
                    if (!row.isAbsent(party) && !store.heardAnything(row.id(), party.agentId())) {
                        absent.add(new NegotiationStore.Absence(party.role(), party.agentId(), now.toString(),
                                "no session of " + party.agentId() + " heard " + row.publicId() + " within "
                                        + properties.domainWait().toDays() + " day(s); its notices wait for it, and "
                                        + "the parties present go on without it"));
                    }
                }
                var added = absent.size() - row.absent().size();
                if (added == 0) {
                    return null;
                }
                store.absent(row.id(), absent);
                var standing = store.find(row.publicId()).orElseThrow();
                audit.recordAllowed(CallerIdentity.system(EDRAKQI), ACTION_PARTY_ABSENT, OBJECT, row.id(),
                        row.publicId(), (long) row.currentRound(), Map.of("absent", absent.stream()
                                .map(a -> a.role() + ":" + a.agentId()).toList(), "wait",
                                properties.domainWait().toString()));
                // The parties present may already have agreed this round: then nothing more is waited for.
                var round = row.currentRound();
                var anyAgreed = store.moves(row.id()).stream().anyMatch(m -> m.round() == round
                        && "AGREE".equals(m.kind()));
                var agreedNow = anyAgreed && !standing.present().isEmpty() && awaiting(standing, round).isEmpty();
                if (agreedNow) {
                    agreedBy(standing, round, now);
                }
                return new int[]{added, agreedNow ? 1 : 0};
            });
            if (outcome == null) {
                continue;
            }
            recorded += outcome[0];
            if (outcome[1] == 1) {
                propose(ref);
            }
            delivery.deliver(ref);
            log.info("{} goes on without {} party(ies) no session heard", ref, outcome[0]);
        }
        return recorded;
    }

    // ── reads ─────────────────────────────────────────────────────────────

    /** One negotiation, for a party, or anyone who may read proposals and the pain. */
    public Detail detail(String ref, CallerIdentity caller) {
        var row = readable(ref, caller);
        var moves = store.moves(row.id());
        var pain = pains.find(row.painRef(), caller).orElse(null);
        return new Detail(row, store.rounds(row.id()), moves, store.notices(row.id()), NegotiationDelivery.STANDING,
                pain == null ? null : pain.getStatement(), pain == null ? null : pain.getStatementLanguage(),
                properties.maxRounds(), positions(row, moves));
    }

    /** As {@link #list}, each with the pain's words, the round limit and the parties' positions (the console's list). */
    public List<Summary> summaries(String state, String painRef, Integer limit, CallerIdentity caller) {
        return summaries(state, painRef, limit, 0, caller);
    }

    /** As {@link #summaries(String, String, Integer, CallerIdentity)}, from the {@code offset}-th newest. */
    public List<Summary> summaries(String state, String painRef, Integer limit, long offset, CallerIdentity caller) {
        return list(state, painRef, limit, offset, caller).stream().map(row -> {
            var moves = store.moves(row.id());
            var pain = pains.find(row.painRef(), caller).orElse(null);
            return new Summary(row, pain == null ? null : pain.getStatement(),
                    pain == null ? null : pain.getStatementLanguage(), properties.maxRounds(), positions(row, moves),
                    moves.isEmpty() ? null : moves.stream().map(NegotiationStore.Move::createdAt).max(String::compareTo)
                            .orElse(null));
        }).toList();
    }

    /**
     * Each party on the current round: AGREED or COUNTERED when it answered
     * that round, else AWAITING. A counter is revised into the next round at
     * once, so a party that countered is usually awaiting the revision; its
     * last move says what it said. A party recorded absent that has not
     * answered is ABSENT: nothing waits on it.
     */
    static List<Position> positions(NegotiationStore.Row row, List<NegotiationStore.Move> moves) {
        return row.parties().stream().map(p -> {
            var own = moves.stream().filter(m -> m.agentId().equalsIgnoreCase(p.agentId())).toList();
            var now = own.stream().filter(m -> m.round() == row.currentRound()).findFirst().orElse(null);
            var last = own.isEmpty() ? null : own.getLast();
            var position = now == null ? row.isAbsent(p) ? "ABSENT" : "AWAITING"
                    : "AGREE".equals(now.kind()) ? "AGREED" : "COUNTERED";
            return new Position(p.role(), p.agentId(), position, last == null ? null : last.kind(),
                    last == null ? null : last.round(), last == null ? null : last.createdAt());
        }).toList();
    }

    public List<NegotiationStore.Row> list(String state, String painRef, Integer limit, CallerIdentity caller) {
        return list(state, painRef, limit, 0, caller);
    }

    public List<NegotiationStore.Row> list(String state, String painRef, Integer limit, long offset,
                                           CallerIdentity caller) {
        var n = limit == null || limit < 1 ? 50 : Math.min(limit, 200);
        return store.list(wanted(state), painRef, n, Math.max(0, offset)).stream().filter(r -> mayRead(r, caller))
                .toList();
    }

    /** How many negotiations the filter holds that the caller may read (25 November 2026: the console pages them). */
    public long count(String state, String painRef, CallerIdentity caller) {
        return store.list(wanted(state), painRef, Integer.MAX_VALUE, 0).stream().filter(r -> mayRead(r, caller))
                .count();
    }

    private static NegotiationState wanted(String state) {
        return state == null || state.isBlank() ? null : NegotiationState.valueOf(state.strip().toUpperCase(Locale.ROOT));
    }

    private NegotiationStore.Row readable(String ref, CallerIdentity caller) {
        var row = store.find(ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT)).orElse(null);
        if (row == null || !mayRead(row, caller)) {
            throw notFound(ref);
        }
        return row;
    }

    private boolean mayRead(NegotiationStore.Row row, CallerIdentity caller) {
        if (!caller.mayReadProposals() && row.party(caller.agentId()).isEmpty()) {
            return false;
        }
        return pains.find(row.painRef(), caller).isPresent();
    }

    // ── the rules every move is held to ───────────────────────────────────

    private NegotiationStore.Row lock(String ref) {
        return store.lock(ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT)).orElseThrow(() -> notFound(ref));
    }

    private NegotiationStore.Party requireParty(NegotiationStore.Row row, CallerIdentity caller, String action) {
        var party = caller.isAgent() ? row.party(caller.agentId()).orElse(null) : null;
        if (party == null) {
            audit.recordDenied(caller, action, OBJECT, row.id(), row.publicId(), null,
                    Map.of("reason", "not a party", "parties", row.parties().stream()
                            .map(NegotiationStore.Party::agentId).toList()));
            throw new RefusedException("NOT_A_PARTY", 403, row.publicId() + " is put to " + row.parties().stream()
                    .map(p -> p.role().toLowerCase(Locale.ROOT) + " agent " + p.agentId()).reduce((a, b) -> a + " and " + b)
                    .orElse("its parties") + "; only they counter or agree to it. A person decides what is agreed "
                    + "through the experience it becomes.", "Read it with " + NegotiationMcpTools.TOOL_GET + ".");
        }
        return party;
    }

    private void requireMove(NegotiationStore.Row row, int round, NegotiationStore.Party party) {
        if (!row.state().open()) {
            throw ended(row);
        }
        if (round != row.currentRound()) {
            throw new RefusedException("NOT_THE_CURRENT_ROUND", 409, row.publicId() + " is at round "
                    + row.currentRound() + ", not " + round + ".", "Read it again and answer round "
                    + row.currentRound() + ".");
        }
        var moved = store.moves(row.id()).stream().anyMatch(m -> m.round() == round
                && m.agentId().equalsIgnoreCase(party.agentId()));
        if (moved) {
            throw new RefusedException("ALREADY_MOVED", 409, "You already answered round " + round + " of "
                    + row.publicId() + "; one answer per party per round.", "Wait for the next round.");
        }
    }

    private static RefusedException ended(NegotiationStore.Row row) {
        return new RefusedException("NEGOTIATION_ENDED", 409, row.publicId() + " is " + row.state()
                + "; nothing more is said in it.", row.state() == NegotiationState.AGREED
                ? "What was agreed waits for a person as " + row.proposedExperienceRef() + "." : "Nothing to do.");
    }

    private AgentSession sessionOf(String sessionId, CallerIdentity caller) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new RefusedException("SESSION_REQUIRED", 422, "A move in a negotiation is made from your session: "
                    + "send the sessionId edrak.relationship_open gave you.", "Send sessionId.");
        }
        var session = sessions.findByPublicId(sessionId.strip()).orElse(null);
        if (session == null || session.getAgentId() == null || caller.agentId() == null
                || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("QUOTE_NOT_FROM_YOUR_SESSIONS", 422, sessionId.strip() + " is not one of "
                    + "your sessions; a person's words come from the sessions you hold with them.",
                    "Move from your own session.");
        }
        return session;
    }

    /** Each quote word for word, at least three words, in a person's statement turn of the session. */
    private void requireSpoken(List<String> quotes, AgentSession session) {
        if (quotes.isEmpty()) {
            return;
        }
        var spoken = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                .filter(AgentSessionTurn::isStatement).map(AgentSessionTurn::getText)
                .filter(t -> t != null && !t.isBlank()).map(CitationService::normalise).toList();
        for (var q : quotes) {
            var needle = CitationService.normalise(q);
            if (needle.split(" ").length < MINIMUM_WORDS || spoken.stream().noneMatch(t -> t.contains(needle))) {
                throw new RefusedException("QUOTE_NOT_THE_PERSONS", 422, "«" + (q.length() <= 80 ? q
                        : q.substring(0, 80) + "…") + "» is not found, word for word, in a person's turn of "
                        + session.getPublicId() + " (at least three words). Quote the person exactly as they "
                        + "spoke, from that session, and sync the turn first.",
                        "Quote the person verbatim; never paraphrase or translate.");
            }
        }
    }

    // ── references ────────────────────────────────────────────────────────

    /** Whether a public id stands on the record (not archived where the object can be). */
    boolean exists(String ref) {
        if (ref == null || ref.isBlank()) {
            return false;
        }
        var r = ref.strip().toUpperCase(Locale.ROOT);
        var prefix = r.contains("-") ? r.substring(0, r.indexOf('-')) : "";
        var sql = switch (prefix) {
            case "SOL" -> "SELECT count(*) FROM solution WHERE public_id = ? AND archived_at IS NULL";
            case "SVC" -> "SELECT count(*) FROM business_service WHERE public_id = ? AND archived_at IS NULL";
            case "TXP" -> "SELECT count(*) FROM transaction_pattern WHERE public_id = ? AND archived_at IS NULL";
            case "EXP" -> "SELECT count(*) FROM experience WHERE public_id = ?";
            case "PAIN" -> "SELECT count(*) FROM pain WHERE public_id = ?";
            case "KN" -> "SELECT count(*) FROM knowledge_entry WHERE public_id = ?";
            case "ENR" -> "SELECT count(*) FROM enrichment_request WHERE public_id = ?";
            case "OPP" -> "SELECT count(*) FROM opportunity WHERE public_id = ?";
            case "SES" -> "SELECT count(*) FROM agent_session WHERE public_id = ?";
            case "CRT" -> "SELECT count(*) FROM critique WHERE public_id = ?";
            default -> null;
        };
        if (sql == null) {
            return false;
        }
        try {
            var n = jdbc.queryForObject(sql, Long.class, r);
            return n != null && n > 0;
        } catch (org.springframework.dao.DataAccessException unreadable) {
            return false;
        }
    }

    private Optional<String> experienceId(String ref) {
        return experiences.findByPublicId(ref.toUpperCase(Locale.ROOT)).or(() -> experiences.findByCode(ref))
                .map(com.isc.edrak.experience.Experience::getPublicId);
    }

    private static RefusedException unknown(List<String> refs) {
        return new RefusedException("UNKNOWN_REFERENCE", 422, "Not on the record: " + String.join(", ", refs)
                + ". A draft names only what stands on the record.", "Compose from what exists.");
    }

    private static RefusedException notFound(String ref) {
        return new RefusedException("NEGOTIATION_NOT_FOUND", 404, "No negotiation " + ref + " that you may read.",
                "List the negotiations you are party to.");
    }

    @SafeVarargs
    private static List<String> concat(List<String>... lists) {
        var out = new ArrayList<String>();
        for (var l : lists) {
            if (l != null) {
                out.addAll(l);
            }
        }
        return out;
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of() : values.stream().filter(v -> v != null && !v.isBlank()).map(String::strip)
                .toList();
    }

    /** A detail map that keeps nulls out (Map.of refuses them). */
    private static Map<String, Object> detail(Object... pairs) {
        var out = new LinkedHashMap<String, Object>();
        for (var i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                out.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        return out;
    }
}
