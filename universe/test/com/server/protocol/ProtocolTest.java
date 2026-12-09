package com.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.server.entity.ServerConnection;

class ProtocolTest {

    static class Bare extends Protocol {
        Bare() { }
        @Override public void receive(ServerConnection c, byte[] data) { }
        @Override public void processMessage(ServerConnection c, String data) { }
    }

    private static byte[] b(String s) { return s.getBytes(); }

    @Test
    void indexOfFindsTheFirstMatch() {
        assertEquals(3, Protocol.indexOf(b("abc\r\n\r\nx"), b("\r\n\r\n"), 0));
        assertEquals(0, Protocol.indexOf(b("aaa"), b("a"), 0));
        assertEquals(2, Protocol.indexOf(b("aaa"), b("a"), 2));
    }

    @Test
    void indexOfMissesCleanly() {
        assertEquals(-1, Protocol.indexOf(b("abc"), b("abcd"), 0));
        assertEquals(-1, Protocol.indexOf(b("abc"), b("x"), 0));
        assertEquals(-1, Protocol.indexOf(b("aaa"), b("a"), 3));
        assertEquals(-1, Protocol.indexOf(new byte[0], b("a"), 0));
    }

    @Test
    void indexOfTreatsNegativeStartAsZero() {
        assertEquals(0, Protocol.indexOf(b("ab"), b("a"), -5));
    }

    @Test
    void nameIndexPortAccessors() {
        Bare p = new Bare();
        assertNull(p.getName());
        p.setName("Mine");
        p.setPort(77);
        assertEquals("Mine", p.getName());
        assertEquals(77, p.getPort());
        assertEquals(0, p.getIndex());
        assertNull(p.getServer());
        // the default hooks do nothing and must not fail
        p.onServerStart();
        p.onConnect(null);
        p.onDisconnect(null);
        p.onTick(null, 0);
    }

    @Test
    void protocolIndexesAreDistinct() {
        assertEquals(0, Protocol.HTTP);
        assertEquals(1, Protocol.TCP);
        assertEquals(2, Protocol.WEBSOCKET);
        assertEquals(3, Protocol.PROXY);
    }
}
