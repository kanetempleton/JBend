package com.server.protocol;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.server.Server;
import com.server.entity.ServerConnection;
import com.testkit.Http.Reply;
import com.testkit.JBendExtension;
import com.testkit.TestKit;
import com.testkit.WsClient;
import com.testkit.WsClient.Frame;

@ExtendWith(JBendExtension.class)
class WebSocketTest {

    /** Echo, plus a record of every hook call. */
    static class Probe extends WebSocket {
        final List<String> texts = new CopyOnWriteArrayList<>();
        final List<byte[]> binaries = new CopyOnWriteArrayList<>();
        final AtomicInteger opens = new AtomicInteger(), closes = new AtomicInteger();
        volatile ServerConnection last;
        Probe(int port) { super(port); }
        @Override public void processCustomMessage(ServerConnection c, String m) { texts.add(m); super.processCustomMessage(c, m); }
        @Override public void processBinaryMessage(ServerConnection c, byte[] m) { binaries.add(m); sendBytes(c, m); }
        @Override public void onOpen(ServerConnection c) { last = c; opens.incrementAndGet(); }
        @Override public void onClose(ServerConnection c) { closes.incrementAndGet(); }
    }

    private Probe probe;

    private Server serve() {
        probe = new Probe(freePort());
        return start(probe);
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    // ------------------------------------------------------------ handshake

    @Test
    void acceptKeyFollowsRfc6455() {
        // the example from RFC 6455 section 1.3
        Server s = serve();
        try (WsClient c = new WsClient(s.getPort())) {
            Reply r = c.sendHandshake("/chat", "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==");
            assertEquals(101, r.status);
            assertEquals("Switching Protocols", r.reason);
            assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", r.header("Sec-WebSocket-Accept"));
            assertEquals("websocket", r.header("Upgrade"));
            assertEquals("Upgrade", r.header("Connection"));
            await(() -> probe.opens.get() == 1, 2000, "onOpen");
            assertEquals("/chat", probe.last.get("path"));
            assertTrue(probe.last.isActive());
        }
    }

    @Test
    void identity() {
        WebSocket w = new WebSocket(5);
        assertEquals("WebSocket", w.getName());
        assertEquals(Protocol.WEBSOCKET, w.getIndex());
    }

    @Test
    void firstSubprotocolOfferedIsAccepted() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort(), "/", "Sec-WebSocket-Protocol: game.v2, game.v1")) {
            assertEquals("game.v2", c.handshake.header("Sec-WebSocket-Protocol"));
        }
        try (WsClient c = WsClient.open(s.getPort())) {
            assertNull(c.handshake.header("Sec-WebSocket-Protocol"));
        }
    }

    @Test
    void plainHttpIsRefused() {
        Server s = serve();
        try (com.testkit.RawClient c = new com.testkit.RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\nHost: x\r\n\r\n");
            Reply r = c.readResponse();
            assertEquals(400, r.status);
            assertEquals("This port speaks WebSocket.", r.text());
            assertTrue(c.closedWithin(2000));
        }
        try (com.testkit.RawClient c = new com.testkit.RawClient(s.getPort())) {
            c.send("POST / HTTP/1.1\r\nUpgrade: websocket\r\nSec-WebSocket-Key: abc\r\n\r\n");
            assertEquals(400, c.readResponse().status);
        }
        try (com.testkit.RawClient c = new com.testkit.RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\nUpgrade: websocket\r\n\r\n");
            assertEquals(400, c.readResponse().status, "no key");
        }
        assertEquals(0, probe.opens.get());
        await(() -> probe.closes.get() == 3, 2000, "onClose for each, handshake or not");
    }

    @Test
    void handshakeCanArriveInPieces() {
        Server s = serve();
        try (WsClient c = new WsClient(s.getPort())) {
            String hs = "GET /x HTTP/1.1\r\nHost: a\r\nUpgrade: WebSocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
            c.raw.trickle(hs.getBytes(), 1);
            assertEquals(101, c.raw.readResponse(true).status);
            c.sendText("after");
            assertEquals("after", c.readText());
        }
    }

    @Test
    void framesSentWithTheHandshakeAreNotLost() {
        Server s = serve();
        try (WsClient c = new WsClient(s.getPort())) {
            String hs = "GET / HTTP/1.1\r\nUpgrade: websocket\r\nSec-WebSocket-Key: " + WsClient.randomKey() + "\r\n\r\n";
            byte[] frame = WsClient.frame(true, WsClient.TEXT, utf8("eager"), true);
            byte[] both = new byte[hs.length() + frame.length];
            System.arraycopy(hs.getBytes(), 0, both, 0, hs.length());
            System.arraycopy(frame, 0, both, hs.length(), frame.length);
            c.raw.send(both);
            assertEquals(101, c.raw.readResponse(true).status);
            assertEquals("eager", c.readText());
        }
    }

    @Test
    void oversizedHandshakeIsDropped() {
        Server s = serve();
        try (com.testkit.RawClient c = new com.testkit.RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\nX: " + TestKit.repeat('a', 17 * 1024));
            assertTrue(c.closedWithin(2000));
        }
    }

    @Test
    void originsCanBeRestricted() {
        probe = new Probe(freePort());
        probe.allowOrigin("example.com");
        probe.allowOrigin("");
        probe.allowOrigin(null);
        Server s = start(probe);
        assertEquals(101, WsClient.open(s.getPort(), "/", "Origin: https://example.com").handshake.status);
        assertEquals(101, WsClient.open(s.getPort(), "/", "Origin: https://play.EXAMPLE.com:8443").handshake.status);
        assertEquals(101, WsClient.open(s.getPort()).handshake.status, "non-browser clients send no Origin");
        try (WsClient c = new WsClient(s.getPort())) {
            Reply r = c.sendHandshake("/", "Origin: https://evil.com");
            assertEquals(403, r.status);
            assertTrue(JBendExtension.log().contains("Refused handshake from origin https://evil.com"));
        }
        try (WsClient c = new WsClient(s.getPort())) {
            assertEquals(403, c.sendHandshake("/", "Origin: https://notexample.com").status);
        }
    }

    @Test
    void anyOriginWhenNoneConfigured() {
        Server s = serve();
        assertEquals(101, WsClient.open(s.getPort(), "/", "Origin: https://anywhere.net").handshake.status);
    }

    @Test
    void forwardedForIsKeptFromLoopback() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort(), "/", "X-Forwarded-For: 198.51.100.4, 10.0.0.2")) {
            await(() -> probe.last != null, 2000, "open");
            assertEquals("198.51.100.4", probe.last.getClientIP());
        }
    }

    @Test
    void bannedAddressCannotOpenASocket() {
        com.server.login.LoginHandler lh = new com.server.login.LoginHandler();
        com.Main.launcher.loadThread(lh, "LoginHandler");
        lh.banIP("198.51.100.9");
        Server s = serve();
        try (WsClient c = new WsClient(s.getPort())) {
            c.raw.send("GET / HTTP/1.1\r\nUpgrade: websocket\r\nX-Forwarded-For: 198.51.100.9\r\nSec-WebSocket-Key: " + WsClient.randomKey() + "\r\n\r\n");
            assertTrue(c.raw.closedWithin(2000));
        }
        assertEquals(0, probe.opens.get());
    }

    // ------------------------------------------------------------- messages

    @Test
    void echoesTextIncludingUnicode() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendText("hello");
            assertEquals("hello", c.readText());
            c.sendText("é€😀");
            assertEquals("é€😀", c.readText());
            c.sendText("");
            assertEquals("", c.readText());
        }
        assertEquals(List.of("hello", "é€😀", ""), probe.texts);
    }

    @Test
    void mediumAndLargeFramesBothWays() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            for (int n : new int[]{125, 126, 127, 65535, 65536, 200_000}) {
                String m = TestKit.repeat('m', n);
                c.sendText(m);
                Frame f = c.readMessage();
                assertEquals(WsClient.TEXT, f.opcode);
                assertEquals(n, f.payload.length, "length " + n);
                assertEquals(m, f.text());
            }
        }
    }

    @Test
    void binaryMessagesGoToTheBinaryHook() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            byte[] b = {0, 1, 2, (byte) 255, 127, (byte) 128};
            c.sendBinary(b);
            Frame f = c.readMessage();
            assertEquals(WsClient.BINARY, f.opcode);
            assertArrayEquals(b, f.payload);
            assertArrayEquals(b, probe.binaries.get(0));
            assertTrue(probe.texts.isEmpty());
        }
    }

    @Test
    void defaultBinaryHookIgnores() {
        Server s = start(new WebSocket(freePort()));
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendBinary(new byte[]{1});
            c.sendText("t");
            assertEquals("t", c.readText(), "the binary message got no answer");
        }
    }

    @Test
    void fragmentedMessagesAreReassembled() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendFrame(false, WsClient.TEXT, utf8("Hel"));
            c.sendFrame(false, WsClient.CONT, utf8("lo, "));
            c.sendFrame(false, WsClient.PING, utf8("mid")); // control frames may come between fragments
            Frame pong = c.read();
            assertEquals(WsClient.PONG, pong.opcode);
            assertEquals("mid", pong.text());
            c.sendFrame(true, WsClient.CONT, utf8("world"));
            assertEquals("Hello, world", c.readText());
            c.sendFrame(false, WsClient.BINARY, new byte[]{1, 2});
            c.sendFrame(true, WsClient.CONT, new byte[]{3});
            assertArrayEquals(new byte[]{1, 2, 3}, c.readMessage().payload);
        }
        assertEquals(List.of("Hello, world"), probe.texts);
    }

    @Test
    void aMultiByteCharacterSplitAcrossFragmentsSurvives() {
        Server s = serve();
        byte[] euro = utf8("€");
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendFrame(false, WsClient.TEXT, new byte[]{euro[0]});
            c.sendFrame(true, WsClient.CONT, new byte[]{euro[1], euro[2]});
            assertEquals("€", c.readText());
        }
    }

    @Test
    void framesTrickledByteByByteAndSeveralPerPacket() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.raw.trickle(WsClient.frame(true, WsClient.TEXT, utf8("slow"), true), 2);
            assertEquals("slow", c.readText());
            byte[] a = WsClient.frame(true, WsClient.TEXT, utf8("one"), true);
            byte[] b = WsClient.frame(true, WsClient.TEXT, utf8("two"), true);
            byte[] both = new byte[a.length + b.length];
            System.arraycopy(a, 0, both, 0, a.length);
            System.arraycopy(b, 0, both, a.length, b.length);
            c.raw.send(both);
            assertEquals("one", c.readText());
            assertEquals("two", c.readText());
        }
    }

    @Test
    void pingIsAnsweredWithTheSamePayload() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendFrame(true, WsClient.PING, utf8("are you there"));
            Frame f = c.read();
            assertEquals(WsClient.PONG, f.opcode);
            assertEquals("are you there", f.text());
            c.sendFrame(true, WsClient.PONG, new byte[0]); // unsolicited pongs are ignored
            c.sendText("ok");
            assertEquals("ok", c.readText());
        }
    }

    @Test
    void closeIsEchoedWithItsCode() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendFrame(true, WsClient.CLOSE, new byte[]{0x03, (byte) 0xE8}); // 1000
            Frame f = c.read();
            assertEquals(WsClient.CLOSE, f.opcode);
            assertEquals(1000, f.closeCode());
            assertTrue(c.raw.closedWithin(2000));
        }
        await(() -> probe.closes.get() == 1, 2000, "onClose");
    }

    @Test
    void closeWithoutACode() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            c.sendFrame(true, WsClient.CLOSE, new byte[0]);
            Frame f = c.read();
            assertEquals(WsClient.CLOSE, f.opcode);
            assertEquals(0, f.payload.length);
        }
    }

    @Test
    void protocolErrorsCloseWithTheRightCode() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) { // clients must mask
            c.raw.send(WsClient.frame(true, WsClient.TEXT, utf8("x"), false));
            assertEquals(1002, c.read().closeCode());
            assertTrue(c.raw.closedWithin(2000));
        }
        try (WsClient c = WsClient.open(s.getPort())) { // continuation with nothing to continue
            c.sendFrame(true, WsClient.CONT, utf8("x"));
            assertEquals(1002, c.read().closeCode());
        }
        try (WsClient c = WsClient.open(s.getPort())) { // reserved opcode
            c.sendFrame(true, 3, utf8("x"));
            assertEquals(1002, c.read().closeCode());
        }
        assertTrue(probe.texts.isEmpty());
    }

    @Test
    void oversizedMessagesAreRefused() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            // claim a 2 MB payload; the server refuses from the header alone
            byte[] h = {(byte) 0x81, (byte) (0x80 | 127), 0, 0, 0, 0, 0, 0x20, 0, 0, 1, 2, 3, 4};
            c.raw.send(h);
            assertEquals(1009, c.read().closeCode());
        }
        try (WsClient c = WsClient.open(s.getPort())) { // many fragments adding up to too much
            byte[] chunk = new byte[600 * 1024];
            c.sendFrame(false, WsClient.BINARY, chunk);
            c.sendFrame(false, WsClient.CONT, chunk);
            assertEquals(1009, c.read().closeCode());
        }
    }

    @Test
    void negativeLengthIsRefused() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            byte[] h = {(byte) 0x81, (byte) (0x80 | 127), (byte) 0x80, 0, 0, 0, 0, 0, 0, 1, 1, 2, 3, 4};
            c.raw.send(h);
            assertEquals(1009, c.read().closeCode());
        }
    }

    @Test
    void pongPrefixAnswersTheConsolePing() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            await(() -> probe.opens.get() == 1, 2000, "the server side of the handshake to finish");
            s.pingpongCheck();
            assertEquals("pingfromserver", c.readText());
            c.sendText("pong::iamalive");
            ServerConnection sc = s.getConnections().get(0);
            await(() -> !sc.getPing(), 2000, "pong accepted");
            assertTrue(probe.texts.isEmpty(), "the pong is not passed to the application");
        }
    }

    // ------------------------------------------------------------- sending

    @Test
    void serverSendsOnlyAfterTheHandshake() {
        Server s = serve();
        try (WsClient c = new WsClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "tcp connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.sendMessage("too early");
            probe.sendBytes(sc, new byte[]{1});
            probe.sendMessage(null, "x");
            probe.sendMessage(sc, null);
            probe.sendBytes(sc, null);
            c.handshake = c.sendHandshake("/");
            assertEquals(101, c.handshake.status);
            await(() -> probe.opens.get() == 1, 2000, "the server side of the handshake to finish");
            sc.sendMessage("now");
            assertEquals("now", c.readText(), "the early message was dropped, not queued");
        }
    }

    @Test
    void serverCanCloseWithACode() {
        Server s = serve();
        try (WsClient c = WsClient.open(s.getPort())) {
            await(() -> probe.last != null, 2000, "open");
            probe.close(probe.last, 4001);
            assertEquals(4001, c.read().closeCode());
            assertTrue(c.raw.closedWithin(2000));
        }
    }

    @Test
    void encodeBuildsServerFrames() {
        assertArrayEquals(new byte[]{(byte) 0x81, 2, 'h', 'i'}, WebSocket.encode(1, utf8("hi")));
        byte[] m = WebSocket.encode(2, new byte[300]);
        assertEquals((byte) 0x82, m[0]);
        assertEquals(126, m[1]);
        assertEquals(300, ((m[2] & 0xFF) << 8) | (m[3] & 0xFF));
        assertEquals(304, m.length);
        byte[] l = WebSocket.encode(1, new byte[70000]);
        assertEquals(127, l[1]);
        long len = 0;
        for (int i = 0; i < 8; i++)
            len = (len << 8) | (l[2 + i] & 0xFF);
        assertEquals(70000, len);
        assertEquals(70010, l.length);
        assertArrayEquals(new byte[]{(byte) 0x88, 0}, WebSocket.encode(8, new byte[0]));
    }

    // ---------------------------------------------------------- keep-alive

    @Test
    void serverPingsAtTheConfiguredInterval() {
        probe = new Probe(freePort());
        probe.setPingInterval(1000);
        Server s = start(probe);
        try (WsClient c = WsClient.open(s.getPort())) {
            Frame f = c.read();
            assertEquals(WsClient.PING, f.opcode);
        }
    }

    @Test
    void pingsCanBeTurnedOff() {
        probe = new Probe(freePort());
        probe.setPingInterval(0);
        Server s = start(probe);
        try (WsClient c = WsClient.open(s.getPort())) {
            assertTrue(c.raw.silentFor(2500));
        }
    }

    @Test
    void idleClientsAreClosedWith1001() {
        probe = new Probe(freePort());
        probe.setPingInterval(0);
        probe.setIdleTimeout(1000);
        Server s = start(probe);
        try (WsClient c = WsClient.open(s.getPort())) {
            assertEquals(1001, c.read().closeCode());
        }
    }

    @Test
    void pongsDoNotCountAsActivity() {
        probe = new Probe(freePort());
        probe.setPingInterval(500);
        probe.setIdleTimeout(2000);
        Server s = start(probe);
        try (WsClient c = WsClient.open(s.getPort())) {
            long t0 = System.currentTimeMillis();
            Frame f = c.readMessage(); // answers each ping with a pong while waiting
            assertEquals(WsClient.CLOSE, f.opcode);
            assertEquals(1001, f.closeCode());
            assertTrue(System.currentTimeMillis() - t0 >= 1000);
        }
    }

    @Test
    void anUnfinishedHandshakeIsDroppedAfterTenSeconds() {
        Server s = serve();
        try (com.testkit.RawClient c = new com.testkit.RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\n");
            assertTrue(c.closedWithin(13000));
        }
    }

    // ------------------------------------------------------------- interop

    @Test
    void javasOwnWebSocketClientWorksAgainstIt() throws Exception {
        Server s = serve();
        LinkedBlockingQueue<String> got = new LinkedBlockingQueue<>();
        java.net.http.WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + s.getPort() + "/interop"), new java.net.http.WebSocket.Listener() {
                    StringBuilder part = new StringBuilder();
                    @Override public CompletionStage<?> onText(java.net.http.WebSocket w, CharSequence data, boolean last) {
                        part.append(data);
                        if (last) {
                            got.add(part.toString());
                            part = new StringBuilder();
                        }
                        w.request(1);
                        return null;
                    }
                    @Override public CompletionStage<?> onBinary(java.net.http.WebSocket w, ByteBuffer data, boolean last) {
                        got.add("binary:" + data.remaining());
                        w.request(1);
                        return null;
                    }
                }).get(5, TimeUnit.SECONDS);
        ws.sendText("from the JDK", true).get(5, TimeUnit.SECONDS);
        assertEquals("from the JDK", got.poll(5, TimeUnit.SECONDS));
        String big = TestKit.repeat('z', 100_000);
        ws.sendText(big, true).get(5, TimeUnit.SECONDS);
        assertEquals(big, got.poll(5, TimeUnit.SECONDS));
        ws.sendBinary(ByteBuffer.wrap(new byte[1000]), true).get(5, TimeUnit.SECONDS);
        assertEquals("binary:1000", got.poll(5, TimeUnit.SECONDS));
        CompletableFuture<java.net.http.WebSocket> closed = ws.sendClose(1000, "bye");
        closed.get(5, TimeUnit.SECONDS);
        await(() -> probe.closes.get() == 1, 3000, "the server to see the close");
        assertFalse(probe.texts.isEmpty());
    }
}
