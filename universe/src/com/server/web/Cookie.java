package com.server.web;

import java.util.ArrayList;

/**
 * An HTTP cookie: parsed from a request's {@code Cookie} header, or built to be
 * sent with a response.
 */
public class Cookie {

    private final String field, value;
    private String path = "/";
    private int maxAge = -1;       // seconds; -1 = session cookie
    private boolean httpOnly, secure;
    private String sameSite = "Lax";

    public Cookie(String k, String v) {
        field = k;
        value = v;
    }

    public Cookie(String k, String v, String p) {
        field = k;
        value = v;
        path = p;
    }

    public String field() { return field; }
    public String value() { return value; }

    /** Lifetime in seconds. 0 deletes the cookie. */
    public Cookie setAge(int age) { maxAge = age; return this; }
    /** Hide the cookie from page scripts. Use it for session tokens. */
    public Cookie setHttpOnly(boolean b) { httpOnly = b; return this; }
    /** Only send the cookie over HTTPS. */
    public Cookie setSecure(boolean b) { secure = b; return this; }
    public Cookie setPath(String p) { path = p; return this; }
    public Cookie setSameSite(String s) { sameSite = s; return this; }

    /** The complete {@code Set-Cookie} header line, including the trailing CRLF. */
    public String header() {
        StringBuilder s = new StringBuilder("Set-Cookie: ").append(field).append('=').append(value);
        if (path != null)
            s.append("; Path=").append(path);
        if (maxAge >= 0)
            s.append("; Max-Age=").append(maxAge);
        if (httpOnly)
            s.append("; HttpOnly");
        if (secure)
            s.append("; Secure");
        if (sameSite != null)
            s.append("; SameSite=").append(sameSite);
        return s.append("\r\n").toString();
    }

    /** Parse a request's {@code Cookie} header value ({@code a=1; b=2}). Null gives an empty list. */
    public static ArrayList<Cookie> parseHeader(String header) {
        ArrayList<Cookie> out = new ArrayList<>();
        if (header == null)
            return out;
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            String name = eq > 0 ? part.substring(0, eq).trim() : "";
            if (!name.isEmpty())
                out.add(new Cookie(name, part.substring(eq + 1).trim()));
        }
        return out;
    }

    @Override
    public String toString() {
        return field + "=" + value;
    }
}
