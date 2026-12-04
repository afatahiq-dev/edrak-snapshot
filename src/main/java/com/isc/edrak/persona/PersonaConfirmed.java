package com.isc.edrak.persona;

/**
 * A persona version was confirmed, by a person or by Labeeb or Nawaar on Helix's suggestion (owner, 9 November 2026):
 * published inside the confirming transaction, heard after it commits — the pains held back for want of it are tried
 * again ({@code com.isc.edrak.pain.HelixConfirmsPains}).
 */
public record PersonaConfirmed(String personaRef, String code, long version) {
}
