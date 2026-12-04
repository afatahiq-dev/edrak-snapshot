package com.isc.edrak.source;

/**
 * Preservation of original source files (specification section 7).
 *
 * <p>A port, not an implementation detail: the enterprise object store is an
 * S3-compatible service, but Edrak's domain must not know that. Stored objects
 * are immutable — a correction is a new artifact, never an overwrite, because
 * knowledge already confirmed cites the bytes that were there at the time.
 */
public interface SourceObjectStore {

    /**
     * @param key         storage key, unique per artifact
     * @param content     the original bytes
     * @param contentType declared media type
     * @return where the bytes were preserved
     */
    StoredObject put(String key, byte[] content, String contentType);

    /** @return the preserved bytes, for re-extraction or reviewer download */
    byte[] get(String objectUri);
}
