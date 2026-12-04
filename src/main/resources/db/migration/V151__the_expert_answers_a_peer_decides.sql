-- Edrak V151: the expert answers a contest, and a second person decides it (ADR-090 amendment 3; ADR-095 §3).
--
-- Architecture's implementation audit (2 November 2026), scenario S2 — "Helix and expert disagree; both positions
-- and evidence remain visible; expert responds; peer decision and rationale are recorded" — ABSENT. Item 2 (V147)
-- recorded a contest and let one person answer it in one act that was both the answer and the decision. This splits
-- it in two, for every contest:
--
--   1. The expert's response: the pain's expert (a live named area_expert of its area or, where the area has none,
--      the person who confirmed the contested version), never an agent and never the raiser, AGREEs with the challenge
--      or DISAGREEs and answers why, with the references it rests on. The contest becomes RESPONDED. The expert may
--      amend their response until a decision; the earlier words stay in the audit trail.
--   2. The peer's decision: a second person with confirming authority over the area, who is not the responder, not
--      the raiser and not the contested version's proposer (their own agent included), decides UPHELD or OVERTURNED
--      with a rationale. A response is needed first, unless 14 days passed without one; then the record says the
--      expert did not answer. OVERTURNED still changes no pain state by itself.
--
-- resolved_by / resolved_at / resolution keep meaning "who closed it, when, in what words" (the decider, the
-- withdrawer, or item 2's single act while the switch edrak.pain.contest.peer-required is false), so every reader of
-- V147 is unchanged. AWAITING_PEER is never stored: it is a RESPONDED contest for which no second person holds
-- authority over the area, computed when it is read.
--
-- The decision is written to validation_record as object type PAIN_CONTEST (UPHELD as APPROVE, OVERTURNED as
-- REJECT), so its evidence — Helix's position, the expert's response, the peer's rationale — is recorded by the
-- decision-evidence recorder (V143) like every other decision.

ALTER TABLE pain_contest
    ADD COLUMN responded_by             VARCHAR(160),
    ADD COLUMN responded_by_function    VARCHAR(64),
    ADD COLUMN responded_at             TIMESTAMPTZ,
    -- AGREE: the expert accepts the challenge. DISAGREE: the expert stands by the pain.
    ADD COLUMN position                 VARCHAR(16),
    ADD COLUMN response                 TEXT,
    -- References the response rests on, never copies.
    ADD COLUMN response_evidence        JSONB,
    ADD COLUMN decided_by               VARCHAR(160),
    ADD COLUMN decided_by_function      VARCHAR(64),
    ADD COLUMN decided_at               TIMESTAMPTZ,
    ADD COLUMN rationale                TEXT,
    -- True: decided on the record after 14 days without the expert's response.
    ADD COLUMN decided_without_response BOOLEAN;

ALTER TABLE pain_contest DROP CONSTRAINT ck_pain_contest_state;
ALTER TABLE pain_contest ADD CONSTRAINT ck_pain_contest_state
    CHECK (state IN ('OPEN', 'RESPONDED', 'UPHELD', 'OVERTURNED', 'WITHDRAWN'));

ALTER TABLE pain_contest DROP CONSTRAINT ck_pain_contest_resolved;
ALTER TABLE pain_contest ADD CONSTRAINT ck_pain_contest_resolved CHECK (
    (state IN ('OPEN', 'RESPONDED') AND resolved_by IS NULL AND resolved_at IS NULL AND resolution IS NULL)
    OR (state NOT IN ('OPEN', 'RESPONDED') AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
        AND resolution IS NOT NULL AND length(btrim(resolution)) > 0));

ALTER TABLE pain_contest ADD CONSTRAINT ck_pain_contest_response CHECK (
    ((responded_by IS NULL) = (responded_at IS NULL))
    AND ((responded_by IS NULL) = (position IS NULL))
    AND ((responded_by IS NULL) = (response IS NULL))
    AND (position IS NULL OR position IN ('AGREE', 'DISAGREE'))
    AND (response IS NULL OR length(btrim(response)) > 0)
    AND (response_evidence IS NULL OR jsonb_typeof(response_evidence) = 'array')
    AND (state <> 'RESPONDED' OR responded_by IS NOT NULL));

ALTER TABLE pain_contest ADD CONSTRAINT ck_pain_contest_decided CHECK (
    ((decided_by IS NULL) = (decided_at IS NULL))
    AND ((decided_by IS NULL) = (rationale IS NULL))
    AND ((decided_by IS NULL) = (decided_without_response IS NULL))
    AND (rationale IS NULL OR length(btrim(rationale)) > 0)
    AND (decided_by IS NULL OR state IN ('UPHELD', 'OVERTURNED'))
    AND (decided_without_response IS NOT TRUE OR responded_by IS NULL));

-- A Helix contest answered by the expert still stands on the version: one standing Helix contest per version.
DROP INDEX ux_pain_contest_open_helix;
CREATE UNIQUE INDEX ux_pain_contest_open_helix ON pain_contest (pain_id, pain_version)
    WHERE source = 'HELIX' AND state IN ('OPEN', 'RESPONDED');

-- The review list (GET /api/v1/pain-contests): by state and when it was opened.
CREATE INDEX ix_pain_contest_review ON pain_contest (state, opened_at);

-- The peer's decision is a decision on the record (validation_record), so its evidence is recorded (V143).
ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION',
                    'CAPABILITY_COMPATIBILITY', 'DOMAIN_VERSION',
                    'OUTCOME_STATE', 'OUTCOME_STATE_BINDING',
                    'PAIN_VERSION', 'PAIN_RELATIONSHIP',
                    'COMPONENT_VERSION', 'COMPONENT_COMPOSITION',
                    'OPPORTUNITY_VERSION',
                    'ASPECT_AUTHORITY_MAP_VERSION', 'CAPABILITY_CLASS_BINDING',
                    'TRANSACTION_PATTERN_VERSION', 'SERVICE_VERSION',
                    'SOLUTION_VERSION',
                    'STANDING_RULE_VERSION',
                    'PAIN_CONTEST'));
