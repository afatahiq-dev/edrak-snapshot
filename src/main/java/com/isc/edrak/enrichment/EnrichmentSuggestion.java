package com.isc.edrak.enrichment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One thing an enrichment request proposed (V072): exactly which object and
 * version, and where in the world the advisor says it is found. Traceable to
 * its request by {@code requestId}, and append-only.
 *
 * <p>{@code seenIn} is the advisor's words — organisations and countries it
 * names — kept as data and shown as plain text, never followed.
 */
@Entity
@Table(name = "enrichment_suggestion")
public class EnrichmentSuggestion {

    /**
     * What was suggested: an object proposed (an experience, a pain, a
     * knowledge item, a transaction pattern), or a weight put on a pain that
     * is already on the record (V091) — the pain itself unchanged — or one of
     * Helix's suggestions filed in the suggestion register (V099, {@code SUG-}),
     * which is never a proposal.
     */
    public enum ObjectKind {
        EXPERIENCE, PAIN, KNOWLEDGE, TRANSACTION_PATTERN, PAIN_WEIGHT, SUGGESTION, PAIN_RANK,
        /** A persona version Helix suggested (PERSONA_DEFINITION, V169): {@code PSN-} and the version filed. */
        PERSONA,
        /** Helix's judgement of a proposed domain (DOMAIN_DEFINITION, V184): {@code DOM-} and the version judged. */
        DOMAIN,
        /** Helix's judgement of a pain link (PAIN_LINK, V185): {@code PREL-}, version 1. */
        PAIN_LINK
    }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "request_id", nullable = false, updatable = false)
    private UUID requestId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "object_kind", nullable = false, length = 32, updatable = false)
    private ObjectKind objectKind;

    @Column(name = "object_ref", nullable = false, length = 32, updatable = false)
    private String objectRef;

    @Column(name = "object_version", nullable = false, updatable = false)
    private long objectVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "seen_in", nullable = false, updatable = false)
    private List<Map<String, String>> seenIn;

    /**
     * PAIN_WEIGHT only (V091): the advisor's judgements of the pain, each null
     * when it made none, with {@code state} PROPOSED and {@code confidence}
     * 0.5 — the database refuses any other. Its words, shown as data.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "weight", updatable = false)
    private Map<String, Object> weight;

    @Column(name = "position", nullable = false, updatable = false)
    private int position;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected EnrichmentSuggestion() {
    }

    EnrichmentSuggestion(UUID requestId, ObjectKind objectKind, String objectRef, long objectVersion,
                         List<Map<String, String>> seenIn, int position, Instant createdAt) {
        this(requestId, objectKind, objectRef, objectVersion, seenIn, null, position, createdAt);
    }

    EnrichmentSuggestion(UUID requestId, ObjectKind objectKind, String objectRef, long objectVersion,
                         List<Map<String, String>> seenIn, Map<String, Object> weight, int position,
                         Instant createdAt) {
        this.weight = weight == null ? null : new java.util.LinkedHashMap<>(weight);
        this.id = UUID.randomUUID();
        this.requestId = requestId;
        this.objectKind = objectKind;
        this.objectRef = objectRef;
        this.objectVersion = objectVersion;
        this.seenIn = seenIn == null ? List.of() : List.copyOf(seenIn);
        this.position = position;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getRequestId() {
        return requestId;
    }

    public ObjectKind getObjectKind() {
        return objectKind;
    }

    public String getObjectRef() {
        return objectRef;
    }

    public long getObjectVersion() {
        return objectVersion;
    }

    public List<Map<String, String>> getSeenIn() {
        return seenIn == null ? List.of() : seenIn;
    }

    /** The weight put on a pain (PAIN_WEIGHT); null for every other kind. */
    public Map<String, Object> getWeight() {
        return weight;
    }

    public int getPosition() {
        return position;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
