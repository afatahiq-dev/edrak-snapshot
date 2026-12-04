-- Relationships as first-class memory (ADR-037).
--
-- A relationship that carries only a type and two ends is a line on a graph;
-- one that carries the reason it holds, and cites the words it rests on, is
-- something a validator can judge and a later reader can trust. The reason
-- lives here; the evidence lives in object_source_ref with object_type
-- RELATIONSHIP (ADR-036's citation model, unchanged).
ALTER TABLE knowledge_relationship ADD COLUMN rationale TEXT;

COMMENT ON COLUMN knowledge_relationship.rationale IS
    'Why the relationship holds, in the proposer''s words; what a validator judges beside the evidence.';
