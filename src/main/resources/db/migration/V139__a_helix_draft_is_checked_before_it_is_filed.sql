-- Edrak V139: a Helix draft is checked against the confirmed record before it is filed (Architecture ruling A6,
-- 1 November 2026).
--
-- On EXP-00000059 a one-click accept filed Helix's "charity first" word for word against TXP-00000329's "a charity
-- or a willing customer claims it". Each expert ruling on a draft now records what the consistency check found for
-- the words it filed: CLEAR, CONFLICT_CORRECTED (the draft conflicted, the expert's words do not) or
-- UNRESOLVED_ACKNOWLEDGED (the check could not settle it and the expert said so, with a reason), and the check
-- itself (candidates, conflicts, model, reason). Null on rulings before this, and where nothing external was filed.
ALTER TABLE manufacturing_ruling ADD COLUMN consistency VARCHAR(32);
ALTER TABLE manufacturing_ruling ADD COLUMN consistency_detail JSONB;
