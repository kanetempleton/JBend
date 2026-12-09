package com.server.protocol;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.server.Server;
import com.server.entity.ServerConnection;
import com.testkit.JBendExtension;
import com.testkit.RawClient;
import com.testkit.TestKit;

@ExtendWith(JBendExtension.class)
class TCPTest {

    /** Records every line instead of echoing. */
    static class Lines extends TCP {
        final List<String> got = new CopyOnWriteArrayList<>();
        Lines(int port) { super(port); }
        @Override public void processMessage(ServerConnection c, String line) { got.add(line); }
    }

    @Test
    void echoesEachLine() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("hello\n");
            assertEquals("hello", c.readLine());
            c.send("café ☕\n");
            assertEquals("café ☕", c.readLine());
        }
    }

    @Test
    void identifiesItself() {
        TCP t = new TCP(1234);
        assertEquals("TCP", t.getName());
        assertEquals(Protocol.TCP, t.getIndex());
        assertEquals(1234, t.getPort());
    }

    @Test
    void stripsCarriageReturns() {
        Lines p = new Lines(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("a\r\nb\n\r\n");
            await(() -> p.got.size() == 3, 2000, "three lines");
            assertEquals(List.of("a", "b", ""), p.got);
        }
    }

    @Test
    void severalLinesInOnePacket() {
        Lines p = new Lines(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("one\ntwo\nthree\n");
            await(() -> p.got.size() == 3, 2000, "three lines");
            assertEquals(List.of("one", "two", "three"), p.got);
        }
    }

    @Test
    void aLineSplitAcrossPacketsIsJoined() {
        Lines p = new Lines(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.trickle("split line\n".getBytes(), 5);
            await(() -> p.got.size() == 1, 2000, "one line");
            assertEquals("split line", p.got.get(0));
            c.send("par");
            TestKit.sleep(100);
            assertTrue(p.got.size() == 1, "an unfinished line waits");
            c.send("tial\nnext\n");
            await(() -> p.got.size() == 3, 2000, "both lines");
            assertEquals("partial", p.got.get(1));
        }
    }

    @Test
    void aMultiByteCharacterSplitAcrossPacketsSurvives() {
        Lines p = new Lines(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.trickle("€\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), 20);
            await(() -> p.got.size() == 1, 2000, "one line");
            assertEquals("€", p.got.get(0));
        }
    }

    @Test
    void anOverlongLineIsRefused() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(TestKit.repeat('x', TCP.MAX_LINE + 10));
            assertEquals("Line too long.", c.readLine());
            assertTrue(c.closedWithin(2000));
        }
    }

    @Test
    void greetingMustComeFirst() {
        TCP t = new Lines(freePort());
        t.setGreeting("HELLO JBEND");
        Server s = start(t);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\n");
            assertEquals("You are not welcome.", c.readLine());
            assertTrue(c.closedWithin(2000));
        }
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("HELLO JBEND\nnow talking\n");
            await(() -> ((Lines) t).got.size() == 1, 2000, "the line after the greeting");
            assertEquals("now talking", ((Lines) t).got.get(0), "the greeting itself is not a message");
        }
    }

    @Test
    void linesAfterAKickAreNotProcessed() {
        Lines p = new Lines(freePort());
        p.setGreeting("hi");
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("wrong\nsecret\n");
            assertTrue(c.closedWithin(2000));
            assertTrue(p.got.isEmpty());
        }
    }

    @Test
    void emptyGreetingMeansNone() {
        Lines p = new Lines(freePort());
        p.setGreeting("");
        p.setGreeting(null);
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("x\n");
            await(() -> p.got.size() == 1, 2000, "line");
        }
    }

    @Test
    void pingPongKeepsAnAnsweringClient() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            s.pingpongCheck();
            assertEquals("pingfromserver", c.readLine());
            c.send("pong::iamalive\n");
            ServerConnection sc = s.getConnections().get(0);
            await(() -> !sc.getPing(), 2000, "pong accepted");
            assertEquals(0, sc.getTTR());
            assertTrue(sc.getNextPing() > System.currentTimeMillis());
        }
    }

    @Test
    void wrongPongIsKicked() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            s.pingpongCheck();
            assertEquals("pingfromserver", c.readLine());
            c.send("pong::nope\n");
            assertTrue(c.closedWithin(2000));
            assertTrue(JBendExtension.log().contains("Wrong pong (nope)"));
        }
    }

    @Test
    void anUnaskedPongIsIgnored() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("pong::whatever\nstill\n");
            assertEquals("still", c.readLine());
            assertFalse(c.closedWithin(200));
        }
    }

    @Test
    void silenceAfterAPingIsKicked() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            s.pingpongCheck();
            assertEquals("pingfromserver", c.readLine());
            assertTrue(c.closedWithin(8000), "kicked about five seconds after an unanswered ping");
            assertTrue(JBendExtension.log().contains("No pong in time"));
        }
    }

    @Test
    void customServerCanBroadcast() {
        TCP chat = new TCP(freePort()) {
            @Override public void processMessage(ServerConnection c, String line) {
                getServer().broadcast(c.getConnectionID() + ": " + line);
            }
        };
        Server s = start(chat);
        try (RawClient a = new RawClient(s.getPort()); RawClient b = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 2, 2000, "two");
            a.send("hey\n");
            String fromA = a.readLine();
            assertTrue(fromA.endsWith(": hey"));
            assertEquals(fromA, b.readLine());
        }
    }

    @Test
    void nullMessagesAreNotSent() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            s.getConnections().get(0).sendMessage(null);
            assertTrue(c.silentFor(200));
        }
    }
}
