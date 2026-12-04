-- Edrak V140: constitutional evidence is manufactured (Architecture ruling A5, 1 November 2026).
--
-- EXP-00000059 reached build-ready and was handed over twice while its gate recorded FAIL: no confirmed evidence
-- answered its principles or the five vision statements, and nothing asked anyone for it. The manufacturing engine
-- now keeps a task for each principle a version names and each vision statement that applies, until confirmed
-- evidence bound to that version answers it. Two task kinds join the engine's.
ALTER TABLE manufacturing_task DROP CONSTRAINT ck_manufacturing_task_kind;
ALTER TABLE manufacturing_task ADD CONSTRAINT ck_manufacturing_task_kind CHECK (kind IN ('FACET', 'OUTCOME_METRIC',
    'PRINCIPLES', 'PERSONAS', 'ASSEMBLY', 'DECISIONS', 'TRANSACTION_PATTERN', 'GAP', 'CRITIC', 'GATE',
    'PRINCIPLE_EVIDENCE', 'VISION_EVIDENCE'));
