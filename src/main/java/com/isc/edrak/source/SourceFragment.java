package com.isc.edrak.source;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * An exact span within a source artifact: the answer to "why does Edrak
 * believe this?" (section 7).
 */
@Entity
@Table(name = "source_fragment")
public class SourceFragment {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_artifact_id", nullable = false, updatable = false)
    private SourceArtifact artifact;

    @Enumerated(EnumType.STRING)
    @Column(name = "locator_type", nullable = false, length = 32, updatable = false)
    private LocatorType locatorType;

    @Column(name = "locator", nullable = false, updatable = false)
    private String locator;

    @Column(name = "excerpt", updatable = false)
    private String excerpt;

    @Column(name = "extraction_method", length = 160, updatable = false)
    private String extractionMethod;

    @Column(name = "extraction_version", length = 64, updatable = false)
    private String extractionVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** ADR-036, for STATEMENT fragments: position in the transcript. */
    @Column(name = "sequence", updatable = false)
    private Integer sequence;

    /** Institutional provenance: the speaker's function, never a name. */
    @Column(name = "speaker_function", updatable = false, length = 64)
    private String speakerFunction;

    /**
     * The restricted audit plane: an accountable reference to the principal
     * who spoke. Never returned by ordinary provenance; only to a caller
     * cleared for the audit plane.
     */
    @Column(name = "speaker_principal_ref", updatable = false, length = 160)
    private String speakerPrincipalRef;

    @Column(name = "spoken_at", updatable = false)
    private Instant spokenAt;

    @Column(name = "asked")
    private String asked;

    /**
     * For a STATEMENT: whether EdrakQi witnessed the person put these words on
     * the record themselves. False when an agent relayed them, and false when
     * nobody can say — a statement sealed before format 1.3, or supplied in a
     * seal request's body. First-hand is something EdrakQi saw, never assumed.
     */
    @Column(name = "first_hand", nullable = false, updatable = false)
    private boolean firstHand;

    /** For a STATEMENT: the agent that relayed these words, when one did. */
    @Column(name = "relayed_by", updatable = false, length = 200)
    private String relayedBy;

    protected SourceFragment() {
    }

    SourceFragment(SourceArtifact artifact, LocatorType locatorType, String locator, String excerpt,
                   String extractionMethod, String extractionVersion, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.artifact = artifact;
        this.locatorType = locatorType;
        this.locator = locator;
        this.excerpt = excerpt;
        this.extractionMethod = extractionMethod;
        this.extractionVersion = extractionVersion;
        this.createdAt = createdAt;
    }

    /** A statement of a conversation (ADR-036): immutable, anchored to the sealed transcript by its sequence. */
    static SourceFragment statement(SourceArtifact conversation, int sequence, String excerpt,
                                    String speakerFunction, String speakerPrincipalRef,
                                    Instant spokenAt, String protocolVersion, Instant createdAt,
                                    boolean firstHand, String relayedBy) {
        var fragment = new SourceFragment(conversation, LocatorType.STATEMENT, "statement:" + sequence,
                excerpt, "k1-transcript", protocolVersion, createdAt);
        fragment.sequence = sequence;
        fragment.speakerFunction = speakerFunction;
        fragment.speakerPrincipalRef = speakerPrincipalRef;
        fragment.spokenAt = spokenAt;
        fragment.firstHand = firstHand;
        fragment.relayedBy = firstHand ? null : relayedBy;
        return fragment;
    }

    public boolean isFirstHand() {
        return firstHand;
    }

    public String getRelayedBy() {
        return relayedBy;
    }

    /**
     * How this statement came to be on the record, as a reader is told it:
     * {@code FIRST_HAND}, {@code RELAYED}, or {@code NOT_STATED} when nobody
     * can vouch either way. Null for a fragment that is not a statement.
     */
    public String testimony() {
        if (locatorType != LocatorType.STATEMENT) {
            return null;
        }
        return firstHand ? "FIRST_HAND" : relayedBy != null ? "RELAYED" : "NOT_STATED";
    }

    /**
     * One capability's answer to one call.
     *
     * <p>The question is kept beside the answer: a machine's result read
     * without the question it answered is how a narrow finding becomes a
     * general claim.
     */
    static SourceFragment response(SourceArtifact capability, String asked, String excerpt,
                                   String tool, Instant answeredAt, Instant createdAt) {
        var fragment = new SourceFragment(capability, LocatorType.RESPONSE, "response:1",
                excerpt, "capability-answer", tool, createdAt);
        fragment.asked = asked;
        fragment.spokenAt = answeredAt;
        return fragment;
    }

    public String getAsked() {
        return asked;
    }

    public Integer getSequence() {
        return sequence;
    }

    public String getSpeakerFunction() {
        return speakerFunction;
    }

    public String getSpeakerPrincipalRef() {
        return speakerPrincipalRef;
    }

    public Instant getSpokenAt() {
        return spokenAt;
    }

    public UUID getId() {
        return id;
    }

    public SourceArtifact getArtifact() {
        return artifact;
    }

    public LocatorType getLocatorType() {
        return locatorType;
    }

    public String getLocator() {
        return locator;
    }

    public String getExcerpt() {
        return excerpt;
    }

    public String getExtractionMethod() {
        return extractionMethod;
    }

    public String getExtractionVersion() {
        return extractionVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
