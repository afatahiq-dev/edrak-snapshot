package com.isc.edrak.outcome;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The governed lifecycle of the outcome register (sections 6.2 and 14).
 *
 * <p>Everything here follows the one rule: EdrakQi proposes, a person confirms.
 * Registering an outcome, binding an assembly's word to one, and settling two
 * words as the same outcome are all acts with consequences beyond the row —
 * bind a word wrongly and two unrelated experiences become each other's
 * ingredients, and every reading afterwards inherits the mistake. So a
 * proposal is all any caller can make, and only an authority over the
 * outcome's areas can turn one into the enterprise's answer.
 *
 * <p>An alias is the exception worth naming: it is written straight, with no
 * proposed state, because it can only be written by a caller who already holds
 * validation authority. There is no weaker version of "these two words are one
 * outcome" worth storing.
 */
@Service
public class OutcomeStateService {

    static final String ACTION_REGISTER = "OUTCOME_STATE_REGISTERED";
    static final String ACTION_CONFIRM = "OUTCOME_STATE_CONFIRMED";
    static final String ACTION_REJECT = "OUTCOME_STATE_REJECTED";
    static final String ACTION_ALIAS = "OUTCOME_STATE_ALIASED";
    static final String ACTION_BIND = "OUTCOME_STATE_BOUND";
    static final String ACTION_CONFIRM_BINDING = "OUTCOME_STATE_BINDING_CONFIRMED";
    static final String ACTION_REJECT_BINDING = "OUTCOME_STATE_BINDING_REJECTED";
    static final String OBJECT_OUTCOME_STATE = "OUTCOME_STATE";
    static final String OBJECT_BINDING = "OUTCOME_STATE_BINDING";

    private final OutcomeStateRepository states;
    private final OutcomeStateAliasRepository aliases;
    private final OutcomeStateBindingRepository bindings;
    private final OutcomeResolver resolver;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public OutcomeStateService(OutcomeStateRepository states,
                               OutcomeStateAliasRepository aliases,
                               OutcomeStateBindingRepository bindings,
                               OutcomeResolver resolver,
                               ValidationRecordRepository validationRepository,
                               AuthorityService authorityService,
                               AuditService auditService,
                               PublicIdSequence publicIdSequence,
                               Clock clock) {
        this.states = states;
        this.aliases = aliases;
        this.bindings = bindings;
        this.resolver = resolver;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Proposes that a word name an outcome for the whole enterprise.
     *
     * <p>Registering the same word twice returns what is already there rather
     * than raising, and the spelling is not the deciding factor:
     * {@code identity-verified} finds {@code identity_verified}. A second row
     * for one word would put the register back in the state the assembly
     * strings are in today, which is the problem it exists to solve. A word
     * somebody rejected comes back rejected, for the same reason: proposing it
     * again under a fresh row would erase the decision rather than reopen it.
     */
    @Transactional
    public OutcomeState register(RegisterOutcomeStateCommand command, CallerIdentity caller) {
        requireScope(caller, CallerIdentity.SCOPE_PROPOSE, ACTION_REGISTER,
                OBJECT_OUTCOME_STATE);

        var word = OutcomeWord.normalise(command.code());
        var existing = states.findByWord(word);
        if (existing.isPresent()) {
            return existing.get();
        }
        // A word already settled as an alias of another outcome would give the
        // enterprise two answers for one spelling, and the resolver would have
        // to choose between them.
        aliases.findByWord(word).ifPresent(alias -> {
            throw new IllegalArgumentException(
                    "'%s' is already another word for an outcome (%s). Register a "
                            .formatted(command.code(), alias.getAlias())
                            + "different word, or take the alias back first.");
        });

        var now = clock.instant();
        var registered = states.save(new OutcomeState(
                publicIdSequence.nextOutcomeStatePublicId(), command, caller.subject(), now));

        auditService.recordAllowed(caller, ACTION_REGISTER, OBJECT_OUTCOME_STATE,
                registered.getId(), registered.getPublicId(), null,
                Map.of("code", registered.getCode(), "domains", registered.getDomainCodes()));
        return registered;
    }

    @Transactional
    public OutcomeState confirm(String reference, String reason, CallerIdentity caller) {
        var candidate = require(reference);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_OUTCOME_STATE, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_OUTCOME_STATE,
                candidate.getId(), candidate.getPublicId(), null,
                Map.of("code", candidate.getCode(), "reason", String.valueOf(reason)));
        return candidate;
    }

