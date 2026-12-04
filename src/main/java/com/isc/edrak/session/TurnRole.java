package com.isc.edrak.session;

/** Who spoke a turn. Only HUMAN turns become citable statements when the session is sealed (ADR-036). */
public enum TurnRole { HUMAN, AGENT }
