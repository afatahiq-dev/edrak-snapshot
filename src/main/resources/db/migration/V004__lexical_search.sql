-- Edrak V004: lexical search over canonical memory (M4).
--
-- Specification references:
--   section 11    recall engine, step 6 "Lexical/metadata search (PostgreSQL)"
--   section 11.1  ranking factors, "lexical relevance"
--   section 25    "Arabic + English text preservation and retrieval architecture
--                  from start"
--
-- Semantic search finds passages that mean something similar. Lexical search
-- finds the ones that say a particular word — a policy number, a merchant
-- category code, a proper noun — which is exactly what an embedding is worst at
-- and what a person asking about "category 5967" actually wants. The recall
-- engine needs both.

-- ---------------------------------------------------------------------------
-- Two text-search configurations, concatenated into one vector.
--
-- 'english' contributes stemmed tokens, so "verifies" matches "verification".
-- 'simple' contributes the raw tokens, which is what makes this work for Arabic:
-- PostgreSQL ships no Arabic stemmer, and running Arabic text through the
-- English one would mangle it. Section 25 requires both languages to be
-- retrievable from the start, and indexing both forms is the way to get that
-- without a language-detection step that would itself be wrong sometimes.
--
-- Both calls use the two-argument form, which is IMMUTABLE and therefore
-- permitted in a generated column. The one-argument form depends on a session
-- setting and is not.
-- ---------------------------------------------------------------------------
ALTER TABLE knowledge_version
    ADD COLUMN search_vector tsvector GENERATED ALWAYS AS (
        to_tsvector('english', coalesce(title, '') || ' ' || coalesce(content, ''))
        || to_tsvector('simple', coalesce(title, '') || ' ' || coalesce(content, ''))
    ) STORED;

CREATE INDEX ix_knowledge_version_search ON knowledge_version USING GIN (search_vector);

COMMENT ON COLUMN knowledge_version.search_vector IS
    'Lexical index over title and content, in English-stemmed and raw forms '
    '(section 25: Arabic and English retrievable from the start). Generated, '
    'never written by the application.';
