package com.isc.edrak.common;

/**
 * Business-readable public identifiers (section 2: one identity per cognitive
 * object - stable UUID plus business-readable public ID plus version).
 */
public final class PublicIds {

    public static final String KNOWLEDGE_PREFIX = "KN";
    public static final String SOURCE_PREFIX = "SRC";
    public static final String INGESTION_PREFIX = "ING";
    public static final String PROPOSAL_PREFIX = "PRP";
    public static final String CAPABILITY_PREFIX = "CAP";
    public static final String RELATIONSHIP_PREFIX = "REL";
    public static final String EXPERIENCE_PREFIX = "EXP";
    public static final String PATTERN_PREFIX = "PAT";
    public static final String DECISION_PREFIX = "DEC";
    public static final String PRINCIPLE_PREFIX = "PRN";
    public static final String ASSEMBLY_PREFIX = "ASM";
    public static final String CRITIQUE_PREFIX = "CRT";
    public static final String EPISODE_PREFIX = "EPI";
    public static final String LEARNING_PREFIX = "LRN";
    public static final String AUTHORITY_PREFIX = "AUT";
    public static final String PERSONA_PREFIX = "PSN";
    public static final String OUTCOME_PREFIX = "OUT";
    /** A state an experience brings about, as against OUT, which is a metric. */
    public static final String OUTCOME_STATE_PREFIX = "OST";
    public static final String COMPATIBILITY_PREFIX = "CMP";
    public static final String SESSION_PREFIX = "SES";

    /** A request EdrakQi made of the enterprise (ruling B). */
    public static final String ACQUISITION_PREFIX = "ACQ";

    /** A pain, in the person's words (ISC Ontology v1 §3; ADR-046 amendment 1). */
    public static final String PAIN_PREFIX = "PAIN";

    /** An evidenced edge between a pain and an experience under {@code isc.pain}. */
    public static final String PAIN_RELATIONSHIP_PREFIX = "PREL";

    /** A question put to an external agent about one experience (V071). */
    public static final String ENRICHMENT_PREFIX = "ENR";

    /** An Interaction Objective: what a directed session is for (BAIP-001 §6, V074). */
    public static final String OBJECTIVE_PREFIX = "OBJ";

    /**
     * A component of a domain (BAIP-001 §5.1, D-2; V079). Not the ruling's
     * {@code CMP}: that has been {@link #COMPATIBILITY_PREFIX} since V014, and
     * one prefix naming two kinds of object would make a reference ambiguous.
     */
    public static final String COMPONENT_PREFIX = "COMP";

    /** The aspect authority map (ADR-068, V086). */
    public static final String ASPECT_AUTHORITY_MAP_PREFIX = "AMAP";

    /** A potential business assembled from demand (BAIP-001 §12A.2, D-9; V077, V080). */
    public static final String OPPORTUNITY_PREFIX = "OPP";

    /** How value changes hands in an experience (ADR-070; V089). */
    public static final String TRANSACTION_PATTERN_PREFIX = "TXP";

    /** Something a domain offers that experiences use (ADR-070; V089). */
    public static final String SERVICE_PREFIX = "SVC";

    /** What is proposed against a pain (ADR-071; V096). */
    public static final String SOLUTION_PREFIX = "SOL";

    /** One of Helix's suggestions: never a proposal, never confirmable (owner, 18 Oct 2026; V099). */
    public static final String SUGGESTION_PREFIX = "SUG";

    /** The blueprint an experience is handed to the builder as, versioned and hashed (V149). */
    public static final String BLUEPRINT_PREFIX = "BLP";

    /**
     * What kind of object a public id's prefix names, in words a refusal can
     * use ({@code TXP-00000034} is a "transaction pattern"), or null when the
     * prefix is none of EdrakQi's. Read from the prefix alone: whether such an
     * object exists is the caller's question.
     */
    public static String kindOf(String publicId) {
        var id = publicId == null ? "" : publicId.strip();
        var dash = id.indexOf('-');
        if (dash <= 0) {
            return null;
        }
        return switch (id.substring(0, dash).toUpperCase(java.util.Locale.ROOT)) {
            case KNOWLEDGE_PREFIX -> "knowledge entry";
            case SOURCE_PREFIX -> "source";
            case INGESTION_PREFIX -> "ingestion";
            case PROPOSAL_PREFIX -> "proposal";
            case CAPABILITY_PREFIX -> "capability";
            case RELATIONSHIP_PREFIX -> "relationship";
            case EXPERIENCE_PREFIX -> "experience";
            case PATTERN_PREFIX -> "experience pattern";
            case DECISION_PREFIX -> "decision";
            case PRINCIPLE_PREFIX -> "principle";
            case ASSEMBLY_PREFIX -> "assembly";
            case CRITIQUE_PREFIX -> "critique";
            case EPISODE_PREFIX -> "run";
            case LEARNING_PREFIX -> "learning";
            case AUTHORITY_PREFIX -> "authority";
            case PERSONA_PREFIX -> "persona";
            case OUTCOME_PREFIX -> "metric";
            case OUTCOME_STATE_PREFIX -> "outcome state";
            case COMPATIBILITY_PREFIX -> "compatibility";
            case SESSION_PREFIX -> "session";
            case ACQUISITION_PREFIX -> "acquisition request";
            case PAIN_PREFIX -> "pain";
            case PAIN_RELATIONSHIP_PREFIX -> "pain relationship";
            case ENRICHMENT_PREFIX -> "enrichment request";
            case OBJECTIVE_PREFIX -> "objective";
            case COMPONENT_PREFIX -> "component";
            case ASPECT_AUTHORITY_MAP_PREFIX -> "aspect authority map";
            case OPPORTUNITY_PREFIX -> "opportunity";
            case TRANSACTION_PATTERN_PREFIX -> "transaction pattern";
            case SERVICE_PREFIX -> "service";
            case SOLUTION_PREFIX -> "solution";
            case SUGGESTION_PREFIX -> "suggestion";
            case BLUEPRINT_PREFIX -> "blueprint";
            default -> null;
        };
    }

    private PublicIds() {
    }

    public static String format(String prefix, long sequenceValue) {
        return "%s-%08d".formatted(prefix, sequenceValue);
    }
}
