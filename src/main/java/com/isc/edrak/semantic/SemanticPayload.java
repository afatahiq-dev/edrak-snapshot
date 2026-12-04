package com.isc.edrak.semantic;

import com.isc.edrak.knowledge.KnowledgeVersion;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The point payload of specification section 9.2.
 *
 * <p>Every field here exists so a search can be filtered before results leave
 * Qdrant. Section 17 forbids a search path that bypasses authorization, and the
 * only way to honour that in a vector store is to carry lifecycle, authority,
 * classification and temporal metadata alongside the vector.
 *
 * <p>What is deliberately absent matters as much: no content, no secrets, no
 * source bytes (section 9.3). The payload identifies a canonical record; the
 * record itself is fetched from PostgreSQL after the governance gates run
 * (section 9.4).
 */
public final class SemanticPayload {

    public static final String CANONICAL_OBJECT_ID = "canonical_object_id";
    public static final String CANONICAL_PUBLIC_ID = "canonical_public_id";
    public static final String OBJECT_TYPE = "object_type";
    public static final String VERSION = "version";
    public static final String KNOWLEDGE_TYPE = "knowledge_type";
    public static final String DOMAIN = "domain";
    public static final String CONCEPTS = "concepts";
    public static final String STATE = "state";
    public static final String AUTHORITY_LEVEL = "authority_level";
    public static final String OWNER_FUNCTION = "owner_function";
    public static final String EFFECTIVE_FROM = "effective_from";
    public static final String EFFECTIVE_TO = "effective_to";
    public static final String CLASSIFICATION = "classification";
    public static final String SOURCE_ARTIFACT_ID = "source_artifact_id";
    public static final String CONTENT_HASH = "content_hash";
    public static final String EMBEDDING_PROFILE = "embedding_profile";

    public static final String OBJECT_TYPE_KNOWLEDGE = "KNOWLEDGE";
    public static final String OBJECT_TYPE_EXPERIENCE = "EXPERIENCE";
    public static final String OBJECT_TYPE_PRINCIPLE = "CONSTITUTION_PRINCIPLE";

    /** Which versioned text representation produced the vector; experience points only, so far. */
    public static final String SEMANTIC_DOCUMENT = "semantic_document";

    private SemanticPayload() {
    }

    public static Map<String, Object> of(KnowledgeVersion version, String embeddingProfile) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put(CANONICAL_OBJECT_ID, version.getEntry().getId().toString());
        payload.put(CANONICAL_PUBLIC_ID, version.getEntry().getPublicId());
        payload.put(OBJECT_TYPE, OBJECT_TYPE_KNOWLEDGE);
        payload.put(VERSION, version.getVersion());
        payload.put(KNOWLEDGE_TYPE, version.getEntry().getType().name());
        payload.put(DOMAIN, version.getDomainCodes());
        payload.put(CONCEPTS, version.getConceptCodes());
        payload.put(STATE, version.getState().name());
        payload.put(AUTHORITY_LEVEL, version.getAuthorityLevel());
        payload.put(OWNER_FUNCTION, version.getOwnerFunction() == null
                ? "" : version.getOwnerFunction());
        payload.put(EFFECTIVE_FROM, version.getEffectiveFrom() == null
                ? "" : version.getEffectiveFrom().format(DateTimeFormatter.ISO_LOCAL_DATE));
        payload.put(EFFECTIVE_TO, version.getEffectiveTo() == null
                ? "" : version.getEffectiveTo().format(DateTimeFormatter.ISO_LOCAL_DATE));
        payload.put(CLASSIFICATION, version.getClassification().name());
        payload.put(SOURCE_ARTIFACT_ID, sourceArtifactIds(version));
        payload.put(CONTENT_HASH, version.getContentHash());
        payload.put(EMBEDDING_PROFILE, embeddingProfile);
        return payload;
    }

    /**
     * An experience point (A3 ruling, 2026-09-12): the second typed canonical
     * object in the index. Same identity and governance fields as knowledge,
     * so the same filters apply; {@code object_type} tells them apart and no
     * caller receives one when it asked for the other.
     */
    public static Map<String, Object> of(com.isc.edrak.experience.ExperienceVersion version,
                                         String embeddingProfile) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put(CANONICAL_OBJECT_ID, version.getExperience().getId().toString());
        payload.put(CANONICAL_PUBLIC_ID, version.getExperience().getPublicId());
        payload.put(OBJECT_TYPE, OBJECT_TYPE_EXPERIENCE);
        payload.put(VERSION, version.getVersion());
        payload.put(DOMAIN, version.getDomainCodes());
        payload.put(STATE, version.getState().name());
        payload.put(AUTHORITY_LEVEL, version.getAuthorityLevel());
        payload.put(OWNER_FUNCTION, version.getOwnerFunction() == null
                ? "" : version.getOwnerFunction());
        payload.put(EFFECTIVE_FROM, version.getEffectiveFrom() == null
                ? "" : version.getEffectiveFrom().format(DateTimeFormatter.ISO_LOCAL_DATE));
        payload.put(EFFECTIVE_TO, version.getEffectiveTo() == null
                ? "" : version.getEffectiveTo().format(DateTimeFormatter.ISO_LOCAL_DATE));
        payload.put(CLASSIFICATION, version.getClassification().name());
        payload.put(CONTENT_HASH, version.getContentHash());
        payload.put(EMBEDDING_PROFILE, embeddingProfile);
        payload.put(SEMANTIC_DOCUMENT, ExperienceSemanticDocument.VERSION);
        return payload;
    }

    /**
     * A Constitution principle, so the two or three that bear on a matter can
     * be found by meaning instead of all nineteen being carried in every
     * prompt. The object type keeps them out of everything else: every search
     * must state the type it wants, and it is a MUST filter, so a knowledge or
     * experience recall cannot return a principle by accident.
     */
    public static Map<String, Object> of(com.isc.edrak.constitution.ConstitutionVersion version,
                                         String embeddingProfile) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put(CANONICAL_OBJECT_ID, version.getPrinciple().getId().toString());
        payload.put(CANONICAL_PUBLIC_ID, version.getPrinciple().getPublicId());
        payload.put(OBJECT_TYPE, OBJECT_TYPE_PRINCIPLE);
        payload.put(VERSION, version.getVersion());
        // A principle is the whole enterprise's, not one area's, and it is
        // never confidential: it is the standard people are held to.
        payload.put(DOMAIN, List.of());
        payload.put(STATE, version.getState().name());
        payload.put(CLASSIFICATION, com.isc.edrak.common.Classification.INTERNAL.name());
        payload.put(CONTENT_HASH, version.getContentHash() == null ? "" : version.getContentHash());
        payload.put(EMBEDDING_PROFILE, embeddingProfile);
        payload.put(SEMANTIC_DOCUMENT, PrincipleSemanticDocument.VERSION);
        payload.put(EFFECTIVE_FROM, "");
        payload.put(EFFECTIVE_TO, "");
        payload.put(OWNER_FUNCTION, "");
        payload.put(AUTHORITY_LEVEL, 0);
        return payload;
    }

    private static List<String> sourceArtifactIds(KnowledgeVersion version) {
        return version.getSourceRefs().stream()
                .map(fragment -> fragment.getArtifact().getId().toString())
                .distinct()
                .sorted()
                .toList();
    }
}
