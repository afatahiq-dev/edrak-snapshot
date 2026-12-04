package com.isc.edrak.governance;

import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * A person never decides what they proposed themselves (1 November 2026, owner: "add the server-side check").
 *
 * <p>The rule was said everywhere and enforced nowhere a person decides. Every governance event an agent receives
 * says "you may not decide your own proposal"; ADR-004 makes the proposer and the confirmer different parties;
 * ADR-068 §3.1 refuses a capability confirming its own proposal; the vision statements' specification lists
 * "refusing when the proposer is the confirmer (two people)" as a follow-up not built. The console's review page
 * (PR #173) hid the action on the person's own proposals, and nothing behind it refused: the same call made
 * outside the console went through.
 *
 * <p>What counts as one's own (ADR-004 amendment 3, closing the exemption amendment 1 made for agents): ADR-095 §1
 * says "the proposer never decides their own proposal, in any form", and the Architecture audit of 2 November 2026
 * found the form that slipped through — a person confirming what their own agent had filed. A version is the
 * deciding person's own when
 * <ul>
 *   <li>its proposer is the deciding person's identity-provider subject — a person is their account (ADR-049
 *       amendment 2, decision 1), so a channel handle linked to them is the same person and never a second one —
 *       whoever made the act that created it. That includes the console's own chat: on production its key carries
 *       the person's own subject (PAIN-00001078's proposed_by is the owner's), and the audit row of its proposal says
 *       {@code AGENT/console-chat}. Amendment 1 read that row as "an agent's, not theirs"; it is the person's own
 *       agent, writing what the person typed, and the person deciding it is deciding their own proposal; or</li>
 *   <li>an agent proposed it in a conversation held for that person: a session ({@code agent_session}) the version
 *       was filed in — named by the proposal tool's idempotency row ({@code tool_invocation.session_public_id}, for
 *       knowledge, experiences, personas and decisions) or by the proposal's own audit detail ({@code originRef} for
 *       pains, patterns and services, {@code sessionRef} for solutions) — that acts for the person
 *       ({@code acting_for_type = HUMAN} and {@code acting_for_id} their subject, or {@code owning_principal} their
 *       subject), or, where it acts for no person, whose person's turns all name them as the speaker
 *       ({@code speaker_principal_ref}, the linked person's subject; ELCP §3: one interview is one person).</li>
 * </ul>
 * An agent filing a <em>different</em> person's words is not the decider's own: Nawaar recording an expert while
 * the owner decides, Labeeb relaying a customer. Nor is a version another person proposed as themselves.
 *
 * <p><strong>Whose testimony it records</strong> (ADR-103 part A; audit B-1): a version an agent filed in a session
 * whose testimony is a person's (ADR-097) is that person's own as well — the person a person attributed the session to
 * ({@code attribution_kind = EXPERT}, {@code attributed_person_sub}), or, while nobody attributed it to an expert, the
 * person the agent named at open through a channel handle they linked ({@code declared_expert_sub}). Every Nawaar
 * session acts for the SYSTEM principal and names no speaker on its turns, so without this the expert whose words
 * Nawaar filed could confirm them: a self-confirmation. Pains, their revisions and reaffirmations alike.
 *
 * <p>{@link #independentOf} asks the same facts as a pure query, whatever the switches: whether a person is
 * independent of a proposal (neither its proposer, nor the person whose agent filed it, nor whose testimony it
 * records). Manufacturing completion requires that independence regardless of the refusal switch (DECISIONS D5).
 *
 * <p>Agents and EdrakQi itself are not asked here: an agent decides nothing (ADR-004), and EdrakQi deciding under
 * a standing rule signs in a person's name under a rule that person confirmed (ADR-075) — neither is a person
 * deciding their own proposal. The owner's constitutional enactments (ADR-095 ruling 2) never reach here: the
 * constitution decides that before asking.
 *
 * <p>Two ways the rule is in force. {@code edrak.governance.refuse-own-proposal} turns it on everywhere, or off for
 * an organisation where one person is, for now, the only authority there is. {@code
 * edrak.governance.refuse-own-proposal-areas} turns it on per area (ADR-095 Phase 3's mechanism, built and off: the
 * list is empty until Architecture approves Phase 3 and the owner gives their go for an area): a decision on a version
 * in a listed area is refused only while that area has at least {@code own-proposal-min-holders} people named its
 * expert ({@code area_expert}), because a refusal with nobody else to decide is a dead end, not a separation. A
 * listed area short of that lets the decision through and records why ({@code NO_SECOND_HOLDER}).
 *
 * <p>Watch mode (ADR-095 Phase 1): with the check off, {@code edrak.governance.watch-own-proposal} (default on) asks
 * the same question and, where the answer is yes, lets the decision through exactly as before and records that it
 * would have been refused ({@link #WOULD_REFUSE}, outcome ALLOWED), with the version's areas, whether the person's
 * own agent filed it, and, per listed area, whether it would have refused there. The facts are read by one method for
 * the refusal, the watch and the console's question; the switches are applied only where the refusal is decided.
 */
@Component
public class OwnProposals {

    /** The refusal's code, which a caller branches on. */
    public static final String CODE = "OWN_PROPOSAL";

    /**
     * The watch's record: a decision the check, had it been on, would have refused. Outcome ALLOWED, because it was.
     * Recorded on the version, after the act that created it, so the first allowed act on a version is still its
     * proposal; and it ends in neither {@code _PROPOSED} nor {@code _RECORDED}, so no reader of a version's origin
     * takes it for one.
     */
    public static final String WOULD_REFUSE = "OWN_PROPOSAL_WOULD_REFUSE";

    /** Why a watched decision was let through: the check is off where it was taken. */
    public static final String CHECK_OFF = "CHECK_OFF";

    /** Why a watched decision was let through: its area is listed, but has too few named experts to refuse in. */
    public static final String NO_SECOND_HOLDER = "NO_SECOND_HOLDER";

    private final AuditEventRepository audit;
    private final AuditService auditService;
    private final JdbcTemplate jdbc;
    private final boolean refuse;
    private final boolean watch;
    private final Set<String> refuseAreas;
    private final int minHolders;

    @Autowired
    public OwnProposals(AuditEventRepository audit, AuditService auditService, JdbcTemplate jdbc,
                        @Value("${edrak.governance.refuse-own-proposal:true}") boolean refuse,
                        @Value("${edrak.governance.watch-own-proposal:true}") boolean watch,
                        @Value("${edrak.governance.refuse-own-proposal-areas:}") String refuseAreas,
                        @Value("${edrak.governance.own-proposal-min-holders:2}") int minHolders) {
        this.audit = audit;
        this.auditService = auditService;
        this.jdbc = jdbc;
        this.refuse = refuse;
        this.watch = watch;
        this.refuseAreas = areaList(refuseAreas);
        this.minHolders = Math.max(1, minHolders);
    }

    /** Without a database for sessions or area experts, and with no area listed: the rule's edges in a unit test. */
    public OwnProposals(AuditEventRepository audit, AuditService auditService, boolean refuse, boolean watch) {
        this(audit, auditService, null, refuse, watch, "", 2);
    }

    private static Set<String> areaList(String csv) {
        var out = new TreeSet<String>();
        if (csv != null) {
            Arrays.stream(csv.split(",")).map(String::strip).filter(s -> !s.isEmpty()).forEach(out::add);
        }
        return Set.copyOf(out);
    }

    /** Whether the check is in force everywhere. */
    public boolean refusing() {
        return refuse;
    }

    /** Whether, with the check off, a decision it would have refused is recorded. */
    public boolean watching() {
        return !refuse && watch;
    }

    /** The areas the check is in force in by itself (ADR-004 amendment 3); empty unless the owner listed one. */
    public List<String> refusingAreas() {
        return List.copyOf(new TreeSet<>(refuseAreas));
    }

    /** How many named experts a listed area needs before the check refuses in it. */
    public int minHolders() {
        return minHolders;
    }

    /**
     * Whether a decision on a version in these areas is refused when it is the person's own: the check is on
     * everywhere, or one of the areas is listed and has enough named experts.
     */
    public boolean refusing(Collection<String> areas) {
        return refuse || listedChecks(areas).stream().anyMatch(AreaCheck::refuses);
    }

    /**
     * Refuses the decision when the deciding person proposed the version themselves, or their own agent did. With the
     * check off and the watch on, lets it through and records that it would have been refused.
     *
     * @param action     the decision's audit action (…_CONFIRMED, …_REJECTED), recorded with the refusal
     * @param objectType the version's audit object type, under which its proposal was recorded
     * @param versionId  the version's id
     * @param publicId   its public reference, for the message
     * @param version    its version number; null for an unversioned record (a decision)
     * @param proposedBy who the version names as its proposer
     */
    public void refuseOwn(CallerIdentity caller, String action, String objectType, UUID versionId, String publicId,
                          Long version, String proposedBy) {
        refuseOwn(caller, action, objectType, versionId, publicId, version, proposedBy, List.of());
    }

    /**
     * The same, for a version in these areas (domain codes), so the check can be in force per area.
     *
     * @param areas the version's areas; empty for one that has none (a principle)
     */
    public void refuseOwn(CallerIdentity caller, String action, String objectType, UUID versionId, String publicId,
                          Long version, String proposedBy, Collection<String> areas) {
        var listed = listed(areas);
        if (!refuse && !watch && listed.isEmpty()) {
            return;
        }
        var own = facts(caller, objectType, versionId, publicId, version, proposedBy);
        if (!own.own()) {
            return;
        }
        var checks = checks(listed);
        var byArea = checks.stream().anyMatch(AreaCheck::refuses);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", own.testimony() ? "the person deciding is whose testimony it records (ADR-097)"
                : own.ownAgent() ? "the person deciding proposed it through their own agent"
                : "the person deciding proposed it");
        detail.put("code", CODE);
        detail.put("areas", areaSet(areas));
        detail.put("ownAgent", own.ownAgent());
        if (own.testimony()) {
            detail.put("testimony", true);
        }
        if (!checks.isEmpty()) {
            var perArea = new LinkedHashMap<String, Object>();
            for (var c : checks) {
                perArea.put(c.area(), Map.of("holders", c.holders(), "wouldRefuse", c.refuses()));
            }
            detail.put("listedAreas", perArea);
            detail.put("minHolders", minHolders);
        }
        if (refuse || byArea) {
            detail.put("refusedBy", refuse ? "GLOBAL" : "AREA");
            auditService.recordDenied(caller, action, objectType, versionId, publicId, version, detail);
            var what = version == null ? publicId : publicId + " version " + version;
            throw new RefusedException(CODE, 403, what + (own.testimony()
                    ? " was filed from your own words (the session records your testimony, ADR-097), and a person may "
                    + "not decide their own proposal (ADR-004)."
                    : own.ownAgent()
                    ? " was proposed by your own agent, and a person may not decide their own proposal (ADR-004)."
                    : " was proposed by you, and a person may not decide their own proposal (ADR-004)."),
                    "Another person with authority over its area decides it. To take it back yourself, withdraw it.");
        }
        // Not refused. A listed area short of holders always says so; otherwise only the watch records it.
        if (checks.isEmpty() && !watch) {
            return;
        }
        detail.put("decidedAction", action);
        if (checks.isEmpty()) {
            detail.put("watchReason", CHECK_OFF);
        } else {
            detail.put("watchReason", NO_SECOND_HOLDER);
            detail.put("holders", checks.stream().mapToInt(AreaCheck::holders).max().orElse(0));
        }
        auditService.recordAllowed(caller, WOULD_REFUSE, objectType, versionId, publicId, version, detail);
    }

    /** Whether this caller deciding this version would be refused as deciding their own proposal. */
    public boolean ownProposal(CallerIdentity caller, String objectType, UUID versionId, String proposedBy) {
        return ownProposal(caller, objectType, versionId, proposedBy, List.of());
    }

    /** The same, for a version in these areas. */
    public boolean ownProposal(CallerIdentity caller, String objectType, UUID versionId, String proposedBy,
                               Collection<String> areas) {
        return refusing(areas) && facts(caller, objectType, versionId, null, null, proposedBy).own();
    }

    /**
     * The same question asked by the version's public reference, for a reader that holds no version id (the console's
     * review of a conversation, which shows the action only where the person may take it).
     */
    public boolean ownProposal(CallerIdentity caller, String publicId, long version, String proposedBy) {
        return ownProposal(caller, publicId, version, proposedBy, List.of());
    }

    /** The same, for a version in these areas: the console hides exactly what the decision would refuse. */
    public boolean ownProposal(CallerIdentity caller, String publicId, long version, String proposedBy,
                               Collection<String> areas) {
        return refusing(areas) && facts(caller, null, null, publicId, version, proposedBy).own();
    }

    /**
     * Whether the version is this person's own — they proposed it, or their own agent did for them — whatever the
     * switches say. For a rule that separates people regardless of the own-proposal check (ADR-090 amendment 3: the
     * second person who decides a contest is never the contested version's proposer).
     */
    public boolean isOwn(CallerIdentity caller, String objectType, UUID versionId, String proposedBy) {
        return facts(caller, objectType, versionId, null, null, proposedBy).own();
    }

    /**
     * A proposal, as {@link #independentOf} is asked about it: found by its id and audit object type where the reader
     * has them, otherwise by public reference and version.
     *
     * @param objectType its audit object type (PAIN_VERSION, PAIN_REAFFIRMATION, …); null with no id
     * @param versionId  its id; null to find it by reference
     * @param publicId   its public reference (PAIN-…, PRA-…)
     * @param version    its version; null for an unversioned record
     * @param proposedBy who it names as its proposer (its recorder, for a reaffirmation)
     */
    public record Proposal(String objectType, UUID versionId, String publicId, Long version, String proposedBy) {
    }

    /**
     * Whether a person is independent of a proposal: neither its proposer, nor a person whose own agent filed it, nor
     * the person whose testimony the session it was filed in records (ADR-097). A pure query: it records nothing and
     * ignores every switch, so a rule that requires independence whatever the own-proposal check says (DECISIONS D5:
     * manufacturing completion) asks it. A blank person is never independent.
     */
    public boolean independentOf(Proposal proposal, String personSub) {
        if (personSub == null || personSub.isBlank() || proposal == null) {
            return false;
        }
        var person = new CallerIdentity(personSub.strip(), ActorType.HUMAN, null, null,
                com.isc.edrak.common.Classification.RESTRICTED, Set.of());
        return !facts(person, proposal.objectType(), proposal.versionId(), proposal.publicId(), proposal.version(),
                proposal.proposedBy()).own();
    }

    /**
     * The watch's rows since an instant, counted per area they name. Rows recorded before amendment 3 name none and
     * are not counted here.
     */
    public Map<String, Long> wouldRefuseByArea(Instant since) {
        var out = new LinkedHashMap<String, Long>();
        if (jdbc == null) {
            return out;
        }
        jdbc.query("""
                SELECT a.area, count(*) AS n FROM audit_event e,
                       jsonb_array_elements_text(CASE WHEN jsonb_typeof(e.detail -> 'areas') = 'array'
                                                      THEN e.detail -> 'areas' ELSE '[]'::jsonb END) AS a(area)
                WHERE e.action = ? AND e.occurred_at >= ?
                GROUP BY a.area ORDER BY a.area""",
                rs -> {
                    out.put(rs.getString("area"), rs.getLong("n"));
                }, WOULD_REFUSE, java.sql.Timestamp.from(since));
        return out;
    }

    /** How many distinct people are named expert of an area now (ADR-093, {@code area_expert}). */
    public int holders(String area) {
        if (jdbc == null || area == null) {
            return 0;
        }
        var n = jdbc.queryForObject("SELECT count(DISTINCT person_sub) FROM area_expert WHERE removed_at IS NULL "
                + "AND domain_code = ?", Integer.class, area);
        return n == null ? 0 : n;
    }

    // ── the facts ─────────────────────────────────────────────────────────

    /** Whether the version is the deciding person's own, and whether their own agent filed it. */
    record Own(boolean own, boolean ownAgent, boolean testimony) {
        static final Own NOT = new Own(false, false, false);

        Own(boolean own, boolean ownAgent) {
            this(own, ownAgent, false);
        }
    }

    /** One listed area of the version: how many named experts it has, and so whether the check refuses there. */
    record AreaCheck(String area, int holders, boolean refuses) {
    }

    /** The version's areas, distinct and in order, without blanks. */
    private static List<String> areaSet(Collection<String> areas) {
        var out = new TreeSet<String>();
        if (areas != null) {
            areas.stream().filter(a -> a != null && !a.isBlank()).map(String::strip).forEach(out::add);
        }
        return List.copyOf(out);
    }

    private List<String> listed(Collection<String> areas) {
        if (areas == null || areas.isEmpty() || refuseAreas.isEmpty()) {
            return List.of();
        }
        return areaSet(areas).stream().filter(refuseAreas::contains).toList();
    }

    private List<AreaCheck> checks(List<String> listed) {
        var out = new ArrayList<AreaCheck>();
        for (var area : listed) {
            var n = holders(area);
            out.add(new AreaCheck(area, n, n >= minHolders));
        }
        return out;
    }

    private List<AreaCheck> listedChecks(Collection<String> areas) {
        return checks(listed(areas));
    }

    /**
     * The facts, whatever the switch: a person deciding a version they proposed, or their own agent proposed for them.
     * Shared by the refusal, the watch and the console's question, so each answers exactly what the others do. The
     * version is found by its id and object type where the caller has them, otherwise by public reference and
     * version.
     */
    Own facts(CallerIdentity caller, String objectType, UUID versionId, String publicId, Long version,
              String proposedBy) {
        if (caller == null || caller.actorType() != ActorType.HUMAN || caller.subject() == null) {
            return Own.NOT;
        }
        var proposal = proposal(objectType, versionId, publicId, version);
        if (proposedBy != null && proposedBy.equals(caller.subject())) {
            // Proposed under the person's own subject: theirs, whether they or their own agent (the console chat) made
            // the act. One with no record at all is taken as the person's own, so a missing trail never opens the door.
            return new Own(true, proposal.map(e -> e.getActorType() == ActorType.AGENT).orElse(false));
        }
        if (jdbc == null || proposal.map(e -> e.getActorType() == ActorType.HUMAN).orElse(false)) {
            return Own.NOT; // another person proposed it as themselves: theirs, not the decider's
        }
        var ref = publicId != null ? publicId : proposal.map(AuditEvent::getObjectPublicId).orElse(null);
        var v = version != null ? version : proposal.map(AuditEvent::getObjectVersion).orElse(null);
        var sessions = sessionsFiledIn(ref, v, proposal.orElse(null));
        if (sessions.isEmpty()) {
            return Own.NOT;
        }
        if (heldFor(sessions, caller.subject())) {
            return new Own(true, true);
        }
        // ADR-103 part A (audit B-1): the person whose testimony the session records proposed what it filed.
        return testimonyOf(sessions, caller.subject()) ? new Own(true, false, true) : Own.NOT;
    }

    /** The act that created the version: the first allowed act recorded on it. */
    private Optional<AuditEvent> proposal(String objectType, UUID versionId, String publicId, Long version) {
        if (versionId != null && objectType != null) {
            return audit.findByObjectIdAndObjectTypeOrderByOccurredAtAsc(versionId, objectType).stream()
                    .filter(e -> e.getOutcome() == AuditOutcome.ALLOWED)
                    .findFirst();
        }
        if (publicId != null) {
            return audit.findFirstByObjectPublicIdAndObjectVersionAndOutcomeOrderByOccurredAtAsc(publicId, version,
                    AuditOutcome.ALLOWED);
        }
        return Optional.empty();
    }

    /**
     * The conversations the version was filed in, as the record names them: the proposal tool's idempotency row, and
     * the proposal's own audit detail ({@code originRef}, {@code sessionRef}). A reference that is no agent session
     * (a console chat id, a review reference) simply matches none.
     */
    private List<String> sessionsFiledIn(String publicId, Long version, AuditEvent proposal) {
        var refs = new LinkedHashSet<String>();
        if (publicId != null) {
            refs.addAll(jdbc.queryForList("SELECT DISTINCT session_public_id FROM tool_invocation "
                    + "WHERE result_public_id = ? AND result_version IS NOT DISTINCT FROM CAST(? AS bigint) "
                    + "AND session_public_id IS NOT NULL", String.class, publicId, version));
        }
        if (proposal != null && proposal.getDetail() != null) {
            for (var key : List.of("originRef", "sessionRef", "session")) {
                var ref = proposal.getDetail().get(key);
                if (ref != null && !ref.toString().isBlank()) {
                    refs.add(ref.toString().strip());
                }
            }
        }
        return List.copyOf(refs);
    }

    /**
     * Whether any of these sessions records this person's testimony (ADR-097): a person attributed it to them as its
     * expert, or — nobody having attributed it to an expert — the agent named them at open through a channel handle
     * they linked. Read from the record every time, as {@code SessionAttributions} reads it.
     */
    private boolean testimonyOf(List<String> sessions, String subject) {
        var n = jdbc.queryForObject("""
                SELECT count(*) FROM agent_session s
                WHERE s.public_id = ANY(?) AND (
                    (s.attribution_kind = 'EXPERT' AND btrim(s.attributed_person_sub) = ?)
                    OR (s.attribution_kind IS DISTINCT FROM 'EXPERT' AND btrim(s.declared_expert_sub) = ?))""",
                Long.class, sessions.toArray(String[]::new), subject, subject);
        return n != null && n > 0;
    }

    /**
     * Whether any of these sessions was held for this person: it acts for them, it is theirs, or — acting for no
     * person — every turn of a person in it that names a speaker names them, and one does.
     */
    private boolean heldFor(List<String> sessions, String subject) {
        var n = jdbc.queryForObject("""
                SELECT count(*) FROM agent_session s
                WHERE s.public_id = ANY(?) AND (
                    (s.acting_for_type = 'HUMAN' AND btrim(s.acting_for_id) = ?)
                    OR btrim(s.owning_principal) = ?
                    OR (s.acting_for_type <> 'HUMAN'
                        AND EXISTS (SELECT 1 FROM agent_session_turn t WHERE t.session_id = s.id AND t.role = 'HUMAN'
                                    AND t.speaker_principal_ref = ?)
                        AND NOT EXISTS (SELECT 1 FROM agent_session_turn t WHERE t.session_id = s.id
                                        AND t.role = 'HUMAN' AND t.speaker_principal_ref IS NOT NULL
                                        AND t.speaker_principal_ref <> ?)))""",
                Long.class, sessions.toArray(String[]::new), subject, subject, subject, subject);
        return n != null && n > 0;
    }
}
