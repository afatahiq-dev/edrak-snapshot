package com.isc.edrak.aspectauthority;

/** The life of an authority map version (V086). Only CONFIRMED is ever read. */
public enum AspectAuthorityMapState {
    PROPOSED,
    CONFIRMED,
    SUPERSEDED,
    REJECTED
}
