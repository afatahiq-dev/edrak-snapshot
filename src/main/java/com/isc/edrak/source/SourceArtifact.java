package com.isc.edrak.source;

import com.isc.edrak.common.Classification;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The original evidence behind every knowledge claim (section 7).
 *
 * <p>"Documents are evidence" (section 2): the artifact record is immutable
 * after registration. Every semantic column is {@code updatable = false} so the
 * mapping itself refuses to rewrite history.
 */
@Entity
@Table(name = "source_artifact")
public class SourceArtifact {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "sha256", nullable = false, length = 64, updatable = false)
    private String sha256;

    @Column(name = "object_uri", nullable = false, updatable = false)
    private String objectUri;

    @Column(name = "mime_type", nullable = false, length = 160, updatable = false)
    private String mimeType;

    @Column(name = "source_department", length = 160, updatable = false)
    private String sourceDepartment;

    @Column(name = "business_owner", length = 160, updatable = false)
    private String businessOwner;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "effective_from", updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to", updatable = false)
    private LocalDate effectiveTo;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "extraction_method", length = 160, updatable = false)
    private String extractionMethod;

    @Column(name = "extraction_version", length = 64, updatable = false)
    private String extractionVersion;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "original_filename", length = 512, updatable = false)
    private String originalFilename;

    @Column(name = "size_bytes", updatable = false)
    private Long sizeBytes;

    @Column(name = "storage_version_id", length = 256, updatable = false)
    private String storageVersionId;

    /** ADR-036: a document the institution wrote, or a conversation its people had. */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    private SourceKind kind = SourceKind.DOCUMENT;

    @Column(name = "capability_registry_id", length = 160, updatable = false)
    private String capabilityRegistryId;

    @Column(name = "capability_endpoint", length = 160, updatable = false)
    private String capabilityEndpoint;

    @Column(name = "capability_tool", length = 160, updatable = false)
    private String capabilityTool;

    @Column(name = "answered_at", updatable = false)
    private Instant answeredAt;

    @Column(name = "session_id", updatable = false, length = 160)
    private String sessionId;

    @Column(name = "started_at", updatable = false)
    private Instant startedAt;

    @Column(name = "closed_at", updatable = false)
    private Instant closedAt;

    @Column(name = "agent_identity", updatable = false, length = 160)
    private String agentIdentity;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "participant_functions", nullable = false, updatable = false)
    private List<String> participantFunctions = List.of();

    @Column(name = "protocol_version", updatable = false, length = 64)
    private String protocolVersion;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected SourceArtifact() {
    }

    SourceArtifact(String publicId, String sha256, String objectUri, String mimeType,
                   String sourceDepartment, String businessOwner, Classification classification,
                   LocalDate effectiveFrom, LocalDate effectiveTo, Instant receivedAt,
                   String extractionMethod, String extractionVersion, String createdBy,
                   Instant createdAt, String originalFilename, Long sizeBytes,
                   String storageVersionId) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.sha256 = sha256;
        this.objectUri = objectUri;
        this.mimeType = mimeType;
        this.sourceDepartment = sourceDepartment;
        this.businessOwner = businessOwner;
        this.classification = classification;
        this.effectiveFrom = effectiveFrom;
        this.effectiveTo = effectiveTo;
        this.receivedAt = receivedAt;
        this.extractionMethod = extractionMethod;
        this.extractionVersion = extractionVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.originalFilename = originalFilename;
        this.sizeBytes = sizeBytes;
        this.storageVersionId = storageVersionId;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getSha256() {
        return sha256;
    }

    public String getObjectUri() {
        return objectUri;
    }

    public String getMimeType() {
        return mimeType;
    }

    public String getSourceDepartment() {
        return sourceDepartment;
    }

    public String getBusinessOwner() {
        return businessOwner;
    }

    public Classification getClassification() {
        return classification;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public String getExtractionMethod() {
        return extractionMethod;
    }

    public String getExtractionVersion() {
        return extractionVersion;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public Long getSizeBytes() {
        return sizeBytes;
    }

    public String getStorageVersionId() {
        return storageVersionId;
    }

    /**
     * Marks this artifact as one capability's answer to one call.
     *
     * <p>What identifies it is not who was present but which capability was
     * asked, through which endpoint and tool, and when — so those are what it
     * carries. Called once, at registration, before the first save.
     */
    void asCapabilityAnswer(String registryId, String endpointName, String tool, Instant answeredAt) {
        this.kind = SourceKind.CAPABILITY;
        this.capabilityRegistryId = registryId;
        this.capabilityEndpoint = endpointName;
        this.capabilityTool = tool;
        this.answeredAt = answeredAt;
    }

    /** Marks this artifact as a conversation (ADR-036). Called once, at registration, before the first save. */
    void asConversation(String sessionId, Instant startedAt, Instant closedAt, String agentIdentity,
                        List<String> participantFunctions, String protocolVersion) {
        this.kind = SourceKind.CONVERSATION;
        this.sessionId = sessionId;
        this.startedAt = startedAt;
        this.closedAt = closedAt;
        this.agentIdentity = agentIdentity;
        this.participantFunctions = participantFunctions == null ? List.of() : List.copyOf(participantFunctions);
        this.protocolVersion = protocolVersion;
    }

    public SourceKind getKind() {
        return kind;
    }

    public String getCapabilityRegistryId() {
        return capabilityRegistryId;
    }

    public String getCapabilityEndpoint() {
        return capabilityEndpoint;
    }

    public String getCapabilityTool() {
        return capabilityTool;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public String getSessionId() {
        return sessionId;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getClosedAt() {
        return closedAt;
    }

    public String getAgentIdentity() {
        return agentIdentity;
    }

    public List<String> getParticipantFunctions() {
        return participantFunctions;
    }

    public String getProtocolVersion() {
        return protocolVersion;
    }
}
