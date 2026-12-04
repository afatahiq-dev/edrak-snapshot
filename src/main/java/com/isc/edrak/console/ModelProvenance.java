package com.isc.edrak.console;

/**
 * Which model wrote a conversation, and how much ISC actually knows about that
 * (Architecture, 25 September 2026, R4).
 *
 * <p>ADR-045 holds that the model is a configuration and is named in the
 * record. An endpoint that does not report its model per call cannot make ISC
 * stop recording one — but it must not make ISC record a guess as a fact
 * either. So the identity is bound wherever it is known, and how it was known
 * travels with it.
 *
 * @param provider   whose model it is — anthropic, openai, labeeb
 * @param modelId    the model as it is named
 * @param version    a version or snapshot when one is given, else null
 * @param deployment which configuration or endpoint answered, so two gateways
 *                   calling themselves the same thing stay distinguishable
 * @param source     how ISC came to know the identity
 */
public record ModelProvenance(String provider, String modelId, String version, String deployment, Source source) {

    public enum Source {
        /** The model named itself in its own answer. This is the strong case. */
        ENDPOINT_REPORTED,
        /**
         * ISC configured this identity and the endpoint does not confirm it.
         * A record carrying this says so: it is ISC's word about its own
         * configuration, not the endpoint's word about itself.
         */
        GATEWAY_DECLARED
    }

    /** What the endpoint said of itself. */
    public static ModelProvenance reported(String provider, String modelId, String deployment) {
        return new ModelProvenance(provider, modelId, null, deployment, Source.ENDPOINT_REPORTED);
    }

    /** What ISC configured, where the endpoint says nothing about which model answered. */
    public static ModelProvenance declared(String provider, String modelId, String deployment) {
        return new ModelProvenance(provider, modelId, null, deployment, Source.GATEWAY_DECLARED);
    }

    /** How a person should read it, in one line. */
    public String asRead() {
        var name = modelId == null || modelId.isBlank() ? "an unnamed model" : modelId;
        var where = deployment == null || deployment.isBlank() ? "" : " through " + deployment;
        return source == Source.ENDPOINT_REPORTED
                ? name + where + ", as it named itself"
                : name + where + ", as ISC configured it — the endpoint does not confirm which model answered";
    }
}
