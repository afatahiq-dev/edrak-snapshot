package com.isc.edrak.provenance;

import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.source.SourceFragment;
import com.isc.edrak.source.SourceFragmentRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Citations from governed objects to source fragments (ADR-036).
 *
 * <p>Two ways to cite. By fragment id, when the evidence already exists as a
 * governed source — a document's fragment, or a sealed conversation's
 * statement. By quote, when the evidence is being spoken as the object is
 * written: the agent gives the speaker's verbatim words, and the citation
 * waits, unresolved, until the session is sealed and the quote is matched
 * against the statements of the immutable transcript. An agent therefore
 * cannot manufacture its evidence: what it quotes must appear in what was
 * actually said, or the citation stays unresolved — and every confirm gate
 * refuses an object whose evidence is unresolved, which is what makes the
 * quote's truth matter rather than its presence.
 */
@Service
public class CitationService {

    private final ObjectSourceRefRepository repository;
    private final SourceFragmentRepository fragments;
    private final Clock clock;
    private final JdbcTemplate jdbc;

    public CitationService(ObjectSourceRefRepository repository, SourceFragmentRepository fragments,
                           Clock clock, JdbcTemplate jdbc) {
        this.repository = repository;
        this.fragments = fragments;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /**
     * Records the citations for one object: fragment ids resolve now; quotes
     * wait for the session to be sealed. A fragment id that names nothing is
     * refused — a citation to evidence that does not exist is worse than none.
     */
    @Transactional
    public void cite(String objectType, UUID objectId, String objectPublicId, Long objectVersion,
                     List<String> fragmentIds, List<String> quotes, CallerIdentity caller) {
        var now = clock.instant();
        for (var fragmentId : fragmentIds == null ? List.<String>of() : fragmentIds) {
            var fragment = fragments.findById(parse(fragmentId))
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Source fragment " + fragmentId + " does not exist; a citation must name evidence that does."));
            repository.save(new ObjectSourceRef(objectType, objectId, objectPublicId, objectVersion,
                    fragment, null, null, caller.subject(), now, personKeyOf(fragment)));
        }
        for (var quote : quotes == null ? List.<String>of() : quotes) {
            if (quote == null || quote.isBlank()) {
                continue;
            }
            repository.save(new ObjectSourceRef(objectType, objectId, objectPublicId, objectVersion,
                    null, quote.strip(), null, caller.subject(), now));
        }
    }

    /** What resolution of an agent's pending quotes produced. */
    /**
     * What a seal did.
     *
     * <p>{@code considered} is the count of pending citations this identity had
     * inside the window — the ones the seal actually weighed. It is here because
     * {@code resolved == 0} meant two unrelated things and said neither: that
     * the transcript answered nothing it was asked about, or that it was never
     * asked about anything, because the identity matched no citation at all.
     * The second is what a mistyped identity looks like, and it reported
     * success.
     */
    public record Resolution(int resolved, int considered, List<String> unresolved) {

        /** Nothing to weigh: no pending citation of this identity fell in the window. */
        public boolean weighedNothing() {
            return considered == 0;
        }
    }

    /** What a seal would do to one quote, decided without writing anything. */
    public enum Verdict {

        /** A statement contains it; the seal would bind it to that statement. */
        WILL_RESOLVE,

        /**
         * No statement of this transcript contains it, so this seal would not
         * bind it. It stays pending — reported, and still refused by every
         * confirm gate, but available to the seal of the conversation it
         * actually came from.
         *
         * <p>This used to say the seal would <em>judge</em> it: the record would
         * state that nobody has been shown to have said these words and no later
         * seal would reconsider. A seal binds and does not judge, so the name
         * said something the act no longer does — and on a surface built to tell
         * a validator what is about to happen, that is the one thing it may not
         * do. See {@code resolveQuotes}.
         */
        WILL_NOT_RESOLVE,

        /** Its citation falls outside this conversation's span; untouched. */
        OUTSIDE_THIS_WINDOW,

        /**
         * The judging pass ({@link CitationJudge}) judged it, and this
         * transcript does not hold it either, so the judgement stands. Had this
         * transcript held it, the verdict would be {@link #WILL_RESOLVE}: a
         * judgement never keeps a quote from the conversation it came from.
         */
        ALREADY_JUDGED
    }

    /**
     * A thing said, as the preview needs it: just the words and where they sit.
     *
     * <p>Deliberately not a {@link SourceFragment} — a fragment belongs to an
     * artifact, and the whole point of a preview is that no artifact exists yet.
     */
    public record Spoken(int sequence, String excerpt) {
    }

    /** One quote, what would happen to it, and which statement would hold it. */
    public record Foresight(java.util.UUID citationId, String objectType, String objectPublicId,
                            Long objectVersion, String quote, Verdict verdict,
                            Integer statementSequence) {
    }

    /**
     * What a seal would do, before it does it.
     *
     * <p>This exists because the one thing a seal cannot take back is the thing
     * it was never showing anyone. It was built when a quote this transcript did
     * not contain was judged rather than left waiting, and every later seal
     * skipped it; a seal now binds and does not judge, so the list it returns is
     * no longer a list of impending losses. It is still the thing to read first,
     * for the other reason: it names which conversation each quote belongs to
     * the seal of, and binding the wrong statement to a quote is the failure
     * ADR-036 cares most about.
     *
     * <p>It shares {@link #resolveQuotes}'s matcher deliberately, line for line:
     * the same selector, the same window test, the same normalisation, the same
     * whole-quote containment. A preview computed any other way is a second
     * implementation that can drift from the one that writes, and a preview that
     * can lie is worse than none.
     *
     * <p>Writes nothing. Safe to call on anything, as often as you like.
     */
    @Transactional(readOnly = true)
    public List<Foresight> foresee(String agentIdentity, Instant from, Instant to,
                                   List<Spoken> statements) {
        if (from == null || to == null) {
            throw new IllegalArgumentException(
                    "A seal must say when the conversation started and ended, and so must a "
                            + "preview of one — otherwise it previews a different act.");
        }
        var seen = new ArrayList<Foresight>();
        for (var citation : repository.findByCreatedByAndFragmentIsNullOrderByCreatedAtAsc(agentIdentity)) {
            // A judged quote is weighed like any other (ADR-036 amendment 2): a
            // judgement says where the words were looked for, and this seal may
            // hold them. Only when it does not is the judgement what stands.
            var verdict = citation.getUnresolvedReason() != null
                    ? Verdict.ALREADY_JUDGED : Verdict.WILL_NOT_RESOLVE;
            Integer where = null;
            if (citation.getCreatedAt().isBefore(from) || citation.getCreatedAt().isAfter(to)) {
                verdict = Verdict.OUTSIDE_THIS_WINDOW;
            } else {
                var needle = normalise(citation.getQuote());
                for (var statement : statements) {
                    if (!needle.isEmpty() && normalise(statement.excerpt()).contains(needle)) {
                        verdict = Verdict.WILL_RESOLVE;
                        where = statement.sequence();
                        break;
                    }
                }
            }
            seen.add(new Foresight(citation.getId(), citation.getObjectType(),
                    citation.getObjectPublicId(), citation.getObjectVersion(),
                    citation.getQuote(), verdict, where));
        }
        return List.copyOf(seen);
    }

    /** How many of this identity's pending quotes this seal would leave unbound. The number that decides whether a person must look. */
    @Transactional(readOnly = true)
    public long wouldNotBind(String agentIdentity, Instant from, Instant to,
                             List<Spoken> statements) {
        return foresee(agentIdentity, from, to, statements).stream()
                .filter(f -> f.verdict() == Verdict.WILL_NOT_RESOLVE).count();
    }

    /**
     * Binds every pending quote made by {@code agentIdentity} during the
     * session — between {@code from} and {@code to} — to the statement of the
     * sealed transcript that contains it. Whole-quote containment after
     * normalisation (case, whitespace, punctuation, diacritics), never fuzzy: a
     * citation is the speaker's words or it is not a citation. Quotes the same
     * agent made outside the window belong to another session and are left
     * pending for that session's seal.
     *
     * <p><strong>A seal binds and does not judge.</strong> A quote this
     * transcript does not contain is left <em>pending</em> and reported, not
     * stamped as words nobody has been shown to have said. That is a change of
     * meaning, and the reason for it is that the premise the judgement rested on
     * is false. {@link #bindContained} already says it, about itself:
     * "condemning a quote for not appearing in the one place that happened to be
     * recorded first would refuse honest evidence on an accident of ordering."
     * The seal was held to be different because "a conversation's seal is the
     * end of that conversation: a quote the transcript does not contain will
     * never be found there" — true only if the window identifies the
     * conversation the quote came from. It does not. A citation carries no
     * session key, so the window is a time range standing in for an identity,
     * and measured on staging on 9 October 2026 the median session whose window
     * reaches a pending citation is 4 and the maximum is 79; 3,094 of 3,169
     * (citation, session) pairs are a seal meeting a quote from somewhere else;
     * and 66 of the 100 citations that some conversation could resolve are also
     * reachable by one that would condemn them first. Which of the two happened
     * to be sealed first decided the provenance, permanently.
     *
     * <p>Nothing the record asks for is lost. ADR-036 asks for a quote to be
     * "left unresolved with the reason" so that fabricated evidence is visible
     * as <em>the object cites words nobody said</em> — pending is exactly that,
     * and all three confirm gates already refuse on it. What is given up is
     * only the claim that one conversation's silence settles the question for
     * every other conversation.
     *
     * <p>Condemnation is not abolished, it is unbundled: it belongs to an act
     * that says so, over a list a person has read, which is what #49 deferred
     * when it built the preview first.
     */
    @Transactional
    public Resolution resolveQuotes(String agentIdentity, Instant from, Instant to,
                                    List<SourceFragment> statements) {
        // The window is not optional, because it is the only thing that scopes
        // this. A citation carries no session key, so the selector below is an
        // identity and the filter below that is a time range; with no range, one
        // seal reaches every pending quote this identity has ever made and
        // binds the ones this transcript happens to contain. That was a
        // destructive act when the rest were condemned for good; it is still
        // the wrong act, because binding is not harmless either — whole-quote
        // containment is not an identifying function (one pending quote here is
        // `لا`, two characters, held by 119 different conversations of the same
        // identity), and a citation attached to the wrong statement reads as
        // verified provenance and passes the confirm gate in silence. So the
        // caller still has to say which conversation it is sealing.
        if (from == null || to == null) {
            throw new IllegalArgumentException(
                    "A seal must say when the conversation started and ended. Without both, this "
                            + "would bind every quote the identity has pending, from any "
                            + "conversation, to whichever statement of this one happens to "
                            + "contain it.");
        }
        var pending = repository.findByCreatedByAndFragmentIsNullOrderByCreatedAtAsc(agentIdentity);
        // Nothing pending under this identity is a different outcome from
        // nothing matched, and the two were indistinguishable: both reported a
        // successful seal with zero resolved. On the body-supplied path the
        // identity is free text a person types, while the citations hold the
        // token's subject, so "resolved 0" was the normal result of a typo and
        // read as "there was nothing to do".
        var considered = 0;
        var unresolved = new ArrayList<String>();
        var resolved = 0;
        var now = clock.instant();
        for (var citation : pending) {
            // A judged quote is weighed too: the judgement is the judging
            // pass's finding about where it looked, and this transcript may be
            // the one it never had (ADR-036 amendment 2). Bound, the judgement
            // is cleared; not found, it stands as it was.
            if (citation.getCreatedAt().isBefore(from) || citation.getCreatedAt().isAfter(to)) {
                continue;
            }
            considered++;
            var needle = normalise(citation.getQuote());
            SourceFragment match = null;
            for (var statement : statements) {
                // The empty-needle guard is foresee's, and it belongs here too:
                // anything.contains("") is true, so a quote that normalises away
                // would have bound itself to the first statement while the
                // preview called it condemnable. The preview promises it cannot
                // describe a different act than the seal; this is the one place
                // the two did not agree.
                if (!needle.isEmpty() && statement.getExcerpt() != null
                        && normalise(statement.getExcerpt()).contains(needle)) {
                    match = statement;
                    break;
                }
            }
            if (match == null) {
                // Pending, and said out loud. Not judged — see this method's
                // note: this transcript's silence is not every transcript's.
                unresolved.add(citation.getObjectPublicId() + ": \"" + citation.getQuote() + "\"");
            } else {
                citation.resolve(match, now, personKeyOf(match));
                resolved++;
            }
        }
        return new Resolution(resolved, considered, List.copyOf(unresolved));
    }

    /**
     * Binds this caller's pending quotes that these fragments contain, and
     * judges nothing else.
     *
     * <p>The difference from {@link #resolveQuotes} is what happens to a quote
     * that is <em>not</em> found, and it matters. A conversation's seal is the
     * end of that conversation: a quote the transcript does not contain will
     * never be found there, so it is marked unresolved and a validator sees it.
     * A capability's answer is one source among several a carrier may be
     * citing, and the others may not have arrived. Condemning a quote for not
     * appearing in the one place that happened to be recorded first would
     * refuse honest evidence on an accident of ordering.
     *
     * <p>So this is additive: it resolves what it can and leaves the rest
     * pending, still unjudged, for the seal or the answer that does contain
     * them. A quote nothing ever contains stays pending and is caught at the
     * signing gate, which is where it should be caught.
     *
     * @return how many pending quotes these fragments settled
     */
    @Transactional
    public int bindContained(String createdBy, List<SourceFragment> fragments) {
        if (createdBy == null || fragments == null || fragments.isEmpty()) {
            return 0;
        }
        var bound = 0;
        var now = clock.instant();
        for (var citation : repository.findByCreatedByAndFragmentIsNullOrderByCreatedAtAsc(createdBy)) {
            // Judged quotes too, as a seal weighs them: see resolveQuotes.
            var needle = normalise(citation.getQuote());
            for (var fragment : fragments) {
                // The same empty-needle guard the other two paths carry: a quote
                // that normalises away would otherwise bind itself to the first
                // fragment, because anything.contains("") is true. This path was
                // missed when the guard was added to foresee and resolveQuotes.
                if (!needle.isEmpty() && fragment.getExcerpt() != null
                        && normalise(fragment.getExcerpt()).contains(needle)) {
                    citation.resolve(fragment, now, personKeyOf(fragment));
                    bound++;
                    break;
                }
            }
        }
        return bound;
    }

    @Transactional(readOnly = true)
    public List<ObjectSourceRef> citationsOf(String objectType, UUID objectId) {
        return repository.findByObjectTypeAndObjectIdOrderByCreatedAtAsc(objectType, objectId);
    }

    /**
     * The citations of an object that rest on nothing: a quote no statement of
     * a sealed transcript contains.
     *
     * <p>A citation starts unresolved and becomes resolved when its session is
     * sealed and the quote is found, whole, in a statement. Until then it is a
     * claim about what somebody said, not a fact about it — and the two were
     * indistinguishable to everyone who mattered. Measured on 4 October 2026
     * across a live store: <strong>24 citations, 0 with a fragment, 0 resolved,
     * 0 marked unresolved.</strong> Neither branch of the promise had ever
     * fired, and a validator confirmed a quote the seal had already reported as
     * contained in no statement — because nothing asked.
     */
    @Transactional(readOnly = true)
    public List<ObjectSourceRef> unresolvedFor(String objectType, UUID objectId) {
        return citationsOf(objectType, objectId).stream()
                .filter(citation -> citation.getFragment() == null)
                .toList();
    }

    /**
     * Whose words a bound citation rests on (V104; owner, 18 October 2026): V097's person_key rule, applied to the
     * statement it is bound to, so a standing rule can count distinct people without working it out again.
     * {@code human:<acting_for_id>} when the conversation was sealed from a session acting for a HUMAN principal;
     * otherwise {@code speaker:<speaker_principal_ref>}; otherwise {@code session:<SES->}. Null for anything that
     * is not a sealed conversation's statement: a document or a capability's answer is a source, not a person.
     * V104's backfill and its view {@code knowledge_citation_person} apply the same rule in SQL.
     */
    String personKeyOf(SourceFragment fragment) {
        if (fragment == null || fragment.getLocatorType() != com.isc.edrak.source.LocatorType.STATEMENT
                || fragment.getArtifact() == null
                || fragment.getArtifact().getKind() != com.isc.edrak.source.SourceKind.CONVERSATION) {
            return null;
        }
        var artifact = fragment.getArtifact();
        var sessionId = artifact.getSessionId() == null ? artifact.getPublicId() : artifact.getSessionId();
        if (sessionId.startsWith("ses:")) {
            var actingFor = jdbc.queryForList("SELECT acting_for_id FROM agent_session WHERE public_id = ? "
                    + "AND acting_for_type = 'HUMAN'", String.class, sessionId.substring(4)).stream()
                    .filter(id -> id != null && !id.isBlank()).findFirst();
            if (actingFor.isPresent()) {
                return "human:" + actingFor.get().strip();
            }
        }
        var speaker = fragment.getSpeakerPrincipalRef();
        if (speaker != null && !speaker.isBlank()) {
            return "speaker:" + speaker.strip();
        }
        return "session:" + sessionId.replaceFirst("^ses:", "");
    }

    /**
     * The verbatim-quote matcher's normal form: case, whitespace, punctuation
     * and diacritics folded, nothing else. Public so the directed session's
     * guard (ADR-055) decides "is this the expert's words" by the same rule a
     * seal binds quotes by.
     */
    public static String normalise(String text) {
        var folded = Normalizer.normalize(text, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        return folded.replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static UUID parse(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Source fragment ids are UUIDs; '" + id + "' is not one.");
        }
    }
}
