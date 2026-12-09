package com.server.entity;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.server.Server;
import com.server.protocol.TCP;
import com.server.protocol.WebSocket;
import com.server.web.Cookie;
import com.testkit.JBendExtension;
import com.testkit.RawClient;

@ExtendWith(JBendExtension.class)
class ServerConnectionTest {

    private Server server;
    private RawClient client;
    private ServerConnection c;

    @BeforeEach
    void connect() {
        server = start(new TCP(freePort()));
        client = new RawClient(server.getPort());
        await(() -> server.numConnections() == 1, 2000, "connection");
        c = server.getConnections().get(0);
    }

    @Test
    void attributes() {
        assertNull(c.get("player"));
        assertFalse(c.has("player"));
        c.set("player", 42);
        assertEquals(42, c.get("player"));
        assertEquals("42", c.getString("player"));
        assertTrue(c.has("player"));
        c.set("player", null);
        assertFalse(c.has("player"));
        assertNull(c.getString("player"));
    }

    @Test
    void userIsAnAttribute() {
        assertNull(c.getUser());
        c.setUser("kane");
        assertEquals("kane", c.getUser());
        assertEquals("kane", c.get("user"));
        assertTrue(c.toString().contains("user=kane"));
        assertTrue(c.toShortString().contains("(kane)"));
    }

    @Test
    void clientIpPrefersTheForwardedAddress() {
        assertEquals("127.0.0.1", c.getClientIP());
        c.set("forwarded-for", "203.0.113.9");
        assertEquals("203.0.113.9", c.getClientIP());
        assertEquals("127.0.0.1", c.getIP());
        assertTrue(c.toShortString().contains("203.0.113.9"));
    }

    @Test
    void cookies() {
        ArrayList<Cookie> list = new ArrayList<>();
        list.add(new Cookie("a", "1"));
        c.setCookies(list);
        assertEquals("1", c.getCookie("a"));
        assertNull(c.getCookie("b"));
        c.setCookies(null);
        assertTrue(c.getCookies().isEmpty());
    }

    @Test
    void stateNameWelcome() {
        assertEquals(0, c.getState());
        assertFalse(c.isActive());
        c.setState(WebSocket.ACTIVE);
        assertTrue(c.isActive());
        c.setName("bob");
        assertEquals("bob", c.getName());
        assertTrue(c.toString().contains("name=bob"));
        c.setWelcome(true);
        assertTrue(c.isWelcome());
        c.setNeedsReply(true);
        assertTrue(c.needsReply());
    }

    @Test
    void identityAndTiming() {
        assertEquals(server, c.getServer());
        assertEquals(client.socket.getLocalPort(), c.getPort());
        assertTrue(c.connectedAt() <= System.currentTimeMillis());
        assertTrue(c.idleMillis() >= 0);
        long before = c.lastActivity();
        com.testkit.TestKit.sleep(20);
        c.touch();
        assertTrue(c.lastActivity() > before);
        assertTrue(c.toString().startsWith("[" + c.getConnectionID() + "] 127.0.0.1:"));
    }

    @Test
    void byteCountsShowInToString() {
        client.send("hello\n");
        assertEquals("hello", client.readLine());
        await(() -> c.toString().contains("in 6B") && c.toString().contains("out 6B"), 2000, "byte counts");
    }

    @Test
    void sendingHelpers() {
        c.sendMessage("one");
        c.sendText("two");
        c.sendBytes("three\n".getBytes());
        assertEquals("one", client.readLine());
        assertEquals("two", client.readLine());
        assertEquals("three", client.readLine());
    }

    @Test
    void disconnectVariants() {
        c.disconnect(server);
        assertTrue(client.closedWithin(2000));
        assertTrue(c.isClosed());
    }

    @Test
    void closingFlagRecordsWhen() {
        assertFalse(c.isClosing());
        c.setClosing();
        long since = c.closingSince();
        assertTrue(c.isClosing());
        c.setClosing();
        assertEquals(since, c.closingSince(), "the first time counts");
    }

    @Test
    void pingFields() {
        c.setPing(true);
        c.setTTR(5);
        c.setPong("x");
        c.setNextPing(7);
        assertTrue(c.getPing());
        assertEquals(5, c.getTTR());
        assertEquals("x", c.getPong());
        assertEquals(7, c.getNextPing());
    }
}
