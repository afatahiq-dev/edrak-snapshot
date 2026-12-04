package com.isc.edrak.acquisition;

import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether an answer to an acquisition request may be accepted from where it
 * came (ADR-065).
 *
 * <p>The dock used to join a proposal to <em>any</em> open request id it was
 * given. On 10 October 2026 that let a conversation about a social takaful app
 * answer four of the advertising-space marketplace's requests with its
 * customer's sentences; nothing asked whether the question had ever been put
 * to that conversation, or whether the conversation had ever discussed that
 * experience. The sentences are now that experience's evidence until somebody
 * unpicks them.
 *
 * <p>An answer is accepted from a conversation the request was offered to, or
 * from a conversation materially about the request's experience
 * ({@link ConversationSubject}). An answer carried outside any conversation is
 * accepted when the request was offered to one of the carrier's own
 * conversations — a record fetched afterwards, say. Anything else is refused
 * with a sentence, before anything is recorded: filing a person's words
 * against an experience they were not talking about is worse than not filing
 * them, and the words can still be proposed as ordinary knowledge.
 *
 * <p>A request id that names nothing live is not this gate's business: the dock
 * has always ignored it and kept the proposal.
 */
@Component
public class AcquisitionAnswerGate {

    private static final Logger log = LoggerFactory.getLogger(AcquisitionAnswerGate.class);

    private final AcquisitionRequestRepository requests;
    private final AgentSessionRepository sessions;
    private final ConversationSubject subject;
    private final AcquisitionDeliveries deliveries;

    public AcquisitionAnswerGate(AcquisitionRequestRepository requests, AgentSessionRepository sessions,
                                 ConversationSubject subject, AcquisitionDeliveries deliveries) {
        this.requests = requests;
        this.sessions = sessions;
        this.subject = subject;
        this.deliveries = deliveries;
    }

    /** An answer refused because the question was never put where it came from. */
    public static class AnswerNotPutHereException extends IllegalArgumentException {
        public AnswerNotPutHereException(String message) {
            super(message);
        }
    }

    /**
     * Refuses, with a sentence, an answer to {@code requestPublicId} from a
     * conversation it was not put to and that is not about its experience.
     *
     * @param sessionPublicId the conversation the answer is carried from, or null
     * @throws AnswerNotPutHereException when the answer may not be accepted from there
     */
    @Transactional(readOnly = true)
    public void admit(String requestPublicId, String sessionPublicId, CallerIdentity caller) {
        if (requestPublicId == null || requestPublicId.isBlank()) {
            return;
        }
        var request = requests.findByPublicId(requestPublicId.trim()).orElse(null);
        if (request == null || request.getState() != AcquisitionState.OPEN) {
            return;
        }
        var cycle = request.getForCycle();
        if (sessionPublicId == null || sessionPublicId.isBlank()) {
            if (deliveries.wasOfferedToSubject(request.getPublicId(), caller.subject())) {
                return;
            }
            throw refused(request, "it was never put to any of your conversations, and this answer names no"
                    + " conversation (sessionId). Pass the sessionId of the conversation it was offered in");
        }
        var session = sessions.findByPublicId(sessionPublicId.trim()).orElse(null);
        if (session == null || !caller.subject().equals(session.getSubject())) {
            throw refused(request, "the conversation named, " + sessionPublicId.trim()
                    + ", is not one of yours");
        }
        if (deliveries.wasOfferedTo(request.getPublicId(), session.getPublicId())) {
            return;
        }
        if (subject.of(session).basisFor(cycle).isPresent()) {
            return;
        }
        throw refused(request, "this conversation was not offered it and is not about " + cycle
                + " — it has not recalled, cited, proposed or named it, and its stated intent does not recall it."
                + " Accepting it would file this conversation's words as " + cycle + "'s evidence");
    }

    private AnswerNotPutHereException refused(AcquisitionRequest request, String why) {
        log.info("Answer to {} ({}) refused: {}", request.getPublicId(), request.getForCycle(), why);
        return new AnswerNotPutHereException(request.getPublicId() + " is a question about "
                + request.getForCycle() + ", and " + why + ". Nothing was recorded."
                + " If what the person said is worth keeping, propose it again without answersRequest,"
                + " as ordinary knowledge under the subject it is actually about.");
    }
}
