package com.isc.edrak.directed;

import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Reads {@code say.intent} out of a directive the model is still writing, for
 * the {@code directive.delta} events of BAIP-001 §9.2 (ADR-056).
 *
 * <p>The model is asked to write {@code move} first and {@code say.intent}
 * first inside {@code say}. Nothing is handed on until the move has been read
 * and is one the turn allows, and is not a move with exact wording; then the
 * intent's characters are decoded as they arrive (JSON escapes included) and
 * handed on in pieces of at least {@link #PIECE} characters, and the rest when
 * the string closes. A {@code stop} predicate, asked before every piece, ends
 * the stream for good: the guard's cheap checks on what has been written so
 * far (an echo of the expert's words, an instruction in them).
 *
 * <p>A delta is never a directive. The {@code directive} event that follows is
 * the move, and it may be the fallback.
 */
final class IntentStream {

    static final int PIECE = 24;

    private static final Pattern MOVE = Pattern.compile("\"move\"\\s*:\\s*\"([A-Za-z_]+)\"");
    private static final Pattern INTENT = Pattern.compile("\"intent\"\\s*:\\s*\"");

    private final Set<Move> allowed;
    private final Consumer<String> sink;
    private final Predicate<String> stop;
    private final StringBuilder raw = new StringBuilder();
    private final StringBuilder intent = new StringBuilder();
    private Move move;
    private int at = -1;
    private int sent;
    private boolean closed;
    private boolean stopped;

    IntentStream(Set<Move> allowed, Consumer<String> sink, Predicate<String> stop) {
        this.allowed = allowed;
        this.sink = sink;
        this.stop = stop;
    }

    /** The move read so far, or null. */
    Move move() {
        return move;
    }

    void feed(String chunk) {
        if (chunk == null || chunk.isEmpty() || closed || stopped) {
            return;
        }
        raw.append(chunk);
        if (move == null) {
            var m = MOVE.matcher(raw);
            if (!m.find()) {
                return;
            }
            try {
                move = Move.valueOf(m.group(1).toUpperCase());
            } catch (IllegalArgumentException invented) {
                stopped = true;
                return;
            }
            if (!allowed.contains(move)) {
                stopped = true;
                return;
            }
        }
        if (at < 0) {
            var m = INTENT.matcher(raw);
            if (!m.find()) {
                return;
            }
            at = m.end();
        }
        decode();
        flush(closed);
    }

    /** Whatever is still held: the model finished. */
    void finish() {
        flush(true);
    }

    private void decode() {
        while (at < raw.length() && !closed) {
            var c = raw.charAt(at);
            if (c == '"') {
                closed = true;
                at++;
                return;
            }
            if (c != '\\') {
                intent.append(c);
                at++;
                continue;
            }
            if (at + 1 >= raw.length()) {
                return; // the escape's second half has not arrived
            }
            var e = raw.charAt(at + 1);
            switch (e) {
                case 'n', 'r', 't' -> {
                    intent.append(' ');
                    at += 2;
                }
                case 'u' -> {
                    if (at + 6 > raw.length()) {
                        return;
                    }
                    try {
                        intent.append((char) Integer.parseInt(raw.substring(at + 2, at + 6), 16));
                    } catch (NumberFormatException broken) {
                        stopped = true;
                        return;
                    }
                    at += 6;
                }
                default -> {
                    intent.append(e);
                    at += 2;
                }
            }
        }
    }

    private void flush(boolean all) {
        if (stopped) {
            return;
        }
        var pending = intent.length() - sent;
        if (pending <= 0 || (!all && pending < PIECE)) {
            return;
        }
        if (stop.test(intent.toString())) {
            stopped = true;
            return;
        }
        sink.accept(intent.substring(sent));
        sent = intent.length();
    }
}
