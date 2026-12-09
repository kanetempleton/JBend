package com.testkit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A plain TCP client for talking to a JBend server byte by byte, so tests can
 * send exactly what they mean (split packets, bad frames, pipelined requests)
 * and see exactly what comes back.
 */
public class RawClient implements AutoCloseable {

    public final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    public RawClient(int port) {
        this("127.0.0.1", port);
    }

    public RawClient(String host, int port) {
        try {
            socket = new Socket(host, port);
            socket.setSoTimeout(5000);
            socket.setTcpNoDelay(true);
            in = socket.getInputStream();
            out = socket.getOutputStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public RawClient send(byte[] b) {
        try {
            out.write(b);
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    public RawClient send(String s) {
        return send(s.getBytes(StandardCharsets.UTF_8));
    }

    /** Send one byte at a time with a pause between, to make the server deal with fragments. */
    public RawClient trickle(byte[] b, int pauseMs) {
        for (byte x : b) {
            send(new byte[]{x});
            TestKit.sleep(pauseMs);
        }
        return this;
    }

    public int read() {
        try {
            return in.read();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Exactly {@code n} bytes. */
    public byte[] readBytes(int n) {
        byte[] b = new byte[n];
        int got = 0;
        try {
            while (got < n) {
                int r = in.read(b, got, n - got);
                if (r < 0)
                    throw new AssertionError("Connection closed after " + got + " of " + n + " bytes");
                got += r;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b;
    }

    /** One line, without its line ending. Null if the server closed the connection first. */
    public String readLine() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int c = read();
            if (c < 0)
                return b.size() == 0 ? null : b.toString(StandardCharsets.UTF_8);
            if (c == '\n')
                break;
            b.write(c);
        }
        String s = new String(b.toByteArray(), StandardCharsets.UTF_8);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    /** Everything until the server closes the connection. */
    public byte[] readAll() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0)
                b.write(buf, 0, n);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }

    /** True if the server closes the connection within {@code ms} (data sent before the close is skipped). */
    public boolean closedWithin(int ms) {
        long end = System.currentTimeMillis() + ms;
        try {
            while (System.currentTimeMillis() < end) {
                socket.setSoTimeout((int) Math.max(1, end - System.currentTimeMillis()));
                try {
                    if (in.read() < 0)
                        return true;
                } catch (SocketTimeoutException e) {
                    return false;
                }
            }
        } catch (IOException e) {
            return true; // reset by the server counts as closed
        } finally {
            try {
                socket.setSoTimeout(5000);
            } catch (IOException e) { /* ignore */ }
        }
        return false;
    }

    /** True if nothing at all arrives for {@code ms}. */
    public boolean silentFor(int ms) {
        try {
            socket.setSoTimeout(ms);
            try {
                int c = in.read();
                return false;
            } catch (SocketTimeoutException e) {
                return true;
            } finally {
                socket.setSoTimeout(5000);
            }
        } catch (IOException e) {
            return false;
        }
    }

    /** Read one HTTP response, using its Content-Length for the body. */
    public Http.Reply readResponse() {
        return readResponse(false);
    }

    /** As {@link #readResponse()}, for a HEAD request: headers only. */
    public Http.Reply readResponse(boolean head) {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        int last4 = 0;
        while (last4 != 0x0D0A0D0A) {
            int c = read();
            if (c < 0)
                throw new AssertionError("Connection closed in the middle of response headers: " + h.toString(StandardCharsets.ISO_8859_1));
            h.write(c);
            last4 = (last4 << 8) | c;
        }
        String[] lines = h.toString(StandardCharsets.ISO_8859_1).split("\r\n");
        String[] start = lines[0].split(" ", 3);
        Map<String, String> headers = new LinkedHashMap<>();
        StringBuilder cookies = new StringBuilder();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0)
                continue;
            String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String v = lines[i].substring(colon + 1).trim();
            if (k.equals("set-cookie"))
                cookies.append(cookies.length() > 0 ? "\n" : "").append(v);
            headers.put(k, v);
        }
        if (cookies.length() > 0)
            headers.put("set-cookie", cookies.toString());
        int len = headers.containsKey("content-length") ? Integer.parseInt(headers.get("content-length")) : 0;
        byte[] body = head ? new byte[0] : readBytes(len);
        return new Http.Reply(Integer.parseInt(start[1]), start.length > 2 ? start[2] : "", headers, body);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException e) { /* ignore */ }
    }
}
