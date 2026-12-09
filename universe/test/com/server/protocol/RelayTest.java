package com.server.protocol;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static com.testkit.TestKit.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.server.Server;
import com.server.entity.ServerConnection;
import com.testkit.Http;
import com.testkit.Http.Reply;
import com.testkit.JBendExtension;
import com.testkit.RawClient;
import com.testkit.TestKit;
import com.testkit.WsClient;
import com.testkit.WsClient.Frame;

/** The pieces that relay a client to another server: the bridge, the proxy, and HTTP's WebSocket upgrade. */
@ExtendWith(JBendExtension.class)
class RelayTest {

    @TempDir
    Path tmp;

    // -------------------------------------------------------------- bridge

    @Test
    void bridgeCarriesWebSocketMessagesToATcpServer() {
        Server tcp = start(new TCP(freePort()));
        Server bridge = start(new WebSocketBridge(freePort(), "127.0.0.1", tcp.getPort()));
        assertEquals("Bridge", bridge.getAPI().getName());
        try (WsClient c = WsClient.open(bridge.getPort())) {
            c.sendText("hello tcp\n");
            Frame f = c.readMessage();
            assertEquals(WsClient.BINARY, f.opcode, "binary by default");
            assertEquals("hello tcp\n", f.text());
            c.sendBinary("raw bytes\n".getBytes());
            assertEquals("raw bytes\n", c.readMessage().text());
            await(() -> tcp.numConnections() == 1, 2000, "one upstream connection per client");
        }
        await(() -> tcp.numConnections() == 0, 3000, "closing the browser side closes the TCP side");
    }

    @Test
    void bridgeTextMode() {
        Server tcp = start(new TCP(freePort()));
        WebSocketBridge b = new WebSocketBridge(freePort(), "127.0.0.1", tcp.getPort());
        b.setTextMode(true);
        Server bridge = start(b);
        try (WsClient c = WsClient.open(bridge.getPort())) {
            c.sendText("as text\n");
            Frame f = c.readMessage();
            assertEquals(WsClient.TEXT, f.opcode);
            assertEquals("as text\n", f.text());
        }
    }

    @Test
    void dataSentBeforeTheUpstreamConnectsIsHeld() {
        Server tcp = start(new TCP(freePort()));
        Server bridge = start(new WebSocketBridge(freePort(), "127.0.0.1", tcp.getPort()));
        try (WsClient c = new WsClient(bridge.getPort())) {
            String hs = "GET / HTTP/1.1\r\nUpgrade: websocket\r\nSec-WebSocket-Key: " + WsClient.randomKey() + "\r\n\r\n";
            c.raw.send(hs.getBytes());
            for (int i = 0; i < 5; i++)
                c.raw.send(WsClient.frame(true, WsClient.TEXT, ("m" + i + "\n").getBytes(), true));
            assertEquals(101, c.raw.readResponse(true).status);
            StringBuilder all = new StringBuilder();
            while (all.length() < 15)
                all.append(c.readMessage().text());
            assertEquals("m0\nm1\nm2\nm3\nm4\n", all.toString());
        }
    }

    @Test
    void anUnreachableTargetClosesTheSocket() {
        Server bridge = start(new WebSocketBridge(freePort(), "127.0.0.1", freePort()));
        try (WsClient c = WsClient.open(bridge.getPort())) {
            Frame f = c.readMessage();
            assertEquals(WsClient.CLOSE, f.opcode);
            assertEquals(1001, f.closeCode());
        }
        assertTrue(JBendExtension.log().contains("Upstream 127.0.0.1:"));
    }

    @Test
    void theTcpServerClosingClosesTheSocket() {
        TCP closer = new TCP(freePort()) {
            @Override public void processMessage(ServerConnection c, String line) {
                if (line.equals("bye"))
                    c.disconnect();
            }
        };
        Server tcp = start(closer);
        Server bridge = start(new WebSocketBridge(freePort(), "127.0.0.1", tcp.getPort()));
        try (WsClient c = WsClient.open(bridge.getPort())) {
            c.sendText("bye\n");
            Frame f = c.readMessage();
            assertEquals(WsClient.CLOSE, f.opcode);
            assertEquals(1001, f.closeCode());
        }
    }

    // --------------------------------------------------------------- proxy

    private Server site(String name) {
        Path home = tmp.resolve(name);
        write(home.resolve("index.html"), "site " + name);
        return start(new HTTP(home.toString(), freePort()));
    }

