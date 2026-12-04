package com.isc.edrak.provenance;

import com.isc.edrak.source.SourceFragment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A citation from a governed object to the evidence it rests on (ADR-036).
 *
 * <p>Two forms. A citation by fragment id is resolved from birth. A citation
 * by <em>quote</em> — the speaker's verbatim words, given by the agent during
 * a session before the transcript exists as an artifact — is pending until
 * the session is sealed, when the quote is matched against the statements of
 * the immutable transcript and bound to one. A quote that matches no
 * statement stays unresolved, with the reason, and is what fabricated
 * evidence looks like in the record: the object cites words nobody said.
 *
 * <p>{@code assertion} names the assertion within the object the evidence
 * supports; null means the object as a whole. The tools expose object-level
 * citation first; the model permits assertion-level, as ruled.
 */
@Entity
@Table(name = "object_source_ref")
public class ObjectSourceRef {

    public static final String EXPERIENCE_VERSION = "EXPERIENCE_VERSION";
    public static final String DECISION = "DECISION";
    public static final String LEARNING_VERSION = "LEARNING_VERSION";
    public static final String KNOWLEDGE_VERSION = "KNOWLEDGE_VERSION";
    public static final String RELATIONSHIP = "RELATIONSHIP";
    /** A pain's wording cites the words it was taken from (ADR-046 amendment 1). */
    public static final String PAIN_VERSION = "PAIN_VERSION";
    /** A pain edge cites the words that placed the pain. */
    public static final String PAIN_RELATIONSHIP = "PAIN_RELATIONSHIP";

    @Id
    private UUID id;

    @Column(name = "object_type", nullable = false, updatable = false, length = 32)
    private String objectType;

    @Column(name = "object_id", nullable = false, updatable = false)
    private UUID objectId;

    @Column(name = "object_public_id", nullable = false, updatable = false, length = 32)
    private String objectPublicId;

    @Column(name = "object_version", updatable = false)
    private Long objectVersion;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_fragment_id")
    private SourceFragment fragment;

    @Column(name = "quote", updatable = false)
    private String quote;

    @Column(name = "assertion", updatable = false, length = 160)
    private String assertion;

    @Column(name = "created_by", nullable = false, updatable = false, length = 160)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "unresolved_reason")
    private String unresolvedReason;

    /** When {@link CitationJudge} last judged it (V148); null while waiting and once bound. */
    @Column(name = "judged_at")
    private Instant judgedAt;

    /**
     * The person whose sealed statement this citation is bound to (V104, by V097's rule); null while pending and
     * for a document or a capability's answer. Never returned: only counts of distinct keys leave the record.
     */
    @Column(name = "person_key", length = 240)
    private String personKey;

    protected ObjectSourceRef() {
    }

    ObjectSourceRef(String objectType, UUID objectId, String objectPublicId, Long objectVersion,
                    SourceFragment fragment, String quote, String assertion, String createdBy,
                    Instant createdAt) {
        this(objectType, objectId, objectPublicId, objectVersion, fragment, quote, assertion, createdBy, createdAt,
                null);
    }

    ObjectSourceRef(String objectType, UUID objectId, String objectPublicId, Long objectVersion,
                    SourceFragment fragment, String quote, String assertion, String createdBy,
                    Instant createdAt, String personKey) {
        this.id = UUID.randomUUID();
        this.personKey = personKey;
        this.objectType = objectType;
        this.objectId = objectId;
        this.objectPublicId = objectPublicId;
        this.objectVersion = objectVersion;
        this.fragment = fragment;
        this.quote = quote;
        this.assertion = assertion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.resolvedAt = fragment == null ? null : createdAt;
    }

    void resolve(SourceFragment fragment, Instant at, String personKey) {
        this.personKey = personKey;
        this.fragment = fragment;
        this.resolvedAt = at;
        // A judgement is a finding about where the words were looked for, not
        // a sentence on them: the conversation that holds them overrides it.
        this.unresolvedReason = null;
        this.judgedAt = null;
    }

    void leaveUnresolved(String reason) {
        this.unresolvedReason = reason;
    }

    /** Judged: still unresolved after its conversation is over, for the reason given (ADR-036 amendment 2). */
    void judge(String reason, Instant at) {
        this.unresolvedReason = reason;
        this.judgedAt = at;
    }

    public Instant getJudgedAt() {
        return judgedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getObjectType() {
        return objectType;
    }

    public UUID getObjectId() {
        return objectId;
    }

    public String getObjectPublicId() {
        return objectPublicId;
    }

    public Long getObjectVersion() {
        return objectVersion;
    }

    public SourceFragment getFragment() {
        return fragment;
    }

    public String getQuote() {
        return quote;
    }

    public String getAssertion() {
        return assertion;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public String getUnresolvedReason() {
        return unresolvedReason;
    }

    String getPersonKey() {
        return personKey;
    }

    public boolean isResolved() {
        return fragment != null;
    }
}
