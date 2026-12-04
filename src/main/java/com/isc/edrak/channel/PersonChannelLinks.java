package com.isc.edrak.channel;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * A person's channel handles, linked to their identity-provider account (ADR-049 amendment 2, decisions 2 and 3).
 *
 * <p>Linking is proven from both sides: the signed-in person asks the console for a code, sends it through the
 * channel, and the agent on the other end hands it over with its own identifier of the sender. Holding the console
 * session and that conversation together is the proof, so the code is the only secret and is kept as a hash.
 *
 * <p>The agent's identifier never reaches the record, the audit or the log: only its keyed hash
 * ({@link ChannelHandles#hmac}) and a four-character reference. With channels off ({@link ChannelHandles#enabled()} false) every act here is refused and
 * {@link #resolve} finds nothing.
 */
@Service
public class PersonChannelLinks {

    public static final String CHANNEL_WHATSAPP = "WHATSAPP";
    public static final String VIA_CODE = "CODE";

    public static final String OBJECT_CHANNEL_LINK = "PERSON_CHANNEL_LINK";
    public static final String OBJECT_LINK_CODE = "PERSON_LINK_CODE";
    public static final String ACTION_CODE_ISSUED = "CHANNEL_LINK_CODE_ISSUED";
    public static final String ACTION_LINKED = "CHANNEL_LINKED";
    public static final String ACTION_UNLINKED = "CHANNEL_UNLINKED";
    public static final String ACTION_LINK_REFUSED = "CHANNEL_LINK_REFUSED";

    /** The window in which an agent's wrong codes are counted. */
    static final Duration ATTEMPT_WINDOW = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(PersonChannelLinks.class);

    private final JdbcTemplate jdbc;
    private final ChannelHandles handles;
    private final ChannelProperties properties;
    private final AuditService audit;
    private final Clock clock;

    /**
     * Wrong codes per agent, in memory. Six digits are a million guesses; five an hour per agent keeps a guess from
     * ever being worth making. Lost on restart, which costs an attacker an hour at most; a durable counter would be a
     * table for nothing better.
     */
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    public PersonChannelLinks(JdbcTemplate jdbc, ChannelHandles handles, ChannelProperties properties,
                              AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.handles = handles;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** One live link, as the person sees it: never the identifier, only a four-character reference and the agent. */
    public record Link(UUID id, String personSub, String personName, String functionCode, String clearance,
                       String channel, String handleHint, String linkedVia, String agentId, Instant linkedAt) {
    }

    /** A code just issued: shown to the person once, kept only as its hash. */
    public record IssuedCode(String code, Instant expiresAt) {
    }

    /** Why a code did not link. */
    public enum Refusal { INVALID_CODE, INVALID_USER_ID, ALREADY_LINKED, NOT_ENABLED, TOO_MANY_ATTEMPTS }

    /** What linking by code came to: the link, or the reason it was refused. */
    public record Linked(Link link, Refusal refusal) {
        public boolean linked() {
            return link != null;
        }
    }

    public boolean enabled() {
        return handles.enabled();
    }

    // ── the person's side ─────────────────────────────────────────────────

    /**
     * A fresh code for the signed-in person. The function and clearance are the person's as their sign-in carries
     * them now; the link holds them, so attribution names what the person is, not what an agent says they are.
     */
    @Transactional
    public IssuedCode issueCode(CallerIdentity person, String personName) {
        requirePerson(person);
        var now = clock.instant();
        var code = ChannelHandles.code();
        var id = UUID.randomUUID();
        var expires = now.plus(properties.codeTtl());
        jdbc.update("insert into person_link_code (id, person_sub, person_name, function_code, clearance, code_hash, "
                        + "created_at, expires_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                id, person.subject(), cut(personName, 200), person.function(), clearanceOf(person),
                ChannelHandles.sha256(code), Timestamp.from(now), Timestamp.from(expires));
        audit.recordAllowed(person, ACTION_CODE_ISSUED, OBJECT_LINK_CODE, id, null, null,
                Map.of("expiresAt", expires.toString()));
        return new IssuedCode(code, expires);
    }

    /** The person's live links, newest first. */
    public List<Link> linksOf(CallerIdentity person) {
        requirePerson(person);
        return jdbc.query("select * from person_channel_link where person_sub = ? and revoked_at is null "
                + "order by linked_at desc", LINK, person.subject());
    }

    /** Removes one of the person's own links; another person's is not found, exactly as one that never existed. */
    @Transactional
    public boolean revoke(CallerIdentity person, UUID linkId) {
        requirePerson(person);
        var link = jdbc.query("select * from person_channel_link where id = ? and person_sub = ? and revoked_at is null "
                + "for update", LINK, linkId, person.subject()).stream().findFirst();
        if (link.isEmpty()) {
            return false;
        }
        jdbc.update("update person_channel_link set revoked_at = ?, revoked_by = ? where id = ?",
                Timestamp.from(clock.instant()), person.subject(), linkId);
        audit.recordAllowed(person, ACTION_UNLINKED, OBJECT_CHANNEL_LINK, linkId, null, null,
                Map.of("channel", link.get().channel(), "hint", link.get().handleHint()));
        log.info("Channel link {} ({} ref {}) removed by its person", linkId, link.get().channel(), link.get().handleHint());
        return true;
    }

    /**
     * Brings the person's live links up to their sign-in: the function and clearance an attributed turn carries
     * follow the person whenever they use the console (decision 4), never the agent's word.
     */
    @Transactional
    public int refresh(CallerIdentity person, String personName) {
        if (!enabled() || person == null || person.isAgent()) {
            return 0;
        }
        // Typed casts: a null name is a parameter Postgres cannot otherwise infer a type for.
        return jdbc.update("update person_channel_link set function_code = ?, clearance = ?, "
                        + "person_name = coalesce(cast(? as varchar), person_name), refreshed_at = ? "
                        + "where person_sub = ? and revoked_at is null "
                        + "and (function_code is distinct from cast(? as varchar) "
                        + "or clearance is distinct from cast(? as varchar) "
                        + "or (cast(? as varchar) is not null and person_name is distinct from cast(? as varchar)))",
                person.function(), clearanceOf(person), cut(personName, 200), Timestamp.from(clock.instant()),
                person.subject(), person.function(), clearanceOf(person), cut(personName, 200), cut(personName, 200));
    }

    // ── the agent's side ──────────────────────────────────────────────────

    /**
     * Links the agent's own identifier of the sender to the person who asked for {@code code}. A wrong code counts against the
     * agent; past {@link ChannelProperties#codeAttempts()} in an hour even a right one is refused until the hour has
     * passed. An identifier already linked to someone else stays theirs: the person must remove it first.
     */
    @Transactional
    public Linked linkByCode(CallerIdentity agent, String code, String channel, String userId) {
        if (!enabled()) {
            return new Linked(null, Refusal.NOT_ENABLED);
        }
        var agentKey = agentKey(agent);
        var hmac = handles.hmac(ChannelHandles.agentKey(agent), userId);
        var hint = ChannelHandles.hint(hmac);
        var now = clock.instant();
        if (tooMany(agentKey, now)) {
            refused(agent, Refusal.TOO_MANY_ATTEMPTS, hint, null);
            return new Linked(null, Refusal.TOO_MANY_ATTEMPTS);
        }
        var normalisedChannel = channel == null ? "" : channel.strip().toUpperCase(java.util.Locale.ROOT);
        var digits = codeOf(code);
        if (hmac == null) {
            // The agent's own mistake (a phone number, a blank id), not a guess at a code: it costs no attempt.
            refused(agent, Refusal.INVALID_USER_ID, hint, null);
            return new Linked(null, Refusal.INVALID_USER_ID);
        }
        if (!CHANNEL_WHATSAPP.equals(normalisedChannel) || !digits.matches("\\d{6}")) {
            failed(agentKey, now);
            refused(agent, Refusal.INVALID_CODE, hint, null);
            return new Linked(null, Refusal.INVALID_CODE);
        }
        var hash = ChannelHandles.sha256(digits);
        var found = jdbc.query("select id, person_sub, person_name, function_code, clearance, code_hash "
                        + "from person_link_code where code_hash = ? and used_at is null and expires_at > ? "
                        + "order by created_at desc limit 1 for update",
                (rs, n) -> new CodeRow(rs.getObject("id", UUID.class), rs.getString("person_sub"),
                        rs.getString("person_name"), rs.getString("function_code"), rs.getString("clearance"),
                        rs.getString("code_hash")),
                hash, Timestamp.from(now)).stream().findFirst();
        if (found.isEmpty() || !ChannelHandles.same(found.get().codeHash(), hash)) {
            failed(agentKey, now);
            refused(agent, Refusal.INVALID_CODE, hint, null);
            log.info("A link code from {} for ref {} matched no live code", agentKey, hint);
            return new Linked(null, Refusal.INVALID_CODE);
        }
        var row = found.get();
        var existing = resolve(normalisedChannel, hmac);
        if (existing.isPresent() && !existing.get().personSub().equals(row.personSub())) {
            // The code stays unspent: the person who asked for it may still link another identifier with it.
            refused(agent, Refusal.ALREADY_LINKED, hint, row.id());
            return new Linked(null, Refusal.ALREADY_LINKED);
        }
        jdbc.update("update person_link_code set used_at = ? where id = ?", Timestamp.from(now), row.id());
        if (existing.isPresent()) {
            // The same person sending a code again for an identifier already theirs: nothing new to record.
            return new Linked(existing.get(), null);
        }
        var link = new Link(UUID.randomUUID(), row.personSub(), row.personName(), row.functionCode(), row.clearance(),
                normalisedChannel, hint, VIA_CODE, agentKey, now);
        try {
            jdbc.update("insert into person_channel_link (id, person_sub, person_name, function_code, clearance, channel, "
                            + "handle_hmac, handle_hint, linked_via, agent_id, linked_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    link.id(), link.personSub(), link.personName(), link.functionCode(), link.clearance(), link.channel(),
                    hmac, hint, link.linkedVia(), agentKey, Timestamp.from(now));
        } catch (DuplicateKeyException raced) {
            // Another call linked the same identifier between our read and this write; its link stands.
            throw new IllegalStateException("The identifier (ref " + hint + ") was linked by another call at the same moment; "
                    + "send the code again.", raced);
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("channel", link.channel());
        detail.put("hint", hint);
        detail.put("person", link.personSub());
        detail.put("code", row.id().toString());
        audit.recordAllowed(agent, ACTION_LINKED, OBJECT_CHANNEL_LINK, link.id(), null, null, detail);
        log.info("Channel link {}: {} ref {} linked to {} by {}", link.id(), link.channel(), hint, link.personSub(), agentKey);
        return new Linked(link, null);
    }

    /** The live link of a hashed handle, if there is one; empty with channels off. */
    public Optional<Link> resolve(String channel, String hmac) {
        if (!enabled() || hmac == null || channel == null) {
            return Optional.empty();
        }
        return jdbc.query("select * from person_channel_link where channel = ? and handle_hmac = ? and revoked_at is null",
                LINK, channel.strip().toUpperCase(java.util.Locale.ROOT), hmac).stream().findFirst();
    }

    /**
     * Who spoke a relayed turn (decision 4).
     *
     * @param principalRef the person's {@code sub} when the handle is linked, else the handle's stable pseudonym
     * @param function     the function the link holds; null when unlinked, and the agent's word then stands
     */
    public record Speaker(String principalRef, String function, boolean linked) {
    }

    /**
     * The speaker of a HUMAN turn an agent relays with the sender's channel and the agent's own identifier of them.
     * Empty when channels are off, the channel is not one EdrakQi links, or the identifier is not one (blank, too
     * long, or a phone number): the turn is then recorded exactly as before. The identifier goes no further than
     * this call.
     */
    public Optional<Speaker> speaker(CallerIdentity agent, String channel, String userId) {
        if (!enabled() || agent == null || channel == null || userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        var c = channel.strip().toUpperCase(java.util.Locale.ROOT);
        if (!CHANNEL_WHATSAPP.equals(c)) {
            return Optional.empty();
        }
        var hmac = handles.hmac(ChannelHandles.agentKey(agent), userId);
        if (hmac == null) {
            return Optional.empty();
        }
        return Optional.of(resolve(c, hmac)
                .map(l -> new Speaker(l.personSub(), l.functionCode(), true))
                .orElseGet(() -> new Speaker(ChannelHandles.pseudonym(hmac), null, false)));
    }

    // ── internals ─────────────────────────────────────────────────────────

    private record CodeRow(UUID id, String personSub, String personName, String functionCode, String clearance,
                           String codeHash) {
    }

    private static final RowMapper<Link> LINK = (rs, n) -> new Link(rs.getObject("id", UUID.class),
            rs.getString("person_sub"), rs.getString("person_name"), rs.getString("function_code"),
            rs.getString("clearance"), rs.getString("channel"), rs.getString("handle_hint"), rs.getString("linked_via"),
            rs.getString("agent_id"), rs.getTimestamp("linked_at").toInstant());

    private void requirePerson(CallerIdentity person) {
        if (!enabled()) {
            throw ChannelRefusals.notEnabled();
        }
        if (person == null || person.isAgent()) {
            throw ChannelRefusals.peopleOnly();
        }
    }

    private boolean tooMany(String agentKey, Instant now) {
        var seen = failures.get(agentKey);
        if (seen == null) {
            return false;
        }
        synchronized (seen) {
            while (!seen.isEmpty() && seen.peekFirst().isBefore(now.minus(ATTEMPT_WINDOW))) {
                seen.pollFirst();
            }
            return seen.size() >= properties.codeAttempts();
        }
    }

    private void failed(String agentKey, Instant now) {
        var seen = failures.computeIfAbsent(agentKey, k -> new ArrayDeque<>());
        synchronized (seen) {
            seen.addLast(now);
        }
    }

    /** A refusal, audited in its own transaction so it survives whatever the call does next. Only the hint. */
    private void refused(CallerIdentity agent, Refusal why, String hint, UUID codeId) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", why.name());
        detail.put("hint", hint == null ? "" : hint);
        if (codeId != null) {
            detail.put("code", codeId.toString());
        }
        audit.recordDenied(agent, ACTION_LINK_REFUSED, OBJECT_CHANNEL_LINK, null, null, null, detail);
        if (why == Refusal.TOO_MANY_ATTEMPTS) {
            log.warn("Link codes from {} refused: {} wrong codes within the hour", agentKey(agent), properties.codeAttempts());
        }
    }

    /** The link keyword the console puts before the code, Arabic or English (channels/logic.js). */
    private static final Pattern LINK_WORD =
            Pattern.compile("^(?:\u0631\u0628\u0637|link)[\\s:\\-]*", Pattern.CASE_INSENSITIVE);

    /**
     * The 6 digits of what the agent passed on: the message as the console wrote it ({@code ربط 482 913}) or the bare
     * code, Arabic-Indic or Persian digits read as 0 to 9, spaces dropped. Anything else stays as it is and is a wrong code.
     */
    static String codeOf(String code) {
        if (code == null) {
            return "";
        }
        var rest = LINK_WORD.matcher(code.strip()).replaceFirst("");
        var out = new StringBuilder(rest.length());
        rest.codePoints().forEach(c -> {
            if (c >= 0x0660 && c <= 0x0669) {
                out.append((char) ('0' + c - 0x0660));
            } else if (c >= 0x06F0 && c <= 0x06F9) {
                out.append((char) ('0' + c - 0x06F0));
            } else if (!Character.isWhitespace(c)) {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }

    private static String agentKey(CallerIdentity agent) {
        return ChannelHandles.agentKey(agent);
    }

    private static String clearanceOf(CallerIdentity person) {
        return person.clearance() == null ? null : person.clearance().name();
    }

    private static String cut(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        var v = s.strip();
        return v.length() > max ? v.substring(0, max) : v;
    }
}
