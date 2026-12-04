package com.isc.edrak.session;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A recorded turn (§5.4). Immutable once recorded: the transcript is what was said. */
@Entity
@Table(name = "agent_session_turn")
public class AgentSessionTurn {

    @Id
    private UUID id;

    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;

    @Column(name = "sequence", nullable = false, updatable = false)
    private int sequence;

    @Column(name = "turn_ref", nullable = false, updatable = false, length = 160)
    private String turnRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, updatable = false, length = 16)
    private TurnRole role;

    @Column(name = "speaker_function", updatable = false, length = 64)
    private String speakerFunction;

    @Column(name = "speaker_principal_ref", updatable = false, length = 200)
    private String speakerPrincipalRef;

    @Column(name = "text", nullable = false, updatable = false)
    private String text;

    @Column(name = "spoken_at", nullable = false, updatable = false)
    private Instant spokenAt;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    /**
     * Who composed these words, when it was not the speaker.
     *
     * <p>Null for almost every turn, and that is the ordinary case: the person
     * typed it, or the agent relayed what somebody said. {@code "AGENT"} means
     * EdrakQi wrote the sentence and the speaker selected it — pressing one of
     * the choices the conversation offered. The act is real and belongs on the
     * record, but the <em>words</em> are EdrakQi's, so the turn is not
     * testimony and {@code planFor} does not make it a statement. A quote of it
     * can then resolve against nothing, which is the truth of it.
     *
     * <p>Never written after birth: who composed a sentence is not revisable.
     */
    @Column(name = "composed_by", updatable = false, length = 16)
    private String composedBy;

    /**
     * Whether the person whose words these are put them on the record
     * themselves, through a channel where EdrakQi had authenticated them.
     *
     * <p>False by default, and that default is the point. Before this, every
     * HUMAN turn was testimony, and {@code role} is the agent's word: an agent
     * that synced {@code role=HUMAN} with a sentence of its choosing produced a
     * statement fragment in the sealed transcript, indistinguishable from a
     * person speaking (component audit 2026-10-10, §6). EdrakQi can only
     * vouch for what it witnessed, so first-hand is a positive fact it records
     * when it saw the person, never a conclusion drawn from the role.
     */
    @Column(name = "first_hand", nullable = false, updatable = false)
    private boolean firstHand;

    /**
     * The agent that put a person's words on the record, when the person did
     * not: the authenticated identity that synced the turn, never a value the
     * agent supplied. Null for an AGENT turn and for a first-hand one.
     */
    @Column(name = "relayed_by", updatable = false, length = 200)
    private String relayedBy;

    /**
     * Under ARP-001 v1.2 (ADR-094) an agent's turn is the question it put to the person, and this is the sha256 of
     * the whole reply it gave, so the record shows the reply existed without holding it. Null otherwise.
     */
    @Column(name = "said_sha256", updatable = false, length = 64)
    private String saidSha256;

    protected AgentSessionTurn() {
    }

    /**
     * @param relayedBy the authenticated agent that synced a HUMAN turn the
     *                  person did not record themselves; null when
     *                  {@code firstHand}, or for an AGENT turn
     */
    AgentSessionTurn(UUID sessionId, int sequence, SessionTurn turn, Instant now,
                     boolean firstHand, String relayedBy) {
        this.id = UUID.randomUUID();
        this.sessionId = sessionId;
        this.sequence = sequence;
        this.turnRef = turn.turnRef();
        this.role = turn.role();
        this.speakerFunction = turn.speakerFunction();
        this.speakerPrincipalRef = turn.speakerPrincipalRef();
        this.text = turn.text();
        this.spokenAt = turn.spokenAt() == null ? now : turn.spokenAt();
        this.recordedAt = now;
        this.composedBy = turn.composedBy();
        this.saidSha256 = turn.role() == TurnRole.AGENT ? turn.saidSha256() : null;
        if (turn.role() == TurnRole.HUMAN) {
            if (!firstHand && (relayedBy == null || relayedBy.isBlank())) {
                // A person's words with nobody accountable for putting them
                // here is the shape the audit found; refuse to build it.
                throw new IllegalArgumentException("A human turn is either recorded by the person or relayed by a named agent.");
            }
            this.firstHand = firstHand;
            this.relayedBy = firstHand ? null : relayedBy;
        }
    }

    public UUID getId() { return id; }
    public UUID getSessionId() { return sessionId; }
    public int getSequence() { return sequence; }
    public String getTurnRef() { return turnRef; }
    public TurnRole getRole() { return role; }
    public String getSpeakerFunction() { return speakerFunction; }
    public String getSpeakerPrincipalRef() { return speakerPrincipalRef; }
    public String getText() { return text; }
    public Instant getSpokenAt() { return spokenAt; }
    public Instant getRecordedAt() { return recordedAt; }
    public String getComposedBy() { return composedBy; }
    public String getSaidSha256() { return saidSha256; }
    public boolean isFirstHand() { return firstHand; }
    public String getRelayedBy() { return relayedBy; }

    /**
     * Whether this turn becomes a statement when the conversation is sealed: a
     * human turn in the speaker's own words, whoever carried it here. Relayed
     * testimony is still testimony, and what a person said to an agent can
     * still be cited; the statement says who relayed it.
     */
    public boolean isStatement() {
        return role == TurnRole.HUMAN && composedBy == null;
    }

    /**
     * Whether this turn is first-hand testimony: a statement the person put on
     * the record themselves. Never true of anything an agent synced, whatever
     * role it claimed.
     */
    public boolean isFirstHandTestimony() {
        return isStatement() && firstHand;
    }
}
