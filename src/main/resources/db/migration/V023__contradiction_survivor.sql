-- Confidence over time (ADR-039) needs to know which side a resolved
-- contradiction went against. The resolution already records what settled
-- it; this names the side that stands, so an object's standing can count
-- the contradictions it lost.
ALTER TABLE knowledge_relationship ADD COLUMN resolved_in_favour_of UUID;
COMMENT ON COLUMN knowledge_relationship.resolved_in_favour_of IS
    'For a resolved CONTRADICTS: the object id of the side that stands; null when scoped, withdrawn, or not a contradiction.';
