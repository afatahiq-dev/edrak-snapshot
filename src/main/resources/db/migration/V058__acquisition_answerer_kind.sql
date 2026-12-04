-- A person to interview, or a capability to call.
--
-- The owner's rule of 4 October 2026: "in the enterprise agent the authority
-- can be a human or a capability built up and authorized -- AML and risk
-- management can be represented by a capability exposed through an MCP."
--
-- The distinction is not decoration. It decides how the answer can be
-- evidenced at all: a person's answer resolves against a sealed statement of
-- the conversation they spoke in (ADR-036), and a capability's answer is a
-- record carrying the identity of the thing that produced it. It also decides
-- what EdrakQi should tell the carrier to go and do -- hold a conversation, or
-- make a call -- and those are not the same instruction.
ALTER TABLE acquisition_request
    ADD COLUMN answer_owed_by_kind VARCHAR(16);

ALTER TABLE acquisition_request
    ADD CONSTRAINT ck_acquisition_answerer_kind
        CHECK (answer_owed_by_kind IS NULL OR answer_owed_by_kind IN ('HUMAN', 'CAPABILITY'));

COMMENT ON COLUMN acquisition_request.answer_owed_by_kind IS
    'Whether the party owing this answer is a person to interview (HUMAN) or an authorised capability to call (CAPABILITY). Null when nobody is answerable yet, or when the answerer came from a SUPPLY grant, which names a function and cannot say which it is.';
