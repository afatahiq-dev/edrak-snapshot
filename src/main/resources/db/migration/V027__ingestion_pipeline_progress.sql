-- The asynchronous acquisition pipeline (ADR-034: acquisition may be built
-- and hardened now; threat-model gap 5 "ingestion is synchronous").
--
-- An upload no longer runs the whole pipeline on the request thread. The
-- job and the bytes are made durable first, the request returns 202, and a
-- supervised actor moves the job through its stages one message at a time.
-- What that needs on the record is *progress*: which stage the job is in,
-- when it started and finished, how many times it has been attempted and
-- what the last attempt said when it failed. A reviewer reading a stuck job
-- months later gets the same answer an operator gets now.
--
-- The lifecycle states of section 8.2 are unchanged: a retried stage re-runs
-- in the state it failed in, and FAILED is reachable from every state a
-- stage can fail in, so the CHECK constraint does not widen.
ALTER TABLE ingestion_job
    ADD COLUMN mode                  VARCHAR(8)   NOT NULL DEFAULT 'SYNC',
    ADD COLUMN stage                 VARCHAR(16),
    ADD COLUMN stage_started_at      TIMESTAMPTZ,
    ADD COLUMN stage_finished_at     TIMESTAMPTZ,
    ADD COLUMN attempts              INTEGER      NOT NULL DEFAULT 0,
    ADD COLUMN last_error            TEXT,
    -- Who uploaded, as the audit rows of the later stages must name them:
    -- the stages run after the request that carried the credential is gone.
    ADD COLUMN created_by_actor_type VARCHAR(16)  NOT NULL DEFAULT 'HUMAN',
    ADD COLUMN created_by_agent_id   VARCHAR(160),
    ADD COLUMN created_by_function   VARCHAR(64);

ALTER TABLE ingestion_job
    ADD CONSTRAINT ck_ingestion_job_mode CHECK (mode IN ('SYNC', 'ASYNC')),
    ADD CONSTRAINT ck_ingestion_job_stage CHECK (stage IS NULL OR stage IN (
        'PARSE', 'SEGMENT', 'EXTRACT', 'PROPOSE', 'SCREEN', 'ROUTE'
    ));

-- The sweep that re-queues an asynchronous job the process lost (a restart
-- between the record and the actor) reads exactly this.
CREATE INDEX ix_ingestion_job_async_open ON ingestion_job (updated_at)
    WHERE mode = 'ASYNC' AND state NOT IN ('COMPLETED', 'FAILED', 'QUARANTINED');
