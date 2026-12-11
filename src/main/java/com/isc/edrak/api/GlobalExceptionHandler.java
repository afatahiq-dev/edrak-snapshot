package com.isc.edrak.api;

import com.isc.edrak.governance.AuthorityNotFoundException;
import com.isc.edrak.episode.EpisodeNotFoundException;
import com.isc.edrak.learning.LearningNotFoundException;
import com.isc.edrak.assembly.AssemblyNotFoundException;
import com.isc.edrak.assembly.EalParseException;
import com.isc.edrak.assembly.InvalidAssemblyException;
import com.isc.edrak.constitution.PrincipleNotFoundException;
import com.isc.edrak.decision.DecisionNotFoundException;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.ecosystem.McpEndpointNotFoundException;
import com.isc.edrak.pattern.PatternNotFoundException;
import com.isc.edrak.api.dto.ApiError;
import com.isc.edrak.capabilitycontext.CapabilityNotFoundException;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.graph.IllegalRelationshipTransitionException;
import com.isc.edrak.graph.RelationshipNotFoundException;
import com.isc.edrak.graph.UnavailableRelationshipException;
import com.isc.edrak.ingestion.DocumentParseException;
import com.isc.edrak.ingestion.IllegalIngestionTransitionException;
import com.isc.edrak.ingestion.IllegalProposalTransitionException;
import com.isc.edrak.ingestion.IngestionNotFoundException;
import com.isc.edrak.ingestion.IngestionQueueFullException;
import com.isc.edrak.limits.RecallRateLimitedException;
import com.isc.edrak.ingestion.UnsupportedSourceTypeException;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.capabilitycontext.CompatibilityNotFoundException;
import com.isc.edrak.outcome.OutcomeNotFoundException;
import com.isc.edrak.outcome.UndefinedOutcomeException;
import com.isc.edrak.persona.PersonaNotFoundException;
import com.isc.edrak.persona.UnresolvedPersonaException;
import com.isc.edrak.source.DuplicateSourceArtifactException;
import com.isc.edrak.source.SourceArtifactNotFoundException;
import com.isc.edrak.semantic.EmbeddingException;
import com.isc.edrak.semantic.SemanticIndexException;
import com.isc.edrak.source.SourceStorageException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.stream.Collectors;

