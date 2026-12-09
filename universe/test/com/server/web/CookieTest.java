package com.server.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class CookieTest {

    @Test
    void defaultHeaderIsSessionCookieForWholeSite() {
        assertEquals("Set-Cookie: a=1; Path=/; SameSite=Lax\r\n", new Cookie("a", "1").header());
    }

    @Test
    void everyAttribute() {
        String h = new Cookie("jbend_session", "tok").setAge(3600).setHttpOnly(true).setSecure(true).setPath("/app").setSameSite("Strict").header();
        assertEquals("Set-Cookie: jbend_session=tok; Path=/app; Max-Age=3600; HttpOnly; Secure; SameSite=Strict\r\n", h);
    }

    @Test
    void ageZeroDeletes() {
        assertTrue(new Cookie("a", "").setAge(0).header().contains("; Max-Age=0"));
    }

    @Test
    void pathAndSameSiteCanBeLeftOut() {
        assertEquals("Set-Cookie: a=1\r\n", new Cookie("a", "1").setPath(null).setSameSite(null).header());
    }

    @Test
    void threeArgumentConstructorSetsPath() {
        assertTrue(new Cookie("a", "1", "/x").header().contains("Path=/x"));
    }

    @Test
    void parseHeader() { // a part with an empty name, like "=bad", is not a cookie
        List<Cookie> c = Cookie.parseHeader(" a=1 ;b = two;  c=x=y ;novalue; =bad");
        assertEquals(3, c.size());
        assertEquals("a", c.get(0).field());
        assertEquals("1", c.get(0).value());
        assertEquals("b", c.get(1).field());
        assertEquals("two", c.get(1).value());
        assertEquals("x=y", c.get(2).value());
    }

    @Test
    void parseNullOrEmpty() {
        assertTrue(Cookie.parseHeader(null).isEmpty());
        assertTrue(Cookie.parseHeader("").isEmpty());
    }

    @Test
    void toStringIsNameEqualsValue() {
        assertEquals("a=1", new Cookie("a", "1").toString());
    }
}
