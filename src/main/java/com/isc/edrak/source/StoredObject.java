package com.isc.edrak.source;

/**
 * The result of preserving an original file (specification section 2:
 * "Documents are evidence").
 *
 * @param objectUri where the original now lives, recorded on the artifact
 * @param versionId object store version, when the store is versioned
 * @param sizeBytes bytes actually stored
 * @param sha256    hash of the stored bytes, recomputed by the store
 */
public record StoredObject(String objectUri, String versionId, long sizeBytes, String sha256) {
}
