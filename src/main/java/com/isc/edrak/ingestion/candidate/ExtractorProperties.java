package com.isc.edrak.ingestion.candidate;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The C1 comprehension candidates and how each is reached
 * (ADR-034: comprehension is a seam; C1: every candidate behind it).
 *
 * <p>{@code candidate} names which extractor bean exists. Absent, the
 * deterministic placeholder stays the only extractor, which is the state a
 * deployment inherits: a model reading institutional documents is asked for,
 * never defaulted into. Every credential comes from the environment; nothing
 * here is a secret and nothing here may be made one.
 *
 * @param candidate which candidate to declare: {@code anthropic}, {@code openai},
 *                  {@code ollama} or {@code remote}; absent means none
 * @param batching  how a long document is split across model calls
 * @param anthropic the Anthropic candidate
 * @param openai    the OpenAI candidate
 * @param ollama    the local Ollama candidate
 * @param remote    the remote comprehension agent (Labeeb) candidate
 */
@ConfigurationProperties(prefix = "edrak.ingestion.extractor")
public record ExtractorProperties(
        String candidate,
        Batching batching,
        Anthropic anthropic,
        OpenAi openai,
        Ollama ollama,
        Remote remote) {

    public ExtractorProperties {
        candidate = blankToNull(candidate);
        batching = batching == null ? new Batching(0, 0) : batching;
        anthropic = anthropic == null ? new Anthropic(null, null, null, null, 0, null) : anthropic;
        openai = openai == null ? new OpenAi(null, null, null, null, null, null) : openai;
        ollama = ollama == null ? new Ollama(null, null, null, null) : ollama;
        remote = remote == null ? new Remote(null, null, null, null, null) : remote;
    }

    /**
     * Segment batching for documents longer than one call should carry.
     * Indexes stay those of the whole document, so a citation means the same
     * thing whichever call produced it.
     *
     * @param maxSegmentsPerCall   the most segments offered in one call
     * @param maxCharactersPerCall the most segment text offered in one call; a
     *                             single longer segment is offered alone
     */
    public record Batching(int maxSegmentsPerCall, int maxCharactersPerCall) {
        public Batching {
            maxSegmentsPerCall = maxSegmentsPerCall <= 0 ? 60 : maxSegmentsPerCall;
            maxCharactersPerCall = maxCharactersPerCall <= 0 ? 24_000 : maxCharactersPerCall;
        }
    }

    /**
     * @param apiKey    from {@code ANTHROPIC_API_KEY}; never from a file in the tree
     * @param baseUrl   an alternative Messages API base URL; tests point it at a stub
     * @param model     the model; part of the candidate's identity
     * @param effort    the effort level: low, medium, high, xhigh or max
     * @param maxTokens the output ceiling; a response that hits it is refused,
     *                  not parsed, because a truncated JSON document is not a
     *                  candidate's answer
     * @param timeout   per-call HTTP timeout
     */
    public record Anthropic(String apiKey, String baseUrl, String model, String effort,
                            long maxTokens, Duration timeout) {
        public Anthropic {
            apiKey = blankToNull(apiKey);
            baseUrl = blankToNull(baseUrl);
            model = model == null || model.isBlank() ? "claude-sonnet-5" : model.strip();
            effort = effort == null || effort.isBlank() ? "high" : effort.strip().toLowerCase();
            maxTokens = maxTokens <= 0 ? 16_000 : maxTokens;
            timeout = timeout == null ? Duration.ofMinutes(5) : timeout;
        }
    }

    /**
     * @param apiKey      from {@code SPRING_AI_OPENAI_API_KEY}
     * @param baseUrl     the Chat Completions base URL, {@code /v1} included
     * @param model       the model; part of the candidate's identity
     * @param temperature sampling temperature, 0 for determinism; null omits it,
     *                    which reasoning models require
     * @param seed        the best-effort determinism seed the API offers
     * @param timeout     per-call HTTP timeout
     */
    public record OpenAi(String apiKey, String baseUrl, String model, Double temperature,
                         Integer seed, Duration timeout) {
        public OpenAi {
            apiKey = blankToNull(apiKey);
            baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : stripSlash(baseUrl);
            model = model == null || model.isBlank() ? "gpt-4.1" : model.strip();
            timeout = timeout == null ? Duration.ofMinutes(5) : timeout;
        }
    }

    /**
     * @param baseUrl the Ollama server, without {@code /api}
     * @param model   the local model; part of the candidate's identity
     * @param seed    sampling seed; with temperature 0 this pins the output
     * @param timeout per-call HTTP timeout; local inference is slow
     */
    public record Ollama(String baseUrl, String model, Integer seed, Duration timeout) {
        public Ollama {
            baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://localhost:11434" : stripSlash(baseUrl);
            model = model == null || model.isBlank() ? "qwen3" : model.strip();
            seed = seed == null ? 7 : seed;
            timeout = timeout == null ? Duration.ofMinutes(10) : timeout;
        }
    }

    /**
     * The remote comprehension agent of the 2026-09-15 observation. EdrakQi
     * calls it; it never writes to EdrakQi.
     *
     * @param url     the endpoint that receives segments and returns candidates
     * @param token   the outbound bearer credential, from {@code EDRAK_LABEEB_TOKEN}
     * @param name    the agent's name, recorded as {@code remote:<name>}
     * @param version the pinned declared version; every response must declare
     *                the same one, or the run stops
     * @param timeout per-call HTTP timeout
     */
    public record Remote(String url, String token, String name, String version, Duration timeout) {
        public Remote {
            url = blankToNull(url);
            token = blankToNull(token);
            name = name == null || name.isBlank() ? "labeeb" : name.strip();
            version = blankToNull(version);
            timeout = timeout == null ? Duration.ofMinutes(5) : timeout;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String stripSlash(String url) {
        var stripped = url.strip();
        return stripped.endsWith("/") ? stripped.substring(0, stripped.length() - 1) : stripped;
    }
}
