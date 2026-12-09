package com.server;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.Main;
import com.server.entity.ServerConnection;
import com.server.protocol.Protocol;
import com.server.protocol.TCP;
import com.testkit.JBendExtension;
import com.testkit.RawClient;
import com.testkit.TestKit;

@ExtendWith(JBendExtension.class)
class ServerTest {

    /** A protocol that records what the server tells it. */
    static class Recorder extends Protocol {
        final List<ServerConnection> connects = new CopyOnWriteArrayList<>();
        final List<ServerConnection> disconnects = new CopyOnWriteArrayList<>();
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final AtomicInteger ticks = new AtomicInteger();
        volatile boolean started;
        volatile boolean throwOnReceive;

        Recorder(int port) { super("Recorder", Protocol.TCP, port); }

        @Override public void onServerStart() { started = true; }
        @Override public void onConnect(ServerConnection c) { connects.add(c); }
        @Override public void onDisconnect(ServerConnection c) { disconnects.add(c); }
        @Override public void onTick(ServerConnection c, long now) { ticks.incrementAndGet(); }
        @Override public void receive(ServerConnection c, byte[] data) {
            if (throwOnReceive)
                throw new IllegalStateException("boom");
            synchronized (received) { received.write(data, 0, data.length); }
        }
        @Override public void processMessage(ServerConnection c, String data) { }
        String text() { synchronized (received) { return received.toString(StandardCharsets.UTF_8); } }
    }

