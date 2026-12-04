package com.isc.edrak.wire;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A response that keeps a copy of what it sends, and sends it exactly as it
 * would have been sent.
 *
 * <p>Spring's {@code ContentCachingResponseWrapper} was the obvious choice and
 * the wrong one: it <em>holds</em> the body until it is copied out at the end,
 * which changes when the agent receives anything and would turn a server-sent
 * stream into a buffer that never drains. This wrapper writes every byte
 * through to the real response the moment it is written and keeps a bounded
 * copy beside it. Flushing, committing, errors and async writes behave as they
 * did without it, because they are the real response's.
 *
 * <p>The copy is bounded at {@code keep}; past that only the count grows, so a
 * download of any size costs the capture a fixed amount of memory and the true
 * size is still known. {@link #stopListening()} ends the copy altogether for a
 * stream whose opening has been recorded: its frames are another channel's to
 * hear, and keeping them here would be both a second capture and a leak for
 * the life of the stream.
 */
final class HeardResponse extends HttpServletResponseWrapper {

    private final int keep;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final StringBuilder chars = new StringBuilder();
    private long sent;
    private volatile boolean listening = true;
    private ServletOutputStream stream;
    private PrintWriter writer;

    HeardResponse(HttpServletResponse response, int keep) {
        super(response);
        this.keep = keep;
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (stream == null) {
            stream = new Tee(super.getOutputStream());
        }
        return stream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (writer == null) {
            // A PrintWriter over a Writer adds no buffer of its own, so a
            // flush still reaches the container when the caller asks for one.
            writer = new PrintWriter(new TeeWriter(super.getWriter()));
        }
        return writer;
    }

    /** From here on, write through and keep nothing. */
    void stopListening() {
        listening = false;
    }

    /** Bytes or characters sent so far, whether or not they were kept. */
    synchronized long sent() {
        return sent;
    }

    /** True when more was sent than was kept. */
    synchronized boolean partial() {
        return sent > keep;
    }

    /** What was kept, as text, in the response's own encoding. */
    synchronized String kept() {
        var text = new StringBuilder();
        if (bytes.size() > 0) {
            text.append(bytes.toString(charset()));
        }
        text.append(chars);
        return text.toString();
    }

    private Charset charset() {
        try {
            var name = getCharacterEncoding();
            return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (RuntimeException unknown) {
            return StandardCharsets.UTF_8;
        }
    }

    private synchronized void keepBytes(byte[] b, int off, int len) {
        if (!listening) {
            return;
        }
        var room = (int) Math.max(0, keep - sent);
        if (room > 0) {
            bytes.write(b, off, Math.min(room, len));
        }
        sent += len;
    }

    private synchronized void keepChars(char[] c, int off, int len) {
        if (!listening) {
            return;
        }
        var room = (int) Math.max(0, keep - sent);
        if (room > 0) {
            chars.append(c, off, Math.min(room, len));
        }
        sent += len;
    }

    /** The real stream first, then the copy: what the agent receives never waits on the capture. */
    private final class Tee extends ServletOutputStream {

        private final ServletOutputStream real;

        Tee(ServletOutputStream real) {
            this.real = real;
        }

        @Override
        public void write(int b) throws IOException {
            real.write(b);
            keepBytes(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            real.write(b, off, len);
            keepBytes(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            real.flush();
        }

        @Override
        public void close() throws IOException {
            real.close();
        }

        @Override
        public boolean isReady() {
            return real.isReady();
        }

        @Override
        public void setWriteListener(WriteListener listener) {
            real.setWriteListener(listener);
        }
    }

    private final class TeeWriter extends Writer {

        private final PrintWriter real;

        TeeWriter(PrintWriter real) {
            this.real = real;
        }

        @Override
        public void write(char[] c, int off, int len) {
            real.write(c, off, len);
            keepChars(c, off, len);
        }

        @Override
        public void flush() {
            real.flush();
        }

        @Override
        public void close() {
            real.close();
        }
    }
}
