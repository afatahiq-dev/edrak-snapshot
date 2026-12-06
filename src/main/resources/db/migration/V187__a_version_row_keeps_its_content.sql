-- Edrak V187: a version row keeps its content; a grant once given is not rewritten (mining checklist C-04).
--
-- C-04: no canonical content is overwritten in place; a change creates a version row. The code holds to it (checked
-- 6 Dec 2026: every version entity maps its content columns updatable = false, and the only native UPDATEs on these
-- tables touch lifecycle columns), but only the code did. A native UPDATE, a psql session or a bulk script could
-- rewrite a confirmed statement and leave content_hash describing something else. V168 closed that for blueprints;
-- this closes it for every other version table.
--
-- Unlike a blueprint, a version row does have a life after it is written: it is proposed, confirmed, rejected,
-- superseded. So the guard is per column, not per row. Each trigger names the columns its table's lifecycle may move
-- (state, who decided and when, the end of its effective period, the optimistic-lock counter, and the few derived or
-- provenance columns the code writes); any other column changing is refused with the names of the columns that did.
-- An UPDATE that writes the same value is not a change, so Hibernate's full-row UPDATEs pass.
--
-- Deletes are not this migration's concern and are left as they are.
--
-- area_expert: a grant (what the actor may validate in the area, on what authority, for what period) is no longer
-- rewritten when a new one is given. AreaExperts.authorize closes the standing row and inserts a new one carrying the
-- same naming, with supersedes pointing back. The trigger holds that: once a row carries a grant, only its closing
-- (removed_at, removed_by, removed_reason, once) may change. Filling the grant into a naming that has none is how the
-- first grant is given and stays allowed. Production had no area_expert rows on 6 Dec 2026.

CREATE FUNCTION edrak_refuse_content_rewrite() RETURNS trigger AS $$
DECLARE
    movable TEXT[] := TG_ARGV::TEXT[];
    changed TEXT;
BEGIN
    SELECT string_agg(o.key, ', ' ORDER BY o.key) INTO changed
    FROM jsonb_each(to_jsonb(OLD)) o
    JOIN jsonb_each(to_jsonb(NEW)) n USING (key)
    WHERE NOT (o.key = ANY (movable)) AND o.value IS DISTINCT FROM n.value;
    IF changed IS NOT NULL THEN
        RAISE EXCEPTION 'A % row keeps its content; % may not change in place (C-04, V187). Record a new version.',
            TG_TABLE_NAME, changed
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION edrak_refuse_content_rewrite() IS
    'BEFORE UPDATE guard (V187, C-04): refuses a change to any column not named in the trigger''s arguments.';

-- The lifecycle every governed version shares: state, authority, end of effect, who validated and when, the lock.
CREATE TRIGGER trg_experience_version_content_fixed BEFORE UPDATE ON experience_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version');
CREATE TRIGGER trg_learning_version_content_fixed BEFORE UPDATE ON learning_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version');
CREATE TRIGGER trg_outcome_definition_version_content_fixed BEFORE UPDATE ON outcome_definition_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version');
CREATE TRIGGER trg_persona_version_content_fixed BEFORE UPDATE ON persona_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version');
CREATE TRIGGER trg_experience_pattern_version_content_fixed BEFORE UPDATE ON experience_pattern_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version');
-- search_vector is derived from the content, never content itself.
CREATE TRIGGER trg_knowledge_version_content_fixed BEFORE UPDATE ON knowledge_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version',
        'search_vector');
-- A principle is enacted from a date set when it takes effect.
CREATE TRIGGER trg_constitution_version_content_fixed BEFORE UPDATE ON constitution_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_from', 'effective_to', 'validated_by', 'validated_at',
        'record_version');
-- The validation report and validity are derived from the EAL document; the composer stamps where a version came
-- from in the run that made it (KernelComposer).
CREATE TRIGGER trg_assembly_version_content_fixed BEFORE UPDATE ON assembly_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version',
        'validation_report', 'valid', 'origin', 'origin_ref');
-- C-03: what a domain version was decided on is recorded with the decision.
CREATE TRIGGER trg_knowledge_domain_version_content_fixed BEFORE UPDATE ON knowledge_domain_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'authority_level', 'effective_to', 'validated_by', 'validated_at', 'record_version',
        'confirmation_basis', 'confirmation_ref');

-- The proposed records: decided, with a reason when rejected.
CREATE TRIGGER trg_pain_version_content_fixed BEFORE UPDATE ON pain_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');
CREATE TRIGGER trg_transaction_pattern_version_content_fixed BEFORE UPDATE ON transaction_pattern_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');
CREATE TRIGGER trg_business_service_version_content_fixed BEFORE UPDATE ON business_service_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');
CREATE TRIGGER trg_component_version_content_fixed BEFORE UPDATE ON component_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');
CREATE TRIGGER trg_solution_version_content_fixed BEFORE UPDATE ON solution_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');
CREATE TRIGGER trg_opportunity_version_content_fixed BEFORE UPDATE ON opportunity_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'validated_by', 'validated_at', 'rejection_reason', 'record_version');

-- Governance records with their own decision columns.
CREATE TRIGGER trg_aspect_authority_map_version_content_fixed BEFORE UPDATE ON aspect_authority_map_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'confirmed_by', 'confirmed_at', 'rejected_by', 'rejected_at', 'superseded_at', 'decision_reason',
        'record_version');
CREATE TRIGGER trg_standing_rule_version_content_fixed BEFORE UPDATE ON standing_rule_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_content_rewrite(
        'state', 'confirmed_by', 'confirmed_by_function', 'confirmed_at', 'suspended_by', 'suspended_at',
        'retired_by', 'retired_at', 'decision_reason');

-- area_expert: a new grant is a new row that says which one it replaces.
ALTER TABLE area_expert ADD COLUMN supersedes UUID REFERENCES area_expert (id);
COMMENT ON COLUMN area_expert.supersedes IS
    'The row this one replaced when a new grant was given (V187, C-04); the replaced row is closed, never rewritten.';

CREATE FUNCTION edrak_area_expert_grant_fixed() RETURNS trigger AS $$
BEGIN
    IF OLD.removed_at IS NOT NULL THEN
        RAISE EXCEPTION 'A closed area_expert row is kept as it was (C-04, V187).'
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF (to_jsonb(OLD) - ARRAY['removed_at', 'removed_by', 'removed_reason'])
            IS DISTINCT FROM (to_jsonb(NEW) - ARRAY['removed_at', 'removed_by', 'removed_reason'])
        AND (OLD.authorized_at IS NOT NULL
             OR (to_jsonb(OLD) - ARRAY['removed_at', 'removed_by', 'removed_reason', 'actor_type',
                     'validation_actions', 'authority_source', 'authorized_by', 'authorized_at', 'effective_from',
                     'effective_to'])
                IS DISTINCT FROM (to_jsonb(NEW) - ARRAY['removed_at', 'removed_by', 'removed_reason', 'actor_type',
                     'validation_actions', 'authority_source', 'authorized_by', 'authorized_at', 'effective_from',
                     'effective_to'])) THEN
        RAISE EXCEPTION 'An area_expert naming and its grant are not rewritten (C-04, V187). Close the row and give a '
            'new grant.' USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_area_expert_grant_fixed BEFORE UPDATE ON area_expert
    FOR EACH ROW EXECUTE FUNCTION edrak_area_expert_grant_fixed();
