package com.isc.edrak.geometry;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * The geometry switch and its dials.
 *
 * <p><strong>Deliberately not a {@code @ConfigurationProperties} bean.</strong>
 * {@code EdrakApplication} carries {@code @ConfigurationPropertiesScan}, so
 * annotating this record would register it in every context whether the
 * feature is on or not. Acceptance criterion AC-11 asks that capture be
 * provably inert when off, and the cleanest proof available is arithmetic: with
 * the switch off this package contributes <em>zero</em> beans, and a test can
 * assert the count rather than argue about a branch. Binding it by hand inside
 * {@link GeometryConfiguration} costs three lines and buys that.
 *
 * @param enabled          the whole feature. Absent means off, and off means
 *                         nothing in this package is constructed
 * @param recordText       whether the exact text handed to the encoder is
 *                         stored beside its vector. On by default because the
 *                         directive asks for exact raw text; ISC can turn it
 *                         off and keep the digest, which still proves two runs
 *                         asked the same thing
 * @param captureDocuments whether stored-side embeddings are captured too. Off
 *                         by default: a full re-projection embeds the entire
 *                         corpus, and capturing that writes one row per record
 *                         per rebuild for evidence the index already holds
 * @param queueCapacity    how many captures may wait to be written before the
 *                         oldest are dropped. Bounded on purpose — evidence
 *                         collection must never become back-pressure on a
 *                         conversation
 * @param probeTopK        the neighbourhood size a probe asks for
 * @param exportMaxRows    the ceiling on one export, so an unqualified request
 *                         cannot stream the whole table by accident
 */
public record GeometryProperties(
        boolean enabled,
        Boolean recordText,
        boolean captureDocuments,
        int queueCapacity,
        int probeTopK,
        int exportMaxRows) {

    public GeometryProperties {
        recordText = recordText == null || recordText;
        queueCapacity = queueCapacity <= 0 ? 4096 : queueCapacity;
        probeTopK = probeTopK <= 0 ? 25 : probeTopK;
        exportMaxRows = exportMaxRows <= 0 ? 200_000 : exportMaxRows;
    }

    /** Everything off, which is what a deployment that says nothing gets. */
    public static GeometryProperties off() {
        return new GeometryProperties(false, true, false, 0, 0, 0);
    }

    static GeometryProperties bind(Environment environment) {
        return Binder.get(environment)
                .bind("edrak.geometry", GeometryProperties.class)
                .orElseGet(GeometryProperties::off);
    }

    public boolean textRecorded() {
        return Boolean.TRUE.equals(recordText);
    }
}
