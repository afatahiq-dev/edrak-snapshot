package com.isc.edrak.semantic.bilingual;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;

/**
 * Language-neutral vectors from any dense embedding model.
 *
 * <p>A multilingual model places an English question nearer to English
 * passages than to the Arabic passage that answers it — measured on BGE-M3
 * as recall@1 of 0.00 across languages while recall@5 is 0.92: the right
 * document is there, and a same-language one always outranks it. This
 * decorator embeds every text twice, as written and as translated into the
 * other language, and averages the two unit vectors (renormalised). Both
 * sides — the indexed passage and the question — then carry both languages,
 * and the language of writing stops being a ranking signal.
 *
 * <p>It is a candidate definition for A1, measured by the same frozen set as
 * every other, and it touches nothing in recall: the delegate is any
 * {@link EmbeddingModel}, the output is one vector per text of the same
 * size. Script detection decides the source language; a text with no
 * Arabic and no Latin letters is embedded once, untranslated.
 */
public class BilingualEmbeddingModel implements EmbeddingModel {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(BilingualEmbeddingModel.class);

    private final EmbeddingModel delegate;
    private final Translator translator;
    private final double weight;

    public BilingualEmbeddingModel(EmbeddingModel delegate, Translator translator, double weight) {
        this.delegate = delegate;
        this.translator = translator;
        this.weight = weight;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var texts = request.getInstructions();
        if (texts == null || texts.isEmpty()) {
            return delegate.call(request);
        }
        // Translate by language group, one call per direction.
        var translated = new String[texts.size()];
        var enIdx = new ArrayList<Integer>();
        var arIdx = new ArrayList<Integer>();
        for (var i = 0; i < texts.size(); i++) {
            switch (Script.of(texts.get(i))) {
                case ARABIC -> arIdx.add(i);
                case LATIN -> enIdx.add(i);
                default -> { }
            }
        }
        fill(translated, texts, enIdx, "en", "ar");
        fill(translated, texts, arIdx, "ar", "en");

        // One delegate call: originals first, then the translations that exist.
        var batch = new ArrayList<String>(texts);
        var translationSlot = new int[texts.size()];
        var rejected = new java.util.EnumMap<DegenerateTranslation.Reason, Integer>(
                DegenerateTranslation.Reason.class);
        for (var i = 0; i < texts.size(); i++) {
            // A translation that has collapsed into a loop is not a
            // translation, and averaging it in would put noise into half the
            // vector. Measured on staging 6 October 2026: of the 58 indexed
            // vectors, three carried one — the worst being KN-00000016, whose
            // Arabic output is "و 2، و 2،" eighty-five times and then
            // "- و - و" to the end. Forced the other way the same text comes
            // back as 255 musical-note characters. Either direction, half that
            // entry's vector was noise.
            //
            // The fallback is the one that already exists for a text with no
            // translation — embed it once, as written. One language is worse
            // than two; half a vector of a loop is simply wrong.
            var reason = DegenerateTranslation.reasonFor(texts.get(i), translated[i]);
            if (reason == null) {
                translationSlot[i] = batch.size();
                batch.add(translated[i]);
                continue;
            }
            translationSlot[i] = -1;
            if (reason != DegenerateTranslation.Reason.ABSENT) {
                rejected.merge(reason, 1, Integer::sum);
            }
        }
        if (!rejected.isEmpty()) {
            // Said out loud and broken down by cause, because the alternative
            // is a vector that is quietly monolingual and a recall number
            // nobody can explain — and because a guard that reports only a
            // total cannot be told apart from a guard that is wrong. The text
            // itself is not logged: it is governed content and this is not the
            // place for a copy of it.
            log.warn("{} of {} translation(s) were left out of the vector {}; those texts are "
                    + "embedded in one language only.",
                    rejected.values().stream().mapToInt(Integer::intValue).sum(), texts.size(), rejected);
        }
        var response = delegate.call(new EmbeddingRequest(batch, request.getOptions()));
        var results = response.getResults();
        var out = new ArrayList<Embedding>(texts.size());
        for (var i = 0; i < texts.size(); i++) {
            var original = results.get(i).getOutput();
            if (translationSlot[i] < 0) {
                out.add(new Embedding(original, i));
                continue;
            }
            out.add(new Embedding(average(original, results.get(translationSlot[i]).getOutput(), weight), i));
        }
        return new EmbeddingResponse(out, response.getMetadata());
    }

    private void fill(String[] translated, List<String> texts, List<Integer> idx, String source, String target) {
        if (idx.isEmpty()) {
            return;
        }
        var in = new ArrayList<String>(idx.size());
        var slots = new ArrayList<Integer>(idx.size());
        for (var i : idx) {
            in.add(texts.get(i));
            slots.add(i);
        }
        var out = translator.translate(in, source, target);
        for (var k = 0; k < slots.size(); k++) {
            translated[slots.get(k)] = out.get(k);
        }
    }

    /** (1−w)·a + w·b, renormalised to unit length; both inputs are unit vectors from the delegate. */
    static float[] average(float[] a, float[] b, double w) {
        var v = new float[a.length];
        double norm = 0;
        for (var i = 0; i < a.length; i++) {
            v[i] = (float) ((1 - w) * a[i] + w * b[i]);
            norm += v[i] * v[i];
        }
        norm = Math.sqrt(norm);
        if (norm > 0) {
            for (var i = 0; i < v.length; i++) {
                v[i] = (float) (v[i] / norm);
            }
        }
        return v;
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    enum Script {
        ARABIC, LATIN, OTHER;

        static Script of(String text) {
            int arabic = 0, latin = 0;
            for (var i = 0; i < text.length(); i++) {
                var c = text.charAt(i);
                var block = Character.UnicodeBlock.of(c);
                if (block == Character.UnicodeBlock.ARABIC || block == Character.UnicodeBlock.ARABIC_SUPPLEMENT
                        || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B) {
                    arabic++;
                } else if (Character.isLetter(c) && c < 0x0250) {
                    latin++;
                }
            }
            if (arabic == 0 && latin == 0) {
                return OTHER;
            }
            return arabic >= latin ? ARABIC : LATIN;
        }
    }
}
