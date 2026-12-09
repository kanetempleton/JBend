package com;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.db.DatabaseManager;
import com.lang.conf.ConfInterpreter;
import com.server.Server;
import com.server.entity.ServerConnection;
import com.server.login.LoginHandler;
import com.server.protocol.HTTP;
import com.server.protocol.TCP;
import com.server.protocol.TCPProxy;
import com.server.protocol.WebSocket;
import com.server.protocol.WebSocketBridge;
import com.server.web.Request;
import com.server.web.Response;
import com.testkit.Http;
import com.testkit.JBendExtension;
import com.testkit.RawClient;
import com.testkit.TestKit;
import com.testkit.WsClient;
import com.util.CareTaker;

@ExtendWith(JBendExtension.class)
class LauncherTest {

    @TempDir
    Path tmp;

    /** Run a config through the launcher in Main.launcher without starting anything. Returns the config errors printed. */
    private static List<String> configure(String text) {
        JBendExtension.clearLog();
        Main.launcher.execute(ConfInterpreter.load(text));
        for (String p : ConfInterpreter.problems)
            System.out.println("config error: " + p);
        List<String> errors = new java.util.ArrayList<>();
        for (String line : JBendExtension.log().split("\n"))
            if (line.startsWith("config error: "))
                errors.add(line.substring(14));
        return errors;
    }

    // ------------------------------------------------------- test handlers

    /** A web handler named in a config. */
    public static class Site extends HTTP {
        public Site(String home, int port) { super(home, port); }
        @Override public Response handle(ServerConnection c, Request req) {
            return req.path.equals("/hello") ? Response.text("hello from Site") : null;
        }
    }

    /** A TCP handler with only an (int port) constructor. */
    public static class Shout extends TCP {
        public Shout(int port) { super(port); }
        @Override public void processMessage(ServerConnection c, String s) { sendMessage(c, s.toUpperCase()); }
    }

    /** A WebSocket handler with only a no-argument constructor. */
    public static class NoArgSocket extends WebSocket {
        public NoArgSocket() { super(0); }
    }

    /** An app thread that records when it ran and what was running at the time. */
    public static class Recorder extends NetApplication {
        static final List<String> events = new CopyOnWriteArrayList<>();
        static volatile boolean webWasUp;
        @Override public String getAppName() { return "Recorder"; }
        @Override public void start() {
            Server web = Main.launcher.getWebServer();
            webWasUp = web != null && web.isRunning();
            events.add("start");
        }
        @Override public void runApplication() { events.add("tick"); }
        @Override public int tickMillis() { return 20; }
    }

    /** A plain Runnable app. */
    public static class Plain implements Runnable {
        static volatile boolean ran;
        @Override public void run() { ran = true; }
    }

    public static class NotRunnable { }

    // ---------------------------------------------------------- the blocks

    @Test
    void webserverBlockBuildsAnHttpServer() {
        int port = freePort();
        assertEquals(List.of(), configure("webserver:\nlisten " + port + "\nhome " + tmp + "\nbind 127.0.0.1\nmax-connections 7\n"));
        Server s = Main.launcher.getServer(port);
        assertNotNull(s);
        assertInstanceOf(HTTP.class, s.getAPI());
        assertEquals(tmp.toString(), ((HTTP) s.getAPI()).getHome());
        assertEquals("127.0.0.1", s.getBindAddress());
        assertEquals(7, s.getMaxConnections());
        assertSame(s, Main.launcher.getWebServer());
        assertEquals(List.of("HTTP:" + port), Main.launcher.threadNames());
        assertSame(s, Main.launcher.getThread("HTTP:" + port));
        assertNull(Main.launcher.getThread("nope"));
    }

    @Test
    void webserverLinesConfigureHttp() {
        int port = freePort();
        TestKit.write(tmp.resolve("page.html"), "{{jbend:who}}");
        assertEquals(List.of(), configure("webserver:\nlisten " + port + "\nhome " + tmp + "\nroute /p /page.html\nmount /m " + tmp
                + "\nset who the config\nupgrade /ws 9999\nmax-body 5\nstatus off\nroutes none.cfg\n"));
        HTTP h = (HTTP) Main.launcher.getServer(port).getAPI();
        assertEquals(List.of("/p -> /page.html"), h.routeList());
        assertEquals("the config", h.getVar("who"));
        Main.launcher.startThreads();
        Server s = Main.launcher.getServer(port);
        await(s::isRunning, 3000, "start");
        assertEquals("the config", Http.get(port, "/p").text());
        assertEquals("the config", Http.get(port, "/m/page.html").text());
        assertEquals(404, Http.get(port, "/api/status").status);
        assertEquals(413, Http.postForm(port, "/x", "123456").status);
    }

