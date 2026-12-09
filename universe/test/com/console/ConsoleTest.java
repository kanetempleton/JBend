package com.console;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.Main;
import com.db.DatabaseManager;
import com.server.Server;
import com.server.login.LoginHandler;
import com.server.protocol.HTTP;
import com.server.protocol.TCP;
import com.testkit.JBendExtension;
import com.testkit.RawClient;

@ExtendWith(JBendExtension.class)
class ConsoleTest {

    private Server tcp, web;

    @BeforeEach
    void setUp() {
        new Console(new BufferedReader(new StringReader(""))); // registers the built-in commands
    }

    /** Start a TCP and an HTTP server the way the launcher would, so the console can see them. */
    private void servers() {
        tcp = new Server(new TCP(freePort()));
        HTTP h = new HTTP(freePort());
        h.addRoute("/x", "/y.html");
        web = new Server(h);
        Main.launcher.loadThread(tcp, "TCP");
        Main.launcher.loadThread(web, "HTTP");
        Main.launcher.startThreads();
        await(() -> tcp.isRunning() && web.isRunning(), 3000, "servers");
    }

    private static String run(String line) {
        JBendExtension.clearLog();
        Console.processCommand(line);
        return JBendExtension.log();
    }

    @Test
    void loggingFormat() {
        Console.output("Web", "hello");
        Console.output("plain");
        Console.log("logged");
        String log = JBendExtension.log();
        assertTrue(log.contains("[Web] hello"));
        assertTrue(log.contains("[JBend] plain"));
        assertTrue(log.contains("[JBend] logged"));
    }

    @Test
    void unknownAndEmptyCommands() {
        assertTrue(run("frobnicate now").contains("Unknown command 'frobnicate'. Type 'help'."));
        assertEquals("", run("   "));
    }

    @Test
    void helpListsEveryCommandWithUsage() {
        String help = run("help");
        for (String c : new String[]{"ban", "bans", "connections", "debug", "help", "kick", "mysql", "ping", "routes", "status", "stop", "threads", "unban"})
            assertTrue(help.contains("  " + c), c);
        assertTrue(help.contains("kick <port|name> <id|all>"));
    }

    @Test
    void commandsAreCaseInsensitiveAndCustomOnesCanBeAdded() {
        List<String> got = new ArrayList<>();
        Console.register("Players", "[world]", "List players", args -> got.add(String.join(",", args)));
        run("PLAYERS  moon   2");
        assertEquals(List.of("PLAYERS,moon,2"), got);
        assertTrue(run("help").contains("players [world]"));
    }

    @Test
    void aFailingCommandIsReportedNotThrown() {
        Console.register("explode", "", "", args -> { throw new IllegalStateException("bang"); });
        assertTrue(run("explode").contains("Command failed: java.lang.IllegalStateException: bang"));
    }

    @Test
    void statusDescribesTheRunningApplication() {
        servers();
        Main.launcher.setApplicationName("shop");
        Main.launcher.loadThread(new LoginHandler(), "LoginHandler");
        DatabaseManager db = new DatabaseManager();
        db.setDSN("u:p@tcp(dbhost:3306)/shopdb");
        Main.launcher.loadThread(db, "DatabaseManager");
        String out = run("status");
        assertTrue(out.contains("shop 1.0.0 on JBend 2.0.0, up "), out);
        assertTrue(out.contains("TCP        0.0.0.0:" + tcp.getPort() + "  running, 0 open, 0 accepted"), out);
        assertTrue(out.contains("HTTP       0.0.0.0:" + web.getPort()), out);
        assertTrue(out.contains("database   shopdb@dbhost:3306  NOT CONNECTED, 0 queries, 0 failed, 0 waiting"), out);
        assertTrue(out.contains("login      0 sessions"), out);
    }

    @Test
    void threadsInStartOrder() {
        servers();
        String out = run("threads");
        assertTrue(out.indexOf("  TCP") < out.indexOf("  HTTP"), out);
    }

    @Test
    void connectionsAndKick() {
        servers();
        try (RawClient a = new RawClient(tcp.getPort()); RawClient b = new RawClient(tcp.getPort())) {
            await(() -> tcp.numConnections() == 2, 2000, "two");
            String out = run("connections " + tcp.getPort());
            assertTrue(out.contains("port " + tcp.getPort() + ": 2 open, 2 accepted since start"), out);
            assertFalse(out.contains("port " + web.getPort()));
            assertTrue(run("connections").contains("port " + web.getPort()), "all servers by default");
            assertTrue(run("connections TCP").contains("2 open"), "a server by protocol name");
            assertTrue(run("connections 1").contains("No server on port or named '1'."));

            int id = tcp.getConnections().get(0).getConnectionID();
            assertTrue(run("kick tcp " + id).contains("Kicking [" + id + "]"));
            await(() -> tcp.numConnections() == 1, 2000, "one kicked");
            assertTrue(run("kick tcp 999").contains("No connection 999 on port " + tcp.getPort()));
            assertTrue(run("kick tcp").contains("Usage: kick <port|name> <id|all>"));
            run("kick " + tcp.getPort() + " all");
            await(() -> tcp.numConnections() == 0, 2000, "all kicked");
            assertTrue(run("kick tcp abc").contains("Command failed"), "a non-number id is reported, not thrown");
        }
    }

