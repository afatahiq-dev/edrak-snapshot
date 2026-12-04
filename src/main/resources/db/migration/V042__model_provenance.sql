-- Architecture ruling of 25 September 2026 (ADR-048 Stage 2, release condition
-- R4): "Every model-mediated record should be resolvable to the actual
-- model/configuration that produced it... If Labeeb cannot return model
-- identity per invocation, EdrakQi should bind the configured model/deployment
-- identity at the gateway and explicitly mark its provenance as
-- gateway-declared, rather than pretending it was endpoint-reported."
--
-- The distinction is the point. "claude-opus-5, as the endpoint said of itself"
-- and "what ISC configured this gateway to call, which the endpoint does not
-- confirm" are different claims about how much ISC knows, and collapsing them
-- would make the record say something ISC cannot stand behind.

ALTER TABLE console_chat
    ADD COLUMN model_provider   VARCHAR(64),
    ADD COLUMN model_version    VARCHAR(80),
    -- Which configuration or deployment answered: an endpoint's name when the
    -- model is reached through one, so two gateways calling themselves the same
    -- thing are still distinguishable.
    ADD COLUMN model_deployment VARCHAR(160),
    -- ENDPOINT_REPORTED: the model named itself in its own answer.
    -- GATEWAY_DECLARED: ISC configured it and the endpoint does not confirm it.
    ADD COLUMN model_provenance VARCHAR(24);

COMMENT ON COLUMN console_chat.model_provenance IS
    'ENDPOINT_REPORTED when the model named itself; GATEWAY_DECLARED when ISC bound the identity and the endpoint does not confirm it.';