    @Test
    void handlerClassesAreBuiltWithWhicheverConstructorTheyHave() {
        int web = freePort(), tcp = freePort(), ws = freePort();
        assertEquals(List.of(), configure(
                "webserver:\nlisten " + web + "\nhome " + tmp + "\nhandler com.LauncherTest$Site\n\n"
                + "tcp:\nlisten " + tcp + "\nhandler com.LauncherTest$Shout\ngreeting \"hi there\"\n\n"
                + "websocket:\nlisten " + ws + "\nhandler com.LauncherTest$NoArgSocket\norigin example.com other.org\nping 30s\nidle 5m\n"));
        assertInstanceOf(Site.class, Main.launcher.getServer(web).getAPI());
        assertInstanceOf(Shout.class, Main.launcher.getServer(tcp).getAPI());
        assertInstanceOf(NoArgSocket.class, Main.launcher.getServer(ws).getAPI());
        assertEquals(ws, Main.launcher.getServer(ws).getAPI().getPort(), "a no-arg handler is given its port");
        Main.launcher.startThreads();
        await(() -> Main.launcher.servers().stream().allMatch(Server::isRunning), 3000, "all three servers");
        assertEquals("hello from Site", Http.get(web, "/hello").text());
        try (RawClient c = new RawClient(tcp)) {
            c.send("hi there\nloud\n");
            assertEquals("LOUD", c.readLine());
        }
        try (WsClient c = new WsClient(ws)) {
            assertEquals(403, c.sendHandshake("/", "Origin: https://evil.com").status);
        }
        assertEquals(101, WsClient.open(ws, "/", "Origin: https://www.other.org").handshake.status);
        assertSame(Main.launcher.getServer(tcp), Main.launcher.getServer());
        assertSame(Main.launcher.getServer(ws), Main.launcher.getWebsocketServer());
    }

    @Test
    void handlerOfTheWrongKindIsAnError() {
        List<String> e = configure("webserver:\nlisten " + freePort() + "\nhandler com.LauncherTest$Shout\n");
        assertEquals(1, e.size());
        assertTrue(e.get(0).contains("must extend com.server.protocol.HTTP"), e.get(0));
        assertTrue(configure("tcp:\nlisten 5\nhandler com.NoSuchClass\n").get(0).contains("ClassNotFoundException"));
    }

    @Test
    void bridgeAndProxyBlocks() {
        int b = freePort(), p = freePort();
        assertEquals(List.of(), configure("bridge:\nlisten " + b + "\ntarget 10.0.0.5 4000\nmode text\n\nproxy:\nlisten " + p
                + "\nmap example.com 8080\ndefault 8081\nbackend 127.0.0.1\n"));
        assertInstanceOf(WebSocketBridge.class, Main.launcher.getServer(b).getAPI());
        TCPProxy x = (TCPProxy) Main.launcher.getServer(p).getAPI();
        assertEquals(8080, x.forwardPort("example.com"));
        assertEquals(8081, x.forwardPort("else"));
        assertEquals(List.of(), configure("bridge:\nlisten " + freePort() + "\ntarget 4001\n"), "target with only a port means this machine");
        assertTrue(configure("bridge:\nlisten " + freePort() + "\n").get(0).contains("needs 'target <host> <port>'"));
        assertTrue(configure("proxy:\nlisten 1\nmap onlyhost\n").get(0).contains("map takes a host name and a port"));
    }

    @Test
    void listenIsRequiredAndChecked() {
        assertTrue(configure("webserver:\nhome x\n").get(0).contains("needs 'listen <port>'"));
        assertTrue(configure("tcp:\nlisten 70000\n").get(0).contains("needs 'listen <port>'"));
        List<String> e = configure("tcp:\nlisten eighty\n");
        assertTrue(e.get(0).contains("listen needs a number, got 'eighty'"), e.toString());
    }

