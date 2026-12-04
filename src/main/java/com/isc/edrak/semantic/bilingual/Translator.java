package com.isc.edrak.semantic.bilingual;

import java.util.List;

/** Arabic ⇄ English, in the boundary. Text in, text out; nothing retained. */
public interface Translator {

    /** Translates every text from {@code source} to {@code target}, in order. */
    List<String> translate(List<String> texts, String source, String target);
}
