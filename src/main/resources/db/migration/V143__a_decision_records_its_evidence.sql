-- Edrak V143: a decision records its evidence (ADR-095 §2, Phase 1; ADR-004 amendment 2).
--
-- "Every decision records supporting and contradicting evidence, confidence and uncertainty, and its reasoning,
-- including an answer to each contradiction." validation_record already says who decided what, when and why; this is
-- what lay in front of them. One row per confirm or reject in validation_record, written after the decision commits
-- and never part of it: a decision that could not be recorded here still stands, and nothing here is ever read to
-- allow or refuse one. Phase 1 records only.
--
-- Not decision_record: that table is the decision register (DEC-…, specification sections 6.1 and 12).
CREATE TABLE decision_evidence (
    id                       UUID         PRIMARY KEY,
    validation_record_id     UUID         NOT NULL REFERENCES validation_record (id),
    object_type              VARCHAR(32)  NOT NULL,
    object_id                UUID         NOT NULL,
    -- From the decision's own audit row; null when none names it.
    object_public_id         VARCHAR(32),
    object_version           BIGINT,
    action                   VARCHAR(16)  NOT NULL,
    decided_by               VARCHAR(160) NOT NULL,
    actor_type               VARCHAR(32),
    under_rule_ref           VARCHAR(48),
    -- The reason the decider gave, as validation_record holds it; null when they gave none.
    reasoning                TEXT,
    -- References, never copies: [{kind, ref, ...}].
    supporting_evidence      JSONB        NOT NULL DEFAULT '[]',
    contradicting_evidence   JSONB        NOT NULL DEFAULT '[]',
    -- Helix's importance of a pain (HIGH, MEDIUM, LOW) and the ENR- it came from; null when no one weighed it.
    -- Never a score EdrakQi made up.
    confidence               VARCHAR(16),
    confidence_source        VARCHAR(64),
    -- True: there was contradicting evidence and a reason was given. False: there was and none was. Null: there was none.
    contradictions_answered  BOOLEAN,
    decided_at               TIMESTAMPTZ  NOT NULL,
    recorded_at              TIMESTAMPTZ  NOT NULL,
    correlation_id           VARCHAR(64),
    CONSTRAINT ux_decision_evidence_validation UNIQUE (validation_record_id),
    CONSTRAINT ck_decision_evidence_action CHECK (action IN ('CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_decision_evidence_actor_type CHECK (actor_type IS NULL OR actor_type IN ('HUMAN', 'AGENT', 'SYSTEM')),
    CONSTRAINT ck_decision_evidence_supporting CHECK (jsonb_typeof(supporting_evidence) = 'array'),
    CONSTRAINT ck_decision_evidence_contradicting CHECK (jsonb_typeof(contradicting_evidence) = 'array'),
    CONSTRAINT ck_decision_evidence_answered CHECK (
        (jsonb_array_length(contradicting_evidence) = 0) = (contradictions_answered IS NULL))
);

CREATE INDEX ix_decision_evidence_public ON decision_evidence (object_public_id, object_version);
CREATE INDEX ix_decision_evidence_object ON decision_evidence (object_id);
