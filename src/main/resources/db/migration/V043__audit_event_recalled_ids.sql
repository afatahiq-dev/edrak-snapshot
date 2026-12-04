-- Edrak V043: how often a belief was relied on, without reading the whole audit log.
--
-- Standing (ADR-039) counts the recalls that returned a belief by asking the
-- audit log "which KNOWLEDGE_RECALLED events name this public id". The log has
-- an index on when, on what and on who, and none on what an event says, so the
-- count was a sequential scan of every audit event ever written — measured at
-- roughly four milliseconds per belief against fifty thousand events, and
-- growing with every turn the enterprise takes, because every turn writes to
-- this table. A read model that gets slower the more the system is used is the
-- wrong shape whatever its constant.
--
-- The index covers exactly the question asked: existence of a public id in the
-- returnedIds array, and only over the events that record a recall. Default
-- jsonb_ops, not jsonb_path_ops, because jsonb_path_ops does not answer the
-- existence operator at all.
--
-- The reader had to change with it. The planner matches a GIN index to the `?`
-- operator and never to jsonb_exists(), the function that means the same thing,
-- so the count is now written with the operator (escaped `??` for the JDBC
-- driver) and turns a sequential scan into a bitmap index scan.

CREATE INDEX ix_audit_event_recalled_ids
    ON audit_event USING gin ((detail -> 'returnedIds'))
    WHERE action = 'KNOWLEDGE_RECALLED';
