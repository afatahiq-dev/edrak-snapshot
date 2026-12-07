package com.isc.edrak.pain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.semantic.PainIntakeHeard;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.expertpain.ExpertPains;
import com.isc.edrak.suggestion.agent.SuggestionAffirmations;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A pain an agent brings from a person, matched against the pain list before
 * anything is written (ADR-069): Labeeb meets people who met a pain in an
 * experience, Nawaar hears it from experts, and the list on the record — every
 * live pain in the area, CONFIRMED first then PROPOSED
 * ({@link PainRegister#listOnRecord}) — is what it is matched against, except
 * a PROPOSED pain an external agent proposed: nobody said it, so a person's
 * words are never recorded as testimony on it (owner, 18 October 2026: Helix's
 * ideas stay suggestions).
 *
 * <ul>
 *   <li><strong>The words are the person's.</strong> The statement and every
 *       quote must be found, word for word (at least three words, after
 *       {@link CitationService#normalise}), in a person's statement turn of a
 *       session the calling agent holds — the rule an opportunity's take-up
 *       applies to a customer's words. They are cited as well, so the seal
 *       binds them to the statement they came from.</li>
 *   <li><strong>Matched lexically, never semantically.</strong> Ruling M(c)
 *       still holds: a pain is never embedded and never placed in recall. The
 *       statement is compared with each pain on the list by
 *       {@link TextSimilarity#jaccard}, in memory, for this call only; nothing
 *       is indexed or stored.</li>
 *   <li><strong>MATCHED</strong> (best overlap at or above
 *       {@code edrak.pain.match-threshold}): no new pain. The person's words are
 *       cited on the matched pain as testimony ({@link PainRegister#observe}),
 *       and where the agent says which experience it was met in, the edge is
 *       proposed on the matched pain (unless that live edge already exists).
 *       The register's identity rule stands: two pains become one only by a
 *       person's merge, so a near-miss that is really another pain costs a
 *       merge, not a lost pain — and a retried call matches its own first
 *       proposal rather than duplicating it.</li>
 *   <li><strong>NOT_ON_LIST</strong>: proposed as a new pain, PROPOSED, origin
 *       AGENT_CONVERSATION referenced by the session, with the edge if an
 *       experience was named, and {@link PainNotOnList} published so an
 *       external advisor can be asked to weigh it.</li>
 *   <li><strong>inspiredBy</strong>: the agent may name the Helix suggestion
 *       ({@code SUG-…}) the person's words answer. The words are checked as
 *       always, must not be the suggestion's own sentence read back
 *       ({@link SuggestionAffirmations#refuseEcho}), and the suggestion gains
 *       AFFIRMED with the pain the words now stand on, once per person. The
 *       suggestion itself is never matched, cited or confirmed. Without it, the
 *       answer names the open suggestions the words resemble
 *       ({@code resembles}), as a hint.</li>
 *   <li><strong>CORROBORATED</strong> ({@code corroborates}, ADR-077): in a
 *       customer conversation, the agent names the expert's pain EdrakQi
 *       offered it ({@code EXPERT_PAIN_NEARBY}, as the move or in an earlier
 *       answer's {@code expertPainsNearby}). The words are checked as always —
 *       they are the evidence; the field only names which pain they speak to —
 *       and cited on that pain without the MATCHED overlap, which two speakers
 *       rarely reach. Accepted only when the pain was offered to this session,
 *       is still alive and readable, the session is an ENTERPRISE_AGENT's or a
 *       HUMAN_MEDIATED_AGENT's, and the words read as that pain: EdrakQi's
 *       conversation model judged it one this customer would recognise, under
 *       the topic it was offered under or the current one (ADR-079 part 2),
 *       or else the words share
 *       at least {@code edrak.pain.corroborate-floor} with it; otherwise refused
 *       with a reason, never quietly filed some other way. Nothing new is
 *       weighed.</li>
 * </ul>
 *
 * <p>Nothing here confirms anything; every write goes through the register,
 * under its governance, audit and outbox.
 */
@Service
public class PainIntake {

    /** How many of the closest pains on the list are returned with the verdict. */
    static final int CLOSEST = 5;
    /** The list is read whole for the area, up to the register's own ceiling. */
    private static final int LIST_CEILING = 200;
    private static final Set<PainRelationType> FELT = Set.of(
            PainRelationType.FELT_IN, PainRelationType.FELT_LEAVING, PainRelationType.FELT_ENTERING);

    public enum Verdict {
        /** The pain is on the list: the words were recorded as testimony on it. */
        MATCHED,
        /** Nothing on the list is close enough: a new pain was proposed. */
        NOT_ON_LIST,
        /**
         * The person corrected a pending wording ({@code supersedes}, ADR-081): it was withdrawn on their words and
         * the statement is the same pain's next wording, PROPOSED. Nothing is matched; the new wording is weighed as
         * REVISED ({@link PainReworded}, 23 November 2026).
         */
        SUPERSEDED,
        /**
         * The customer met the expert's pain the agent named in {@code corroborates}: the words were recorded as
         * testimony on it (ADR-077). A verdict of its own rather than MATCHED with a flag: only a caller that sent the
         * new field ever sees it, and a corroboration is not a lexical match.
         */
        CORROBORATED
    }

    /** The session classes that are customer conversations: the only ones EdrakQi offers experts' pains to. */
    static final Set<AgentClass> CUSTOMERS = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.HUMAN_MEDIATED_AGENT);

    /**
     * What the agent brings.
     *
     * @param sessionId     the session the person said it in (required)
     * @param statement     the pain in the person's words, verbatim (required)
     * @param language      BCP-47 tag of the statement (required)
     * @param domain        the governed area (required)
     * @param quotes        further verbatim words of the person; may be empty — the statement is cited either way
     * @param experienceRef the experience it was met in, by code or {@code EXP-}; optional
     * @param relation      FELT_IN, FELT_LEAVING or FELT_ENTERING; FELT_IN when an experience is named and this is not
     * @param feltBy        who feels it, in the person's description; optional
     * @param personaCodes  governed persona codes; optional
     * @param classification defaults to INTERNAL
     * @param inspiredBy    the Helix suggestion ({@code SUG-…}) the person's words answer; optional
     * @param corroborates  the expert's pain ({@code PAIN-…}) EdrakQi offered this conversation, which the customer
     *                      says in their own words they meet (ADR-077); optional
     * @param supersedes    the pending wording of a pain ({@code ref}, {@code version}) the person corrected, and their
     *                      words taking it back (ADR-081): the statement becomes that pain's next wording; optional
     * @param distinctFrom  pains ({@code PAIN-…}) the agent says these words are NOT, though their wording is close
     *                      (C-09): a score never decides alone that two sayings are one pain; optional
     */
    /**
     * Mining checklist C-10: the classification the words brought are held to when they leave ISC (the pain index's
     * outside embedder): the most sensitive of the pain they stand on, the classification the agent gave them, and
     * their own confidentiality marker. Unknown (null) when the pain's is, so the ceiling refuses it.
     */
    static Classification outbound(Classification standing, BroughtPain brought) {
        if (standing == null) {
            return null;
        }
        var most = standing;
        for (var c : new Classification[] {brought.classification(),
                com.isc.edrak.directed.Phrases.classificationOf(brought.statement())}) {
            if (c != null && c.isAtLeastAsSensitiveAs(most)) {
                most = c;
            }
        }
        return most;
    }

    public record BroughtPain(String sessionId, String statement, String language, String domain,
                              List<String> quotes, String experienceRef, String relation, String feltBy,
                              List<String> personaCodes, Classification classification, String inspiredBy,
                              String corroborates, com.isc.edrak.withdrawal.Supersedes supersedes,
                              List<String> distinctFrom) {

        public BroughtPain(String sessionId, String statement, String language, String domain, List<String> quotes,
                           String experienceRef, String relation, String feltBy, List<String> personaCodes,
                           Classification classification, String inspiredBy, String corroborates,
                           com.isc.edrak.withdrawal.Supersedes supersedes) {
            this(sessionId, statement, language, domain, quotes, experienceRef, relation, feltBy, personaCodes,
                    classification, inspiredBy, corroborates, supersedes, List.of());
        }

        public BroughtPain(String sessionId, String statement, String language, String domain, List<String> quotes,
                           String experienceRef, String relation, String feltBy, List<String> personaCodes,
                           Classification classification, String inspiredBy, String corroborates) {
            this(sessionId, statement, language, domain, quotes, experienceRef, relation, feltBy, personaCodes,
                    classification, inspiredBy, corroborates, null);
        }

        public BroughtPain(String sessionId, String statement, String language, String domain, List<String> quotes,
                           String experienceRef, String relation, String feltBy, List<String> personaCodes,
                           Classification classification, String inspiredBy) {
            this(sessionId, statement, language, domain, quotes, experienceRef, relation, feltBy, personaCodes,
                    classification, inspiredBy, null);
        }

        public BroughtPain(String sessionId, String statement, String language, String domain, List<String> quotes,
                           String experienceRef, String relation, String feltBy, List<String> personaCodes,
                           Classification classification) {
            this(sessionId, statement, language, domain, quotes, experienceRef, relation, feltBy, personaCodes,
                    classification, null, null);
        }
    }

    /**
     * C-09: the pains the words may be matched to: the closest, less any the agent says they are not. The declined
     * pains are not offered as a match; the words are then weighed against the rest, and brought as new when none is
     * close enough.
     */
    static List<PainMatch> considered(List<PainMatch> matches, BroughtPain brought) {
        if (brought.distinctFrom() == null || brought.distinctFrom().isEmpty()) {
            return matches;
        }
        var declined = brought.distinctFrom().stream().filter(r -> r != null && !r.isBlank())
                .map(r -> r.strip().toUpperCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
        return matches.stream().filter(m -> !declined.contains(m.pain())).toList();
    }

    /** One pain on the list, as close as it is. */
    public record PainMatch(String pain, long version, String statement, String statementLanguage, String domain,
                            String state, String origin, double similarity) {
    }

    /**
     * The answer.
     *
     * @param verdict              MATCHED, NOT_ON_LIST or CORROBORATED
     * @param threshold            the overlap MATCHED needs
     * @param pain                 the pain the words now stand on: the matched one, the new one, or the one corroborated
     * @param version              its version the words were cited on (MATCHED, CORROBORATED) or proposed as
     *                             (NOT_ON_LIST)
     * @param state                that version's state
     * @param matches              the closest pains on the list, closest first
     * @param relationship         the edge to the experience, proposed now or already live; null when none named
     * @param relationshipState    its state
     * @param weighByExternalAgent true for NOT_ON_LIST: the pain is offered to an external advisor to weigh
     * @param next                 what the agent says and does next
     * @param inspiredBy           the suggestion the words answered, now AFFIRMED by this person; null when none
     * @param resembles            open Helix PAIN suggestions the words overlap: a hint to cite one, never a match
     * @param expertPainsNearby    pains domain experts brought (via Nawaar) close to this one, for a customer
     *                             conversation: to ask whether the person also meets them, in their own words (ADR-077)
     * @param closeInOtherAreas    for a pain not on the list: the pains of other areas its words come close to, a
     *                             hint that it may have been filed in the wrong area (ADR-090), never a match
     */
    public record Intake(String verdict, double threshold, String pain, long version, String state,
                         List<PainMatch> matches, String relationship, String relationshipState,
                         boolean weighByExternalAgent, String next, String inspiredBy, List<String> resembles,
                         List<ExpertPain> expertPainsNearby, List<PainMatch> closeInOtherAreas) {

        public Intake {
            resembles = resembles == null ? List.of() : List.copyOf(resembles);
            expertPainsNearby = expertPainsNearby == null ? List.of() : List.copyOf(expertPainsNearby);
            closeInOtherAreas = closeInOtherAreas == null ? List.of() : List.copyOf(closeInOtherAreas);
        }

        public Intake(String verdict, double threshold, String pain, long version, String state,
                      List<PainMatch> matches, String relationship, String relationshipState,
                      boolean weighByExternalAgent, String next, String inspiredBy, List<String> resembles,
                      List<ExpertPain> expertPainsNearby) {
            this(verdict, threshold, pain, version, state, matches, relationship, relationshipState,
                    weighByExternalAgent, next, inspiredBy, resembles, expertPainsNearby, List.of());
        }

        public Intake(String verdict, double threshold, String pain, long version, String state,
                      List<PainMatch> matches, String relationship, String relationshipState,
                      boolean weighByExternalAgent, String next, String inspiredBy, List<String> resembles) {
            this(verdict, threshold, pain, version, state, matches, relationship, relationshipState,
                    weighByExternalAgent, next, inspiredBy, resembles, List.of());
        }

        /** The same answer with what the agent does next extended (fix 3: EdrakQi's insistence on missing facets). */
        public Intake withNext(String more) {
            return more == null || more.isBlank() ? this
                    : new Intake(verdict, threshold, pain, version, state, matches, relationship, relationshipState,
                            weighByExternalAgent, next + " " + more, inspiredBy, resembles, expertPainsNearby,
                            closeInOtherAreas);
        }

        /** The same answer carrying the experts' pains near it, and what to do with them (ADR-077). */
        public Intake withExpertPains(List<ExpertPain> nearby) {
            if (nearby == null || nearby.isEmpty()) {
                return this;
            }
            var said = next + " Domain experts (via Nawaar) brought " + nearby.size() + " pain(s) close to this one ("
                    + String.join(", ", nearby.stream().map(ExpertPain::pain).toList()) + ", in expertPainsNearby): "
                    + "ask whether the person also meets them, in their own words, never as theirs. If the customer "
                    + "confirms in their own words, file it with edrak.propose_pain and corroborates=PAIN-… (that "
                    + "pain's reference), their words as the statement, in that pain's own area.";
            return new Intake(verdict, threshold, pain, version, state, matches, relationship, relationshipState,
                    weighByExternalAgent, said, inspiredBy, resembles, nearby, closeInOtherAreas);
        }
    }

    /**
     * One pain as the list holds it.
     *
     * @param observedBy   distinct persons agents brought this pain from (ADR-072), merged pains' people included
     * @param observations how many times it was brought
     * @param helix        Helix's latest weighing of it, an outside agent's view at 0.5; null when never weighed
     */
    public record ListedPain(String pain, long version, String statement, String statementLanguage, String domain,
                             String state, String origin, String externalRef, Double confidence, Double similarity,
                             int observedBy, int observations, PainHelixWeights.Helix helix) {

        ListedPain observed(PainObservations.Count count, PainHelixWeights.Helix weighed) {
            return new ListedPain(pain, version, statement, statementLanguage, domain, state, origin, externalRef,
                    confidence, similarity, count.persons(), count.observations(), weighed);
        }
    }

    public record PainList(List<String> domains, String experience, String text, int returned, List<ListedPain> pains,
                           String note) {
    }

    private final PainRegister register;
    private final DomainGuard domainGuard;
    private final PainProperties properties;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final PainObservations observations;
    private final SpokenWords spokenWords;
    private final SuggestionAffirmations suggestions;
    private final PainHelixWeights weights;
    /** Where the offers of experts' pains are read from, for {@code corroborates} (ADR-077). */
    private final ObjectProvider<ExpertPains> expertPains;
    /** The areas an experience is in, read for the area check (ADR-090). */
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public PainIntake(PainRegister register,
                      DomainGuard domainGuard, PainProperties properties, ApplicationEventPublisher events,
                      Clock clock, PainObservations observations, SpokenWords spokenWords,
                      SuggestionAffirmations suggestions, PainHelixWeights weights,
                      ObjectProvider<ExpertPains> expertPains, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.weights = weights;
        this.expertPains = expertPains;
        this.observations = observations;
        this.spokenWords = spokenWords;
        this.suggestions = suggestions;
        this.register = register;
        this.domainGuard = domainGuard;
        this.properties = properties;
        this.events = events;
        this.clock = clock;
    }

    /** Article 11 as in force (ADR-090; ADR-095 ruling 4); absent only where no context wires it. */
    private AdvisorDisclosure disclosure;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDisclosure(AdvisorDisclosure disclosure) {
        this.disclosure = disclosure;
    }

    public double threshold() {
        return properties.matchThreshold();
    }

    @Transactional
    public Intake bring(BroughtPain brought, CallerIdentity caller) {
        return bring(brought, caller, true);
    }

    /**
     * The same, saying whether a pain not on the list is offered to the external advisor. A directed session
     * says no: nothing the expert said goes to Helix (EOC-001 art. 11), and a new pain's statement is the
     * expert's words — unless the Article 11 in force lets an expert's proposed statement be weighed (ADR-095
     * ruling 4), when it is offered as Nawaar's is.
     */
    @Transactional
    public Intake bring(BroughtPain brought, CallerIdentity caller, boolean offerToAdvisor) {
        if (brought.statement() == null || brought.statement().isBlank()) {
            throw new IllegalArgumentException("A pain needs the person's words: send the statement as they said it.");
        }
        if (brought.language() == null || brought.language().isBlank()) {
            throw new IllegalArgumentException("A pain needs the language its statement was spoken in (ar, en, ar-IQ).");
        }
        if (brought.domain() == null || brought.domain().isBlank()) {
            throw new IllegalArgumentException(
                    "A pain needs its area: the domain is half of what makes it this pain, and names who confirms it.");
        }
        var domain = brought.domain().strip().toLowerCase(Locale.ROOT);
        domainGuard.requireGoverned(List.of(domain));
        var relation = relationOf(brought);
        var session = spokenWords.heldSession(brought.sessionId(), "A pain", caller);
        var words = new LinkedHashSet<String>();
        words.add(brought.statement().strip());
        (brought.quotes() == null ? List.<String>of() : brought.quotes()).stream()
                .filter(q -> q != null && !q.isBlank()).map(String::strip).forEach(words::add);
        spokenWords.requireSpoken(session, words);
        // The suggestion is checked before anything is written: readable, and not merely read back.
        var inspiredBy = suggestions.requireCitable(brought.inspiredBy(), words, caller);
        // So is the corroboration: refused with its reason before anything is written, never filed some other way.
        var corroboration = requireCorroborable(brought.corroborates(), session, words, caller);
        // The area is checked against the session and the experience before anything is written (ADR-090): a pain
        // filed in the wrong area is matched only against that area's list, and so is proposed again as new.
        var areaWarning = requireArea(domain, session, brought, relation);
        var evidence = new PainEvidence(List.copyOf(words), List.of());

        var matches = considered(closest(brought.statement(), domain, caller), brought);
        var best = matches.isEmpty() ? 0.0 : matches.getFirst().similarity();
        var superseding = brought.supersedes() != null;
        var corroborated = !superseding && corroboration != null;
        // A corroboration stands on the named pain as a match does: no new pain, nothing for Helix to weigh.
        // So does a correction (ADR-081): it is the same pain's next wording.
        var matched = superseding || corroborated || best >= threshold();
        PainVersion standing;
        if (superseding) {
            var ref = brought.supersedes().ref();
            if (ref == null || ref.isBlank()) {
                throw new RefusedException("SUPERSEDES_NOT_PENDING", 422, "A pain's correction names the pain: "
                        + "supersedes {ref: PAIN-…, version, sourceQuotes}.", "Send supersedes.ref.",
                        "supersedes.ref");
            }
            standing = register.proposeSuperseding(ref.strip().toUpperCase(Locale.ROOT), new ProposePainCommand(
                    brought.statement(), brought.language(), domain, brought.personaCodes(), brought.feltBy(),
                    brought.classification(), PainOrigin.AGENT_CONVERSATION, session.getPublicId(), evidence),
                    brought.supersedes(), caller);
        } else if (corroborated) {
            standing = register.corroborate(corroboration.pain().getPain().getPublicId(), evidence,
                    session.getPublicId(), corroboration.offer(), caller);
        } else if (matched) {
            standing = register.observe(matches.getFirst().pain(), evidence, PainOrigin.AGENT_CONVERSATION,
                    session.getPublicId(), caller);
        } else {
            standing = register.propose(new ProposePainCommand(brought.statement(), brought.language(), domain,
                    brought.personaCodes(), brought.feltBy(), brought.classification(),
                    PainOrigin.AGENT_CONVERSATION, session.getPublicId(), evidence), caller);
        }
        var painRef = standing.getPain().getPublicId();

        PainRelationship edge = null;
        if (relation != null) {
            var quote = brought.statement().strip();
            edge = matched ? liveEdge(painRef, relation, brought.experienceRef().strip(), caller) : null;
            if (edge == null) {
                edge = register.proposeRelationship(new ProposePainRelationshipCommand(relation, painRef,
                        brought.experienceRef(), quote, null, List.of(), PainOrigin.AGENT_CONVERSATION,
                        session.getPublicId()), caller);
            }
        }
        // Who was observed, durably, on either path (ADR-072): customer demand counts these.
        observations.record(standing, corroborated ? PainObservations.Origin.CORROBORATED
                        : matched ? PainObservations.Origin.MATCHED : PainObservations.Origin.NEW,
                session, brought.statement().strip(), List.copyOf(words), edge);
        // An expert's words are weighed before a person confirms them only under Article 11 v3 (ADR-095 ruling 4,
        // ADR-090 amendment 1): its statement alone, as NEW. Otherwise a pain Nawaar or a directed session brings from
        // an expert is weighed once confirmed, and only if the article in force allows it. Asked again when the
        // weighing is decided and when it is sent (AdvisorDisclosure.mayBeWeighed).
        var expertSession = session.getAgentClass() == AgentClass.BUSINESS_AGENT || !offerToAdvisor;
        var weigh = !matched && (!expertSession || (disclosure != null && disclosure.amendedForProposed()));
        if (superseding && (!expertSession || (disclosure != null && disclosure.amendedForProposed()))) {
            // The person's correction is the same pain's next wording, weighed as such (23 November 2026).
            events.publishEvent(new PainReworded(painRef, standing.getVersion(), standing.getAreaCode(),
                    session.getPublicId()));
        }
        if (weigh) {
            events.publishEvent(new PainNotOnList(painRef, standing.getVersion(), standing.getAreaCode(),
                    standing.getStatement(), standing.getStatementLanguage(),
                    relation == null ? null : brought.experienceRef().strip(),
                    relation == null ? null : relation.name(), edge == null ? null : edge.getPublicId(),
                    session.getPublicId(), caller.agentId(), caller.subject(), best, clock.instant()));
        }
        if (!superseding && !corroborated) {
            // ADR-046 amendment 4, in shadow: after this commits, the pain index is asked what it would have done.
            events.publishEvent(new PainIntakeHeard(painRef, (int) standing.getVersion(), standing.getAreaCode(),
                    brought.statement().strip(), outbound(standing.getClassification(), brought),
                    matched ? Verdict.MATCHED.name() : Verdict.NOT_ON_LIST.name(), best, weigh, session.getPublicId(),
                    clock.instant()));
        }
        if (inspiredBy != null) {
            suggestions.affirm(inspiredBy, session, brought.statement().strip(), null, painRef, caller);
        }
        var resembles = inspiredBy != null ? List.<String>of()
                : suggestions.resembling(brought.statement(), domain, caller);
        var next = superseding
                ? ("Superseded: %s version %d is withdrawn on the person's words, and their correction is version %d, "
                        + "PROPOSED. A person with authority over %s decides it; do not say it is confirmed.")
                        .formatted(painRef, brought.supersedes().version(), standing.getVersion(), domain)
                : corroborated
                ? ("Corroborated: %s (%s), the pain domain experts brought, which EdrakQi offered this conversation. "
                        + "The customer's own words were recorded as testimony on it (word overlap %.2f); no new pain "
                        + "was created and nothing is weighed again. Tell them it is a pain experts also describe%s — "
                        + "and never that it is confirmed unless its state says so.")
                        .formatted(painRef, standing.getState(), corroboration.overlap(),
                                standing.getState() == LifecycleState.CONFIRMED ? ", confirmed" : ", still awaiting a person")
                : matched
                ? ("On the list: %s (%s), at %.2f. The person's words were recorded as testimony on it; no new pain "
                        + "was created. Tell them it is a pain ISC already holds%s — and never that it is confirmed "
                        + "unless its state says so.")
                        .formatted(painRef, standing.getState(), best,
                                standing.getState() == LifecycleState.CONFIRMED ? ", confirmed" : ", still awaiting a person")
                : ("Not on the list: proposed as %s, PROPOSED. A person with authority over %s confirms it;%s "
                        + "Do not say it is confirmed.").formatted(painRef, domain, weigh
                        ? (expertSession ? " its statement alone — never the expert's identity, the session or anything "
                                + "else they said — is offered to an external advisor to weigh while it is proposed "
                                + "(EOC-001 art. 11); the answer is a suggestion and never a confirmation."
                                : " it is offered to an external advisor to weigh, whose answer is a suggestion and "
                                        + "never a confirmation.") : expertSession
                        ? " an expert's pain is weighed by the external advisor only once a person has confirmed it, "
                                + "as its statement alone (EOC-001 art. 11)." : "");
        var elsewhere = !matched ? closestElsewhere(brought.statement(), domain, caller) : List.<PainMatch>of();
        if (!elsewhere.isEmpty()) {
            next += " Close to it in other areas (a hint, never a match): " + String.join(", ", elsewhere.stream()
                    .map(m -> m.pain() + " in " + m.domain() + " at " + m.similarity()).toList())
                    + ". If the person's pain is one of those, the area was wrong: say so to a person, who can merge "
                    + "the two.";
        }
        if (areaWarning != null) {
            next += " " + areaWarning;
        }
        if (inspiredBy != null) {
            next += " The person said, in their own words, what Helix suggested as " + inspiredBy.ref()
                    + ": recorded as their affirmation of it. The suggestion stays Helix's; the pain is theirs.";
        } else if (!resembles.isEmpty()) {
            next += " Their words resemble Helix's suggestion " + String.join(", ", resembles) + " (a hint, never "
                    + "a match): when they answer one, bring it again with inspiredBy.";
        }
        var verdict = superseding ? Verdict.SUPERSEDED : corroborated ? Verdict.CORROBORATED
                : matched ? Verdict.MATCHED : Verdict.NOT_ON_LIST;
        return new Intake(verdict.name(), threshold(), painRef,
                standing.getVersion(), standing.getState().name(), matches,
                edge == null ? null : edge.getPublicId(), edge == null ? null : edge.getState().name(),
                weigh, next, inspiredBy == null ? null : inspiredBy.ref(), resembles, List.of(), elsewhere);
    }

    /** ADR-106: the requests an agent answers. Null in a unit test, where no request can be answered. */
    private com.isc.edrak.pain.revelation.PainRevelations revelations;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRevelations(com.isc.edrak.pain.revelation.PainRevelations revelations) {
        this.revelations = revelations;
    }

    /**
     * ADR-106 stage 2: a pain the agent revealed when EdrakQi asked (a {@code PRR-} request opened for a run that
     * failed the customer). EdrakQi holds no transcript: the person's words come as evidence, each quote with the
     * agent's turn reference and the sha256 of the whole turn, and the statement must be one of them. The pain is
     * placed in the request's experience (FELT_IN unless the agent says otherwise), stored with origin
     * {@code AGENT_REPORT}, and, when it is not on the list, weighed by Helix as an agent's pain is. A pain on the list
     * gains the words as testimony. Never routed to Nawaar (owner, Q1). No inspiredBy, corroborates or supersedes:
     * those answer a conversation EdrakQi read.
     */
    @Transactional
    public Intake bringRevealed(BroughtPain brought, String answersRequest,
                                List<com.isc.edrak.pain.revelation.PainRevelations.Quote> evidence,
                                CallerIdentity caller) {
        if (revelations == null) {
            throw new IllegalStateException("Pain revelation requests are not wired here.");
        }
        if (brought.statement() == null || brought.statement().isBlank()) {
            throw new IllegalArgumentException("A pain needs the person's words: send the statement as they said it.");
        }
        if (brought.language() == null || brought.language().isBlank()) {
            throw new IllegalArgumentException("A pain needs the language its statement was spoken in (ar, en, ar-IQ).");
        }
        if (brought.domain() == null || brought.domain().isBlank()) {
            throw new IllegalArgumentException(
                    "A pain needs its area: the domain is half of what makes it this pain, and names who confirms it.");
        }
        if ((brought.inspiredBy() != null && !brought.inspiredBy().isBlank())
                || (brought.corroborates() != null && !brought.corroborates().isBlank())
                || brought.supersedes() != null) {
            throw new IllegalArgumentException("A pain revealed for a request carries no inspiredBy, corroborates or "
                    + "supersedes: bring those from a session.");
        }
        var quotes = com.isc.edrak.pain.revelation.PainRevelations.requireEvidence(brought.statement(), evidence);
        var request = revelations.requireAnswerable(answersRequest, caller);
        var domain = brought.domain().strip().toLowerCase(Locale.ROOT);
        domainGuard.requireGoverned(List.of(domain));
        var experienceRef = brought.experienceRef() == null || brought.experienceRef().isBlank()
                ? request.experienceRef() : brought.experienceRef().strip();
        if (!experienceRef.equalsIgnoreCase(request.experienceRef())) {
            throw new RefusedException("REQUEST_EXPERIENCE", 422, ("%s asks about %s; the pain was placed in %s.")
                    .formatted(request.ref(), request.experienceRef(), experienceRef), "Leave experienceRef out, or "
                    + "name " + request.experienceRef() + ".", "experienceRef");
        }
        var relation = relationOf(new BroughtPain(null, brought.statement(), brought.language(), domain, null,
                request.experienceRef(), brought.relation(), null, null, null));
        if (jdbc != null) {
            var areas = experienceAreas(request.experienceRef());
            if (!areas.isEmpty() && !areas.contains(domain)) {
                throw new RefusedException("PAIN_AREA_NOT_THE_EXPERIENCES", 422, ("%s is in %s, and the pain met in "
                        + "it was filed in %s.").formatted(request.experienceRef(), String.join(", ", areas), domain),
                        "Bring it in " + String.join(" or ", areas) + ".", "domain");
            }
        }
        var personas = brought.personaCodes() == null || brought.personaCodes().isEmpty()
                ? (request.failedFor() == null ? List.<String>of() : List.of(request.failedFor()))
                : brought.personaCodes();
        var classification = brought.classification() == null ? request.classification() : brought.classification();
        var words = new LinkedHashSet<String>();
        words.add(brought.statement().strip());
        quotes.stream().map(q -> q.quote().strip()).forEach(words::add);
        var painEvidence = new PainEvidence(List.copyOf(words), List.of());

        var matches = considered(closest(brought.statement(), domain, caller), brought);
        var best = matches.isEmpty() ? 0.0 : matches.getFirst().similarity();
        var matched = best >= threshold();
        var standing = matched
                ? register.observe(matches.getFirst().pain(), painEvidence, PainOrigin.AGENT_REPORT, request.ref(),
                        caller)
                : register.propose(new ProposePainCommand(brought.statement(), brought.language(), domain, personas,
                        brought.feltBy(), classification, PainOrigin.AGENT_REPORT, request.ref(), painEvidence), caller);
        var painRef = standing.getPain().getPublicId();
        var edge = matched ? liveEdge(painRef, relation, request.experienceRef(), caller) : null;
        if (edge == null) {
            edge = register.proposeRelationship(new ProposePainRelationshipCommand(relation, painRef,
                    request.experienceRef(), brought.statement().strip(), null, List.of(), PainOrigin.AGENT_REPORT,
                    request.ref()), caller);
        }
        revelations.answered(request, painRef, standing.getVersion(), quotes, caller);
        // An expert's pain waits for a person before Helix weighs it (EOC-001 art. 11); a customer's is weighed now.
        var expert = "BUSINESS_AGENT".equals(request.agentClass());
        var weigh = !matched && (!expert || (disclosure != null && disclosure.amendedForProposed()));
        if (weigh) {
            events.publishEvent(new PainNotOnList(painRef, standing.getVersion(), standing.getAreaCode(),
                    standing.getStatement(), standing.getStatementLanguage(), request.experienceRef(), relation.name(),
                    edge.getPublicId(), request.sessionId(), caller.agentId(), caller.subject(), best,
                    clock.instant()));
        }
        events.publishEvent(new PainIntakeHeard(painRef, (int) standing.getVersion(), standing.getAreaCode(),
                brought.statement().strip(), outbound(standing.getClassification(), brought),
                matched ? Verdict.MATCHED.name() : Verdict.NOT_ON_LIST.name(), best, weigh, request.sessionId(),
                clock.instant()));
        var next = matched
                ? ("Answered %s: the person's pain is on the list as %s (%s), at %.2f; their words were recorded as "
                        + "testimony on it and it is placed in %s. No new pain was created. Never say it is confirmed "
                        + "unless its state says so.").formatted(request.ref(), painRef, standing.getState(), best,
                        request.experienceRef())
                : ("Answered %s: revealed as %s, PROPOSED, placed in %s. %s Do not say it is confirmed.")
                        .formatted(request.ref(), painRef, request.experienceRef(), weigh
                                ? "Helix weighs it; real and core, it is confirmed on Helix's weighing (ADR-103)."
                                : "An expert's pain is weighed only once a person confirms it (EOC-001 art. 11).");
        var verdict = matched ? Verdict.MATCHED : Verdict.NOT_ON_LIST;
        return new Intake(verdict.name(), threshold(), painRef, standing.getVersion(), standing.getState().name(),
                matches, edge.getPublicId(), edge.getState().name(), weigh, next, null, List.of(), List.of(),
                List.of());
    }

    /**
     * The area, checked (ADR-090). Refused when the session acts in one area and this is another, or when the
     * experience named is in areas and this is none of them; each refusal names the remedy. A session acting in
     * several areas, none of them this one, is only warned (returned). A correction keeps its pain's area and a
     * corroboration is filed in the expert's pain's area, so neither is held to the session's.
     */
    String requireArea(String domain, AgentSession session, BroughtPain brought, PainRelationType relation) {
        String warning = null;
        var scope = session.getDomainScope() == null ? List.<String>of() : session.getDomainScope().stream()
                .filter(a -> a != null && !a.isBlank()).map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct()
                .toList();
        var ownArea = brought.supersedes() == null
                && (brought.corroborates() == null || brought.corroborates().isBlank());
        if (ownArea && !scope.isEmpty() && !scope.contains(domain)) {
            if (scope.size() == 1) {
                throw new RefusedException("PAIN_AREA_OUTSIDE_SESSION", 422, ("%s acts in %s, and the pain was "
                        + "filed in %s: matched only against %s's list, it would be proposed again as new.")
                        .formatted(session.getPublicId(), scope.getFirst(), domain, domain),
                        ("Bring it in %s, the area this conversation is in; or, if it truly belongs to %s, open a "
                                + "relationship whose domainScope names %s.").formatted(scope.getFirst(), domain,
                                domain), "domain");
            }
            warning = ("Note: %s acts in %s, not %s; check the area is right — a pain is matched only against its "
                    + "own area's list.").formatted(session.getPublicId(), String.join(", ", scope), domain);
        }
        if (relation != null && jdbc != null) {
            var areas = experienceAreas(brought.experienceRef().strip());
            if (!areas.isEmpty() && !areas.contains(domain)) {
                throw new RefusedException("PAIN_AREA_NOT_THE_EXPERIENCES", 422, ("%s is in %s, and the pain met in "
                        + "it was filed in %s.").formatted(brought.experienceRef().strip(), String.join(", ", areas),
                        domain), ("Bring it in %s; or, if it is a pain of %s, without experienceRef.")
                        .formatted(String.join(" or ", areas), domain), "domain");
            }
        }
        return warning;
    }

    /** The areas of the experience's latest live version, by code or EXP-; none when it is not found. */
    private List<String> experienceAreas(String experienceRef) {
        var rows = jdbc.queryForList("""
                select v.domain_codes from experience e join experience_version v on v.experience_id = e.id
                where (e.public_id = ? or e.code = ?) and v.state in ('PROPOSED', 'CONFIRMED')
                order by (v.state = 'CONFIRMED') desc, v.version desc limit 1""", experienceRef, experienceRef);
        if (rows.isEmpty()) {
            return List.of();
        }
        var value = rows.getFirst().get("domain_codes");
        try {
            if (value instanceof java.sql.Array array) {
                return java.util.Arrays.stream((Object[]) array.getArray()).filter(a -> a != null)
                        .map(a -> String.valueOf(a).toLowerCase(Locale.ROOT)).toList();
            }
        } catch (java.sql.SQLException unreadable) {
            return List.of();
        }
        return value instanceof String[] codes ? java.util.Arrays.stream(codes)
                .map(a -> a.toLowerCase(Locale.ROOT)).toList() : List.of();
    }

    /** At most this many pains of other areas are named as close. */
    static final int ELSEWHERE = 3;

    /**
     * The pains of other areas the statement comes close to — half the overlap MATCHED needs, or more — as a hint that
     * the area was wrong (ADR-090). Never a match: nothing is written on them.
     */
    private List<PainMatch> closestElsewhere(String statement, String domain, CallerIdentity caller) {
        var floor = threshold() / 2;
        if (jdbc != null) {
            return closestElsewhereByWords(statement, domain, floor, caller);
        }
        return register.listOnRecord(List.of(), LIST_CEILING, caller).stream()
                .filter(v -> !domain.equals(v.getAreaCode()))
                .filter(v -> !(v.getOrigin() == PainOrigin.EXTERNAL_AGENT && v.getState() == LifecycleState.PROPOSED))
                .map(v -> new PainMatch(v.getPain().getPublicId(), v.getVersion(), v.getStatement(),
                        v.getStatementLanguage(), v.getAreaCode(), v.getState().name(),
                        v.getOrigin().name(), round(TextSimilarity.jaccard(statement, v.getStatement()))))
                .filter(m -> m.similarity() >= floor)
                .sorted(Comparator.comparingDouble(PainMatch::similarity).reversed())
                .limit(ELSEWHERE)
                .toList();
    }

    /** Candidates of other areas read for {@link #closestElsewhereByWords}, newest first. */
    static final int ELSEWHERE_CANDIDATES = 500;

    /**
     * The same, its candidates chosen by the words they share with the statement rather than the first
     * {@value #LIST_CEILING} pains on record. Found 11 November 2026: with more than {@value #LIST_CEILING} confirmed
     * pains on record (production has more), the first page held confirmed pains only, so a proposed pain of another
     * area, however close, was never named. Each pain at its confirmed version, else its newest; the same visibility as
     * the list (clearance; proposals only to a caller who may read them; Helix's own proposals left out).
     */
    private List<PainMatch> closestElsewhereByWords(String statement, String domain, double floor,
                                                    CallerIdentity caller) {
        var tokens = TextSimilarity.significantTokens(statement).stream()
                .sorted(Comparator.comparingInt(String::length).reversed()).limit(12)
                .map(t -> "%" + t.replace("\\", "").replace("%", "").replace("_", "") + "%").toList();
        if (tokens.isEmpty()) {
            return List.of();
        }
        var rows = jdbc.queryForList("""
                select * from (
                    select distinct on (p.id) p.public_id, v.version, v.statement, v.statement_language, v.area_code,
                           v.state, v.origin, v.classification
                    from pain p join pain_version v on v.pain_id = p.id
                    where p.archived_at is null and p.merged_into is null and v.area_code <> ?
                      and v.state in ('CONFIRMED', 'PROPOSED')
                      and edrak_fold(v.statement) like any(?)
                    order by p.id, (v.state = 'CONFIRMED') desc, v.version desc) c
                order by c.version desc, c.public_id desc limit ?""",
                domain, tokens.toArray(String[]::new), ELSEWHERE_CANDIDATES);
        return rows.stream()
                .filter(r -> caller.mayRead(com.isc.edrak.common.Classification.valueOf(String.valueOf(
                        r.get("classification")))))
                .filter(r -> "CONFIRMED".equals(r.get("state")) || caller.mayReadProposals())
                .filter(r -> !("EXTERNAL_AGENT".equals(r.get("origin")) && "PROPOSED".equals(r.get("state"))))
                .map(r -> new PainMatch(String.valueOf(r.get("public_id")), ((Number) r.get("version")).longValue(),
                        String.valueOf(r.get("statement")), (String) r.get("statement_language"),
                        String.valueOf(r.get("area_code")), String.valueOf(r.get("state")),
                        String.valueOf(r.get("origin")),
                        round(TextSimilarity.jaccard(statement, String.valueOf(r.get("statement"))))))
                .filter(m -> m.similarity() >= floor)
                .sorted(Comparator.comparingDouble(PainMatch::similarity).reversed())
                .limit(ELSEWHERE)
                .toList();
    }

    /** Nawaar's pain list, filtered: by area, by the experience it is met in, by words. */
    @Transactional(readOnly = true)
    public PainList recall(String domain, String experienceRef, String text, Integer limit, CallerIdentity caller) {
        var max = limit == null || limit < 1 ? 20 : Math.min(limit, 100);
        var domains = domain == null || domain.isBlank() ? List.<String>of()
                : List.of(domain.strip().toLowerCase(Locale.ROOT));
        var listed = register.listOnRecord(domains, LIST_CEILING, caller);
        if (experienceRef != null && !experienceRef.isBlank()) {
            var felt = register.relationshipsOfExperience(experienceRef.strip(), caller).stream()
                    .filter(e -> e.getState().isLive())
                    .map(e -> e.getPain().getPublicId()).collect(Collectors.toSet());
            listed = listed.stream().filter(v -> felt.contains(v.getPain().getPublicId())).toList();
        }
        var words = text == null || text.isBlank() ? null : text.strip();
        var out = new ArrayList<ListedPain>();
        for (var v : listed) {
            Double similarity = null;
            if (words != null) {
                var score = TextSimilarity.jaccard(words, v.getStatement());
                var contains = CitationService.normalise(v.getStatement()).contains(CitationService.normalise(words));
                if (score <= 0 && !contains) {
                    continue;
                }
                similarity = round(score);
            }
            out.add(listed(v, similarity));
        }
        if (words != null) {
            // Within each state, the closest first; CONFIRMED still before PROPOSED.
            out.sort(Comparator.comparing((ListedPain p) -> !"CONFIRMED".equals(p.state()))
                    .thenComparing(p -> -p.similarity()));
        }
        var page = observed(out.stream().limit(max).toList());
        return new PainList(domains, experienceRef == null || experienceRef.isBlank() ? null : experienceRef.strip(),
                words, page.size(), page,
                "The pain list on the record: CONFIRMED pains first, then PROPOSED ones awaiting a person. Statements "
                        + "are the person's words; quote them as written. A PROPOSED pain is not yet true. observedBy "
                        + "is how many distinct people an agent brought the pain from. helix, when present, is Helix's "
                        + "weighing: " + PainHelixWeights.STANDING + ", never a confirmation.");
    }

    // ---- helpers ------------------------------------------------------------------

    /** The pain a corroboration stands on, the offer it answers, and how much the words share with it. */
    private record Corroboration(PainVersion pain, String offer, double overlap) {
    }

    /**
     * Null when the agent did not name a pain; otherwise the pain, checked (ADR-077 open point 4). The words were
     * already found in the session. Each refusal names its reason and says to bring the words without
     * {@code corroborates}, where they are matched against the list as any other pain is.
     */
    private Corroboration requireCorroborable(String corroborates, AgentSession session, Collection<String> words,
                                              CallerIdentity caller) {
        if (corroborates == null || corroborates.isBlank()) {
            return null;
        }
        var ref = corroborates.strip();
        var fileIt = "Bring the person's words without corroborates: they are matched against the list as any pain is.";
        if (!ref.startsWith("PAIN-")) {
            throw new RefusedException("NOT_A_PAIN", 422, "«" + ref + "» is not a pain: corroborates names the PAIN- "
                    + "reference EdrakQi offered this conversation.", fileIt);
        }
        // Only a customer's conversation is offered experts' pains; an expert's own words are matched as always.
        if (!CUSTOMERS.contains(session.getAgentClass())) {
            throw new RefusedException("CORROBORATION_NOT_A_CUSTOMER_CONVERSATION", 422, session.getPublicId()
                    + " is a " + session.getAgentClass() + " session: only a customer conversation (ENTERPRISE_AGENT "
                    + "or HUMAN_MEDIATED_AGENT) corroborates a pain domain experts brought.", fileIt);
        }
        // Named only because EdrakQi put it to this customer: never a pain the agent picked from the list itself.
        var experts = expertPains.getIfAvailable();
        var offer = experts == null ? null : experts.offerOf(session, ref);
        if (offer == null) {
            throw new RefusedException("CORROBORATION_NOT_OFFERED", 422, ref + " was not offered to "
                    + session.getPublicId() + " by EdrakQi (no EXPERT_PAIN_NEARBY for it, as a move or in "
                    + "expertPainsNearby): corroborates answers only a pain put to this conversation.", fileIt);
        }
        var pain = register.find(ref, caller).orElse(null);
        if (pain == null) {
            throw new RefusedException("CORROBORATION_PAIN_UNREADABLE", 422, ref + " is not readable by you.", fileIt);
        }
        if (pain.getPain().isMerged()) {
            throw new RefusedException("CORROBORATION_PAIN_MERGED", 409, ref + " was merged into another pain since "
                    + "it was offered.", fileIt);
        }
        if (pain.getPain().isArchived()) {
            throw new RefusedException("CORROBORATION_PAIN_ARCHIVED", 409, ref + " is archived.", fileIt);
        }
        if (pain.getState() != LifecycleState.PROPOSED && pain.getState() != LifecycleState.CONFIRMED) {
            throw new RefusedException("CORROBORATION_PAIN_NOT_ALIVE", 409, ref + " is " + pain.getState()
                    + ": a person decided it is not a pain on the list.", fileIt);
        }
        // The rule closest() applies: a person's words are never testimony on Helix's own proposal.
        if (pain.getOrigin() == PainOrigin.EXTERNAL_AGENT && pain.getState() == LifecycleState.PROPOSED) {
            throw new RefusedException("CORROBORATION_PAIN_NOT_ALIVE", 409, ref + " is an outside agent's proposal "
                    + "nobody has said.", fileIt);
        }
        // The meaning check. EdrakQi's conversation model judged the pain one this customer would recognise, under
        // the topic it was offered under or the one the conversation is on now (ADR-079 part 2): that is the check,
        // whatever words the two share. A customer's Iraqi Arabic shares no word with an expert's English statement,
        // and need not. A judgement under some other topic of the conversation does not stand for these words.
        var overlap = round(words.stream().mapToDouble(w -> TextSimilarity.jaccard(w, pain.getStatement()))
                .max().orElse(0));
        var judged = experts.judged(session, ref);
        if (judged != null) {
            return new Corroboration(pain, offer, overlap);
        }
        // Otherwise (an offer made before the model judged them) a sanity floor, not a match: words that share
        // nothing with the pain most likely name the wrong one.
        if (overlap < properties.corroborateFloor()) {
            throw new RefusedException("CORROBORATION_TOO_FAR", 422, ("The person's words share %.2f with %s's "
                    + "statement, below the %.2f a corroboration needs: they do not read as that pain.")
                    .formatted(overlap, ref, properties.corroborateFloor()), fileIt);
        }
        return new Corroboration(pain, offer, overlap);
    }

    /**
     * The pains a person's words may be testimony on: the list on the record, less every PROPOSED pain an
     * external agent proposed. Nobody said those; recording a person's words on one would make Helix's sentence
     * read as that person's (owner, 18 October 2026).
     */
    private List<PainMatch> closest(String statement, String domain, CallerIdentity caller) {
        return register.listOnRecord(List.of(domain), LIST_CEILING, caller).stream()
                .filter(v -> !(v.getOrigin() == PainOrigin.EXTERNAL_AGENT && v.getState() == LifecycleState.PROPOSED))
                .map(v -> new PainMatch(v.getPain().getPublicId(), v.getVersion(), v.getStatement(),
                        v.getStatementLanguage(), v.getAreaCode(), v.getState().name(),
                        v.getOrigin().name(), round(TextSimilarity.jaccard(statement, v.getStatement()))))
                .filter(m -> m.similarity() > 0)
                .sorted(Comparator.comparingDouble(PainMatch::similarity).reversed()
                        .thenComparing(m -> !"CONFIRMED".equals(m.state())))
                .limit(CLOSEST)
                .toList();
    }

    private static PainRelationType relationOf(BroughtPain brought) {
        var hasExperience = brought.experienceRef() != null && !brought.experienceRef().isBlank();
        var named = brought.relation() == null || brought.relation().isBlank() ? null : brought.relation().strip();
        if (!hasExperience) {
            if (named != null) {
                throw new IllegalArgumentException(
                        "A relation places the pain in an experience; name the experience (experienceRef) too.");
            }
            return null;
        }
        if (named == null) {
            return PainRelationType.FELT_IN;
        }
        PainRelationType type;
        try {
            type = PainRelationType.valueOf(named.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            type = null;
        }
        if (type == null || !FELT.contains(type)) {
            throw new IllegalArgumentException(("\"%s\" is not where a person meets a pain: use FELT_IN, FELT_LEAVING "
                    + "or FELT_ENTERING. REMOVES is a claim about the experience's design, not a person's pain.")
                    .formatted(named));
        }
        return type;
    }

    private PainRelationship liveEdge(String painRef, PainRelationType type, String experienceRef,
                                      CallerIdentity caller) {
        return register.relationshipsOfPain(painRef, caller).stream()
                .filter(e -> e.getState().isLive() && e.getRelationType() == type)
                .filter(e -> experienceRef.equals(e.getExperience().getPublicId())
                        || experienceRef.equals(e.getExperience().getCode()))
                .findFirst().orElse(null);
    }

    private static ListedPain listed(PainVersion v, Double similarity) {
        var external = v.getOrigin() == PainOrigin.EXTERNAL_AGENT;
        return new ListedPain(v.getPain().getPublicId(), v.getVersion(), v.getStatement(), v.getStatementLanguage(),
                v.getAreaCode(), v.getState().name(), v.getOrigin().name(), external ? v.getOriginRef() : null,
                v.getConfidence() == null ? null : v.getConfidence().doubleValue(), similarity, 0, 0, null);
    }

    /** The page with how many people each pain was brought from, and Helix's weighing: one read each for the page. */
    private List<ListedPain> observed(List<ListedPain> page) {
        var refs = page.stream().map(ListedPain::pain).toList();
        var counts = observations.observedBy(refs);
        var weighed = weights.of(refs);
        return page.stream().map(p -> p.observed(counts.getOrDefault(p.pain(), PainObservations.Count.NONE),
                weighed.get(p.pain()))).toList();
    }

    private static double round(double value) {
        return Math.round(value * 10_000d) / 10_000d;
    }
}
