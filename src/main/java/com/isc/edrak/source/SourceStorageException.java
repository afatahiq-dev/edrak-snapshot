package com.isc.edrak.source;

/** Raised when the object store cannot preserve or return an original. */
public class SourceStorageException extends RuntimeException {

    public SourceStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
