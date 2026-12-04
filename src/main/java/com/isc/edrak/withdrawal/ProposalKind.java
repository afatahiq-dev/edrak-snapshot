package com.isc.edrak.withdrawal;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.outbox.EventType;

import java.util.Locale;

/**
 * The six kinds of proposal an agent may withdraw on the person's word
 * (ADR-081, decisions 1 and 3), by the prefix of their public ids.
 *
 * <p>The name of each is also its outbox aggregate type, so the event that
 * proposed a version ({@code <KIND>_PROPOSED}) and the one that withdraws it
 * ({@code <KIND>_WITHDRAWN}) are named from it, and
 * {@code proposal_withdrawal.kind} holds it (V125).
 */
public enum ProposalKind {

    SERVICE("SVC-", "service"),
    TRANSACTION_PATTERN("TXP-", "transaction pattern"),
    SOLUTION("SOL-", "solution"),
    PAIN("PAIN-", "pain"),
    EXPERIENCE("EXP-", "experience"),
    /** Knowledge ids are {@code KN-…}; ADR-081 calls them KNO-, and either prefix is read. */
    KNOWLEDGE("KN-", "knowledge");

    private final String prefix;
    private final String noun;

    ProposalKind(String prefix, String noun) {
        this.prefix = prefix;
        this.noun = noun;
    }

    public String prefix() {
        return prefix;
    }

    public String noun() {
        return noun;
    }

    /** The outbox aggregate type its events carry. */
    public String aggregateType() {
        return name();
    }

    public EventType proposedEvent() {
        return EventType.valueOf(name() + "_PROPOSED");
    }

    public EventType withdrawnEvent() {
        return EventType.valueOf(name() + "_WITHDRAWN");
    }

    /** The audit action a withdrawal writes: {@code SERVICE_WITHDRAWN}, …, {@code KNOWLEDGE_WITHDRAWN}. */
    public String withdrawnAction() {
        return name() + "_WITHDRAWN";
    }

    /** The reference as stored: stripped, upper case, and a {@code KNO-} read as the {@code KN-} it names. */
    public static String normalise(String ref) {
        if (ref == null) {
            return null;
        }
        var r = ref.strip().toUpperCase(Locale.ROOT);
        return r.startsWith("KNO-") ? "KN-" + r.substring(4) : r;
    }

    /** The kind a reference names, or {@code NOT_WITHDRAWABLE} naming the field. */
    public static ProposalKind of(String ref) {
        var r = normalise(ref);
        if (r != null) {
            for (var k : values()) {
                if (r.startsWith(k.prefix)) {
                    return k;
                }
            }
        }
        throw new RefusedException("NOT_WITHDRAWABLE", 422, "«" + ref + "» is not a proposal an agent withdraws: "
                + "edrak.withdraw_proposal takes a SVC-, TXP-, SOL-, PAIN-, EXP- or KN- reference.",
                "Send the reference the propose tool gave you.", "ref");
    }
}
