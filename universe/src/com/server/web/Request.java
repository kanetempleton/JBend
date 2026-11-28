package com.server.web;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One parsed HTTP request: method, path, query string, headers, cookies and
 * body. Form fields from the query string and from a URL-encoded body are
 * merged into {@link #param(String)}.
 */
public class Request {

    public final String method;
    /** The path, URL-decoded, without the query string. Always starts with {@code /}. */
    public final String path;
    /** The raw query string (after the {@code ?}), or an empty string. */
    public final String query;
    public final String version;
    public final byte[] body;

    private final Map<String, String> headers = new LinkedHashMap<>();
    private final Map<String, String> params = new LinkedHashMap<>();
    private ArrayList<Cookie> cookies = new ArrayList<>();
    private String user;

    public Request(String method, String target, String version, Map<String, String> headers, byte[] body) {
        this.method = method.toUpperCase(Locale.ROOT);
        this.version = version;
        this.body = body == null ? new byte[0] : body;
        int q = target.indexOf('?');
        this.query = q >= 0 ? target.substring(q + 1) : "";
        String p = decode(q >= 0 ? target.substring(0, q) : target);
        this.path = p.startsWith("/") ? p : "/" + p;
        this.headers.putAll(headers);
        parseForm(query);
        String type = header("content-type");
        if (type != null && type.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded"))
            parseForm(new String(this.body, StandardCharsets.UTF_8));
        cookies = Cookie.parseHeader(header("cookie"));
    }

    private void parseForm(String s) {
        if (s == null || s.isEmpty())
            return;
        for (String pair : s.split("&")) {
            if (pair.isEmpty())
                continue;
            int eq = pair.indexOf('=');
            String k = decode(eq >= 0 ? pair.substring(0, eq) : pair);
            String v = eq >= 0 ? decode(pair.substring(eq + 1)) : "";
            params.put(k, v);
        }
    }

    /** URL-decode, leaving the text as it is if it isn't validly encoded. */
    public static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    /** A header value by name (case-insensitive), or null. */
    public String header(String name) { return headers.get(name.toLowerCase(Locale.ROOT)); }
    public Map<String, String> headers() { return headers; }

    /** A form or query-string field, or null. */
    public String param(String name) { return params.get(name); }

    /** A form or query-string field, or {@code fallback} if it is missing. */
    public String param(String name, String fallback) {
        String v = params.get(name);
        return v == null ? fallback : v;
    }

    public Map<String, String> params() { return params; }

    /** The body as UTF-8 text. */
    public String bodyText() { return new String(body, StandardCharsets.UTF_8); }

    public String cookie(String name) {
        for (Cookie c : cookies)
            if (c.field().equals(name))
                return c.value();
        return null;
    }

    public ArrayList<Cookie> cookies() { return cookies; }

    /** The logged-in account making this request, or null. */
    public String user() { return user; }
    public void setUser(String u) { user = u; }

    public boolean is(String m) { return method.equalsIgnoreCase(m); }

    @Override
    public String toString() { return method + " " + path + (query.isEmpty() ? "" : "?" + query); }
}
