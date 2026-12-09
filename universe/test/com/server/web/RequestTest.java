package com.server.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class RequestTest {

    private static Request req(String method, String target, String... headerPairs) {
        return withBody(method, target, null, headerPairs);
    }

    private static Request withBody(String method, String target, String body, String... headerPairs) {
        Map<String, String> h = new LinkedHashMap<>();
        for (int i = 0; i < headerPairs.length; i += 2)
            h.put(headerPairs[i], headerPairs[i + 1]);
        return new Request(method, target, "HTTP/1.1", h, body == null ? null : body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void splitsPathAndQuery() {
        Request r = req("GET", "/a/b?x=1&y=2");
        assertEquals("/a/b", r.path);
        assertEquals("x=1&y=2", r.query);
        assertEquals("1", r.param("x"));
        assertEquals("2", r.param("y"));
    }

    @Test
    void methodIsUpperCased() {
        Request r = req("get", "/");
        assertEquals("GET", r.method);
        assertTrue(r.is("GET"));
        assertTrue(r.is("get"));
        assertFalse(r.is("POST"));
    }

    @Test
    void pathIsUrlDecodedButQueryIsRaw() {
        Request r = req("GET", "/my%20file.html?q=a%20b");
        assertEquals("/my file.html", r.path);
        assertEquals("q=a%20b", r.query);
        assertEquals("a b", r.param("q"));
    }

    @Test
    void plusInQueryIsASpace() {
        assertEquals("hello world", req("GET", "/?m=hello+world").param("m"));
    }

    @Test
    void pathAlwaysStartsWithSlash() {
        assertEquals("/x", req("GET", "x").path);
        assertEquals("/", req("GET", "").path);
    }

    @Test
    void badPercentEncodingIsKeptAsIs() {
        assertEquals("/100%", req("GET", "/100%").path);
        assertEquals("%zz", req("GET", "/?v=%zz").param("v"));
    }

    @Test
    void utf8PercentEncodingDecodes() {
        assertEquals("/caf\u00e9", req("GET", "/caf%C3%A9").path);
    }

    @Test
    void paramsWithoutValuesAndEmptyPairs() {
        Request r = req("GET", "/?flag&&k=");
        assertEquals("", r.param("flag"));
        assertEquals("", r.param("k"));
        assertEquals(2, r.params().size());
    }

    @Test
    void paramFallback() {
        Request r = req("GET", "/?a=1");
        assertEquals("1", r.param("a", "z"));
        assertEquals("z", r.param("missing", "z"));
        assertNull(r.param("missing"));
    }

    @Test
    void laterParamWins() {
        assertEquals("2", req("GET", "/?a=1&a=2").param("a"));
    }

    @Test
    void formBodyIsMergedWithQuery() {
        Request r = withBody("POST", "/login?from=home", "username=kane&password=p%40ss", "content-type", "application/x-www-form-urlencoded; charset=UTF-8");
        assertEquals("home", r.param("from"));
        assertEquals("kane", r.param("username"));
        assertEquals("p@ss", r.param("password"));
    }

    @Test
    void nonFormBodyIsNotParsed() {
        Request r = withBody("POST", "/api", "{\"a\":1}", "content-type", "application/json");
        assertNull(r.param("{\"a\":1}"));
        assertTrue(r.params().isEmpty());
        assertEquals("{\"a\":1}", r.bodyText());
    }

    @Test
    void nullBodyIsEmpty() {
        assertEquals(0, req("GET", "/").body.length);
        assertEquals("", req("GET", "/").bodyText());
    }

    @Test
    void headersAreCaseInsensitiveOnLookup() {
        Request r = req("GET", "/", "user-agent", "test");
        assertEquals("test", r.header("User-Agent"));
        assertEquals("test", r.header("USER-AGENT"));
        assertNull(r.header("accept"));
        assertEquals(1, r.headers().size());
    }

    @Test
    void cookiesComeFromTheCookieHeader() {
        Request r = req("GET", "/", "cookie", "a=1; jbend_session=abc; b=");
        assertEquals("1", r.cookie("a"));
        assertEquals("abc", r.cookie("jbend_session"));
        assertEquals("", r.cookie("b"));
        assertNull(r.cookie("c"));
        assertEquals(3, r.cookies().size());
    }

    @Test
    void userIsSetBySessionLookup() {
        Request r = req("GET", "/");
        assertNull(r.user());
        r.setUser("kane");
        assertEquals("kane", r.user());
    }

    @Test
    void toStringShowsMethodPathAndQuery() {
        assertEquals("GET /a?b=1", req("GET", "/a?b=1").toString());
        assertEquals("POST /a", req("POST", "/a").toString());
    }

    @Test
    void decodeHelper() {
        assertEquals("a b", Request.decode("a%20b"));
        assertEquals("a b", Request.decode("a+b"));
        assertEquals("%", Request.decode("%"));
    }
}
