package com.isc.edrak.channel;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.access.AgentRoleRegistry;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.AgentClass;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * One person across channels over MCP (ADR-049 amendment 2, decision 2): the agent's half of the link. The person
 * asked the console for a code and sent it through WhatsApp; Labeeb or Nawaar hands it over here with its own identifier of
 * the sender, never their number. A thin adapter: every rule is {@link PersonChannelLinks}'s.
 *
 * <p>Only the agents that speak to people through a channel may call it: Labeeb (ENTERPRISE_AGENT) and Nawaar
 * (BUSINESS_AGENT). Every refusal is an answer, never an error, so the agent can tell the person what to do.
 */
@Component
public class ChannelMcpTools {

    public static final String TOOL_LINK_CHANNEL = "edrak.link_channel";

    /** The classes that reach people through a channel. */
    static final Set<AgentClass> CHANNEL_AGENTS = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.BUSINESS_AGENT);

    /** Refused because the caller is not an agent that reaches people through a channel. */
    public static final String NOT_A_CHANNEL_AGENT = "NOT_A_CHANNEL_AGENT";

    private final PersonChannelLinks links;
    private final CallerIdentityResolver callerResolver;
    private final ObjectProvider<AgentRoleRegistry> roles;
    private final AuditService audit;

    public ChannelMcpTools(PersonChannelLinks links, CallerIdentityResolver callerResolver,
                           ObjectProvider<AgentRoleRegistry> roles, AuditService audit) {
        this.links = links;
        this.callerResolver = callerResolver;
        this.roles = roles;
        this.audit = audit;
    }

    /**
     * {@code linked} true: the agent's identifier now speaks for {@code person} (their display name), shown back as {@code hint}.
     * Otherwise {@code reason}: INVALID_CODE, INVALID_USER_ID, ALREADY_LINKED, NOT_ENABLED, TOO_MANY_ATTEMPTS or NOT_A_CHANNEL_AGENT,
     * and {@code note} says what to tell the person.
     */
    public record LinkResult(boolean linked,
                             @JsonProperty(required = false) String hint,
                             @JsonProperty(required = false) String person,
                             @JsonProperty(required = false) String reason,
                             @JsonProperty(required = false) String note) {
    }

    @McpTool(name = TOOL_LINK_CHANNEL,
            description = """
                    Link the person you are talking to on WhatsApp to their EdrakQi account. Call it when the \
                    person sends you the link message their EdrakQi console showed them (My channels → Link \
                    WhatsApp): the word ربط (or link) and 6 digits, and nothing else in the message. Only then: a \
                    bare 6-digit number is normal chat (a price, an order number), never a code, because every wrong \
                    code counts against you and too many within the hour stop every link you make. Pass the message \
                    or its 6 digits, channel WHATSAPP, and userId — your own \
                    stable, opaque identifier of the sender (the id you keep for them, such as a UUID), never their \
                    phone number: an identifier that reads as a phone number is refused as INVALID_USER_ID. The code \
                    is single use and lasts 10 minutes. From then on, send speakerChannel and speakerUserId (the \
                    same identifier) on every HUMAN turn of theirs you sync: EdrakQi attributes the turn to the \
                    person and their function, and they can read the conversation in the console. Linking says who \
                    spoke; it signs nothing — every confirmation stays the person's own, at the console. The answer \
                    is linked true with a four-character reference for the link and the person's name to greet them \
                    by, or linked false with reason: INVALID_CODE (wrong, used or expired: ask them for a new code \
                    from the console), INVALID_USER_ID (blank, over 200 characters, or a phone number: send your own \
                    identifier of them), ALREADY_LINKED (your identifier of them belongs to another account: its \
                    owner removes it in the console first), TOO_MANY_ATTEMPTS (too many wrong codes from you within \
                    the hour: wait), NOT_ENABLED (this EdrakQi does not link channels) or NOT_A_CHANNEL_AGENT (only \
                    Labeeb and Nawaar link channels). Never repeat the code back to anyone else.""")
    public LinkResult linkChannel(
            @McpToolParam(description = "The link message the person sent you (ربط and the 6 digits, Arabic or Latin digits), or just its 6 digits.", required = true)
            String code,
            @McpToolParam(description = "The channel the person wrote on: WHATSAPP.", required = true)
            String channel,
            @McpToolParam(description = "Your own stable, opaque identifier of the sender (the id you keep for them, "
                    + "such as a UUID), never their phone number. Send the same identifier as speakerUserId on their "
                    + "turns. EdrakQi keeps only a keyed hash of it, scoped to you.", required = true)
            String userId) {
        var caller = callerResolver.current();
        if (!links.enabled()) {
            return refusal(PersonChannelLinks.Refusal.NOT_ENABLED.name());
        }
        if (!mayLink(caller)) {
            audit.recordDenied(caller, PersonChannelLinks.ACTION_LINK_REFUSED, PersonChannelLinks.OBJECT_CHANNEL_LINK,
                    null, null, null, Map.of("reason", NOT_A_CHANNEL_AGENT));
            return refusal(NOT_A_CHANNEL_AGENT);
        }
        var outcome = links.linkByCode(caller, code, channel, userId);
        if (outcome.linked()) {
            var l = outcome.link();
            return new LinkResult(true, l.handleHint(), l.personName() == null ? l.personSub() : l.personName(), null,
                    "Linked. Send speakerChannel WHATSAPP and speakerUserId with this identifier on every HUMAN turn "
                            + "of theirs you sync.");
        }
        return refusal(outcome.refusal().name());
    }

    /** An agent of a channel class: the class EdrakQi assigned it, else the class its credential was issued with. */
    private boolean mayLink(CallerIdentity caller) {
        if (!caller.isAgent()) {
            return false;
        }
        var registry = roles.getIfAvailable();
        var assigned = registry == null ? null : registry.assignedClassOf(caller.agentId()).orElse(null);
        if (assigned != null) {
            return CHANNEL_AGENTS.contains(assigned);
        }
        var issued = callerResolver.currentAgentClaims().agentClass();
        if (issued == null) {
            return false;
        }
        try {
            return CHANNEL_AGENTS.contains(AgentClass.valueOf(issued.strip().toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    private static LinkResult refusal(String reason) {
        return new LinkResult(false, null, null, reason, switch (reason) {
            case "INVALID_CODE" -> "The code is wrong, used or expired. Ask the person for a new one from their EdrakQi console.";
            case "INVALID_USER_ID" -> "userId is blank, longer than 200 characters, or a phone number. Send your own stable identifier of the person, such as the UUID you keep for them.";
            case "ALREADY_LINKED" -> "Your identifier of this person is linked to another EdrakQi account; its owner removes it in the console first.";
            case "TOO_MANY_ATTEMPTS" -> "Too many wrong codes from you within the hour. Wait before sending another.";
            case "NOT_ENABLED" -> "This EdrakQi does not link channels.";
            default -> "Only Labeeb and Nawaar link a person's channel.";
        });
    }
}