    @Test
    void proxyRoutesByHostHeader() {
        Server a = site("a"), b = site("b");
        TCPProxy p = new TCPProxy(freePort());
        p.mapPort("A.example.com", a.getPort());
        p.mapPort("b.example.com", b.getPort());
        p.setDefaultPort(b.getPort());
        Server proxy = start(p);
        assertEquals("site a", viaHost(proxy, "a.example.com"));
        assertEquals("site b", viaHost(proxy, "b.example.com:8080"));
        assertEquals("site b", viaHost(proxy, "unknown.example.com"));
        assertTrue(JBendExtension.log().contains("A.example.com -> 127.0.0.1:" + a.getPort()));
    }

    private static String viaHost(Server proxy, String host) {
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.send("GET / HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n");
            return c.readResponse().text();
        }
    }

    @Test
    void proxyWithoutAMatchOrDefaultIs502() {
        Server a = site("a");
        TCPProxy p = new TCPProxy(freePort());
        p.mapPort("a.test", a.getPort());
        Server proxy = start(p);
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.send("GET / HTTP/1.1\r\nHost: other.test\r\n\r\n");
            Reply r = c.readResponse();
            assertEquals(502, r.status);
            assertEquals("No backend is mapped for this host.", r.text());
        }
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.send("GET / HTTP/1.1\r\n\r\n"); // no Host at all
            assertEquals(502, c.readResponse().status);
        }
    }

    @Test
    void proxyRefusesToLoopToItself() {
        int port = freePort();
        TCPProxy p = new TCPProxy(port);
        p.setDefaultPort(port);
        Server proxy = start(p);
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.send("GET / HTTP/1.1\r\nHost: x\r\n\r\n");
            assertEquals(502, c.readResponse().status);
        }
    }

    @Test
    void proxyKeepsRelayingTheWholeConnection() {
        Server a = site("a");
        TCPProxy p = new TCPProxy(freePort());
        p.setDefaultPort(a.getPort());
        Server proxy = start(p);
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.trickle("GET / HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(), 1); // headers in pieces
            assertEquals("site a", c.readResponse().text());
            c.send("GET / HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n");
            assertEquals("site a", c.readResponse().text());
        }
    }

    @Test
    void webSocketsPassThroughTheProxy() {
        Server ws = start(new WebSocket(freePort()));
        TCPProxy p = new TCPProxy(freePort());
        p.mapPort("ws.test", ws.getPort());
        Server proxy = start(p);
        try (WsClient c = WsClient.open(proxy.getPort(), "/", "Host: ws.test")) {
            c.sendText("through the proxy");
            assertEquals("through the proxy", c.readText());
        }
    }

    @Test
    void proxyDropsEndlessHeaders() {
        TCPProxy p = new TCPProxy(freePort());
        p.setDefaultPort(1);
        Server proxy = start(p);
        try (RawClient c = new RawClient(proxy.getPort())) {
            c.send("GET / HTTP/1.1\r\nX: " + TestKit.repeat('a', 17 * 1024));
            assertTrue(c.closedWithin(2000));
        }
    }

    @Test
    void forwardPortLookup() {
        TCPProxy p = new TCPProxy(1);
        assertEquals(-1, p.forwardPort("x"));
        assertEquals(-1, p.forwardPort(null));
        p.setDefaultPort(80);
        p.mapPort("Game.Example.com", 81);
        assertEquals(81, p.forwardPort("game.example.COM"));
        assertEquals(80, p.forwardPort("other"));
        assertEquals(80, p.forwardPort(null));
        assertEquals("Proxy", p.getName());
        assertEquals(Protocol.PROXY, p.getIndex());
    }

    @Test
    void proxyToAnotherBackendHost() throws Exception {
        // the backend host is configurable; here it is a plain socket server that answers once
        try (ServerSocket backend = new ServerSocket(0)) {
            AtomicReference<String> seen = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try (Socket s = backend.accept()) {
                    InputStream in = s.getInputStream();
                    byte[] buf = new byte[4096];
                    int n = in.read(buf);
                    seen.set(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes());
                    out.flush();
                } catch (Exception e) { /* test fails on its own */ }
            });
            t.start();
            TCPProxy p = new TCPProxy(freePort());
            p.setBackendHost("localhost");
            p.setDefaultPort(backend.getLocalPort());
            Server proxy = start(p);
            assertEquals("ok", viaHost(proxy, "anything"));
            t.join(2000);
            assertTrue(seen.get().startsWith("GET / HTTP/1.1\r\nHost: anything\r\n"), "the request is relayed untouched");
        }
    }

    // ------------------------------------------- HTTP upgrade to a WebSocket

    @Test
    void httpHandsWebSocketUpgradesToTheWebSocketServer() {
        AtomicReference<String> ip = new AtomicReference<>();
        WebSocket game = new WebSocket(freePort()) {
            @Override public void onOpen(ServerConnection c) { ip.set(c.getClientIP()); }
        };
        Server ws = start(game);
        Path home = tmp.resolve("web");
        write(home.resolve("index.html"), "page");
        HTTP h = new HTTP(home.toString(), freePort());
        h.addUpgrade("/ws", ws.getPort());
        Server web = start(h);
        try (WsClient c = WsClient.open(web.getPort(), "/ws")) {
            c.sendText("same port as the page");
            assertEquals("same port as the page", c.readText());
            byte[] big = new byte[150_000];
            c.sendBinary(big);
            c.sendText("after big");
            assertEquals("after big", c.readText());
        }
        assertEquals("127.0.0.1", ip.get(), "the web server adds X-Forwarded-For with the visitor's address");
        assertEquals("page", Http.get(web.getPort(), "/").text(), "ordinary requests still work");
    }

    @Test
    void upgradeKeepsAForwardedForFromAProxyInFront() {
        AtomicReference<String> ip = new AtomicReference<>();
        WebSocket game = new WebSocket(freePort()) {
            @Override public void onOpen(ServerConnection c) { ip.set(c.getClientIP()); }
        };
        Server ws = start(game);
        HTTP h = new HTTP(tmp.toString(), freePort());
        h.addUpgrade("/ws", ws.getPort());
        Server web = start(h);
        try (WsClient c = WsClient.open(web.getPort(), "/ws", "X-Forwarded-For: 192.0.2.1")) {
            await(() -> ip.get() != null, 2000, "open");
        }
        assertEquals("192.0.2.1", ip.get());
    }

    @Test
    void upgradeOnAnUnknownPathIs404() {
        HTTP h = new HTTP(tmp.toString(), freePort());
        h.addUpgrade("/ws", 1);
        Server web = start(h);
        try (WsClient c = new WsClient(web.getPort())) {
            Reply r = c.sendHandshake("/other");
            assertEquals(404, r.status);
        }
    }

    @Test
    void closingTheBrowserSideClosesTheUpstreamSocket() {
        Server ws = start(new WebSocket(freePort()));
        HTTP h = new HTTP(tmp.toString(), freePort());
        h.addUpgrade("/ws", ws.getPort());
        Server web = start(h);
        WsClient c = WsClient.open(web.getPort(), "/ws");
        await(() -> ws.numConnections() == 1, 2000, "relayed connection");
        c.close();
        await(() -> ws.numConnections() == 0, 3000, "the relay to close too");
        await(() -> web.numConnections() == 0, 3000, "and the browser side to be forgotten");
    }

    @Test
    void writingWithoutAnUpstreamFails() {
        Server s = start(new TCP(freePort()));
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            assertTrue(!Upstream.write(sc, new byte[]{1}));
            Upstream.close(sc); // nothing to close; must not fail
        }
    }

    @Test
    void writingAfterCloseFails() throws Exception {
        try (ServerSocket backend = new ServerSocket(0)) {
            Server s = start(new TCP(freePort()));
            try (RawClient c = new RawClient(s.getPort())) {
                await(() -> s.numConnections() == 1, 2000, "connection");
                ServerConnection sc = s.getConnections().get(0);
                Upstream.open(sc, "127.0.0.1", backend.getLocalPort(), new Upstream.Sink() {
                    public void data(ServerConnection cc, byte[] b) { }
                    public void closed(ServerConnection cc, String reason) { }
                });
                try (Socket accepted = backend.accept()) {
                    assertTrue(Upstream.write(sc, "x".getBytes()));
                    assertEquals('x', accepted.getInputStream().read());
                    Upstream.close(sc);
                    assertTrue(!Upstream.write(sc, "y".getBytes()));
                    assertEquals(-1, accepted.getInputStream().read(), "the upstream socket was closed");
                }
            }
        }
    }
}
