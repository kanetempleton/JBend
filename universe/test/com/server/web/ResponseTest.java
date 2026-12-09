package com.server.web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class ResponseTest {

    private static String body(Response r) {
        return new String(r.body(), StandardCharsets.UTF_8);
    }

    @Test
    void factoriesSetStatusTypeAndBody() {
        Response h = Response.html("<p>hi</p>");
        assertEquals(200, h.status());
        assertEquals("text/html; charset=utf-8", h.headers().get("Content-Type"));
        assertEquals("<p>hi</p>", body(h));

        assertEquals("text/plain; charset=utf-8", Response.text("x").headers().get("Content-Type"));
        assertEquals("application/json; charset=utf-8", Response.json("{}").headers().get("Content-Type"));
        assertEquals("image/png", Response.bytes("image/png", new byte[]{1, 2}).headers().get("Content-Type"));
        assertArrayEquals(new byte[]{1, 2}, Response.bytes("image/png", new byte[]{1, 2}).body());
    }

    @Test
    void statusAndErrorFactories() {
        Response s = Response.status(404, "nope");
        assertEquals(404, s.status());
        assertEquals("nope", body(s));
        Response e = Response.error(500, "<h1>x</h1>");
        assertEquals(500, e.status());
        assertEquals("text/html; charset=utf-8", e.headers().get("Content-Type"));
    }

    @Test
    void redirectHasLocation() {
        Response r = Response.redirect("/next/");
        assertEquals(302, r.status());
        assertEquals("/next/", r.headers().get("Location"));
        assertEquals("Redirecting to /next/", body(r));
    }

    @Test
    void nullsBecomeEmpty() {
        assertEquals(0, Response.html(null).body().length);
        assertEquals(0, new Response(200, null, null).body().length);
        assertNull(new Response(200, "", null).headers().get("Content-Type"));
    }

    @Test
    void bodyIsUtf8() {
        assertArrayEquals("\u00e9\u20ac".getBytes(StandardCharsets.UTF_8), Response.text("\u00e9\u20ac").body());
    }

    @Test
    void headersAndCookiesChain() {
        Cookie c = new Cookie("a", "1");
        Response r = Response.text("x").header("X-One", "1").header("X-Two", "2").cookie(c);
        assertEquals("1", r.headers().get("X-One"));
        assertEquals("2", r.headers().get("X-Two"));
        assertEquals(c, r.cookies().get(0));
    }

    @Test
    void headerReplacesSameName() {
        assertEquals("b", Response.text("x").header("X", "a").header("X", "b").headers().get("X"));
    }

    @Test
    void withStatusCopiesEverythingButTheCode() {
        Response a = Response.json("{}").header("Cache-Control", "no-store").cookie(new Cookie("s", "t"));
        Response b = a.withStatus(400);
        assertNotSame(a, b);
        assertEquals(200, a.status());
        assertEquals(400, b.status());
        assertEquals("application/json; charset=utf-8", b.headers().get("Content-Type"));
        assertEquals("no-store", b.headers().get("Cache-Control"));
        assertEquals(1, b.cookies().size());
        assertArrayEquals(a.body(), b.body());
    }

    @Test
    void deferredIsASentinel() {
        assertEquals(0, Response.DEFERRED.status());
        assertEquals(0, Response.DEFERRED.body().length);
    }

    @Test
    void reasonPhrases() {
        int[] codes = {200, 204, 301, 302, 304, 400, 401, 403, 404, 405, 413, 429, 431, 500, 503};
        String[] reasons = {"OK", "No Content", "Moved Permanently", "Found", "Not Modified", "Bad Request", "Unauthorized", "Forbidden",
            "Not Found", "Method Not Allowed", "Payload Too Large", "Too Many Requests", "Request Header Fields Too Large",
            "Internal Server Error", "Service Unavailable"};
        for (int i = 0; i < codes.length; i++)
            assertEquals(reasons[i], Response.reason(codes[i]));
        assertEquals("Status", Response.reason(418));
    }

    @Test
    void jsonEscape() {
        assertEquals("a\\\"b\\\\c", Response.jsonEscape("a\"b\\c"));
        assertEquals("\\n\\r\\t", Response.jsonEscape("\n\r\t"));
        assertEquals("\\u0001", Response.jsonEscape("\u0001"));
        assertEquals("", Response.jsonEscape(null));
        assertEquals("caf\u00e9", Response.jsonEscape("caf\u00e9"));
    }

    @Test
    void jsonEscapeMakesHtmlSafe() {
        // so a value can never close a <script> block it is embedded in
        String s = Response.jsonEscape("</script><b>&");
        assertEquals("\\u003c/script\\u003e\\u003cb\\u003e\\u0026", s);
        assertFalse(s.contains("<"));
    }

    @Test
    void htmlEscape() {
        assertEquals("&lt;a href=&quot;x&quot; title=&#39;y&#39;&gt;&amp;&lt;/a&gt;", Response.htmlEscape("<a href=\"x\" title='y'>&</a>"));
        assertEquals("", Response.htmlEscape(null));
        assertEquals("&amp;amp;", Response.htmlEscape("&amp;"));
    }
}
