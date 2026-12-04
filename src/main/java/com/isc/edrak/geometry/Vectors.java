package com.isc.edrak.geometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The encoding of a vector, in one place so that the writer, the export and
 * any future reader cannot disagree about it.
 *
 * <p>Little-endian IEEE-754 binary32, in order, no header. The same bits the
 * model produced, and the same layout {@code numpy.frombuffer(bytes,
 * dtype='&lt;f4')} expects, so the round trip from EdrakQi to a researcher's
 * notebook is the identity rather than a decimal approximation of it. This
 * matters more than it looks: a 1,024-D unit vector written as JSON decimals
 * and read back is no longer the vector whose neighbourhood was measured, and
 * every distance computed from it is quietly a different number.
 */
final class Vectors {

    /** Little-endian, because that is what every analysis stack assumes by default. */
    static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;

    private Vectors() {
    }

    static byte[] toBytes(float[] vector) {
        var buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ORDER);
        for (var value : vector) {
            buffer.putFloat(value);
        }
        return buffer.array();
    }

    static float[] fromBytes(byte[] bytes) {
        var buffer = ByteBuffer.wrap(bytes).order(ORDER);
        var vector = new float[bytes.length / Float.BYTES];
        for (var i = 0; i < vector.length; i++) {
            vector[i] = buffer.getFloat();
        }
        return vector;
    }

    /**
     * The Euclidean norm, accumulated in double precision.
     *
     * <p>Recorded rather than derived at analysis time because it answers a
     * question about the perception itself: a profile that claims to normalise
     * and returns norms drifting from 1.0 is a defect, and it is invisible
     * once the vector has been through anything.
     */
    static double norm(float[] vector) {
        var total = 0.0d;
        for (var value : vector) {
            total += (double) value * (double) value;
        }
        return Math.sqrt(total);
    }

    /** Identifies the exact input even where the text itself is not stored. */
    static String digest(String text) {
        try {
            var bytes = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform.", impossible);
        }
    }
}
