-- Who owes the answer, as distinct from who confirms it.
--
-- EdrakQi commissions a request when an experience cycle lacks evidence, and
-- until now the request could say what was needed, what evidence would do, and
-- which function would confirm what came back — and nothing about which party
-- in the business must actually speak. So an ask reached Labeeb with no
-- addressee, and Labeeb did the only thing an agent can do with an unaddressed
-- question: it answered it. Twenty-seven of twenty-nine experience proposals on
-- staging came from labeeb with no persona and no evidence behind them.
--
-- The owner's direction (3 October): "EdrakQi should delegate Labeeb to collect
-- answers from authorized business entities since Labeeb is connected to the
-- enterprise." So the request names the party, Labeeb carries the question to
-- them and the answer back, and the answer arrives as that party's words or a
-- record with its identity — never as Labeeb's own.
--
-- Expressed in the authority model rather than a new register, because that
-- model already governs by domain, already carries an effective window and a
-- revocation, and already requires a human to grant.

-- 1. Authority has two kinds, and they must never be confused.
--
-- CONFIRM is what every existing grant is: the right to decide that something
-- is true. SUPPLY is the new one: the obligation to answer for a domain. A
-- SUPPLY grant confers no right to confirm anything — if it did, authorising a
-- business owner to answer a question would also let them sign their own
-- answer, which is the one separation this system protects everywhere else
-- (an agent may never confirm; agents carry the pen, humans sign). Every
-- caller-facing authority check filters on CONFIRM explicitly.
ALTER TABLE authority_assignment
    ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'CONFIRM';

ALTER TABLE authority_assignment
    ADD CONSTRAINT ck_authority_kind CHECK (kind IN ('CONFIRM', 'SUPPLY'));

-- Existing rows are CONFIRM by construction: they were granted when CONFIRM was
-- the only kind there was. The default above has already set them; it stays so
-- that a grant written without a kind means the conservative one.
COMMENT ON COLUMN authority_assignment.kind IS
    'CONFIRM: may decide a claim is true. SUPPLY: owes answers for the domain, and may confirm nothing.';

-- A function may hold both kinds over the same domain, so uniqueness is per
-- kind. V011's index was `(function_code, domain_code) WHERE revoked_at IS
-- NULL`, written when CONFIRM was the only kind and one grant per function and
-- domain was therefore the whole truth. Its reason still holds exactly as
-- written — "a second would make the effective authority level depend on row
-- order, which is exactly the ambiguity a governance table must not have" — and
-- applies per kind: two live CONFIRM grants are still that ambiguity, while a
-- CONFIRM beside a SUPPLY is two separate acts a human took for two separate
-- reasons. Without this the database refuses the one pairing the SUPPLY kind
-- exists to create, which is how the test for it failed.
DROP INDEX ux_authority_live;

CREATE UNIQUE INDEX ux_authority_live
    ON authority_assignment (function_code, domain_code, kind)
    WHERE revoked_at IS NULL;

CREATE INDEX ix_authority_kind_domain ON authority_assignment (kind, domain_code)
    WHERE revoked_at IS NULL;

-- 2. The request records who owes the answer.
--
-- Nullable on purpose. A domain with no SUPPLY grant does not stop EdrakQi
-- commissioning: the gap is real whether or not anyone has been made
-- answerable for it, and a request that refused to open until the register was
-- filled would be the persona gate again — a gate nobody can satisfy, which
-- stops reading as governance and starts reading as a broken button. Instead
-- the request stands with no addressee and says so, which is a thing a
-- validator can see and fix.
ALTER TABLE acquisition_request
    ADD COLUMN answer_owed_by VARCHAR(64);

COMMENT ON COLUMN acquisition_request.answer_owed_by IS
    'The function that owes this answer, from a SUPPLY authority grant over the domain. Null when nobody has been made answerable yet — which the delegation says out loud rather than hiding.';
