package com.isc.edrak.episode;

/** No episode with that public id. */
public class EpisodeNotFoundException extends RuntimeException {

    public EpisodeNotFoundException(String reference) {
        super("No episode %s.".formatted(reference));
    }
}
