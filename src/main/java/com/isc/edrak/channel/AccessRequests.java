package com.isc.edrak.channel;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.wire.WireAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Access to EdrakQi asked for by an agent, granted by a person (ADR-049 amendment 2, decisions 7 to 9).
 *
 * <p>Labeeb or Nawaar asks, from within its own session, for the person it talks to on WhatsApp. A holder of
 * {@code edrak.admin}, or a Knowledge Office validator, decides: approving creates the account in the identity
 * provider with no password, links the agent's identifier the request came with, and tells the requesting session
 * ({@code ACCESS_GRANTED}, which carries no link). The agent that asked then fetches the single-use activation link
 * itself ({@code edrak.get_access_link}), so the link is never written to the session's log, where anyone who reads
 * the conversation could take it; the person chooses their own password on that page. Agents propose; a
 * person grants (ADR-004). No password ever travels through the agent: the deviation from the owner's words is the
 * ADR's, on purpose.
 *
 * <p>The agent's identifier is never stored, logged or audited (decision 3): only its keyed hash, to find the request and the
 * link again, and its last four digits, to show a person. The activation token is kept as its SHA-256 only, and is
 * never audited.
 */
@Service
public class AccessRequests {

    public static final String OBJECT_ACCESS_REQUEST = "ACCESS_REQUEST";
    public static final String PREFIX = "ACR";

    public static final String ACTION_REQUESTED = "ACCESS_REQUESTED";
    public static final String ACTION_REQUEST_REPEATED = "ACCESS_REQUEST_REPEATED";
    public static final String ACTION_ALREADY_HAS_ACCESS = "ACCESS_REQUEST_ALREADY_HAS_ACCESS";
    public static final String ACTION_GRANTED = "ACCESS_GRANTED";
    public static final String ACTION_DECLINED = "ACCESS_DECLINED";
    public static final String ACTION_LINK_REISSUED = "ACCESS_LINK_REISSUED";
    public static final String ACTION_LINK_ISSUED = "ACCESS_LINK_ISSUED";
    public static final String ACTION_ACTIVATED = "ACCESS_ACTIVATED";
    public static final String ACTION_READ = "ACCESS_REQUESTS_READ";
    public static final String ACTION_ADDED = "ACCESS_ADDED_IN_CONSOLE";

    public static final String CHANNEL_WHATSAPP = "WHATSAPP";
    /** The channel of a person added in the console (ADR-085): no agent asked, and no identifier was sent. */
    public static final String CHANNEL_CONSOLE = "CONSOLE";
    /** The {@code person_channel_link.linked_via} of a link recorded on approval. */
    static final String LINKED_VIA = "ACCESS_GRANTED";
    static final String KNOWLEDGE_OFFICE = "KNOWLEDGE_OFFICE";
    static final String SCOPE_ADMIN = com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN;