    @Test
    void unknownLinesAndBlocksAreReportedWithLineNumbers() {
        List<String> e = configure("app-id:x\n\nwebserver:\nlisten 1\nlisen 2\n\nwebsocket:\nlisten 2\ngreeting x\n\nfrobnicate:\na b\n");
        assertEquals(3, e.size(), e.toString());
        assertTrue(e.get(0).startsWith("line 5: 'lisen' means nothing in a webserver block"), e.get(0));
        assertTrue(e.get(1).startsWith("line 9: 'greeting' means nothing in a websocket block"), e.get(1));
        assertTrue(e.get(2).startsWith("line 11: unknown block 'frobnicate'"), e.get(2));
    }

    @Test
    void badArgumentsToHttpLines() {
        List<String> e = configure("webserver:\nlisten 1\nroute /only\nmount /only\nset lonely\nupgrade /ws\n");
        assertEquals(4, e.size(), e.toString());
        assertTrue(e.get(0).contains("route takes a URL and a file"));
        assertTrue(e.get(1).contains("mount takes a URL prefix and a directory"));
        assertTrue(e.get(2).contains("set takes a name and a value"));
        assertTrue(e.get(3).contains("upgrade takes a path and the port"));
    }

    @Test
    void topLevelSettings() {
        assertEquals(List.of(), configure("app-id:shop\nset greeting hello there world\nset limit 12\ndebug 2\n"));
        assertEquals("shop", Main.launcher.getApplicationName());
        assertEquals("hello there world", Main.launcher.get("greeting"));
        assertEquals("hello there world", Main.launcher.setting("greeting", "x"));
        assertEquals(12, Main.launcher.setting("limit", 0));
        assertEquals(5, Main.launcher.setting("greeting", 5), "not a number: the fallback");
        assertEquals(5, Main.launcher.setting("missing", 5));
        assertEquals("fb", Main.launcher.setting("missing", "fb"));
        assertEquals("DNE", Main.launcher.get("missing"));
        assertTrue(Main.launcher.is("limit", "12"));
        assertEquals(2, Server.DEBUG_LEVEL);
        assertEquals(2, Launcher.DEBUG_SERVER_LEVEL);
        Server.DEBUG_LEVEL = 0;
        Launcher.DEBUG_SERVER_LEVEL = 0;
        assertTrue(configure("set onlyname\n").get(0).contains("set needs a name and a value"));
        assertTrue(configure("listen 80\n").get(0).contains("'listen' is outside any block"));
    }

    @Test
    void keysByPrefix() {
        Main.launcher.store("game.speed", "1");
        Main.launcher.store("game.size", "2");
        Main.launcher.store("other", "3");
        String[] k = Main.launcher.getKeys_byPrefix("game.");
        Arrays.sort(k);
        assertArrayEquals(new String[]{"game.size", "game.speed"}, k);
    }

    @Test
    void environmentVariablesInTheConfig() {
        assertEquals(List.of(), configure("set p ${PATH}\n"));
        assertEquals(System.getenv("PATH"), Main.launcher.get("p"));
        List<String> e = configure("set p env:JBEND_TEST_SURELY_UNSET_VARIABLE\n");
        assertTrue(e.get(0).contains("JBEND_TEST_SURELY_UNSET_VARIABLE is not set"));
    }

    @Test
    void dataserverBlock() {
        assertEquals(List.of(), configure("dataserver:\nsource mysql://u:p@db.local:3307/shop\nprefix app_\n"));
        DatabaseManager d = Main.launcher.databaseManager();
        assertEquals("db.local", d.getURL());
        assertEquals(3307, d.getPort());
        assertEquals("shop", d.getDatabaseName());
        assertEquals("u", d.getDatabaseUser());
        assertEquals("app_users", d.table("users"));
    }

    @Test
    void dataserverHostAndNameWithCredentials() {
        assertEquals(List.of(), configure("dataserver:\nsource dbhost:3310 mydb\ncredentials me secret\n"));
        DatabaseManager d = Main.launcher.databaseManager();
        assertEquals("dbhost", d.getURL());
        assertEquals(3310, d.getPort());
        assertEquals("mydb", d.getDatabaseName());
        assertEquals("me", d.getDatabaseUser());
    }

    @Test
    void dataserverErrors() {
        assertTrue(configure("dataserver:\nsource not-a-dsn\n").get(0).contains("could not read the database address"));
        assertTrue(configure("dataserver:\nsource a b c\n").get(0).contains("source takes a connection string"));
        assertTrue(configure("dataserver:\ncredentials\n").get(0).contains("credentials takes a user and a password"));
        assertTrue(configure("dataserver:\nport 1\n").get(0).contains("'port' means nothing in a dataserver block"));
    }