    @Transactional
    public OutcomeState reject(String reference, String reason, CallerIdentity caller) {
        var candidate = require(reference);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_OUTCOME_STATE, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_OUTCOME_STATE,
                candidate.getId(), candidate.getPublicId(), null,
                Map.of("code", candidate.getCode(), "reason", String.valueOf(reason)));
        return candidate;
    }

    /**
     * Records that another word names an outcome the register already holds.
     *
     * <p>This is the answer to "the same outcome, worded differently", and it
     * is a person's answer. Nothing in EdrakQi proposes an alias: a resolver
     * that could invent one would be deciding that two teams mean the same
     * thing on the evidence that their words look alike.
     */
    @Transactional
    public OutcomeStateAlias alias(String reference, String alias, String reason,
                                   CallerIdentity caller) {
        var outcome = require(reference);
        requireValidationAuthority(caller, outcome, ACTION_ALIAS);

        var word = OutcomeWord.normalise(alias);
        if (word.isEmpty()) {
            throw new IllegalArgumentException(
                    "'%s' has no letters or digits in it, so nothing could ever match it."
                            .formatted(alias));
        }
        states.findByWord(word).ifPresent(clash -> {
            throw new IllegalArgumentException(
                    "'%s' is already the register's own word for %s. Two outcomes cannot "
                            .formatted(alias, clash.getPublicId())
                            + "share one spelling.");
        });
        var existing = aliases.findByWord(word);
        if (existing.isPresent()) {
            if (!existing.get().getOutcomeStateId().equals(outcome.getId())) {
                throw new IllegalArgumentException(
                        "'%s' is already another word for a different outcome. Settle which "
                                .formatted(alias) + "outcome it names before reusing it.");
            }
            return existing.get();
        }

        var now = clock.instant();
        var saved = aliases.save(new OutcomeStateAlias(outcome.getId(), alias,
                caller.subject(), reason, now));
        auditService.recordAllowed(caller, ACTION_ALIAS, OBJECT_OUTCOME_STATE,
                outcome.getId(), outcome.getPublicId(), null,
                Map.of("alias", alias, "reason", String.valueOf(reason)));
        return saved;
    }

    /**
     * Proposes that one assembly's word means a given outcome.
     *
     * <p>The remedy for both failures the resolver refuses to decide: a word
     * two areas use for different states, and a state two areas word
     * differently. Scoped to the assembly, so settling it for merchant
     * onboarding says nothing about anybody else's vocabulary.
     */
    @Transactional
    public OutcomeStateBinding bind(UUID assemblyId, String outcomeWord, String reference,
                                    String reason, CallerIdentity caller) {
        requireScope(caller, CallerIdentity.SCOPE_PROPOSE, ACTION_BIND, OBJECT_BINDING);
        var outcome = require(reference);

        var word = OutcomeWord.normalise(outcomeWord);
        var live = bindings.findLive(assemblyId, word);
        if (live.isPresent()) {
            var standing = live.get();
            if (standing.getOutcomeStateId().equals(outcome.getId())) {
                return standing;
            }
            throw new IllegalArgumentException(
                    ("'%s' is already bound in this assembly to another outcome. Reject that "
                            + "binding before proposing a different one.").formatted(outcomeWord));
        }

        // How it was arrived at, recorded rather than assumed: a reader
        // deciding whether to trust a composition needs to know whether the
        // word matched anything or whether somebody simply said so.
        var resolved = resolver.resolve(assemblyId, outcomeWord);
        var basis = switch (resolved.verdict()) {
            case BY_CODE -> OutcomeBindingBasis.CODE;
            case BY_ALIAS -> OutcomeBindingBasis.ALIAS;
            default -> OutcomeBindingBasis.STATED;
        };

        var now = clock.instant();
        var saved = bindings.save(new OutcomeStateBinding(assemblyId, outcomeWord,
                outcome.getId(), basis, reason, caller.subject(), now));
        auditService.recordAllowed(caller, ACTION_BIND, OBJECT_BINDING,
                saved.getId(), outcome.getPublicId(), null,
                Map.of("assembly", assemblyId.toString(), "outcome", outcomeWord,
                        "basis", basis.name()));
        return saved;
    }

    @Transactional
    public OutcomeStateBinding confirmBinding(UUID bindingId, String reason,
                                              CallerIdentity caller) {
        var candidate = requireBinding(bindingId);
        var outcome = require(candidate.getOutcomeStateId());
        requireValidationAuthority(caller, outcome, ACTION_CONFIRM_BINDING);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_BINDING, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM_BINDING, OBJECT_BINDING,
                candidate.getId(), outcome.getPublicId(), null,
                Map.of("outcome", candidate.getOutcome(), "reason", String.valueOf(reason)));
        return candidate;
    }

    @Transactional
    public OutcomeStateBinding rejectBinding(UUID bindingId, String reason,
                                             CallerIdentity caller) {
        var candidate = requireBinding(bindingId);
        var outcome = require(candidate.getOutcomeStateId());
        requireValidationAuthority(caller, outcome, ACTION_REJECT_BINDING);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_BINDING, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT_BINDING, OBJECT_BINDING,
                candidate.getId(), outcome.getPublicId(), null,
                Map.of("outcome", candidate.getOutcome(), "reason", String.valueOf(reason)));
        return candidate;
    }

    @Transactional(readOnly = true)
    public List<OutcomeState> registered() {
        return states.findAll();
    }

    @Transactional(readOnly = true)
    public List<OutcomeStateBinding> bindingsOf(UUID assemblyId) {
        return bindings.findByAssemblyId(assemblyId);
    }

    /** Everything anyone has settled as another word for this outcome. */
    @Transactional(readOnly = true)
    public List<String> aliasesOf(OutcomeState outcome) {
        return aliases.findByOutcomeStateId(outcome.getId()).stream()
                .map(OutcomeStateAlias::getAlias).toList();
    }

    /** By ISC's identity, or by the word — in either spelling. */
    @Transactional(readOnly = true)
    public OutcomeState require(String reference) {
        return states.findByPublicId(reference)
                .or(() -> states.findByWord(OutcomeWord.normalise(reference)))
                .or(() -> aliases.findByWord(OutcomeWord.normalise(reference))
                        .flatMap(alias -> states.findById(alias.getOutcomeStateId())))
                .orElseThrow(() -> new OutcomeStateNotFoundException(reference));
    }

    private OutcomeState require(UUID id) {
        return states.findById(id)
                .orElseThrow(() -> new OutcomeStateNotFoundException(id.toString()));
    }

    private OutcomeStateBinding requireBinding(UUID id) {
        return bindings.findById(id)
                .orElseThrow(() -> new OutcomeStateNotFoundException(id.toString()));
    }

    private void requireScope(CallerIdentity caller, String scope, String action, String object) {
        if (caller.hasScope(scope)) {
            return;
        }
        auditService.recordDenied(caller, action, object, null, null, null,
                Map.of("reason", "missing scope " + scope));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(scope));
    }

    /**
     * An outcome is confirmed by whoever owns the areas it belongs to, the way
     * an assembly is confirmed by the function that owns its experience.
     *
     * <p>An outcome filed under no area at all can be confirmed by nobody:
     * authority is held over areas, so with no area there is no one to hold it
     * and {@code canValidate} refuses everyone. That is the safe direction —
     * nothing is confirmed by default — but it means a word meant for the whole
     * enterprise must still be filed under an area before anyone can settle it.
     */
    private void requireValidationAuthority(CallerIdentity caller, OutcomeState outcome,
                                            String action) {
        if (authorityService.canValidate(caller, outcome.getDomainCodes())) {
            return;
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("function", String.valueOf(caller.function()));
        detail.put("domains", outcome.getDomainCodes());
        auditService.recordDenied(caller, action, OBJECT_OUTCOME_STATE,
                outcome.getId(), outcome.getPublicId(), null, detail);
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose outcomes and bindings but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), outcome.getDomainCodes()));
    }
}
