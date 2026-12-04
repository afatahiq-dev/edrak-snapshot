-- ADR-089 decision 1 (review of PR #156, finding 5). In dry run the gate records a verdict on every confirmed
-- experience, so the dry-run review has something to read. Outside dry run an automatic evaluation records one only
-- for an experience that is ready to build or already judged; with every confirmed experience judged in dry run,
-- "already judged" would be true of all of them once dry run is switched off, and the triggers would keep writing
-- verdicts nobody asked for. A verdict recorded in dry run is marked, and outside dry run it does not count as
-- judged. Reaffirming it outside dry run makes it a verdict of the live gate.
ALTER TABLE constitutional_gate_verdict ADD COLUMN dry_run BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN constitutional_gate_verdict.dry_run IS
    'Recorded while the gate was in dry run (ADR-089): outside dry run it does not make an experience "already judged".';
