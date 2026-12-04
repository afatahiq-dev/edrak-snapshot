package com.isc.edrak.pain;

import com.isc.edrak.security.CallerIdentity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The Pain register: the one place pains and their {@code isc.pain} v1 edges
 * are written and read (ADR-046 amendment 1; ISC Ontology v1 §3–§7).
 *
 * <p>The contract every implementation keeps:
 * <ul>
 *   <li><strong>Identity.</strong> A pain is its statement, in the person's
 *       words, plus its area. Proposing never matches an existing pain by
 *       similarity; each {@link #propose} creates a new {@code PAIN-}.
 *       {@link #proposeNewVersion} refines the wording of one that exists.
 *       {@link PainIntake} matches an agent's pain against the list before it
 *       chooses between {@link #propose} and {@link #observe}; the register
 *       itself never does.</li>
 *   <li><strong>Governance.</strong> Proposing (and {@link #observe}) needs {@code edrak.propose};
 *       confirming, rejecting, archiving and merging need {@code edrak.validate}
 *       <em>and</em> {@code AuthorityService.canValidate(caller, [areaCode])}
 *       for the pain's area (both pains' areas for a merge). Agents never
 *       confirm, reject, archive or merge, whatever they hold. Every act writes
 *       one audit row ({@code ACTION_*}, allowed or denied) and one outbox event
 *       ({@code EventType.PAIN_*}) in its transaction; an observation, which
 *       moves nothing, writes the audit row alone.</li>
 *   <li><strong>Areas are governed.</strong> {@code areaCode} must be a
 *       confirmed domain ({@code DomainGuard.requireGoverned}); persona codes
 *       must be confirmed personas.</li>
 *   <li><strong>Merge</strong> is the only way two pains become one, with the
 *       authority of a confirm; see {@link Pain} and {@link PainMerge}.</li>
 *   <li><strong>Cross-area edges.</strong> An edge is CONFIRMED only when every
 *       area in its {@code affectedAreaCodes} (the pain's area plus the
 *       experience's areas, fixed at proposal) has a confirmation row from a
 *       person holding that area's authority.</li>
 *   <li><strong>Ontology version.</strong> Edges are stamped
 *       {@code isc.pain}/1 and never reinterpreted.</li>
 *   <li><strong>Clearance.</strong> A pain whose version is above the caller's
 *       clearance ({@code caller.mayRead(classification)}) is not found, not
 *       forbidden; listings omit it. An edge is visible only when its pain is.</li>
 *   <li><strong>Reads are audited</strong> with {@code AuditService.recordRead}
 *       and an action ending in {@code _READ}.</li>
 *   <li><strong>No semantic projection</strong> (ruling M(c), still held): no
 *       method here embeds a pain, places it in recall, or projects it to the
 *       graph. Listings are lexical, by area; never by similarity.</li>
 * </ul>
 *
 * <p>References: a pain is named by {@code PAIN-########}; an edge by
 * {@code PREL-########}; an experience by its code or {@code EXP-########}.
 */
public interface PainRegister {

    // ---- object types (audit_event.object_type, validation_record.object_type,
    //      object_source_ref.object_type) ---------------------------------------
    String OBJECT_PAIN_VERSION = "PAIN_VERSION";
    String OBJECT_PAIN_RELATIONSHIP = "PAIN_RELATIONSHIP";

    // ---- acts (never end in _READ: AuditActions keeps acts and reads apart) ----
    String ACTION_PROPOSED = "PAIN_PROPOSED";
    String ACTION_CONFIRMED = "PAIN_CONFIRMED";
    String ACTION_SUPERSEDED = "PAIN_SUPERSEDED";
    String ACTION_REJECTED = "PAIN_REJECTED";
    String ACTION_WITHDRAWN = "PAIN_WITHDRAWN";
    String ACTION_ARCHIVED = "PAIN_ARCHIVED";
    String ACTION_MERGED = "PAIN_MERGED";
    String ACTION_RELATIONSHIP_PROPOSED = "PAIN_RELATIONSHIP_PROPOSED";
    /** One area's confirmation; written once per area row, whether or not the edge is now CONFIRMED. */
    String ACTION_RELATIONSHIP_CONFIRMED = "PAIN_RELATIONSHIP_CONFIRMED";
    String ACTION_RELATIONSHIP_REJECTED = "PAIN_RELATIONSHIP_REJECTED";
    String ACTION_RELATIONSHIP_ARCHIVED = "PAIN_RELATIONSHIP_ARCHIVED";
    /** A person unlinked a pain from an experience on demand (V185). */
    String ACTION_RELATIONSHIP_UNLINKED = "PAIN_RELATIONSHIP_UNLINKED";
    /**
     * A person met a pain already on the list again, and their words were cited
     * on it ({@link #observe}). Testimony, not a move: no state changes, so it
     * writes an audit row and no outbox event.
     */
    String ACTION_OBSERVED = "PAIN_OBSERVED";
    /**
     * A customer met a pain domain experts brought, which EdrakQi offered their
     * conversation, and their own words were cited on it ({@link #corroborate};
     * ADR-077). Testimony like {@link #ACTION_OBSERVED}, named apart so the
     * audit tells a corroboration from a lexical match.
     */
    String ACTION_CORROBORATED = "PAIN_CORROBORATED";

    // ---- reads (end in _READ, so retention and the activity log treat them as reads)
    /** One pain read: {@link #require}, {@link #find}, {@link #versions}. */
    String ACTION_READ = "PAIN_READ";
    /** A listing: {@link #listConfirmed}, {@link #listForReview}. */
    String ACTION_LIST_READ = "PAINS_READ";
    /** Edges of a pain or an experience, or one edge's confirmations. */
    String ACTION_RELATIONSHIPS_READ = "PAIN_RELATIONSHIPS_READ";

    // ---- pains ------------------------------------------------------------------

    /**
     * A new pain an external agent suggested: version 1, PROPOSED, origin
     * {@link PainOrigin#EXTERNAL_AGENT} referenced by the suggestion's
     * {@code ENR-} request, at {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE}.
     * The only path that accepts that origin; {@link #propose} refuses it from
     * every caller. Confirming it keeps the origin and the confidence.
     */
    PainVersion proposeExternalSuggestion(ProposePainCommand command,
                                          com.isc.edrak.common.ExternalSuggestion suggestion,
                                          CallerIdentity caller);

    /** A new pain, version 1, PROPOSED. Citations from {@code command.evidence()}. */
    PainVersion propose(ProposePainCommand command, CallerIdentity caller);

    /**
     * A new PROPOSED wording of an existing pain. Refused while another version
     * is PROPOSED (one pending wording per pain), and for a merged or archived
     * pain. {@code supersedesVersion} is the CONFIRMED version, if any.
     */
    PainVersion proposeNewVersion(String painRef, ProposePainCommand command, CallerIdentity caller);

    /**
     * The correction in one step (ADR-081, decision 2): the pending version
     * {@code supersedes} names is withdrawn on the person's words, as
     * {@link #withdraw} does it, and {@code command} becomes the next
     * PROPOSED wording of the same pain, recording the version it superseded
     * as its {@code supersedesVersion}. Both in one transaction, or neither.
     */
    PainVersion proposeSuperseding(String painRef, ProposePainCommand command,
                                   com.isc.edrak.withdrawal.Supersedes supersedes, CallerIdentity caller);

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 1): only by
     * the agent that proposed the version, from the session it was proposed
     * in, quoting the person's turns synced after it
     * ({@link com.isc.edrak.withdrawal.Withdrawals}). Validation record,
     * {@link #ACTION_WITHDRAWN} audit row, {@code PAIN_WITHDRAWN} outbox event.
     * Never a judgement, and, as a pain's rejection does not, it retires
     * nothing: a pain is archived only by a person.
     */
    com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdraw(String painRef, long version,
                                                             com.isc.edrak.withdrawal.Withdrawals.Request request,
                                                             CallerIdentity caller);

    /**
     * A test run's pain relationship, PROPOSED → ARCHIVED with the test run it came from (ADR-082): a human
     * validator's act, with a reason; nobody judged the link. False, and nothing written, when it is no longer
     * PROPOSED. Which session it came from is the caller's to have checked.
     */
    boolean archiveRelationshipOfTestRun(String relationshipRef, String reason, CallerIdentity caller);

    /** PROPOSED → CONFIRMED; the previous CONFIRMED version, if any, becomes SUPERSEDED. */
    PainVersion confirm(String painRef, long version, String reason, CallerIdentity caller);

    /**
     * PROPOSED → CONFIRMED on Helix's weighing, real and core, of a pain an agent brought from a conversation (the
     * owner's ruling of 9 November 2026, ADR-103 amendment 1): EdrakQi's act, never a person's. Empty when the
     * version is not one such a weighing confirms, or a check a person's confirmation makes holds it back.
     */
    default Optional<PainVersion> confirmOnHelixWeight(String painRef, long version, String enrichmentRef,
                                                       String suggestionRef) {
        return Optional.empty();
    }

    /** PROPOSED → REJECTED, with a reason (required). */
    PainVersion reject(String painRef, long version, String reason, CallerIdentity caller);

    /**
     * Withdraws a wording automatic enrichment proposed, because it now lives
     * as a Helix suggestion (the owner, 18 October 2026; V100): PROPOSED →
     * REJECTED with the reason "Moved to Helix suggestions as SUG-…", through
     * the path every rejection takes (validation record, {@link #ACTION_REJECTED}
     * audit row, {@code PAIN_REJECTED} outbox event). Only the system
     * ({@code ActorType.SYSTEM}) withdraws, and only a version of origin
     * {@link PainOrigin#EXTERNAL_AGENT} that is still PROPOSED. Empty, and
     * nothing written, when the version is no longer PROPOSED: a person
     * decided it, or it was already withdrawn.
     */
    Optional<PainVersion> withdrawAsSuggestion(String painRef, long version, String suggestionRef,
                                               CallerIdentity caller);

    /**
     * Archives the pain: its CONFIRMED version → ARCHIVED, the pain's archive
     * bookkeeping set, and its live edges ARCHIVED. Reason required.
     */
    PainVersion archive(String painRef, String reason, CallerIdentity caller);

    /**
     * Merges {@code fromRef} into {@code intoRef}: {@code from} is archived and
     * marked merged, its edges re-pointed. Both pains must be live and
     * distinct; the caller needs authority over both areas. Reason required.
     */
    PainMerge merge(String fromRef, String intoRef, String reason, CallerIdentity caller);

    /**
     * The version a reader sees: the CONFIRMED one, else the latest. A merged
     * pain answers with its own last version; the caller reads
     * {@code getPain().getMergedInto()} to send the reader on.
     *
     * @throws PainNotFoundException no such pain, or above the caller's clearance
     */
    PainVersion require(String painRef, CallerIdentity caller);

    /** As {@link #require}, empty instead of throwing. */
    Optional<PainVersion> find(String painRef, CallerIdentity caller);

    /** Every version of a pain the caller may read, newest first. */
    List<PainVersion> versions(String painRef, CallerIdentity caller);

    /**
     * Confirmed pains in {@code areaCodes} (all areas when null or empty), by
     * area then statement, at most {@code limit}, clearance-filtered. What the
     * conversation's opener offers.
     */
    List<PainVersion> listConfirmed(Collection<String> areaCodes, int limit, CallerIdentity caller);

    /**
     * The pain list on the record (ADR-069): every live pain in {@code areaCodes}
     * (all areas when null or empty), whatever its origin, CONFIRMED wordings
     * first, then pains with only a PROPOSED wording (the latter only for a
     * caller who may read proposals); each pain once, as {@link #require} would
     * answer it. By area then statement within each state, at most
     * {@code limit}, clearance-filtered. Lexical, never by similarity.
     */
    List<PainVersion> listOnRecord(Collection<String> areaCodes, int limit, CallerIdentity caller);

    /**
     * Records that a person met a pain already on the record again: the words
     * in {@code evidence} are cited on the pain's current version (CONFIRMED,
     * else the latest), beside the citations it was proposed with, so they
     * resolve at the seal of the conversation they were said in like every
     * other quote. Creates no pain and changes no state: the identity rule
     * above still holds, and two pains become one only by a person's merge.
     * Needs {@code edrak.propose} and a conversation origin, as proposing does;
     * refused for a merged or archived pain.
     */
    PainVersion observe(String painRef, PainEvidence evidence, PainOrigin origin, String originRef,
                        CallerIdentity caller);

    /**
     * As {@link #observe}, for a customer who corroborates a pain EdrakQi
     * offered their conversation (ADR-077): the words are cited the same way,
     * and the audit row says {@link #ACTION_CORROBORATED} with the offer it
     * answers. The intake has checked the offer; the register checks what it
     * always does — scope, origin, liveness, the words.
     *
     * @param offer the EXPERT_PAIN_NEARBY intervention that offered the pain to the conversation
     */
    PainVersion corroborate(String painRef, PainEvidence evidence, String originRef, String offer,
                            CallerIdentity caller);

    /**
     * PROPOSED versions awaiting a decision the caller could make (their areas),
     * oldest first, clearance-filtered.
     */
    List<PainVersion> listForReview(CallerIdentity caller);

    // ---- edges ------------------------------------------------------------------

    /**
     * A new ASSERTED edge under {@code isc.pain}/1, PROPOSED, with
     * {@code affectedAreaCodes} fixed now. Refused when a live edge of that
     * type already joins the pain and the experience (no duplicates), or when
     * either end is archived, merged or not visible to the caller.
     */
    PainRelationship proposeRelationship(ProposePainRelationshipCommand command, CallerIdentity caller);

    /**
     * Records the caller's confirmation for every affected area they hold
     * authority over and that has not yet confirmed; the edge becomes CONFIRMED
     * when every affected area has. Refused for an agent, for a caller holding
     * none of the outstanding areas, and for an edge not PROPOSED.
     * {@code reason} may be null.
     */
    PainRelationship confirmRelationship(String relationshipRef, String reason, CallerIdentity caller);

    /** PROPOSED → REJECTED by any one affected area's confirmer. Reason required. */
    PainRelationship rejectRelationship(String relationshipRef, String reason, CallerIdentity caller);

    /**
     * Confirms a PROPOSED link in EdrakQi's name, every affected area at once, on {@code basis}
     * (CORE_PAIN_CONFIRMED_EXPERIENCE, or HELIX_LINK with its ENR-) — the owner, 3 December 2026: pain links confirm
     * automatically. Whether the link qualifies is {@link PainLinkConfirmations}'s to decide.
     *
     * @return the link confirmed; empty when it is no longer PROPOSED
     */
    java.util.Optional<PainRelationship> confirmRelationshipOn(String relationshipRef, String basis, String basisRef,
                                                             String reason);

    /**
     * Unlinks a pain from an experience on demand (the owner, 3 December 2026): a live link, PROPOSED or CONFIRMED, is
     * archived and marked unlinked, so it is never confirmed automatically again. A person only, with the validate
     * scope and confirming authority over one of the link's areas (the Knowledge Office holds them all). Reason
     * required.
     */
    PainRelationship unlinkRelationship(String relationshipRef, String reason, CallerIdentity caller);

    /** Every edge of the pain (all states), oldest first. */
    List<PainRelationship> relationshipsOfPain(String painRef, CallerIdentity caller);

    /** Every edge of the experience whose pain the caller may read, oldest first. */
    List<PainRelationship> relationshipsOfExperience(String experienceRef, CallerIdentity caller);

    /** Who has confirmed one edge, for which area, oldest first. */
    List<PainRelationshipConfirmation> confirmationsOf(String relationshipRef, CallerIdentity caller);
}
