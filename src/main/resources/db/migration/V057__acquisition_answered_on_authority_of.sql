-- The receiving dock: whose answer closed the question.
--
-- EdrakQi has been able to commission a gap since ruling B, and since ADR-050
-- to address it to a party. What it could never do is RECEIVE the answer.
-- Measured on a live instance on 4 October 2026, driving EdrakQi as Labeeb over
-- its own MCP surface: 97 acquisition requests commissioned, 97 still OPEN,
-- zero ever answered, zero ever closed. `grep -rn "ACQ-" src/main` returned no
-- hits at all -- nothing in the running product read or wrote an acquisition id.
--
-- The ask itself says "cite its id on the proposal that answers it". No tool
-- had a field to cite it with, nothing parsed the id out of prose, and
-- AcquisitionRequestService.answered() -- written, documented and tested --
-- had no production caller. The instruction was unfulfillable by construction,
-- and an agent that followed it to the letter left the request untouched and
-- still being re-announced as outstanding.
--
-- This column carries the second half of the answer: not what was said, but on
-- whose authority the enterprise says it.
ALTER TABLE acquisition_request
    ADD COLUMN answered_on_authority_of VARCHAR(64);

-- Deliberately NOT evidence, and the distinction is the whole point.
--
-- `answer_owed_by` is EdrakQi's record of who it ASKED (from a SUPPLY grant a
-- human made). This column is the conduit's ASSERTION of who actually answered
-- -- Labeeb naming the function inside the enterprise whose answer it carried
-- back. EdrakQi cannot verify it, and must not pretend otherwise: the thing
-- that proves whose words a claim rests on is the citation resolved against a
-- sealed statement (ADR-036, CitationService), which refuses an agent's own
-- turn as evidence. Recording the assertion is still worth doing -- it is the
-- difference between "Labeeb answered" and "Labeeb says Merchant Operations
-- answered", and a validator weighing the claim should be told which it is
-- looking at.
COMMENT ON COLUMN acquisition_request.answered_on_authority_of IS
    'The enterprise authority the conduit asserts this answer came from. An assertion, not evidence: the proof is the resolved citation. Null when the answerer claimed none.';
