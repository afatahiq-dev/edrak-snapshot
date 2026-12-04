package com.isc.edrak.ingestion;

import com.isc.edrak.knowledge.KnowledgeType;

/**
 * The typed cognitive objects an extractor may propose (specification
 * section 8.1).
 *
 * <p>Section 8.1 is emphatic that chunks are not memory: an extractor proposes
 * one of these, each of which maps onto a canonical knowledge type. EXPERIENCE,
 * ASSEMBLY and LEARNING are recognised here but have no canonical home until
 * M7-M10; until then they are proposed as knowledge of the nearest type and
 * carry their class for later migration.
 */
public enum ExtractionClass {

    /** "A merchant category has a defined meaning." */
    FACT(KnowledgeType.SEMANTIC),
    /** "Category X requires enhanced verification." */
    RULE(KnowledgeType.SEMANTIC),
    /** "Steps for merchant activation." */
    PROCEDURE(KnowledgeType.PROCEDURAL),
    /** "Architecture committee selected a verification mechanism." */
    DECISION(KnowledgeType.EPISODIC),
    /** "Policy P governs Capability C." */
    RELATIONSHIP(KnowledgeType.RELATIONAL),
    /** "Merchant Onboarding experience exists." */
    EXPERIENCE(KnowledgeType.SEMANTIC),
    /** "Verify Identity precedes Merchant Eligibility." */
    ASSEMBLY(KnowledgeType.RELATIONAL),
    /** "Prior assembly reduced abandonment." */
    LEARNING(KnowledgeType.EPISODIC);

    private final KnowledgeType knowledgeType;

    ExtractionClass(KnowledgeType knowledgeType) {
        this.knowledgeType = knowledgeType;
    }

    public KnowledgeType knowledgeType() {
        return knowledgeType;
    }
}
