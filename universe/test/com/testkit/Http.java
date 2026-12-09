package com.testkit;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** HTTP helpers for tests: one-shot requests over a raw socket. */
public final class Http {

    private Http() { }

    /** A response as the test client read it. */
    public static class Reply {
        public final int status;
        public final String reason;
        /** Lower-case header names. Several Set-Cookie headers are joined with newlines. */
        public final Map<String, String> headers;
        public final byte[] body;

        Reply(int status, String reason, Map<String, String> headers, byte[] body) {
            this.status = status;
            this.reason = reason;
            this.headers = headers;
            this.body = body;
        }

        public String header(String name) { return headers.get(name.toLowerCase()); }
        public String text() { return new String(body, StandardCharsets.UTF_8); }

        @Override
        public String toString() { return status + " " + reason + " " + headers + "\n" + text(); }
    }

    /** {@code GET path} with {@code Connection: close}. */
    public static Reply get(int port, String path, String... headerLines) {
        return request(port, "GET", path, null, headerLines);
    }

    /** A form POST with {@code Connection: close}. */
    public static Reply postForm(int port, String path, String form, String... headerLines) {
        String[] h = new String[headerLines.length + 1];
        h[0] = "Content-Type: application/x-www-form-urlencoded";
        System.arraycopy(headerLines, 0, h, 1, headerLines.length);
        return request(port, "POST", path, form, h);
    }

    public static Reply request(int port, String method, String path, String body, String... headerLines) {
        try (RawClient c = new RawClient(port)) {
            c.send(raw(method, path, body, headerLines));
            return c.readResponse(method.equals("HEAD"));
        }
    }

    /** The bytes of a request, closing the connection afterwards unless a Connection header is given. */
    public static String raw(String method, String path, String body, String... headerLines) {
        StringBuilder b = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: localhost\r\n");
        boolean conn = false;
        for (String h : headerLines) {
            b.append(h).append("\r\n");
            conn |= h.toLowerCase().startsWith("connection:");
        }
        if (!conn)
            b.append("Connection: close\r\n");
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (body != null)
            b.append("Content-Length: ").append(bytes.length).append("\r\n");
        b.append("\r\n");
        if (body != null)
            b.append(body);
        return b.toString();
    }
}
