package com.server.web;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An HTTP response under construction. Build one with a factory method, add
 * headers or cookies if needed, and return it from your handler:
 *
 * <pre>
 * return Response.json("{\"ok\":true}").cookie(new Cookie("seen", "1"));
 * </pre>
 */
public class Response {

    /**
     * Return this from a handler that will answer later, typically from a
     * database callback, with {@code http.respond(connection, response)}.
     */
    public static final Response DEFERRED = new Response(0, "", new byte[0]);

    private final int status;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private final List<Cookie> cookies = new ArrayList<>();
    private byte[] body;

    public Response(int status, String contentType, byte[] body) {
        this.status = status;
        this.body = body == null ? new byte[0] : body;
        if (contentType != null && !contentType.isEmpty())
            headers.put("Content-Type", contentType);
    }

    public static Response html(String html) { return new Response(200, "text/html; charset=utf-8", utf8(html)); }
    public static Response text(String text) { return new Response(200, "text/plain; charset=utf-8", utf8(text)); }
    public static Response json(String json) { return new Response(200, "application/json; charset=utf-8", utf8(json)); }
    public static Response bytes(String contentType, byte[] data) { return new Response(200, contentType, data); }
    public static Response status(int code, String text) { return new Response(code, "text/plain; charset=utf-8", utf8(text)); }
    public static Response error(int code, String html) { return new Response(code, "text/html; charset=utf-8", utf8(html)); }

    public static Response redirect(String location) {
        return new Response(302, "text/plain; charset=utf-8", utf8("Redirecting to " + location)).header("Location", location);
    }

    private static byte[] utf8(String s) { return (s == null ? "" : s).getBytes(StandardCharsets.UTF_8); }

    public Response header(String name, String value) { headers.put(name, value); return this; }
    public Response cookie(Cookie c) { cookies.add(c); return this; }
    /** The same response with a different status code. */
    public Response withStatus(int code) {
        Response r = new Response(code, null, body);
        r.headers.putAll(headers);
        r.cookies.addAll(cookies);
        return r;
    }

    public int status() { return status; }
    public byte[] body() { return body; }
    public Map<String, String> headers() { return headers; }
    public List<Cookie> cookies() { return cookies; }

    public static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 204: return "No Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 304: return "Not Modified";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            case 431: return "Request Header Fields Too Large";
            case 500: return "Internal Server Error";
            case 503: return "Service Unavailable";
            default: return "Status";
        }
    }

    /** Escape text for use inside a JSON string literal. */
    public static String jsonEscape(String s) {
        if (s == null)
            return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (ch < 0x20 || ch == '<' || ch == '>' || ch == '&')
                        b.append(String.format("\\u%04x", (int) ch));
                    else
                        b.append(ch);
            }
        }
        return b.toString();
    }

    /** Escape text for use inside HTML. */
    public static String htmlEscape(String s) {
        if (s == null)
            return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