    /** Who may ask: the agents that face people (Labeeb, an enterprise agent; Nawaar, a business agent). */
    static final Set<AgentClass> REQUESTERS = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.BUSINESS_AGENT);

    /** A Keycloak username: lower case, as Keycloak keeps it, from 3 to 60 characters. */
    static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._-]{2,59}");
    static final Pattern FUNCTION = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");
    static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]+");

    static final String NOTE_FETCH = "Call edrak.get_access_link with this requestId to receive the single-use "
            + "activation link, then send it to that person only. Never send a password.";
    static final String NOTE_SEND = "Send this link to that person only, on the channel the request came from; it "
            + "works once. Never send a password: the person chooses theirs on that page.";

    private static final Logger log = LoggerFactory.getLogger(AccessRequests.class);

    private final JdbcTemplate jdbc;
    private final ChannelHandles handles;
    private final ChannelProperties properties;
    private final KeycloakAccounts accounts;
    private final AgentSessionRepository sessions;
    private final AgentSessionService speaker;
    private final AuditService audit;
    private final Clock clock;
    private final WireAccess wire;

    public AccessRequests(JdbcTemplate jdbc, ChannelHandles handles, ChannelProperties properties,
                          KeycloakAccounts accounts, AgentSessionRepository sessions, AgentSessionService speaker,
                          AuditService audit, Clock clock, WireAccess wire) {
        this.jdbc = jdbc;
        this.handles = handles;
        this.properties = properties;
        this.accounts = accounts;
        this.sessions = sessions;
        this.speaker = speaker;
        this.audit = audit;
        this.clock = clock;
        this.wire = wire;
    }

    public boolean enabled() {
        return handles.enabled();
    }

    // ---- what is answered -----------------------------------------------------

    /**
     * The answer to {@code edrak.request_access}.
     *
     * @param state     NOT_ENABLED, ALREADY_HAS_ACCESS, PROPOSED, or APPROVED (granted, the link not yet used)
     * @param requestId the ACR- reference; null when nothing was created
     */
    public record Requested(String state, String requestId, String note) {
    }

    /** An access request as a person reads it. Never the identifier, its hash or the activation token's hash. */
    public record View(String requestId, String state, String channel, String handleHint, String displayName,
                       String reason, String requestedByAgent, String agentClass, String sessionId, Instant createdAt,
                       String decidedBy, Instant decidedAt, String decisionReason, String username, String functionCode,
                       String clearance, Instant activationExpiresAt, Instant activatedAt, String email,
                       boolean mayConfirm) {
    }

    /**
     * What an approval or a reissue did.
     *
     * @param delivered      whether the requesting session was told ({@code ACCESS_GRANTED}), so its agent fetches the link
     * @param activationLink only when it was not delivered (the session closed or gone): the approver's to pass on,
     *                       shown this once
     */
    public record Granted(View request, boolean delivered, String activationLink, Instant expiresAt, String note) {
    }

    /**
     * The activation link, answered once to the agent that asked ({@code edrak.get_access_link}). The member is named
     * {@code activationLinkSecret} on purpose: the wire redacts every member whose name says "secret", so the copy of
     * this answer the wire keeps does not carry the link.
     */
    public record AccessLink(String requestId, String username, String activationLinkSecret, Instant expiresAt,
                             String note) {
    }

    /** What the activation page shows. */
    public record Activation(String username, String displayName, Instant expiresAt) {
    }

    public record Activated(String username, String state, String note) {
    }

    // ---- 1. the agent asks (decision 7) -------------------------------------------

    @Transactional
    public Requested request(CallerIdentity caller, String sessionPublicId, String channel, String userId,
                             String displayName, String reason) {
        if (!enabled()) {
            return new Requested("NOT_ENABLED", null, "One person across channels is switched off in this "
                    + "deployment (no handle secret): access cannot be requested through an agent here.");
        }
        if (caller == null || !caller.isAgent()) {
            throw new RefusedException("ACCESS_REQUEST_NOT_FROM_AN_AGENT", 403, "Access is requested through "
                    + "edrak.request_access by the agent that talks to the person; a person is granted it in the "
                    + "console.", "Ask from your agent session.");
        }
        if (sessionPublicId == null || sessionPublicId.isBlank()) {
            throw new RefusedException("SESSION_REQUIRED", 422, "Access is requested from the session you hold with "
                    + "the person: send the sessionId edrak.relationship_open gave you.", "Send sessionId.");
        }
        var session = sessions.findByPublicId(sessionPublicId.strip()).orElse(null);
        if (session == null || session.getAgentId() == null || caller.agentId() == null
                || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("SESSION_NOT_YOURS", 422, sessionPublicId.strip() + " is not one of your "
                    + "sessions.", "Ask from your own session with the person.");
        }
        if (!REQUESTERS.contains(session.getAgentClass())) {
            throw new RefusedException("ACCESS_REQUEST_NOT_FROM_THIS_CLASS", 403, session.getPublicId() + " is a "
                    + session.getAgentClass() + " session: only an agent that talks to people for ISC (ENTERPRISE_AGENT "
                    + "such as Labeeb, BUSINESS_AGENT such as Nawaar) asks access for them.", null);
        }
        requireChannel(channel);
        var hmac = handles.hmac(ChannelHandles.agentKey(caller), userId);
        if (hmac == null) {
            throw new RefusedException("INVALID_USER_ID", 422, "userId is not an identifier EdrakQi takes: it is "
                    + "blank, longer than 200 characters, or a phone number.", "Send your own stable identifier of the "
                    + "person, such as the UUID you keep for them, never their number.");
        }
        var hint = ChannelHandles.hint(hmac);
        var name = displayName == null ? "" : displayName.strip();
        if (name.isEmpty() || name.length() > 200) {
            throw new RefusedException("DISPLAY_NAME_REQUIRED", 422, "Name the person as they call themselves "
                    + "(at most 200 characters).", "Send displayName.");
        }
        var why = reason == null || reason.isBlank() ? null : clip(reason.strip(), 2000);
        // One request per identifier at a time, whatever two calls race: the idempotency below is read under this lock.
        jdbc.queryForObject("select count(*) from (select pg_advisory_xact_lock(hashtext(?))) l", Long.class,
                "access:" + hmac);

        var detail = new LinkedHashMap<String, Object>();
        detail.put("channel", CHANNEL_WHATSAPP);
        detail.put("handleHint", hint);
        detail.put("displayName", name);
        detail.put("session", session.getPublicId());
        detail.put("agentClass", session.getAgentClass().name());
        if (linked(hmac)) {
            audit.recordAllowed(caller, ACTION_ALREADY_HAS_ACCESS, OBJECT_ACCESS_REQUEST, null, null, null, detail);
            return new Requested("ALREADY_HAS_ACCESS", null, "Your identifier of this person is already linked to an "
                    + "EdrakQi account: they sign in to the console as themselves. Nothing was created.");
        }
        var open = jdbc.query("select " + COLUMNS + " from access_request where handle_hmac = ? and channel = ? and "
                        + "(state = 'PROPOSED' or (state = 'APPROVED' and activated_at is null)) order by created_at desc limit 1",
                ROW, hmac, CHANNEL_WHATSAPP);
        if (!open.isEmpty()) {
            var r = open.getFirst();
            detail.put("state", r.state());
            audit.recordAllowed(caller, ACTION_REQUEST_REPEATED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
            return new Requested(r.state(), r.publicId(), "PROPOSED".equals(r.state())
                    ? "Already asked; a person at ISC decides. If granted, an ACCESS_GRANTED event reaches the session "
                    + "that asked; then call edrak.get_access_link from it for the link."
                    : "Already granted: call edrak.get_access_link from the session that asked for the activation "
                    + "link.");
        }
        var id = UUID.randomUUID();
        var publicId = PublicIds.format(PREFIX, jdbc.queryForObject("select nextval('access_request_seq')", Long.class));
        var now = clock.instant();
        jdbc.update("""
                insert into access_request (id, public_id, state, channel, handle_hmac, handle_hint, display_name, reason,
                    requested_by_agent, agent_class, session_public_id, created_at)
                values (?, ?, 'PROPOSED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, publicId, CHANNEL_WHATSAPP, hmac, hint, name, why, caller.agentId(),
                session.getAgentClass().name(), session.getPublicId(), Timestamp.from(now));
        if (why != null) {
            detail.put("reason", why);
        }
        audit.recordAllowed(caller, ACTION_REQUESTED, OBJECT_ACCESS_REQUEST, id, publicId, null, detail);
        log.info("{}: {} asked access for {} (ref {}) from {}", publicId, caller.agentId(), name, hint,
                session.getPublicId());
        return new Requested("PROPOSED", publicId, "Asked. A person at ISC decides; you will be told in this session. "
                + "If granted, an ACCESS_GRANTED event arrives here: then call edrak.get_access_link with its "
                + "requestId for the single-use activation link, and send it to that person only. Never send or ask "
                + "for a password.");
    }

    // ---- 2. a person reads and decides ------------------------------------------

    /** Whether this caller may decide access requests: a person holding edrak.admin, or a Knowledge Office validator. */
    public static boolean mayApprove(CallerIdentity caller) {
        return caller != null && !caller.isAgent()
                && (caller.hasScope(SCOPE_ADMIN) || (KNOWLEDGE_OFFICE.equalsIgnoreCase(caller.function())
                && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)));
    }

    @Transactional(readOnly = true)
    public List<View> list(CallerIdentity caller, String state) {
        requireApprover(caller, "read access requests");
        var filter = state == null || state.isBlank() ? null : state.strip().toUpperCase(Locale.ROOT);
        if (filter != null && !Set.of("PROPOSED", "APPROVED", "DECLINED", "ACTIVATED").contains(filter)) {
            throw new RefusedException("UNKNOWN_STATE", 400, "«" + state + "» is not a state of an access request.",
                    "Use PROPOSED, APPROVED, DECLINED or ACTIVATED.");
        }
        var rows = filter == null
                ? jdbc.query("select " + COLUMNS + " from access_request order by created_at desc limit 500", ROW)
                : jdbc.query("select " + COLUMNS + " from access_request where state = ? order by created_at desc limit 500",
                ROW, filter);
        audit.recordRead(caller, ACTION_READ, OBJECT_ACCESS_REQUEST, null, null, null,
                Map.of("state", filter == null ? "ALL" : filter, "count", rows.size()));
        return rows.stream().map(Row::view).toList();
    }

    @Transactional(readOnly = true)
    public View get(CallerIdentity caller, String publicId) {
        requireApprover(caller, "read access requests");
        var r = find(publicId);
        audit.recordRead(caller, ACTION_READ, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, Map.of("state", r.state()));
        return r.view();
    }

    /** The PROPOSED requests for "What needs you": none for a caller who may not decide them, nor while switched off. */
    @Transactional(readOnly = true)
    public List<View> awaiting(CallerIdentity caller) {
        if (!enabled() || !mayApprove(caller)) {
            return List.of();
        }
        return jdbc.query("select " + COLUMNS + " from access_request where state = 'PROPOSED' order by created_at", ROW)
                .stream().map(Row::view).toList();
    }

    /**
     * Grants the access (decision 8): the account and the channel link, in one transaction, and the agent told. The
     * account is created first; if the transaction then rolls back, the account is removed again, so a failed
     * approval leaves no person in the realm without a record here.
     */
    @Transactional
    public Granted approve(CallerIdentity caller, String publicId, String username, String functionCode,
                           String clearance) {
        requireApprover(caller, "grant access");
        if (!accounts.configured()) {
            throw KeycloakAccounts.notConfigured();
        }
        var r = lock(publicId);
        if (!"PROPOSED".equals(r.state())) {
            throw new RefusedException("ACCESS_REQUEST_DECIDED", 409, r.publicId() + " is " + r.state()
                    + ": it was decided already.", "APPROVED and not yet activated: reissue its link instead.");
        }
        var user = username(username, suggestUsername(r.displayName(), r.handleHint()));
        var fn = function(functionCode);
        var granted = clearance(clearance);
        if (!caller.clearance().isAtLeastAsSensitiveAs(granted)) {
            audit.recordDenied(caller, ACTION_GRANTED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null,
                    Map.of("clearance", granted.name(), "approverClearance", caller.clearance().name()));
            throw new RefusedException("CLEARANCE_ABOVE_YOURS", 403, "You hold " + caller.clearance() + ": you cannot "
                    + "grant " + granted + ".", "Grant " + caller.clearance() + " or lower, or ask a person cleared for "
                    + granted + ".");
        }
        if (linked(r.handleHmac())) {
            throw new RefusedException("ALREADY_HAS_ACCESS", 409, "The person of " + r.publicId() + " (ref "
                    + r.handleHint() + ") was linked to a person's account since it was asked.",
                    "Decline it: the person signs in as themselves.");
        }
        var idpUserId = accounts.create(user, r.displayName(), fn, granted);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        accounts.delete(idpUserId);
                    }
                }
            });
        }
        var now = clock.instant();
        // No link yet: the requesting agent fetches it with edrak.get_access_link, so it is never written to the
        // session's log, where anyone who reads the conversation could take it.
        jdbc.update("""
                update access_request set state = 'APPROVED', decided_by = ?, decided_at = ?, username = ?,
                    function_code = ?, clearance = ?, idp_user_id = ?, activation_hash = null,
                    activation_expires_at = null
                where id = ?
                """, caller.subject(), Timestamp.from(now), user, fn, granted.name(), idpUserId, r.id());
        // The identifier is the one the request came with, so the link stands at once (decision 8).
        jdbc.update("""
                insert into person_channel_link (id, person_sub, person_name, function_code, clearance, channel,
                    handle_hmac, handle_hint, linked_via, agent_id, linked_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), idpUserId, r.displayName(), fn, granted.name(), r.channel(), r.handleHmac(),
                r.handleHint(), LINKED_VIA, r.requestedByAgent(), Timestamp.from(now));
        var delivered = tell(r, user);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("username", user);
        detail.put("function", fn);
        detail.put("clearance", granted.name());
        detail.put("idpUserId", idpUserId);
        detail.put("handleHint", r.handleHint());
        detail.put("session", r.sessionPublicId());
        detail.put("delivered", delivered);
        audit.recordAllowed(caller, ACTION_GRANTED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
        log.info("{}: access granted by {} as {} ({}, {}); link {}", r.publicId(), caller.subject(), user, fn, granted,
                delivered ? "the agent told in " + r.sessionPublicId() : "not delivered: the session is closed");
        var after = find(r.publicId()).view();
        return delivered
                ? new Granted(after, true, null, null, "The account is created. " + r.requestedByAgent() + " is told "
                + "in " + r.sessionPublicId() + " and fetches the single-use activation link itself, to send to the "
                + "person; the link is never written to the conversation.")
                : new Granted(after, false, null, null, "The account is created, but " + r.sessionPublicId()
                + " is closed, so the link could not be sent through the agent. Reissue it: the new link is shown "
                + "to you once, to pass to the person yourself.");
    }

    /**
     * A person added in the console, with no agent asking first (ADR-085): the account is created in the identity
     * provider with no password, the grant recorded as APPROVED on the channel CONSOLE, and the single-use
     * activation link answered to the person who added them, this once, to pass on themselves. As with an approval,
     * a transaction that rolls back removes the account again.
     *
     * <p>Only a person who may confirm gives that to someone else: {@code mayConfirm} asks for {@code edrak.validate}.
     */
    @Transactional
    public Granted add(CallerIdentity caller, String username, String displayName, String email, String functionCode,
                       String clearance, boolean mayConfirm, String reason) {
        return add(caller, username, displayName, email, functionCode, clearance, mayConfirm, reason, null);
    }

    /**
     * As above, and the wire of the agents named, when {@code wireAccess} asks for it (ADR-092): granted to the new
     * account in the same transaction, so a refused grant adds nobody, and audited on its own as every grant is.
     */
    @Transactional
    public Granted add(CallerIdentity caller, String username, String displayName, String email, String functionCode,
                       String clearance, boolean mayConfirm, String reason, WireAccessAsked wireAccess) {
        requireApprover(caller, "give a person access");
        if (wireAccess != null && wireAccess.asks()) {
            // Refused before the account exists, so a grant that cannot be
            // made never leaves a person in the realm behind it.
            wireAccess.check();
        }
        if (!accounts.configured()) {
            throw KeycloakAccounts.notConfigured();
        }
        var name = displayName == null ? "" : displayName.strip();
        if (name.isEmpty() || name.length() > 200) {
            throw new RefusedException("DISPLAY_NAME_REQUIRED", 422, "Name the person as they call themselves "
                    + "(at most 200 characters).", "Send displayName.");
        }
        var user = username(username, suggestUsername(name, null));
        var mail = email == null || email.isBlank() ? null : email.strip();
        if (mail != null && (mail.length() > 254 || !EMAIL.matcher(mail).matches())) {
            throw new RefusedException("EMAIL_INVALID", 422, "«" + mail + "» is not an email address.",
                    "Send it as name@example.com, or leave it out.");
        }
        var fn = function(functionCode);
        var granted = clearance(clearance);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("username", user);
        detail.put("function", fn);
        detail.put("clearance", granted.name());
        detail.put("mayConfirm", mayConfirm);
        if (!caller.clearance().isAtLeastAsSensitiveAs(granted)) {
            detail.put("approverClearance", caller.clearance().name());
            audit.recordDenied(caller, ACTION_ADDED, OBJECT_ACCESS_REQUEST, null, null, null, detail);
            throw new RefusedException("CLEARANCE_ABOVE_YOURS", 403, "You hold " + caller.clearance() + ": you cannot "
                    + "grant " + granted + ".", "Grant " + caller.clearance() + " or lower, or ask a person cleared for "
                    + granted + ".");
        }
        if (mayConfirm && !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_ADDED, OBJECT_ACCESS_REQUEST, null, null, null, detail);
            throw new RefusedException("MAY_CONFIRM_NOT_YOURS", 403, "You do not confirm records yourself "
                    + "(edrak.validate), so you cannot let someone else confirm them.",
                    "Add them without it, or ask a validator to add them.");
        }
        var idpUserId = accounts.create(user, name, mail, fn, granted, mayConfirm);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        accounts.delete(idpUserId);
                    }
                }
            });
        }
        var id = UUID.randomUUID();
        var publicId = PublicIds.format(PREFIX, jdbc.queryForObject("select nextval('access_request_seq')", Long.class));
        var now = clock.instant();
        var token = ChannelHandles.token();
        var expires = now.plus(properties.activationTtl());
        var why = reason == null || reason.isBlank() ? null : clip(reason.strip(), 2000);
        jdbc.update("""
                insert into access_request (id, public_id, state, channel, display_name, reason, created_at, decided_by,
                    decided_at, username, function_code, clearance, idp_user_id, activation_hash, activation_expires_at,
                    email, may_confirm)
                values (?, ?, 'APPROVED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, publicId, CHANNEL_CONSOLE, name, why, Timestamp.from(now), caller.subject(), Timestamp.from(now),
                user, fn, granted.name(), idpUserId, ChannelHandles.sha256(token), Timestamp.from(expires), mail,
                mayConfirm);
        detail.put("idpUserId", idpUserId);
        detail.put("displayName", name);
        detail.put("expiresAt", expires.toString());
        if (why != null) {
            detail.put("reason", why);
        }
        audit.recordAllowed(caller, ACTION_ADDED, OBJECT_ACCESS_REQUEST, id, publicId, null, detail);
        if (wireAccess != null && wireAccess.asks()) {
            wire.grant(caller, idpUserId, name, wireAccess.everyAgentAsked(), wireAccess.agents(),
                    wireAccess.reason());
        }
        log.info("{}: {} added in the console by {} ({}, {}{})", publicId, user, caller.subject(), fn, granted,
                mayConfirm ? ", may confirm" : "");
        return new Granted(find(publicId).view(), false, link(token), expires, "The account is created with no "
                + "password. Pass this link to " + name + " yourself, on a channel you trust: it is shown this once "
                + "and works once, and on it they choose their own password. Never send a password.");
    }

    @Transactional
    public View decline(CallerIdentity caller, String publicId, String reason) {
        requireApprover(caller, "decline access");
        var r = lock(publicId);
        if (!"PROPOSED".equals(r.state())) {
            throw new RefusedException("ACCESS_REQUEST_DECIDED", 409, r.publicId() + " is " + r.state()
                    + ": it was decided already.", null);
        }
        if (reason == null || reason.isBlank()) {
            throw new RefusedException("REASON_REQUIRED", 422, "A decline says why.", "Send reason.");
        }
        var why = clip(reason.strip(), 2000);
        var now = clock.instant();
        jdbc.update("update access_request set state = 'DECLINED', decided_by = ?, decided_at = ?, decision_reason = ? "
                + "where id = ?", caller.subject(), Timestamp.from(now), why, r.id());
        audit.recordAllowed(caller, ACTION_DECLINED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null,
                Map.of("reason", why, "handleHint", r.handleHint(), "session", String.valueOf(r.sessionPublicId())));
        return find(r.publicId()).view();
    }

    /**
     * A new activation link, voiding the last (decision 9): only for a grant not yet activated. While the requesting
     * session is open, the current link is voided and the agent is told again, to fetch a fresh one with
     * {@code edrak.get_access_link}; nothing is answered here. Once that session has closed, the link is generated
     * and answered to the approver, this once, and never kept anywhere but as its hash.
     */
    @Transactional
    public Granted reissue(CallerIdentity caller, String publicId) {
        requireApprover(caller, "reissue an activation link");
        var r = lock(publicId);
        if (!"APPROVED".equals(r.state()) || r.activatedAt() != null) {
            throw new RefusedException("ACCESS_NOT_AWAITING_ACTIVATION", 409, r.publicId() + " is " + r.state()
                    + ": only a grant not yet activated has a link to reissue.", null);
        }
        if (open(r)) {
            jdbc.update("update access_request set activation_hash = null, activation_expires_at = null where id = ?",
                    r.id());
            tell(r, r.username());
            audit.recordAllowed(caller, ACTION_LINK_REISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null,
                    Map.of("delivered", true, "session", String.valueOf(r.sessionPublicId())));
            return new Granted(find(r.publicId()).view(), true, null, null, "The last link no longer works; "
                    + r.requestedByAgent() + " is told in " + r.sessionPublicId() + " to fetch a fresh one.");
        }
        var token = ChannelHandles.token();
        var expires = clock.instant().plus(properties.activationTtl());
        jdbc.update("update access_request set activation_hash = ?, activation_expires_at = ? where id = ?",
                ChannelHandles.sha256(token), Timestamp.from(expires), r.id());
        audit.recordAllowed(caller, ACTION_LINK_REISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null,
                Map.of("delivered", false, "session", String.valueOf(r.sessionPublicId()),
                        "expiresAt", expires.toString()));
        return new Granted(find(r.publicId()).view(), false, link(token), expires, "The session that asked is "
                + "closed, so this link is yours to pass to the person yourself, on a channel you trust. It is shown "
                + "this once and works once; the last one no longer works.");
    }

    /**
     * The activation link, to the agent that asked, from the session it asked in (decision 8): a new one on every
     * call, voiding the last. Answered once and kept only as its hash; the audit never holds it.
     */
    @Transactional
    public AccessLink issueLink(CallerIdentity caller, String sessionPublicId, String publicId) {
        if (!enabled()) {
            throw AccessRequestController.notEnabled();
        }
        var r = lock(publicId);
        var session = sessionPublicId == null ? "" : sessionPublicId.strip();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("session", session);
        detail.put("requestedBy", r.requestedByAgent());
        if (caller == null || !caller.isAgent() || caller.agentId() == null
                || !caller.agentId().equalsIgnoreCase(r.requestedByAgent())) {
            audit.recordDenied(caller, ACTION_LINK_ISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
            throw new RefusedException("ACCESS_LINK_NOT_YOURS", 403, r.publicId() + " was asked by another agent: "
                    + "only the agent that asked receives its link.", null);
        }
        if (!session.equals(r.sessionPublicId())) {
            audit.recordDenied(caller, ACTION_LINK_ISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
            throw new RefusedException("ACCESS_LINK_WRONG_SESSION", 403, r.publicId() + " was asked from "
                    + r.sessionPublicId() + ": its link is given only in that session.",
                    "Call it from the session the request came from.");
        }
        if (!"APPROVED".equals(r.state()) || r.activatedAt() != null) {
            detail.put("state", r.state());
            audit.recordDenied(caller, ACTION_LINK_ISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
            throw new RefusedException("ACCESS_NOT_AWAITING_ACTIVATION", 409, r.publicId() + " is " + r.state()
                    + ": only a grant not yet activated has a link.", "PROPOSED: wait for ACCESS_GRANTED.");
        }
        var token = ChannelHandles.token();
        var expires = clock.instant().plus(properties.activationTtl());
        jdbc.update("update access_request set activation_hash = ?, activation_expires_at = ? where id = ?",
                ChannelHandles.sha256(token), Timestamp.from(expires), r.id());
        detail.put("expiresAt", expires.toString());
        audit.recordAllowed(caller, ACTION_LINK_ISSUED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
        return new AccessLink(r.publicId(), r.username(), link(token), expires, NOTE_SEND
                + " Calling again gives a new link and voids this one.");
    }

    // ---- 3. the person activates (decision 9) -------------------------------------

    @Transactional(readOnly = true)
    public Activation activation(String token) {
        var r = live(token, false);
        return new Activation(r.username(), r.displayName(), r.activationExpiresAt());
    }

    @Transactional
    public Activated activate(String token, String password) {
        var r = live(token, true);
        if (password == null || password.codePointCount(0, password.length()) < properties.minPasswordLength()) {
            throw new RefusedException("PASSWORD_TOO_SHORT", 422, "A password here is " + properties.minPasswordLength()
                    + " characters or more.", "Choose a longer password.");
        }
        if (!accounts.configured()) {
            throw KeycloakAccounts.notConfigured();
        }
        // Set in the identity provider before the record moves: if it refuses, the link still works.
        accounts.setPassword(r.idpUserId(), password);
        var now = clock.instant();
        jdbc.update("update access_request set state = 'ACTIVATED', activated_at = ?, activation_hash = null, "
                + "activation_expires_at = null where id = ?", Timestamp.from(now), r.id());
        var person = new CallerIdentity(r.idpUserId(), ActorType.HUMAN, null, r.functionCode(),
                Classification.valueOf(r.clearance()), Set.of());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("username", r.username());
        detail.put("channel", r.channel());
        if (r.handleHint() != null) {
            detail.put("handleHint", r.handleHint());
        }
        audit.recordAllowed(person, ACTION_ACTIVATED, OBJECT_ACCESS_REQUEST, r.id(), r.publicId(), null, detail);
        return new Activated(r.username(), "ACTIVATED", "Your password is set. Sign in to the EdrakQi console as "
                + r.username() + ".");
    }

    // ---- helpers ------------------------------------------------------------------

    /**
     * The grant an activation token stands for, or one 404 for an unknown, used and expired token alike: the page must
     * not tell a guesser which tokens once existed.
     */
    private Row live(String token, boolean forUpdate) {
        if (!enabled() || token == null || token.isBlank() || token.length() > 128) {
            throw activationNotFound();
        }
        var rows = jdbc.query("select " + COLUMNS + " from access_request where activation_hash = ? and state = 'APPROVED'"
                + (forUpdate ? " for update" : ""), ROW, ChannelHandles.sha256(token));
        if (rows.isEmpty()) {
            throw activationNotFound();
        }
        var r = rows.getFirst();
        if (r.activationExpiresAt() == null || !r.activationExpiresAt().isAfter(clock.instant())
                || !ChannelHandles.same(r.activationHash(), ChannelHandles.sha256(token))) {
            throw activationNotFound();
        }
        return r;
    }

    static RefusedException activationNotFound() {
        return new RefusedException("ACTIVATION_NOT_FOUND", 404, "This activation link does not work: it may have "
                + "been used already, or have expired.", "Ask the person who gave you access for a new link.");
    }

    /** Whether the requesting session is still open, so its agent can be told and can fetch the link. */
    private boolean open(Row r) {
        var session = r.sessionPublicId() == null ? null : sessions.findByPublicId(r.sessionPublicId()).orElse(null);
        return session != null && session.getState().isOpen();
    }

    /**
     * The ACCESS_GRANTED event in the requesting session, when it is still open; false when it cannot be sent. It
     * carries no link: the agent fetches that with edrak.get_access_link, so the log never holds one.
     */
    private boolean tell(Row r, String username) {
        if (!open(r)) {
            return false;
        }
        var payload = new LinkedHashMap<String, Object>();
        payload.put("requestId", r.publicId());
        payload.put("username", username);
        payload.put("handleHint", r.handleHint());
        payload.put("note", NOTE_FETCH);
        speaker.speak(r.sessionPublicId(), SessionEventType.ACCESS_GRANTED, payload, r.publicId(), List.of());
        return true;
    }

    private String link(String token) {
        var base = properties.consoleUrl() == null ? "" : properties.consoleUrl().strip();
        if (!base.isEmpty() && !base.endsWith("/")) {
            base = base + "/";
        }
        return base + "#activate/" + token;
    }

    private boolean linked(String hmac) {
        var n = jdbc.queryForObject("select count(*) from person_channel_link where channel = ? and handle_hmac = ? "
                + "and revoked_at is null", Integer.class, CHANNEL_WHATSAPP, hmac);
        return n != null && n > 0;
    }

    // ---- 4. the wire of named agents (ADR-092) -------------------------------------

    /**
     * The wire asked for a person, as the forms send it: nothing, these agents, or every agent, with the reason.
     * {@code everyAgent} null or false and no agents asks for nothing.
     */
    public record WireAccessAsked(Boolean everyAgent, List<String> agents, String reason) {

        boolean asks() {
            return Boolean.TRUE.equals(everyAgent) || (agents != null && agents.stream()
                    .anyMatch(a -> a != null && !a.isBlank()));
        }

        boolean everyAgentAsked() {
            return Boolean.TRUE.equals(everyAgent);
        }

        /** The checks a grant makes that need no person yet: a reason, and agents the wire can name. */
        void check() {
            if (reason == null || reason.isBlank()) {
                throw new RefusedException("REASON_REQUIRED", 422, "Say why this person reads the wire of these "
                        + "agents; the reason is kept in the audit.", "Send wireAccess.reason.");
            }
            if (!everyAgentAsked()) {
                WireAccess.normalised(agents);
            }
        }
    }

    /** A person's reading of the wire, as People shows it; {@code grant} is null when they hold none. */
    public record PersonWireAccess(String requestId, String username, WireAccess.WireGrant grant) {
    }

    @Transactional(readOnly = true)
    public PersonWireAccess wireAccess(CallerIdentity caller, String publicId) {
        requireApprover(caller, "read who reads the wire");
        var r = find(publicId);
        return new PersonWireAccess(r.publicId(), r.username(),
                r.idpUserId() == null ? null : wire.liveFor(r.idpUserId()).orElse(null));
    }

    /** Gives a person the wire of these agents, or every agent, or changes what they hold; a reason is required. */
    @Transactional
    public PersonWireAccess giveWire(CallerIdentity caller, String publicId, WireAccessAsked asked) {
        requireApprover(caller, "give a person the wire");
        var r = find(publicId);
        var a = asked == null ? new WireAccessAsked(null, null, null) : asked;
        var grant = wire.grant(caller, account(r), r.displayName(), a.everyAgentAsked(), a.agents(), a.reason());
        return new PersonWireAccess(r.publicId(), r.username(), grant);
    }

    /** Takes the wire back; the person's open streams of it close, and their next reading is refused. */
    @Transactional
    public PersonWireAccess takeWireBack(CallerIdentity caller, String publicId, String reason) {
        requireApprover(caller, "take the wire back");
        var r = find(publicId);
        if (r.idpUserId() != null) {
            wire.revoke(caller, r.idpUserId(), reason);
        }
        return new PersonWireAccess(r.publicId(), r.username(), null);
    }

    /** The subject a person signs in with: their account in the identity provider, once they have been let in. */
    private static String account(Row r) {
        if (r.idpUserId() == null || !("APPROVED".equals(r.state()) || "ACTIVATED".equals(r.state()))) {
            throw new RefusedException("NO_ACCOUNT_YET", 409, r.publicId() + " has no account yet: the wire is "
                    + "given to a person who has been let in.", "Approve their access first.");
        }
        return r.idpUserId();
    }

    private void requireApprover(CallerIdentity caller, String what) {
        if (!mayApprove(caller)) {
            throw new RefusedException("NOT_AN_ACCESS_APPROVER", 403, "Only a person holding edrak.admin, or a "
                    + "Knowledge Office validator, may " + what + "; agents never grant access.", null);
        }
    }

    private static void requireChannel(String channel) {
        if (channel == null || !CHANNEL_WHATSAPP.equalsIgnoreCase(channel.strip())) {
            throw new RefusedException("CHANNEL_UNSUPPORTED", 422, "«" + channel + "» is not a channel EdrakQi links: "
                    + "WHATSAPP is the only one.", "Send channel WHATSAPP.");
        }
    }

    private static String username(String username, String suggestion) {
        var user = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(user).matches()) {
            throw new RefusedException("USERNAME_INVALID", 422, "«" + (username == null ? "" : username.strip())
                    + "» is not a username: 3 to 60 lower-case letters, digits, '.', '_' or '-', starting with a "
                    + "letter or a digit.", "Choose a username such as " + suggestion + ".");
        }
        return user;
    }

    private static String function(String functionCode) {
        var fn = functionCode == null ? "" : functionCode.strip().toUpperCase(Locale.ROOT);
        if (!FUNCTION.matcher(fn).matches()) {
            throw new RefusedException("FUNCTION_INVALID", 422, "«" + (functionCode == null ? "" : functionCode)
                    + "» is not a function code.", "Choose the function the person acts for, e.g. MERCHANT_OPERATIONS.");
        }
        return fn;
    }

    private static Classification clearance(String clearance) {
        try {
            return Classification.valueOf(clearance == null ? "" : clearance.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new RefusedException("CLEARANCE_INVALID", 422, "«" + clearance + "» is not a clearance.",
                    "Choose PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED.");
        }
    }

    /** A username to offer the approver: the display name in plain ASCII when it has some, else {@code user-<hint>}. */
    public static String suggestUsername(String displayName, String hint) {
        var ascii = java.text.Normalizer.normalize(displayName == null ? "" : displayName, java.text.Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", ".").replaceAll("^\\.+|\\.+$", "");
        if (ascii.length() > 40) {
            ascii = ascii.substring(0, 40).replaceAll("\\.+$", "");
        }
        return USERNAME.matcher(ascii).matches() ? ascii : "user-" + (hint == null || hint.isBlank() ? "new" : hint.toLowerCase(Locale.ROOT));
    }

    private Row find(String publicId) {
        var rows = jdbc.query("select " + COLUMNS + " from access_request where public_id = ?", ROW,
                publicId == null ? "" : publicId.strip());
        if (rows.isEmpty()) {
            throw notFound(publicId);
        }
        return rows.getFirst();
    }

    private Row lock(String publicId) {
        var rows = jdbc.query("select " + COLUMNS + " from access_request where public_id = ? for update", ROW,
                publicId == null ? "" : publicId.strip());
        if (rows.isEmpty()) {
            throw notFound(publicId);
        }
        return rows.getFirst();
    }

    private static RefusedException notFound(String publicId) {
        return new RefusedException("ACCESS_REQUEST_NOT_FOUND", 404, "No access request " + publicId + ".", null);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static final String COLUMNS = "id, public_id, state, channel, handle_hmac, handle_hint, display_name, "
            + "reason, requested_by_agent, agent_class, session_public_id, created_at, decided_by, decided_at, "
            + "decision_reason, username, function_code, clearance, idp_user_id, activation_hash, activation_expires_at, "
            + "activated_at, email, may_confirm";

    record Row(UUID id, String publicId, String state, String channel, String handleHmac, String handleHint,
               String displayName, String reason, String requestedByAgent, String agentClass, String sessionPublicId,
               Instant createdAt, String decidedBy, Instant decidedAt, String decisionReason, String username,
               String functionCode, String clearance, String idpUserId, String activationHash,
               Instant activationExpiresAt, Instant activatedAt, String email, boolean mayConfirm) {

        View view() {
            return new View(publicId, state, channel, handleHint, displayName, reason, requestedByAgent, agentClass,
                    sessionPublicId, createdAt, decidedBy, decidedAt, decisionReason, username, functionCode, clearance,
                    activatedAt == null ? activationExpiresAt : null, activatedAt, email, mayConfirm);
        }
    }

    private static final RowMapper<Row> ROW = (rs, n) -> new Row(rs.getObject("id", UUID.class),
            rs.getString("public_id"), rs.getString("state"), rs.getString("channel"), rs.getString("handle_hmac"),
            rs.getString("handle_hint"), rs.getString("display_name"), rs.getString("reason"),
            rs.getString("requested_by_agent"), rs.getString("agent_class"), rs.getString("session_public_id"),
            instant(rs.getTimestamp("created_at")), rs.getString("decided_by"), instant(rs.getTimestamp("decided_at")),
            rs.getString("decision_reason"), rs.getString("username"), rs.getString("function_code"),
            rs.getString("clearance"), rs.getString("idp_user_id"), rs.getString("activation_hash"),
            instant(rs.getTimestamp("activation_expires_at")), instant(rs.getTimestamp("activated_at")),
            rs.getString("email"), rs.getBoolean("may_confirm"));

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
