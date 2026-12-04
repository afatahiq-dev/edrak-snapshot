-- ADR-102 part A (Architecture's condition A, round two): the constitutional gate judges the design a person chose,
-- and each verdict says what it was reached on. The binding is the experience version, the newest blueprint version
-- when it was evaluated, the chosen design and the comparison round judged (and the round chosen on), the pain version
-- that round answers, the constitutional version in force and the evidence read. A verdict whose binding no longer
-- matches the record is stale on read and does not count for manufacturing completion.
--
-- Verdicts stored before this migration keep binding NULL: still readable, read as UNBOUND, never counted.
ALTER TABLE constitutional_gate_verdict ADD COLUMN binding JSONB;
ALTER TABLE constitutional_gate_verdict ADD COLUMN bound_design_ref VARCHAR(32);
ALTER TABLE constitutional_gate_verdict ADD COLUMN constitution_hash VARCHAR(64);

CREATE INDEX ix_constitutional_gate_verdict_design
    ON constitutional_gate_verdict (bound_design_ref) WHERE bound_design_ref IS NOT NULL;

COMMENT ON COLUMN constitutional_gate_verdict.binding IS
    'ADR-102 A: what the verdict was reached on (experience version, blueprint, chosen design and round, pain version, '
    'constitution entries and hash, evidence refs). NULL before V162: an unbound verdict.';
COMMENT ON COLUMN constitutional_gate_verdict.bound_design_ref IS
    'ADR-102 A: the chosen design (DAL-) the verdict judged; NULL when none was chosen (NO_DESIGN) or unbound.';
COMMENT ON COLUMN constitutional_gate_verdict.constitution_hash IS
    'ADR-102 A: SHA-256 over the principles in force and the vision statements that applied, with their versions.';