    @Test
    void loginBlock() {
        assertEquals(List.of(), configure("login:\nsessions 2h\nregistration closed\n"));
        LoginHandler lh = Main.launcher.getLoginHandler();
        assertEquals(7200, lh.sessionSeconds());
        lh.register("newuser", "password1", "", "1.2.3.4", r -> assertEquals("closed", r.code));
        assertTrue(configure("login:\nfoo bar\n").get(0).contains("'foo' means nothing in a login block"));
    }

    @Test
    void caretakerAndConsoleBlocks() {
        assertEquals(List.of(), configure("caretaker:\ninterval 30m\n\nconsole:\noff\n"));
        assertInstanceOf(CareTaker.class, Main.launcher.getThread("CareTaker"));
        assertTrue(configure("caretaker:\nevery 1\n").get(0).contains("'every' means nothing in a caretaker block"));
    }

    @Test
    void appBlock() {
        assertEquals(List.of(), configure("app:\nclass com.LauncherTest$Recorder\nset speed fast\n\napp:\nclass com.LauncherTest$Plain\nname My Plain App\n"));
        assertInstanceOf(Recorder.class, Main.launcher.getThread("Recorder"));
        assertInstanceOf(Plain.class, Main.launcher.getThread("My Plain App"));
        assertEquals("fast", Main.launcher.get("speed"));
        assertEquals(List.of(), configure("app:\nclass com.LauncherTest$Plain\n"));
        assertTrue(Main.launcher.threadNames().contains("LauncherTest$Plain"), Main.launcher.threadNames().toString());
    }

    @Test
    void appBlockErrors() {
        assertTrue(configure("app:\nname x\n").get(0).contains("an app block needs a 'class' line"));
        assertTrue(configure("app:\nclass com.LauncherTest$NotRunnable\n").get(0).contains("must implement Runnable"));
        assertTrue(configure("app:\nclass x.Y\nwhat 1\n").get(0).contains("'what' means nothing in a app block"));
    }

    @Test
    void duplicateThreadNamesAreMadeUnique() {
        Main.launcher.loadThread(new Plain(), "same");
        Main.launcher.loadThread(new Plain(), "same");
        Main.launcher.loadThread(null, "ignored");
        assertEquals(List.of("same", "same#1"), Main.launcher.threadNames());
        Main.launcher.loadThread(new Plain());
        assertEquals("Plain", Main.launcher.threadNames().get(2));
    }

    // ------------------------------------------------------------ starting

    @Test
    void threadsStartInOrderEachWaitingForTheOneBefore() {
        Recorder.events.clear();
        Recorder.webWasUp = false;
        Plain.ran = false;
        int port = freePort();
        assertEquals(List.of(), configure("webserver:\nlisten " + port + "\nhome " + tmp + "\n\napp:\nclass com.LauncherTest$Recorder\n\napp:\nclass com.LauncherTest$Plain\n"));
        Main.launcher.startThreads();
        Main.launcher.startThreads(); // a second call does nothing
        await(() -> Recorder.events.size() >= 3, 3000, "the app to start and tick");
        assertEquals("start", Recorder.events.get(0));
        assertEquals("tick", Recorder.events.get(1));
        assertTrue(Recorder.webWasUp, "the app started after the web server was listening");
        await(() -> Plain.ran, 2000, "the plain runnable after it");
        await(() -> JBendExtension.log().contains("Started 3 threads: HTTP:" + port + ", Recorder, LauncherTest$Plain"), 2000, "the summary line");
        ((Recorder) Main.launcher.getThread("Recorder")).stop();
    }

    @Test
    void aFailingAppTickIsLoggedAndTheLoopGoesOn() {
        final int[] calls = {0};
        NetApplication app = new NetApplication() {
            public String getAppName() { return "Flaky"; }
            public void runApplication() {
                if (++calls[0] == 1)
                    throw new IllegalStateException("first tick fails");
            }
            public int tickMillis() { return 0; } // treated as 1ms
        };
        Main.launcher.loadThread(app, app.getAppName());
        Main.launcher.startThreads();
        await(() -> calls[0] >= 3, 2000, "ticks after the failure");
        app.stop();
        assertTrue(JBendExtension.log().contains("first tick fails"));
    }