    @Test
    void pingSkipsWebServers() {
        servers();
        try (RawClient c = new RawClient(tcp.getPort()); RawClient h = new RawClient(web.getPort())) {
            await(() -> tcp.numConnections() == 1 && web.numConnections() == 1, 2000, "connections");
            run("ping");
            assertEquals("pingfromserver", c.readLine());
            assertTrue(h.silentFor(300), "HTTP clients are not pinged");
        }
    }

    @Test
    void routes() {
        servers();
        assertTrue(run("routes").contains(":" + web.getPort() + " /x -> /y.html"));
    }

    @Test
    void debugLevel() {
        assertTrue(run("debug 2").contains("Debug level 2"));
        assertEquals(2, Server.DEBUG_LEVEL);
        assertTrue(run("debug").contains("Debug level 2"));
        run("debug 0");
        assertEquals(0, Server.DEBUG_LEVEL);
    }

    @Test
    void banCommandsNeedALoginBlock() {
        assertTrue(run("ban user x").contains("No login block is configured."));
        assertTrue(run("bans").contains("No login block is configured."));
        assertTrue(run("unban ip 1.2.3.4").contains("No login block is configured."));
    }

    @Test
    void banAndUnban() {
        LoginHandler lh = new LoginHandler();
        Main.launcher.loadThread(lh, "LoginHandler");
        assertTrue(run("ban").contains("Usage: ban user|ip <value>"));
        assertTrue(run("ban thing x").contains("Usage: ban user|ip <value>"));
        assertTrue(run("ban user Griefer").contains("Banned user Griefer."));
        assertTrue(run("ban ip 203.0.113.5").contains("Banned ip 203.0.113.5."));
        assertTrue(lh.userBanned("griefer"));
        assertTrue(lh.ipBanned("203.0.113.5"));
        String bans = run("bans");
        assertTrue(bans.contains("Banned users: [griefer]"), bans);
        assertTrue(bans.contains("Banned addresses: [203.0.113.5]"), bans);
        run("unban user griefer");
        run("unban ip 203.0.113.5");
        assertFalse(lh.userBanned("griefer"));
        assertFalse(lh.ipBanned("203.0.113.5"));
    }

    @Test
    void aBanDropsLiveConnections() {
        servers();
        LoginHandler lh = new LoginHandler();
        Main.launcher.loadThread(lh, "LoginHandler");
        try (RawClient a = new RawClient(tcp.getPort()); RawClient b = new RawClient(tcp.getPort())) {
            await(() -> tcp.numConnections() == 2, 2000, "two");
            tcp.getConnections().get(0).setUser("Cheater");
            run("ban user cheater");
            await(() -> tcp.numConnections() == 1, 2000, "the banned user dropped");
            run("ban ip 127.0.0.1");
            await(() -> tcp.numConnections() == 0, 2000, "everyone from that address dropped");
            run("unban ip 127.0.0.1");
        }
    }

    @Test
    void mysqlCommand() {
        assertTrue(run("mysql info").contains("No dataserver block is configured."));
        DatabaseManager db = new DatabaseManager();
        db.setDSN("mysql://kane:pw@db.example:3307/game");
        Main.launcher.loadThread(db, "DatabaseManager");
        String info = run("mysql");
        assertTrue(info.contains("game at db.example:3307 as kane, not connected, table prefix 'jbend_'"), info);
        run("mysql reconnect");
        run("mysql SELECT 1");
        assertEquals(2, db.pending(), "both are queued for the database thread");
    }

    @Test
    void runReadsCommandsUntilTheInputEnds() {
        List<String> got = new ArrayList<>();
        Console.register("note", "", "", args -> got.add(args[1]));
        Console c = new Console(new BufferedReader(new StringReader("note one\n\nnote two\n")));
        int before = com.Launcher.stage;
        c.run();
        assertEquals(List.of("one", "two"), got);
        assertTrue(com.Launcher.stage > before, "the console reports ready to the launcher"); // other threads may move it too
    }
}
