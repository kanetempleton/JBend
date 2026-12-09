package com.testkit;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * A minimal WebSocket client written for the tests, independent of the
 * server's code, so it can also send what a real browser never would.
 */
public class WsClient implements AutoCloseable {

    public static final int CONT = 0, TEXT = 1, BINARY = 2, CLOSE = 8, PING = 9, PONG = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One frame from the server. */
    public static class Frame {
        public final boolean fin;
        public final int opcode;
        public final byte[] payload;

        Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }

        public String text() { return new String(payload, StandardCharsets.UTF_8); }
        /** The status code of a close frame, or -1. */
        public int closeCode() { return payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : -1; }
        @Override
        public String toString() { return "Frame(op=" + opcode + ", fin=" + fin + ", " + payload.length + " bytes)"; }
    }

    public final RawClient raw;
    /** The handshake response. */
    public Http.Reply handshake;

    public WsClient(int port) {
        raw = new RawClient(port);
    }

    /** Connect and complete the opening handshake for {@code path}. */
    public static WsClient open(int port, String path, String... headerLines) {
        WsClient c = new WsClient(port);
        c.handshake = c.sendHandshake(path, headerLines);
        if (c.handshake.status != 101)
            throw new AssertionError("Handshake refused: " + c.handshake);
        return c;
    }

    public static WsClient open(int port) {
        return open(port, "/");
    }

    public static String randomKey() {
        byte[] k = new byte[16];
        RANDOM.nextBytes(k);
        return Base64.getEncoder().encodeToString(k);
    }

    public Http.Reply sendHandshake(String path, String... headerLines) {
        StringBuilder b = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n");
        boolean key = false;
        for (String h : headerLines) {
            b.append(h).append("\r\n");
            key |= h.toLowerCase().startsWith("sec-websocket-key");
        }
        if (!key)
            b.append("Sec-WebSocket-Key: ").append(randomKey()).append("\r\n");
        b.append("Sec-WebSocket-Version: 13\r\n\r\n");
        raw.send(b.toString());
        return raw.readResponse(true);
    }

    /** Build a client-to-server frame. */
    public static byte[] frame(boolean fin, int opcode, byte[] payload, boolean masked) {
        int n = payload.length;
        int header = n < 126 ? 2 : (n < 65536 ? 4 : 10);
        byte[] out = new byte[header + (masked ? 4 : 0) + n];
        out[0] = (byte) ((fin ? 0x80 : 0) | opcode);
        if (n < 126) {
            out[1] = (byte) n;
        } else if (n < 65536) {
            out[1] = 126;
            out[2] = (byte) (n >> 8);
            out[3] = (byte) n;
        } else {
            out[1] = 127;
            for (int i = 0; i < 8; i++)
                out[2 + i] = (byte) ((long) n >> (8 * (7 - i)));
        }
        if (masked)
            out[1] |= (byte) 0x80;
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        int at = header;
        if (masked) {
            System.arraycopy(mask, 0, out, at, 4);
            at += 4;
        }
        for (int i = 0; i < n; i++)
            out[at + i] = masked ? (byte) (payload[i] ^ mask[i & 3]) : payload[i];
        return out;
    }

    public WsClient sendFrame(boolean fin, int opcode, byte[] payload) {
        raw.send(frame(fin, opcode, payload, true));
        return this;
    }

    public WsClient sendText(String s) {
        return sendFrame(true, TEXT, s.getBytes(StandardCharsets.UTF_8));
    }

    public WsClient sendBinary(byte[] b) {
        return sendFrame(true, BINARY, b);
    }

    /** The next frame from the server. */
    public Frame read() {
        byte[] h = raw.readBytes(2);
        boolean fin = (h[0] & 0x80) != 0;
        int op = h[0] & 0x0F;
        if ((h[1] & 0x80) != 0)
            throw new AssertionError("The server must not mask its frames");
        long len = h[1] & 0x7F;
        if (len == 126) {
            byte[] e = raw.readBytes(2);
            len = ((e[0] & 0xFF) << 8) | (e[1] & 0xFF);
        } else if (len == 127) {
            byte[] e = raw.readBytes(8);
            len = 0;
            for (byte x : e)
                len = (len << 8) | (x & 0xFF);
        }
        return new Frame(fin, op, raw.readBytes((int) len));
    }

    /** The next frame that isn't a ping (pings are answered as a browser would). */
    public Frame readMessage() {
        while (true) {
            Frame f = read();
            if (f.opcode != PING)
                return f;
            sendFrame(true, PONG, f.payload);
        }
    }

    public String readText() {
        Frame f = readMessage();
        if (f.opcode != TEXT)
            throw new AssertionError("Expected a text frame, got " + f);
        return f.text();
    }

    @Override
    public void close() {
        raw.close();
    }
}