    @Test
    void defaultTickIsOneSecond() {
        NetApplication app = new NetApplication() {
            public String getAppName() { return "x"; }
            public void runApplication() { }
        };
        assertEquals(1000, app.tickMillis());
        app.start();
    }

    @Test
    void aServerThatFailsToBindDoesNotHoldUpTheRest() throws Exception {
        try (java.net.ServerSocket taken = new java.net.ServerSocket(0)) {
            Plain.ran = false;
            assertEquals(List.of(), configure("tcp:\nlisten " + taken.getLocalPort() + "\n\napp:\nclass com.LauncherTest$Plain\n"));
            Main.launcher.startThreads();
            await(() -> Plain.ran, 3000, "the app after the failed server");
        }
    }

    @Test
    void anUnreachableDatabaseDoesNotHoldUpTheServers() {
        int port = freePort();
        assertEquals(List.of(), configure("dataserver:\nsource root:x@tcp(127.0.0.1:" + freePort() + ")/nothing\n\nwebserver:\nlisten " + port + "\nhome " + tmp + "\n"));
        Main.launcher.startThreads();
        await(() -> Main.launcher.getServer(port).isRunning(), 15000, "the web server despite the database");
        assertTrue(JBendExtension.log().contains("Starting anyway"));
        String status = Http.get(port, "/api/status").text();
        assertTrue(status.contains("\"database\":{\"connected\":false"), status);
    }

    @Test
    void addMethodsAssembleAnApplicationInCode() {
        Launcher l = Main.launcher;
        int t = freePort(), h = freePort(), w = freePort(), x = freePort();
        l.addTCPServer(t);
        l.addHTTPServer(h);
        l.addHTTPServer(tmp.toString(), x);
        l.addWebSocketServer(w);
        l.addServer(new TCPProxy(freePort()));
        l.addLoginHandler();
        l.addCareTaker(5000);
        l.addDatabaseManager();
        l.addDatabaseManager("db:1234", "n", "u", "p");
        l.addConsole();
        l.addConsole(); // only one console
        assertEquals(5, l.servers().size());
        assertNotNull(l.getLoginHandler());
        assertNotNull(l.console());
        assertEquals("db", l.databaseManager().getURL());
        assertEquals(1234, l.databaseManager().getPort());
        assertTrue(l.threadNames().containsAll(List.of("TCP:" + t, "HTTP:" + h, "HTTP:" + x, "WebSocket:" + w, "LoginHandler", "CareTaker", "Console")));
        assertEquals(1, l.threadNames().stream().filter(n -> n.equals("Console")).count());
    }

    @Test
    void cryptographyIsMadeOnce() {
        assertSame(Main.launcher.cryptography(), Main.launcher.cryptography());
    }

    @Test
    void versionsAndUptime() {
        assertEquals("2.0.0", Launcher.JBEND_VERSION);
        assertEquals(Launcher.JBEND_VERSION, Main.launcher.fetchVersion("anything"));
        assertEquals("1.0.0", Main.launcher.appVersion(), "read from config/version.conf");
        assertTrue(Main.launcher.uptimeMillis() >= 0);
        assertTrue(Main.launcher.uptimeString().matches("\\d+m \\d+s"), Main.launcher.uptimeString());
    }

    @Test
    void statusJsonWithEverything() {
        Main.launcher.setApplicationName("a\"b");
        LoginHandler lh = new LoginHandler();
        Main.launcher.loadThread(lh, "LoginHandler");
        DatabaseManager db = new DatabaseManager();
        Main.launcher.loadThread(db, "DatabaseManager");
        String j = Main.launcher.statusJSON();
        assertTrue(j.startsWith("{\"app\":\"a\\\"b\",\"appVersion\":\"1.0.0\",\"jbend\":\"2.0.0\",\"java\":\""), j);
        assertTrue(j.contains("\"servers\":[]"));
        assertTrue(j.contains("\"database\":{\"connected\":false,\"queries\":0,\"failed\":0}"));
        assertTrue(j.endsWith(",\"sessions\":0}"), j);
    }

    @Test
    void parseDuration() {
        assertEquals(90, Launcher.parseDuration("90"));
        assertEquals(45, Launcher.parseDuration("45s"));
        assertEquals(1800, Launcher.parseDuration("30m"));
        assertEquals(43200, Launcher.parseDuration("12h"));
        assertEquals(604800, Launcher.parseDuration("7d"));
        assertEquals(604800, Launcher.parseDuration(" 7D "));
        assertEquals(2, Launcher.parseDuration("2500ms"));
        assertEquals(1, Launcher.parseDuration("10ms"), "never rounds down to zero");
        assertThrows(NumberFormatException.class, () -> Launcher.parseDuration("soon"));
    }

