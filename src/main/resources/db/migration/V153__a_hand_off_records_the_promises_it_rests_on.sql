-- Edrak V153: a hand-off records the promised capabilities it rests on (implementation audit of 2 November 2026,
-- workstream G, backlog item 8).
--
-- Design may stand without capabilities, and a gap a person accepted with a route and an owner counts as feasible
-- (ADR-086): EXP-00000059 v3 reached BUILD_READY on eight accepted gaps and no confirmed capability. The readiness now
-- says what it rests on (readyOn: CAPABILITIES, PROMISES or MIXED) and lists the accepted, unresolved gaps; each
-- hand-off, a person's or EdrakQi's, writes the same on the build request it issues. Nothing here changes who may hand
-- over, and LIVE is still refused while any gap is unresolved (ADR-089 decision 3).
--
-- Both columns are nullable: a build request issued before V153 was not asked what it rests on and says so by
-- carrying nothing (BLD-00000003).
ALTER TABLE build_request
    ADD COLUMN rests_on      TEXT,
    ADD COLUMN promised_gaps TEXT[];

ALTER TABLE build_request ADD CONSTRAINT ck_build_request_rests_on CHECK (
    rests_on IS NULL OR rests_on IN ('CAPABILITIES', 'PROMISES', 'MIXED'));

COMMENT ON COLUMN build_request.rests_on IS
    'What the steps of the journey handed over rest on: CAPABILITIES (only what stands: confirmed ISC capabilities, '
    'confirmed builder blocks, gaps resolved), PROMISES (every step on an accepted, unresolved gap) or MIXED; NULL '
    'before V153, or when no step was checked.';
COMMENT ON COLUMN build_request.promised_gaps IS
    'The GAP- ids of the accepted, unresolved gaps the readiness counted as covered when it was handed over, any route '
    '(ISC_BUILDS, ISC_ACQUIRES, BUILDER_BUILDS); NULL before V153, empty when none.';
