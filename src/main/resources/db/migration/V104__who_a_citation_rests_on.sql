-- Standing rules (owner, 18 October 2026): knowledge is confirmed under a
-- rule only when it rests on enough distinct people. Who a citation rests on
-- was nowhere a query could count: a resolved citation pointed at a sealed
-- statement, and the person behind that statement had to be worked out each
-- time from the fragment, its conversation and the session it was sealed
-- from. V097 settled the rule for pains; this applies the same rule to every
-- citation of a sealed statement, once, when it is bound.
--
-- object_source_ref.person_key is the person whose statement the citation is
-- bound to, by V097's rule, in this order:
--
--   'human:'   || acting_for_id   the conversation was sealed from a session
--                                 acting for a HUMAN principal (Labeeb in that
--                                 person's interview session);
--   'speaker:' || ref             otherwise the statement's speaker_principal_ref;
--   'session:' || SES-            otherwise the session itself (one interview
--                                 session is one person, ELCP §3).
--
-- Null while the citation is pending, and for a citation of a document or a
-- capability's answer: those are sources, not people. Written by
-- CitationService when it binds; backfilled here for what is already bound.
-- The key is never returned; only counts of distinct keys leave the record.
--
-- The three validation_record columns the standing rules need, and the outbox
-- admitting CONVERSATION_SEALED, are V103's, not this migration's.

ALTER TABLE object_source_ref ADD COLUMN person_key VARCHAR(240);

UPDATE object_source_ref r
   SET person_key = CASE
           WHEN s.acting_for_type = 'HUMAN' AND coalesce(btrim(s.acting_for_id), '') <> ''
               THEN 'human:' || btrim(s.acting_for_id)
           WHEN coalesce(btrim(f.speaker_principal_ref), '') <> ''
               THEN 'speaker:' || btrim(f.speaker_principal_ref)
           ELSE 'session:' || regexp_replace(coalesce(a.session_id, a.public_id), '^ses:', '')
       END
  FROM source_fragment f
  JOIN source_artifact a ON a.id = f.source_artifact_id
  LEFT JOIN agent_session s ON a.session_id = 'ses:' || s.public_id
 WHERE r.source_fragment_id = f.id
   AND r.person_key IS NULL
   AND a.kind = 'CONVERSATION'
   AND f.locator_type = 'STATEMENT';

CREATE INDEX ix_object_source_ref_person ON object_source_ref (object_type, object_id) WHERE person_key IS NOT NULL;

COMMENT ON COLUMN object_source_ref.person_key IS
  'The person whose sealed statement this citation is bound to (V097''s rule): human:<acting_for_id>, '
  'speaker:<speaker_principal_ref> or session:<SES->. Null while pending and for documents and capability answers. '
  'Never returned; only distinct counts are.';

-- The people a knowledge version rests on: one row per distinct person, from
-- its quote citations bound to sealed statements and from the sealed
-- statements it cites by fragment id (knowledge_version_source_ref).
CREATE VIEW knowledge_citation_person AS
SELECT r.object_id AS knowledge_version_id, r.person_key
  FROM object_source_ref r
 WHERE r.object_type = 'KNOWLEDGE_VERSION'
   AND r.person_key IS NOT NULL
UNION
SELECT k.knowledge_version_id,
       CASE
           WHEN s.acting_for_type = 'HUMAN' AND coalesce(btrim(s.acting_for_id), '') <> ''
               THEN 'human:' || btrim(s.acting_for_id)
           WHEN coalesce(btrim(f.speaker_principal_ref), '') <> ''
               THEN 'speaker:' || btrim(f.speaker_principal_ref)
           ELSE 'session:' || regexp_replace(coalesce(a.session_id, a.public_id), '^ses:', '')
       END
  FROM knowledge_version_source_ref k
  JOIN source_fragment f ON f.id = k.source_fragment_id
  JOIN source_artifact a ON a.id = f.source_artifact_id
  LEFT JOIN agent_session s ON a.session_id = 'ses:' || s.public_id
 WHERE a.kind = 'CONVERSATION'
   AND f.locator_type = 'STATEMENT';

COMMENT ON VIEW knowledge_citation_person IS
  'Standing rules (owner, 18 Oct 2026): the distinct people a knowledge version rests on, by V097''s person_key rule.';