    @Test
    void runIsStartThreads() {
        Plain.ran = false;
        Main.launcher.loadThread(new Plain(), "p");
        Main.launcher.run();
        await(() -> Plain.ran, 2000, "run() starts the threads");
    }

    // ---------------------------------------------- whole program, as main()

    private Process runMain(String... args) throws Exception {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String[] cmd = new String[args.length + 4];
        cmd[0] = java;
        cmd[1] = "-cp";
        // the console launcher loads the tests in a class loader of its own, so build the classpath from where JBend's classes are
        String out = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        cmd[2] = out + File.pathSeparator + "res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar";
        cmd[3] = "com.Main";
        System.arraycopy(args, 0, cmd, 4, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.redirectInput(ProcessBuilder.Redirect.from(new File(File.separatorChar == '/' ? "/dev/null" : "NUL")));
        return pb.start();
    }

    private static String finish(Process p) throws Exception {
        assertTrue(p.waitFor(20, TimeUnit.SECONDS), "the process should exit");
        return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void mainExitsWithHelpWhenTheConfigIsMissing() throws Exception {
        Process p = runMain(tmp.resolve("none.conf").toString());
        String out = finish(p);
        assertEquals(1, p.exitValue());
        assertTrue(out.contains("JBend 2.0.0"));
        assertTrue(out.contains("No config file at"));
        assertTrue(out.contains("./init.sh"));
    }

    @Test
    void mainRefusesToStartWithConfigErrors() throws Exception {
        Path conf = TestKit.write(tmp.resolve("bad.conf"), "app-id:bad\n\nwebserver:\nlisten 8080\nlisen 1\n\nnonsense:\n");
        Process p = runMain(conf.toString());
        String out = finish(p);
        assertEquals(1, p.exitValue(), out);
        assertTrue(out.contains("config error: line 5: 'lisen' means nothing in a webserver block"), out);
        assertTrue(out.contains("config error: line 7: unknown block 'nonsense'"), out);
        assertTrue(out.contains("has 2 errors. Fix them and start again."), out);
        assertFalse(out.contains("Listening on"), "nothing started");
    }

    @Test
    void mainStartsTheApplicationDescribedByTheConfig() throws Exception {
        int port = freePort();
        TestKit.write(tmp.resolve("site/index.html"), "<p>from a config file</p>");
        Path conf = TestKit.write(tmp.resolve("app.conf"), "app-id:demo\n\nwebserver:\nlisten " + port + "\nbind 127.0.0.1\nhome " + tmp.resolve("site") + "\n");
        Process p = runMain(conf.toString());
        try {
            await(() -> {
                try (java.net.Socket s = new java.net.Socket("127.0.0.1", port)) {
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }, 15000, "the configured server to open its port");
            assertEquals("<p>from a config file</p>", Http.get(port, "/").text());
            assertTrue(Http.get(port, "/api/status").text().startsWith("{\"app\":\"demo\""));
        } finally {
            p.destroy();
            p.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void mainInProcess() {
        int port = freePort();
        TestKit.write(tmp.resolve("site/index.html"), "in process");
        Path conf = TestKit.write(tmp.resolve("app.conf"), "app-id:inproc\n\nwebserver:\nlisten " + port + "\nhome " + tmp.resolve("site") + "\n\nconsole:\noff\n");
        Main.main(new String[]{conf.toString()});
        assertEquals("inproc", Main.launcher.getApplicationName());
        assertNull(Main.launcher.console(), "console: off");
        await(() -> Main.launcher.getServer(port) != null && Main.launcher.getServer(port).isRunning(), 5000, "the server");
        assertEquals("in process", Http.get(port, "/").text());
        assertTrue(JBendExtension.log().contains("Loaded " + conf + " for application 'inproc' 1.0.0"));
    }

    @Test
    void launcherConstructorsReadTheDefaultConfigLocation() {
        assertEquals("config/application.conf", Launcher.DEFAULT_CONFIG);
        assertEquals(15000, Launcher.STAGE_TIMEOUT_MS);
        assertFalse(new File(Launcher.DEFAULT_CONFIG).getPath().isEmpty());
    }
}