    @Test
    void acceptsConnectionsAndReportsThem() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        assertTrue(p.started);
        assertTrue(s.isRunning());
        assertEquals(p, s.getAPI());
        assertEquals(p.getPort(), s.getPort());
        try (RawClient a = new RawClient(s.getPort()); RawClient b = new RawClient(s.getPort())) {
            await(() -> p.connects.size() == 2, 2000, "two connections");
            assertEquals(2, s.numConnections());
            assertEquals(2, s.totalAccepted());
            assertEquals(2, s.getConnections().size());
            ServerConnection c = p.connects.get(0);
            assertEquals("127.0.0.1", c.getIP());
            assertEquals(c, s.getConnectionFromID(c.getConnectionID()));
            assertTrue(s.uptimeMillis() >= 0);
        }
    }

    @Test
    void bytesReachTheProtocolInOrder() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("hello ");
            c.send("world");
            await(() -> p.text().equals("hello world"), 2000, "data");
        }
    }

    @Test
    void largeUploadArrivesWhole() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        String big = TestKit.repeat('x', 500_000);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(big);
            await(() -> p.text().length() == big.length(), 5000, "the whole upload");
        }
    }

    @Test
    void clientCloseIsNoticedExactlyOnce() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        RawClient c = new RawClient(s.getPort());
        await(() -> s.numConnections() == 1, 2000, "connection");
        c.close();
        await(() -> s.numConnections() == 0, 2000, "disconnect");
        TestKit.sleep(300);
        assertEquals(1, p.disconnects.size());
        assertTrue(p.disconnects.get(0).isClosed());
    }

    @Test
    void sendQueuesAndDeliversLargeResponses() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        byte[] big = new byte[8 * 1024 * 1024];
        for (int i = 0; i < big.length; i++)
            big[i] = (byte) (i * 31);
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.sendBytes(big); // far more than the socket buffer holds: most of it is queued
            assertArrayEquals(big, c.readBytes(big.length));
        }
    }

    @Test
    void sendsFromManyThreadsStayWhole() throws Exception {
        TCP p = new TCP(freePort()) {
            @Override public void processMessage(ServerConnection c, String data) { }
        };
        Server s = start(p);
        int threads = 8, each = 300;
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            List<Thread> ts = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int id = t;
                Thread th = new Thread(() -> {
                    for (int i = 0; i < each; i++)
                        sc.sendMessage("thread-" + id + "-message-" + i + "-" + TestKit.repeat('.', 200));
                });
                ts.add(th);
                th.start();
            }
            for (Thread th : ts)
                th.join();
            Set<String> seen = new HashSet<>();
            int[] next = new int[threads];
            for (int i = 0; i < threads * each; i++) {
                String line = c.readLine();
                String[] parts = line.split("-");
                int t = Integer.parseInt(parts[1]);
                int n = Integer.parseInt(parts[3]);
                assertEquals(next[t]++, n, "messages from one thread arrive in order");
                assertTrue(line.endsWith(TestKit.repeat('.', 200)), "no message is cut or interleaved");
                seen.add(line);
            }
            assertEquals(threads * each, seen.size());
        }
    }

    @Test
    void dropConnectionWaitsForQueuedDataButDropNowDoesNot() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        byte[] big = new byte[4 * 1024 * 1024];
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.sendBytes(big);
            sc.disconnect();
            assertEquals(big.length, c.readAll().length, "everything queued is written before the close");
        }
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.sendBytes(big);
            sc.kill();
            assertTrue(c.readAll().length < big.length, "kill discards what wasn't sent");
            assertTrue(sc.isClosed());
        }
    }

    @Test
    void sendsToClosedConnectionsAreIgnored() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.kill();
            sc.sendBytes(new byte[]{1});
            s.send(null, new byte[]{1});
            s.send(sc, null);
            s.send(sc, new byte[0]);
            sc.disconnect();
            s.dropConnection(null);
            s.dropNow(null);
            assertEquals(1, p.disconnects.size());
        }
    }

    @Test
    void connectionCapRefusesTheExtra() {
        Recorder p = new Recorder(freePort());
        Server s = new Server(p);
        s.setMaxConnections(2);
        assertEquals(2, s.getMaxConnections());
        start(s);
        s.setMaxConnections(50); // no effect once running
        assertEquals(2, s.getMaxConnections());
        try (RawClient a = new RawClient(s.getPort()); RawClient b = new RawClient(s.getPort()); RawClient c = new RawClient(s.getPort())) {
            assertTrue(c.closedWithin(2000));
            assertEquals(2, s.numConnections());
            assertTrue(JBendExtension.log().contains("Server is full (2)"));
        }
    }

    @Test
    void connectionIdsAreRecycled() {
        Recorder p = new Recorder(freePort());
        Server s = new Server(p);
        s.setMaxConnections(2);
        start(s);
        for (int round = 0; round < 5; round++) {
            try (RawClient a = new RawClient(s.getPort()); RawClient b = new RawClient(s.getPort())) {
                await(() -> s.numConnections() == 2, 2000, "two connections");
                for (ServerConnection c : s.getConnections())
                    assertTrue(c.getConnectionID() == 0 || c.getConnectionID() == 1);
            }
            await(() -> s.numConnections() == 0, 2000, "both closed");
        }
        assertEquals(10, s.totalAccepted());
    }

    @Test
    void invalidCapIsIgnored() {
        Server s = new Server(new Recorder(freePort()));
        s.setMaxConnections(0);
        assertEquals(Server.MAX_CONNECTIONS, s.getMaxConnections());
    }

    @Test
    void kickAndDropAll() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        RawClient a = new RawClient(s.getPort());
        RawClient b = new RawClient(s.getPort());
        RawClient c = new RawClient(s.getPort());
        await(() -> s.numConnections() == 3, 2000, "three connections");
        int id = s.getConnections().get(0).getConnectionID();
        assertEquals(1, s.kickConnection(id));
        assertEquals(0, s.kickConnection(999));
        assertEquals(0, s.kickConnection((ServerConnection) null));
        await(() -> s.numConnections() == 2, 2000, "one kicked");
        s.dropAllConnections();
        assertEquals(0, s.numConnections());
        assertTrue(a.closedWithin(2000));
        assertTrue(b.closedWithin(2000));
        assertTrue(c.closedWithin(2000));
        assertNull(s.getConnectionFromID(-1));
        assertNull(s.getConnectionFromID(100000));
    }

    @Test
    void anExceptionInTheProtocolDropsOnlyThatConnection() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient good = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            p.throwOnReceive = true;
            try (RawClient bad = new RawClient(s.getPort())) {
                bad.send("x");
                assertTrue(bad.closedWithin(2000));
            }
            p.throwOnReceive = false;
            good.send("still here");
            await(() -> p.text().contains("still here"), 2000, "the other connection still works");
            assertTrue(s.isRunning());
        }
    }

    @Test
    void broadcastReachesEveryone() {
        TCP p = new TCP(freePort());
        Server s = start(p);
        try (RawClient a = new RawClient(s.getPort()); RawClient b = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 2, 2000, "two connections");
            s.broadcast("hi all");
            assertEquals("hi all", a.readLine());
            assertEquals("hi all", b.readLine());
        }
    }

    @Test
    void messageHelpers() {
        TCP p = new TCP(freePort());
        Server s = start(p);
        try (RawClient a = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection c = s.getConnections().get(0);
            s.messageToClient(c, "raw");          // no framing: no newline added
            s.sendMessage(c, "framed");           // through TCP: newline added
            s.messageToClient(c.getSocket(), "by-socket\n");
            s.messageToClient(c.getSocket(), (String) null);
            assertEquals("rawframed", a.readLine());
            assertEquals("by-socket", a.readLine());
        }
    }

    @Test
    void stopClosesEveryConnectionAndThePort() throws Exception {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        RawClient a = new RawClient(s.getPort());
        await(() -> s.numConnections() == 1, 2000, "connection");
        s.stop();
        assertTrue(a.closedWithin(2000));
        await(() -> !s.isRunning(), 2000, "stopped");
        TestKit.sleep(200);
        try (ServerSocket again = new ServerSocket()) {
            again.setReuseAddress(true); // as Server does, so closed connections in TIME_WAIT don't matter
            again.bind(new java.net.InetSocketAddress(s.getPort()));
            assertTrue(again.isBound(), "the port is free again");
        }
        assertTrue(JBendExtension.log().contains("Stopped."));
    }

    @Test
    void aPortInUseIsReportedAndTheLauncherCarriesOn() throws Exception {
        try (ServerSocket taken = new ServerSocket(0)) {
            Recorder p = new Recorder(taken.getLocalPort());
            Server s = new Server(p);
            int before = com.Launcher.stage;
            Thread t = new Thread(s);
            t.start();
            t.join(3000);
            assertFalse(t.isAlive(), "startServer returns when it can't bind");
            assertFalse(s.isRunning());
            assertTrue(com.Launcher.stage > before, "the launcher is told to start the next thread anyway"); // other threads may move it too
            assertTrue(JBendExtension.log().contains("Could not start on 0.0.0.0:" + taken.getLocalPort()));
            assertEquals(0, s.uptimeMillis());
        }
    }

    @Test
    void bindAddress() throws Exception {
        Server s = new Server(new Recorder(freePort()));
        assertEquals("0.0.0.0", s.getBindAddress());
        for (String any : new String[]{null, "", "*", "0.0.0.0"}) {
            s.setBindAddress(any);
            assertEquals("0.0.0.0", s.getBindAddress());
        }
        s.setBindAddress("127.0.0.1");
        assertEquals("127.0.0.1", s.getBindAddress());
        start(s);
        try (RawClient c = new RawClient("127.0.0.1", s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "a connection on loopback");
        }
    }

    @Test
    void ticksReachTheProtocolAboutOnceASecond() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> p.ticks.get() >= 2, 4000, "two ticks");
        }
    }

    @Test
    void bannedAddressIsRefusedAtTheDoor() {
        com.server.login.LoginHandler lh = new com.server.login.LoginHandler();
        Main.launcher.loadThread(lh, "LoginHandler");
        lh.banIP("127.0.0.1");
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            assertTrue(c.closedWithin(2000));
            assertEquals(0, p.connects.size());
            assertTrue(JBendExtension.log().contains("Refused banned address 127.0.0.1"));
        }
    }

    @Test
    void printConnectionsInfoListsEachConnection() {
        Recorder p = new Recorder(freePort());
        Server s = start(p);
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            String[] buf = {""};
            s.printConnectionsInfo(buf);
            assertTrue(buf[0].contains("Recorder :" + s.getPort() + " connections"));
            assertTrue(buf[0].contains("total connections: 1"));
            assertTrue(buf[0].contains("127.0.0.1"));
        }
    }

    @Test
    void debugLevels() {
        Server s = new Server(new Recorder(freePort()));
        Server.DEBUG_LEVEL = 0;
        s.debug(1, "quiet");
        Server.debug_global(1, "quiet-global");
        assertFalse(JBendExtension.log().contains("quiet"));
        Server.DEBUG_LEVEL = 2;
        s.debug(2, "loud");
        Server.debug_global(1, "loud-global");
        assertTrue(JBendExtension.log().contains("[Recorder] loud"));
        assertTrue(JBendExtension.log().contains("[Server] loud-global"));
    }

    @Test
    void connectionCountShowsInLauncherTotals() {
        Recorder p = new Recorder(freePort());
        Server s = new Server(p);
        Main.launcher.loadThread(s, "rec");
        Main.launcher.startThreads(); // the launcher starts it, as in a real application
        await(s::isRunning, 3000, "the launcher to start the server");
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> Main.launcher.totalConnections() == 1, 2000, "launcher sees the connection");
            assertNotNull(Main.launcher.getServer(s.getPort()));
        }
    }
}