/**
 * Maps domain failures onto HTTP without leaking internals. A governance
 * refusal is a 403 with the reason it was refused - section 8 requires that
 * failures stay understandable and traceable.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(NotAuthorizedException.class)
    public ResponseEntity<ApiError> handleNotAuthorized(NotAuthorizedException exception) {
        return build(HttpStatus.FORBIDDEN, exception.getMessage());
    }

    @ExceptionHandler({KnowledgeNotFoundException.class, SourceArtifactNotFoundException.class,
            com.isc.edrak.session.SessionNotFoundException.class,
            IngestionNotFoundException.class, CapabilityNotFoundException.class,
            RelationshipNotFoundException.class, ExperienceNotFoundException.class, McpEndpointNotFoundException.class,
            com.isc.edrak.enrichment.EnrichmentNotFoundException.class,
            PatternNotFoundException.class, PrincipleNotFoundException.class,
            DecisionNotFoundException.class, AssemblyNotFoundException.class,
            EpisodeNotFoundException.class, LearningNotFoundException.class,
            AuthorityNotFoundException.class, PersonaNotFoundException.class,
            OutcomeNotFoundException.class, CompatibilityNotFoundException.class,
            com.isc.edrak.outcome.OutcomeStateNotFoundException.class,
            com.isc.edrak.pain.PainNotFoundException.class,
            com.isc.edrak.objective.ObjectiveNotFoundException.class,
            com.isc.edrak.opportunity.OpportunityNotFoundException.class,
            com.isc.edrak.component.ComponentNotFoundException.class,
            com.isc.edrak.transaction.TransactionNotFoundException.class,
            com.isc.edrak.domain.DomainNotFoundException.class,
            com.isc.edrak.solution.SolutionNotFoundException.class,
            com.isc.edrak.suggestion.HelixSuggestionNotFoundException.class,
            com.isc.edrak.certification.CertificationNotFoundException.class,
            com.isc.edrak.access.AgentKeyNotFoundException.class,
            com.isc.edrak.helixfeedback.HelixFeedbackNotFoundException.class,
            com.isc.edrak.wire.ExchangeNotOnTheWireException.class})
    public ResponseEntity<ApiError> handleNotFound(RuntimeException exception) {
        return build(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    /**
     * A capability this environment does not offer — agent keys where the
     * identity provider is the issuer — is a conflict with how the environment
     * is configured, not a bad request and not a server fault.
     */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleIllegalState(IllegalStateException exception) {
        return build(HttpStatus.CONFLICT, exception.getMessage());
    }

    /**
     * A refused upload is the caller's answer, not a server fault: the type or
     * size was not acceptable (section 8, "Validate type/security").
     */
    /**
     * A relationship whose objects arrive at a later milestone. 501 rather than
     * 400: the caller's request is well formed and the relationship is part of
     * the model — Edrak simply cannot hold its endpoints yet, and the message
     * names the milestone.
     */
    @ExceptionHandler(UnavailableRelationshipException.class)
    public ResponseEntity<ApiError> handleUnavailableRelationship(
            UnavailableRelationshipException exception) {
        return build(HttpStatus.NOT_IMPLEMENTED, exception.getMessage());
    }

    /**
     * A document that is not EAL at all: 400, because the caller sent something
     * that could not be read, not something that was read and found wanting.
     */
    @ExceptionHandler(EalParseException.class)
    public ResponseEntity<ApiError> handleEalParseFailure(EalParseException exception) {
        return build(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    /**
     * A readable assembly that does not satisfy section 14.1: 422, and the
     * findings travel with it. "Invalid" alone is not something an author can
     * act on.
     */
    @ExceptionHandler(InvalidAssemblyException.class)
    public ResponseEntity<ApiError> handleInvalidAssembly(InvalidAssemblyException exception) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
    }

    /**
     * An experience above the enrichment ceiling: the request is understood
     * and will not be carried out, so 422. The refusal is already on the
     * record as a REFUSED {@code ENR-} row, and the body is that request in
     * the shape every enrichment answer has ({@code status: REFUSED}, its
     * {@code publicId}), with the error fields beside it.
     */
    @ExceptionHandler(com.isc.edrak.enrichment.EnrichmentRefusedException.class)
    public ResponseEntity<EnrichmentController.EnrichmentRefusal> handleEnrichmentRefused(
            com.isc.edrak.enrichment.EnrichmentRefusedException exception) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).contentType(MediaType.APPLICATION_JSON)
                .body(EnrichmentController.EnrichmentRefusal.from(exception.getRefusal(),
                        HttpStatus.UNPROCESSABLE_ENTITY, CorrelationId.current()));
    }

    /**
     * A coded refusal (EOC-001 art. 13, BAIP-001 §16): the code an agent
     * branches on, the reason, and the remedy, beside the usual fields.
     */
    @ExceptionHandler(com.isc.edrak.governance.RefusedException.class)
    public ResponseEntity<com.isc.edrak.api.dto.RefusalError> handleRefused(
            com.isc.edrak.governance.RefusedException exception) {
        var status = HttpStatus.valueOf(exception.status());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(new com.isc.edrak.api.dto.RefusalError(Instant.now(), status.value(),
                        status.getReasonPhrase(), exception.code(), exception.getMessage(),
                        exception.remedy(), exception.field(), CorrelationId.current()));
    }

    /**
     * A hand-off the constitutional gate held (ADR-068 amendment 1): the coded refusal's fields, plus the verdict, its
     * failed checks, whether a mandatory requirement is touched and whether a written {@code overrideReason} would
     * carry it, so the console can offer a reason box only where one counts.
     */
    @ExceptionHandler(com.isc.edrak.review.HandoverGuard.Refused.class)
    public ResponseEntity<HandoverRefusal> handleHandoverRefused(com.isc.edrak.review.HandoverGuard.Refused exception) {
        var status = HttpStatus.valueOf(exception.status());
        var d = exception.decision();
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(new HandoverRefusal(Instant.now(), status.value(), status.getReasonPhrase(), exception.code(),
                        exception.getMessage(), exception.remedy(), d.mode(), d.verdictRef(), d.verdict(),
                        d.failedChecks(), d.mandatory(), d.mandatoryBecause(), d.overridePossible(), d.assemblyRef(),
                        d.assemblyBoundTo(), CorrelationId.current()));
    }

    /** The body of a hand-off the gate held: {@link com.isc.edrak.api.dto.RefusalError}'s fields and the gate's. */
    public record HandoverRefusal(Instant timestamp, int status, String error, String code, String message,
                                  String remedy, String mode, String verdictRef, String verdict,
                                  java.util.List<com.isc.edrak.review.HandoverGuard.FailedCheck> failedChecks,
                                  boolean mandatory, java.util.List<String> mandatoryBecause, boolean overridePossible,
                                  String assemblyRef, Long assemblyBoundTo, String correlationId) {
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException exception) {
        return build(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(UnsupportedSourceTypeException.class)
    public ResponseEntity<ApiError> handleUnsupportedType(UnsupportedSourceTypeException exception) {
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE, exception.getMessage());
    }

    @ExceptionHandler(DocumentParseException.class)
    public ResponseEntity<ApiError> handleParseFailure(DocumentParseException exception) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
    }

    /**
     * Object storage is a dependency, and its absence is a degraded service
     * rather than a bad request. Canonical data is untouched either way.
     */
    /**
     * Canonical storage is unreachable.
     *
     * <p>The mirror image of the semantic-index case below, and the more serious
     * one. A missing index costs discovery and §19 says to carry on; a missing
     * PostgreSQL means there is no grounded answer to give, and the only honest
     * response is to say so.
     *
     * <p>It was previously saying something else. Nothing mapped these, so they
     * escaped to the container's default handler and a database outage was
     * reported as <strong>500 Internal Server Error</strong>, in Spring's own
     * error shape rather than {@link ApiError} — which meant no correlation id,
     * on precisely the request an operator would most want to find in the logs.
     * The chaos suite stopped the container and read it back.
     *
     * <p>500 and 503 are different instructions. A 500 tells a caller this
     * service is broken and a retry is pointless; a 503 tells it the service is
     * intact and its dependency is not, which is both true and actionable. The
     * Hub will be deciding whether to fail a task or wait, on this signal.
     *
     * <p>The Neo4j driver's own {@code ServiceUnavailableException} is included
     * for the same reason and is worth a note, because the graph is normally
     * handled far more gracefully than this: a canonical read succeeds with the
     * graph stopped, and recall degrades with a warning. That handling covers a
     * store which <em>refuses</em> connections. A store that is <em>restarting</em>
     * accepts the connection and then terminates it, which surfaces as a
     * different exception on a different path — and the chaos suite only found
     * it because stopping PostgreSQL happened to coincide with Neo4j coming back
     * up. Either way an unreachable store is never this service's fault.
     */
    @ExceptionHandler({CannotCreateTransactionException.class,
            DataAccessResourceFailureException.class,
            QueryTimeoutException.class,
            org.neo4j.driver.exceptions.ServiceUnavailableException.class})
    public ResponseEntity<ApiError> handleCanonicalStoreUnavailable(Exception exception) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Canonical memory is unreachable, so no answer can be grounded and none is "
                        + "given. The service is intact; its store is not.");
    }

    /**
     * A connection that died in the caller's hands.
     *
     * <p>The handler above catches the tidy case: a cold pool, no connection to
     * be had, {@code CannotCreateTransactionException} at acquisition. A busy
     * service loses its database differently — the connections are already open
     * and in use, and they are torn out mid-statement. Hibernate wraps that in
     * {@link JpaSystemException}, which is a generic bag and cannot be mapped
     * wholesale: it also carries real defects, and answering 503 to a bug would
     * tell the Hub to retry something that will never work.
     *
     * <p>So the decision is made on SQLState, which is standard rather than a
     * message the driver is free to reword: class {@code 08} is
     * <em>connection exception</em>, and {@code 57P01} is PostgreSQL's
     * "terminating connection due to administrator command" — precisely what a
     * stopped container produces. Anything else is rethrown and handled as it
     * was before, which matters: 500 is deliberately left undocumented in the
     * OpenAPI contract so that the campaign flags any it sees, and quietly
     * absorbing them here would spend that signal.
     *
     * <p>The chaos suite found this by stopping PostgreSQL while requests were
     * in flight. A probe against an idle instance takes the tidy path and never
     * reaches it.
     */
    @ExceptionHandler(JpaSystemException.class)
    public ResponseEntity<ApiError> handleJpaSystemFailure(JpaSystemException exception) {
        if (!indicatesLostConnection(exception)) {
            throw exception;
        }
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Canonical memory became unreachable while the request was being served. "
                        + "The service is intact; its store is not.");
    }

    /**
     * Whether any cause in the chain says the connection is gone.
     *
     * <p>Two signals, and the second is less pleasant than the first.
     *
     * <p>SQLState is the standard one and covers what the <em>driver</em>
     * reports: class {@code 08} is connection exception, and {@code 57P01} is
     * PostgreSQL's operator-shutdown code. Preferred wherever it is present,
     * because it is specified rather than incidental.
     *
     * <p>But the failure that actually reaches this handler most often is raised
     * by the <em>pool</em>, not the driver: HikariCP hands back a closed proxy
     * whose exception carries a message and no SQLState at all. There is nothing
     * standard to match on, so the message is matched — and because that is a
     * string a library is free to reword, {@code ClosedConnectionSignalTest}
     * drives a real HikariCP pool into the same state and asserts this method
     * still recognises it. An upgrade that changes the wording fails the build
     * rather than quietly turning 503s back into 500s.
     */
    private boolean indicatesLostConnection(Throwable exception) {
        for (var cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sqlException) {
                var state = sqlException.getSQLState();
                if (state != null && (state.startsWith("08") || state.equals("57P01"))) {
                    return true;
                }
                var message = sqlException.getMessage();
                if (message != null && message.toLowerCase(java.util.Locale.ROOT)
                        .contains("connection is closed")) {
                    return true;
                }
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** Visible so the pool-behaviour test can assert the signal is still recognised. */
    boolean recognisesLostConnection(Throwable exception) {
        return indicatesLostConnection(exception);
    }

    /**
     * A failing semantic index is degraded recall, never a correctness problem:
     * canonical memory is unaffected and still answers (section 19).
     */
    @ExceptionHandler(SemanticIndexException.class)
    public ResponseEntity<ApiError> handleSemanticIndexFailure(SemanticIndexException exception) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "The semantic index is unavailable; canonical memory is unaffected.");
    }

    /**
     * The embedding provider, not the index. Also degraded discovery and also
     * 503, but named separately because the two send an operator to different
     * systems: one to Qdrant, the other to whatever model
     * {@code edrak.semantic.embedding} points at (ADR-019).
     */
    /** C-10: the query was above the ceiling for an embedding provider outside ISC; nothing is wrong, nothing was sent. */
    @ExceptionHandler(com.isc.edrak.semantic.EmbeddingWithheldException.class)
    public ResponseEntity<ApiError> handleEmbeddingWithheld(com.isc.edrak.semantic.EmbeddingWithheldException exception) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY,
                "The query carries a confidentiality marker, so it was not sent to the embedding provider outside "
                        + "ISC. Use recall (lexical search over canonical memory) instead.");
    }

    @ExceptionHandler(EmbeddingException.class)
    public ResponseEntity<ApiError> handleEmbeddingFailure(EmbeddingException exception) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "The embedding model is unavailable, so semantic search cannot run; "
                        + "canonical memory is unaffected.");
    }

    @ExceptionHandler(SourceStorageException.class)
    public ResponseEntity<ApiError> handleStorageFailure(SourceStorageException exception) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Source object storage is unavailable; the upload was not accepted.");
    }

    /**
     * The queued pipeline is full (threat-model gap 5). Nothing was recorded,
     * and the request thread was not made to wait: the caller is told when to
     * come back.
     */
    /** A faculty the production profile disables (ARP-001 v1.2 §0.1): not authorization, a promise the deployment made. */
    @ExceptionHandler(com.isc.edrak.profile.FacultyDisabledException.class)
    public ResponseEntity<ApiError> handleFacultyDisabled(com.isc.edrak.profile.FacultyDisabledException exception) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiError(Instant.now(), HttpStatus.FORBIDDEN.value(),
                        HttpStatus.FORBIDDEN.getReasonPhrase(), exception.getMessage(),
                        CorrelationId.current()));
    }

    @ExceptionHandler(IngestionQueueFullException.class)
    public ResponseEntity<ApiError> handleQueueFull(IngestionQueueFullException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(exception.retryAfter().toSeconds()))
                .body(new ApiError(Instant.now(), HttpStatus.SERVICE_UNAVAILABLE.value(),
                        HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(), exception.getMessage(),
                        CorrelationId.current()));
    }

    /**
     * Recall over the caller's rate (threat-model gap 6). The refusal is
     * audited before it reaches here; the answer says when the bucket has a
     * permit again.
     */
    @ExceptionHandler(RecallRateLimitedException.class)
    public ResponseEntity<ApiError> handleRateLimited(RecallRateLimitedException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(exception.retryAfterSeconds()))
                .body(new ApiError(Instant.now(), HttpStatus.TOO_MANY_REQUESTS.value(),
                        HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(), exception.getMessage(),
                        CorrelationId.current()));
    }

    @ExceptionHandler({IllegalLifecycleTransitionException.class,
            com.isc.edrak.session.IllegalSessionTransitionException.class,
            IllegalIngestionTransitionException.class, IllegalProposalTransitionException.class,
            IllegalRelationshipTransitionException.class, UnresolvedPersonaException.class,
            com.isc.edrak.experience.PainFirst.PainRequiredException.class,
            com.isc.edrak.provenance.UnresolvedEvidenceException.class,
            UndefinedOutcomeException.class})
    public ResponseEntity<ApiError> handleIllegalTransition(RuntimeException exception) {
        return build(HttpStatus.CONFLICT, exception.getMessage());
    }

    /**
     * A domain nobody has defined: the request named something the registry
     * does not govern, so nobody could confirm what it proposes. The caller's
     * mistake (or the registry's gap), never the server's — seen on staging
     * day 1, when the first proposal arrived before the first domain.
     */
    @ExceptionHandler(com.isc.edrak.domain.UngovernedDomainException.class)
    public ResponseEntity<ApiError> handleUngovernedDomain(com.isc.edrak.domain.UngovernedDomainException exception) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
    }

    @ExceptionHandler(DuplicateSourceArtifactException.class)
    public ResponseEntity<ApiError> handleDuplicate(DuplicateSourceArtifactException exception) {
        return build(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleConcurrentChange(OptimisticLockingFailureException exception) {
        return build(HttpStatus.CONFLICT,
                "The record changed concurrently. Re-read the current version and retry.");
    }

    /**
     * A constraint the database refused, which reaches here only when the
     * application's own checks did not see it coming.
     *
     * <p>Almost always that means concurrency. Version numbers are allocated as
     * {@code highestVersion + 1} and confirmation checks for an incumbent, both
     * read-then-write with no lock, so two callers racing the same rule pass
     * the application checks and collide at the index. The schema is what
     * actually holds the line — and the caller was being told the server had
     * failed, when in truth it had been beaten to the write.
     *
     * <p>The two kinds are distinguished by the schema's own naming convention,
     * which is consistent across every migration: {@code ux_} for the unique
     * indexes that arbitrate races, {@code ck_} for the check constraints that
     * express what a valid row is. Losing a race is a conflict and worth
     * retrying; violating a check is not, and retrying it would only fail
     * again.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleIntegrityViolation(DataIntegrityViolationException exception) {
        var constraint = violatedConstraint(exception);
        if (constraint != null && constraint.startsWith("ux_")) {
            return build(HttpStatus.CONFLICT,
                    "Another caller changed this first (" + constraint
                            + "). Re-read the current state and retry.");
        }
        return build(HttpStatus.UNPROCESSABLE_ENTITY,
                constraint == null
                        ? "The request would leave the record in a state the schema does not allow."
                        : "The request violates " + constraint + ".");
    }

    /** The constraint Hibernate names, or null when the cause is not one. */
    private String violatedConstraint(Throwable exception) {
        for (var cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation) {
                return violation.getConstraintName();
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return null;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException exception) {
        var message = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * A body Jackson could not read. The caller is told the request was
     * malformed and nothing about the parser: exception text from a
     * deserializer names internal types and is not something to hand back.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException exception) {
        return build(HttpStatus.BAD_REQUEST,
                "The request body could not be read. Check that it is valid JSON and that "
                        + "field types match the documented contract.");
    }

    /**
     * Every refusal in this class leaves through here, and it leaves as JSON
     * because it is asked to be.
     *
     * <p>The content type is stated rather than negotiated, and that is the
     * whole of it. A handler method that declares
     * {@code produces = text/event-stream} — the two console chat routes and
     * the agent conversation's — pins that media type onto the request, and
     * the pin survives into the exception handler. Nothing can write an
     * {@link ApiError} as an event stream, so Spring raised
     * {@code HttpMessageNotWritableException} and returned <strong>500 with an
     * empty body</strong>: the status replaced the sentence, and the sentence
     * is the part that was worth sending. Every refusal on those routes was
     * affected — the identity provider would not exchange the chat's token
     * (409), this conversation is not yours (403), there is no such
     * conversation (404), the store is unavailable (503) — and the console
     * printed "500: " with nothing after the colon.
     *
     * <p>A concrete content type on the response skips negotiation entirely,
     * so the refusal is written as what it is. The streaming routes keep
     * streaming; only the explanation for not streaming changes.
     */
    private ResponseEntity<ApiError> build(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(new ApiError(
                Instant.now(), status.value(), status.getReasonPhrase(), message,
                CorrelationId.current()));
    }
}
