package com.isc.edrak.channel;

import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * A person's own channels and the conversations they held through them (ADR-049 amendment 2, decisions 2 and 6).
 *
 * <p>People only: an agent has no channel of its own and is refused here, whatever it holds. Every call refreshes the
 * person's links from their sign-in, so the function an attributed turn carries is the one the person holds today.
 * With channels off (no handle secret) every route answers 404.
 */
@RestController
@RequestMapping("/api/v1/me")
public class PersonChannelsController {

    private final PersonChannelLinks links;
    private final OwnConversations conversations;
    private final CallerIdentityResolver callerResolver;

    public PersonChannelsController(PersonChannelLinks links, OwnConversations conversations,
                                    CallerIdentityResolver callerResolver) {
        this.links = links;
        this.conversations = conversations;
        this.callerResolver = callerResolver;
    }

    /** A code to send to Labeeb or Nawaar: six digits, shown once, valid until {@code expiresAt}. */
    public record ChannelCodeResponse(String code, String expiresAt) {
    }

    /** One link, as a four-character reference and the agent it came through; never the agent's identifier. */
    public record ChannelLinkResponse(String id, String channel, String hint, String agent, String linkedVia,
                                      String linkedAt) {
        static ChannelLinkResponse from(PersonChannelLinks.Link l) {
            return new ChannelLinkResponse(l.id().toString(), l.channel(), l.handleHint(), l.agentId(), l.linkedVia(),
                    l.linkedAt().toString());
        }
    }

    public record OwnConversationResponse(String publicId, String agent, String openedAt, String lastActivityAt,
                                       int turnsByMe) {
        static OwnConversationResponse from(OwnConversations.Held c) {
            return new OwnConversationResponse(c.publicId(), c.agent(), c.openedAt().toString(),
                    c.lastActivityAt().toString(), c.turnsByMe());
        }
    }

    public record OwnTurnResponse(int sequence, String role, String text, String spokenAt, boolean mine) {
        static OwnTurnResponse from(OwnConversations.Turn t) {
            return new OwnTurnResponse(t.sequence(), t.role(), t.text(), t.spokenAt().toString(), t.mine());
        }
    }

    @PostMapping("/channels/code")
    public ChannelCodeResponse issueCode() {
        var person = person();
        var issued = links.issueCode(person, displayName());
        return new ChannelCodeResponse(issued.code(), issued.expiresAt().toString());
    }

    @GetMapping("/channels")
    public List<ChannelLinkResponse> channels() {
        return links.linksOf(person()).stream().map(ChannelLinkResponse::from).toList();
    }

    @DeleteMapping("/channels/{id}")
    public ResponseEntity<Void> remove(@PathVariable String id) {
        var person = person();
        UUID linkId;
        try {
            linkId = UUID.fromString(id.strip());
        } catch (IllegalArgumentException notAnId) {
            throw ChannelRefusals.linkNotFound(id);
        }
        if (!links.revoke(person, linkId)) {
            throw ChannelRefusals.linkNotFound(id);
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/conversations")
    public List<OwnConversationResponse> conversations() {
        return conversations.list(person()).stream().map(OwnConversationResponse::from).toList();
    }

    @GetMapping("/conversations/{sessionPublicId}")
    public List<OwnTurnResponse> conversation(@PathVariable String sessionPublicId) {
        return conversations.read(person(), sessionPublicId).stream().map(OwnTurnResponse::from).toList();
    }

    /** The signed-in person, refused when an agent; their links brought up to date with their sign-in first. */
    private CallerIdentity person() {
        var caller = callerResolver.current();
        if (!links.enabled()) {
            throw ChannelRefusals.notEnabled();
        }
        if (caller.isAgent()) {
            throw ChannelRefusals.peopleOnly();
        }
        links.refresh(caller, displayName());
        return caller;
    }

    /** The name the sign-in carries, for the agent to greet the person by; never asserted by anyone else. */
    private static String displayName() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
            for (var claim : List.of("name", "preferred_username")) {
                var v = token.getToken().getClaimAsString(claim);
                if (v != null && !v.isBlank()) {
                    return v.strip();
                }
            }
        }
        return null;
    }
}
