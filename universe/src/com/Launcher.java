package com;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import com.console.Console;
import com.db.DatabaseLock;
import com.db.DatabaseManager;
import com.func.AppDef;
import com.func.ConfFunction;
import com.func.Def;
import com.func.Fed;
import com.func.Func;
import com.lang.conf.ConfInterpreter;
import com.server.Server;
import com.server.login.LoginHandler;
import com.server.protocol.HTTP;
import com.server.protocol.Protocol;
import com.server.protocol.TCP;
import com.server.protocol.TCPProxy;
import com.server.protocol.WebSocket;
import com.server.protocol.WebSocketBridge;
import com.server.web.Response;
import com.util.CareTaker;
import com.util.crypt.CryptoHandler;

/**
 * Builds an application out of {@code config/application.conf} and starts it.
 *
 * <p>Each block in the file becomes one thread: a database manager, a server,
 * the login handler, your own application class. The launcher starts them one
 * at a time, in the order they appear, and each thread calls
 * {@link #nextStage()} when it is ready, so a web server never accepts a
 * request before the database it depends on is connected.</p>
 *
 * <p>Applications reach the running pieces through the single instance at
 * {@code Main.launcher}: {@link #databaseManager()}, {@link #getLoginHandler()},
 * {@link #getServer(int)}, and settings from the config with
 * {@link #setting(String, String)}.</p>
 *
 * <p>The same pieces can be assembled in code instead of a file with the
 * {@code add...} methods; see the documentation's "Embedding" page.</p>
 */
public class Launcher implements Runnable {

    public static final String JBEND_VERSION = "2.0.0";
    public static final String DEFAULT_CONFIG = "config/application.conf";
    public static final String VERSION_FILE = "config/version.conf";
    /** How long the launcher waits for a thread to report ready before starting the next one anyway. */
    public static final int STAGE_TIMEOUT_MS = 15000;

    public static int stage;
    public static DatabaseLock databaseLock = new DatabaseLock();
    public static int DEBUG_SERVER_LEVEL = 0;

    private final List<Runnable> threads = new ArrayList<>();
    private final List<String> threadNames = new ArrayList<>();
    private final List<Server> servers = new ArrayList<>();
    private int startedCount;
    private boolean announced;
    private final long startedAt = System.currentTimeMillis();

    private DatabaseManager databaseManager;
    private Console console;
    private LoginHandler loginHandler;
    private CryptoHandler cryptoHandler;

    /** Settings from the config file ({@code set name value}), and anything an application stores. */
    public HashMap<String, String> lookup = new HashMap<>();
    private final Map<String, Callable<String>> statusEntries = new LinkedHashMap<>();
    public String app_id = "jbend-app";
    private String appVersion = "";
    private int configErrors;

    // block being read from the config
    private String block;
    private int blockLine;
    private final List<Func> blockFuncs = new ArrayList<>();
    private boolean consoleWanted = true;

    /** An empty launcher, for assembling an application in code with the {@code add...} methods. */
    public Launcher() {
        Main.launcher = this;
        appVersion = readVersion();
    }

    /** Read an application from a config file. Exits with a message if the file is missing or has errors. */
    public Launcher(String configPath) {
        this();
        banner();
        loadConfig(configPath);
        if (consoleWanted)
            addConsole();
    }

    /** Read the default config file and add {@code app} as the last thread. */
    public Launcher(NetApplication app) {
        this(DEFAULT_CONFIG);
        loadThread(app, app.getAppName());
    }

    private void banner() {
        System.out.println("JBend " + JBEND_VERSION);
    }

    private String readVersion() {
        File f = new File(VERSION_FILE);
        if (!f.isFile())
            return "";
        try {
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#"))
                    return line.startsWith("version:") ? line.substring(8).trim() : line;
            }
        } catch (Exception e) { /* no version, no problem */ }
        return "";
    }

    /** Kept for JBend 1.x code. */
    public String fetchVersion(String file) { return JBEND_VERSION; }
    public void run() { startThreads(); }

    // ------------------------------------------------------------- config

    /** Read and execute a config file. */
    public void loadConfig(String filename) {
        File f = new File(filename);
        if (!f.isFile()) {
            System.out.println("No config file at " + f.getAbsolutePath());
            System.out.println("A JBend application is described by config/application.conf.");
            System.out.println("Copy config/application.conf.example to config/application.conf, or run ./init.sh, then start again.");
            System.exit(1);
        }
        String text;
        try {
            text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.out.println("Could not read " + filename + ": " + e.getMessage());
            System.exit(1);
            return;
        }
        List<ConfFunction> program = ConfInterpreter.load(text);
        for (String p : ConfInterpreter.problems)
            configError(p);
        execute(program);
        if (configErrors > 0) {
            System.out.println(filename + " has " + configErrors + " error" + (configErrors == 1 ? "" : "s") + ". Fix them and start again.");
            System.exit(1);
        }
        Console.output("Launcher", "Loaded " + filename + " for application '" + app_id + "'" + (appVersion.isEmpty() ? "" : " " + appVersion));
    }

    private void configError(String message) {
        configErrors++;
        System.out.println("config error: " + message);
    }

    public void execute(List<ConfFunction> program) {
        for (ConfFunction f : program)
            execute(f);
    }

    public void execute(ConfFunction f) {
        if (f instanceof AppDef) {
            setApplicationName(f.args(0));
        } else if (f instanceof Def) {
            block = f.function_name();
            blockLine = f.line();
            blockFuncs.clear();
        } else if (f instanceof Fed) {
            closeDef();
        } else if (f instanceof Func) {
            if (block != null)
                blockFuncs.add((Func) f);
            else
                topLevel((Func) f);
        }
    }

    private void topLevel(Func f) {
        switch (f.function_name()) {
            case "set":
                if (f.args().length >= 2)
                    store(f.args(0), joinFrom(f, 1));
                else
                    configError("line " + f.line() + ": set needs a name and a value");
                break;
            case "debug":
                Server.DEBUG_LEVEL = DEBUG_SERVER_LEVEL = parseInt(f, 0, 0);
                break;
            default:
                configError("line " + f.line() + ": '" + f.function_name() + "' is outside any block. Blocks start with a name and a colon, like 'webserver:'");
        }
    }

    private static String joinFrom(Func f, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < f.args().length; i++)
            b.append(i > from ? " " : "").append(f.args(i));
        return b.toString();
    }

    private int parseInt(Func f, int arg, int fallback) {
        try {
            return Integer.parseInt(f.args(arg));
        } catch (NumberFormatException e) {
            configError("line " + f.line() + ": " + f.function_name() + " needs a number, got '" + f.args(arg) + "'");
            return fallback;
        }
    }

    /** Turn {@code 90}, {@code 45s}, {@code 30m}, {@code 12h} or {@code 7d} into seconds. */
    public static long parseDuration(String s) {
        s = s.trim().toLowerCase();
        long mult = 1;
        if (s.endsWith("ms")) return Math.max(1, Long.parseLong(s.substring(0, s.length() - 2)) / 1000);
        if (s.endsWith("s")) { s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("m")) { mult = 60; s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("h")) { mult = 3600; s = s.substring(0, s.length() - 1); }
        else if (s.endsWith("d")) { mult = 86400; s = s.substring(0, s.length() - 1); }
        return Long.parseLong(s) * mult;
    }

    /** A block has ended: build what it describes. */
    public void closeDef() {
        if (block == null)
            return;
        String name = block;
        block = null;
        try {
            switch (name) {
                case "dataserver": buildDataserver(); break;
                case "login":      buildLogin(); break;
                case "webserver":  buildServer("webserver"); break;
                case "websocket":  buildServer("websocket"); break;
                case "tcp":        buildServer("tcp"); break;
                case "bridge":     buildServer("bridge"); break;
                case "proxy":      buildServer("proxy"); break;
                case "caretaker":  buildCareTaker(); break;
                case "app":        buildApp(); break;
                case "console":
                    for (Func f : blockFuncs)
                        if (f.function_name().equals("off"))
                            consoleWanted = false;
                    break;
                default:
                    configError("line " + blockLine + ": unknown block '" + name + "'. Blocks are: dataserver, login, webserver, websocket, tcp, bridge, proxy, caretaker, app, console");
            }
        } catch (Exception e) {
            configError("block '" + name + "' at line " + blockLine + ": " + e);
        }
        blockFuncs.clear();
    }

    private void unknown(String blockName, Func f) {
        configError("line " + f.line() + ": '" + f.function_name() + "' means nothing in a " + blockName + " block");
    }

    private void buildDataserver() {
        DatabaseManager m = new DatabaseManager();
        for (Func f : blockFuncs) {
            switch (f.function_name()) {
                case "source":
                    if (f.args().length == 1) {
                        if (!m.setDSN(f.args(0)))
                            configError("line " + f.line() + ": could not read the database address. Use user:password@tcp(host:3306)/database, mysql://user:password@host:3306/database, or 'source host database'");
                    } else if (f.args().length == 2) {
                        m.setDatabaseURL(f.args(0), -1);
                        m.setDB_name(f.args(1));
                    } else {
                        configError("line " + f.line() + ": source takes a connection string, or a host and a database name");
                    }
                    break;
                case "credentials":
                    if (f.args().length < 1)
                        configError("line " + f.line() + ": credentials takes a user and a password");
                    else
                        m.setLoginCredentials(f.args(0), f.args(1));
                    break;
                case "prefix":
                    m.setTablePrefix(f.args(0));
                    break;
                default:
                    unknown("dataserver", f);
            }
        }
        loadThread(m, "DatabaseManager");
    }

    private void buildLogin() {
        LoginHandler lh = new LoginHandler();
        for (Func f : blockFuncs) {
            switch (f.function_name()) {
                case "sessions":
                    lh.setSessionSeconds((int) parseDuration(f.args(0)));
                    break;
                case "registration":
                    lh.setRegistrationOpen(!f.args(0).equalsIgnoreCase("closed") && !f.args(0).equalsIgnoreCase("off"));
                    break;
                default:
                    unknown("login", f);
            }
        }
        loadThread(lh, "LoginHandler");
    }

    private void buildCareTaker() {
        long seconds = 300;
        for (Func f : blockFuncs) {
            if (f.function_name().equals("interval"))
                seconds = parseDuration(f.args(0));
            else
                unknown("caretaker", f);
        }
        addCareTaker(seconds * 1000);
    }

    private void buildApp() throws Exception {
        String cls = null, name = null;
        for (Func f : blockFuncs) {
            switch (f.function_name()) {
                case "class": cls = f.args(0); break;
                case "name": name = joinFrom(f, 0); break;
                case "set":
                    if (f.args().length >= 2)
                        store(f.args(0), joinFrom(f, 1));
                    break;
                default: unknown("app", f);
            }
        }
        if (cls == null) {
            configError("line " + blockLine + ": an app block needs a 'class' line naming a Runnable");
            return;
        }
        Object o = Class.forName(cls).getDeclaredConstructor().newInstance();
        if (!(o instanceof Runnable)) {
            configError("line " + blockLine + ": " + cls + " must implement Runnable (or extend NetApplication)");
            return;
        }
        if (name == null)
            name = o instanceof NetApplication ? ((NetApplication) o).getAppName() : cls.substring(cls.lastIndexOf('.') + 1);
        loadThread((Runnable) o, name);
    }

    private void buildServer(String kind) throws Exception {
        int port = -1, max = -1;
        String bind = null, handler = null, home = HTTP.DEFAULT_HOME_DIRECTORY, targetHost = null;
        int targetPort = -1;
        for (Func f : blockFuncs) {
            switch (f.function_name()) {
                case "listen": port = parseInt(f, 0, -1); break;
                case "bind": bind = f.args(0); break;
                case "handler": handler = f.args(0); break;
                case "home": home = f.args(0); break;
                case "max-connections": max = parseInt(f, 0, -1); break;
                case "target":
                    targetHost = f.args().length > 1 ? f.args(0) : "127.0.0.1";
                    targetPort = parseInt(f, f.args().length > 1 ? 1 : 0, -1);
                    break;
                default: break; // protocol-specific lines are applied below
            }
        }
        if (port < 1 || port > 65535) {
            configError("line " + blockLine + ": the " + kind + " block needs 'listen <port>'");
            return;
        }
        Protocol p;
        switch (kind) {
            case "webserver":
                p = handler == null ? new HTTP(home, port) : (Protocol) construct(handler, HTTP.class, home, port);
                break;
            case "websocket":
                p = handler == null ? new WebSocket(port) : (Protocol) construct(handler, WebSocket.class, null, port);
                break;
            case "tcp":
                p = handler == null ? new TCP(port) : (Protocol) construct(handler, Protocol.class, null, port);
                break;
            case "bridge":
                if (targetPort < 1) {
                    configError("line " + blockLine + ": a bridge block needs 'target <host> <port>'");
                    return;
                }
                p = new WebSocketBridge(port, targetHost, targetPort);
                break;
            default:
                p = new TCPProxy(port);
        }
        for (Func f : blockFuncs)
            applyProtocolLine(kind, p, f);
        Server s = new Server(p, Server.MESSAGE_BUFFER_SIZE);
        if (bind != null)
            s.setBindAddress(bind);
        if (max > 0)
            s.setMaxConnections(max);
        loadThread(s, p.getName() + ":" + port);
    }

    private void applyProtocolLine(String kind, Protocol p, Func f) {
        String fn = f.function_name();
        switch (fn) {
            case "listen": case "bind": case "handler": case "home": case "max-connections": case "target":
                return;
            default:
        }
        if (p instanceof HTTP) {
            HTTP h = (HTTP) p;
            switch (fn) {
                case "routes": h.setRoutesFile(f.args(0)); return;
                case "route":
                    if (f.args().length == 2) h.addRoute(f.args(0), f.args(1));
                    else configError("line " + f.line() + ": route takes a URL and a file, like 'route /play /game/play.html'");
                    return;
                case "mount":
                    if (f.args().length == 2) h.mount(f.args(0), f.args(1));
                    else configError("line " + f.line() + ": mount takes a URL prefix and a directory");
                    return;
                case "set":
                    if (f.args().length >= 2) h.setVar(f.args(0), joinFrom(f, 1));
                    else configError("line " + f.line() + ": set takes a name and a value");
                    return;
                case "upgrade":
                    if (f.args().length == 2) h.addUpgrade(f.args(0), parseInt(f, 1, -1));
                    else configError("line " + f.line() + ": upgrade takes a path and the port of a WebSocket server, like 'upgrade /ws 8091'");
                    return;
                case "max-body": h.setMaxBody(parseInt(f, 0, 1024 * 1024)); return;
                case "status": h.setStatusEndpoint(!f.args(0).equalsIgnoreCase("off")); return;
                default:
            }
        }
        if (p instanceof WebSocket) {
            WebSocket w = (WebSocket) p;
            switch (fn) {
                case "origin":
                    for (String o : f.args()) w.allowOrigin(o);
                    return;
                case "ping": w.setPingInterval((int) parseDuration(f.args(0)) * 1000); return;
                case "idle": w.setIdleTimeout((int) parseDuration(f.args(0)) * 1000); return;
                case "mode":
                    if (p instanceof WebSocketBridge) {
                        ((WebSocketBridge) p).setTextMode(f.args(0).equalsIgnoreCase("text"));
                        return;
                    }
                    break;
                default:
            }
        }
        if (p instanceof TCP && fn.equals("greeting")) {
            ((TCP) p).setGreeting(joinFrom(f, 0));
            return;
        }
        if (p instanceof TCPProxy) {
            TCPProxy x = (TCPProxy) p;
            switch (fn) {
                case "map":
                    if (f.args().length == 2) x.mapPort(f.args(0), parseInt(f, 1, -1));
                    else configError("line " + f.line() + ": map takes a host name and a port");
                    return;
                case "default": x.setDefaultPort(parseInt(f, 0, -1)); return;
                case "backend": x.setBackendHost(f.args(0)); return;
                default:
            }
        }
        unknown(kind, f);
    }

    /** Build a handler class named in the config. It may take (String home, int port), (int port), or nothing. */
    private Object construct(String className, Class<?> mustBe, String home, int port) throws Exception {
        Class<?> c = Class.forName(className);
        if (!mustBe.isAssignableFrom(c))
            throw new IllegalArgumentException(className + " must extend " + mustBe.getName());
        Object o;
        try {
            Constructor<?> k = c.getConstructor(String.class, int.class);
            o = k.newInstance(home, port);
        } catch (NoSuchMethodException e) {
            try {
                o = c.getConstructor(int.class).newInstance(port);
            } catch (NoSuchMethodException e2) {
                o = c.getDeclaredConstructor().newInstance();
                ((Protocol) o).setPort(port);
            }
        }
        return o;
    }

    // ------------------------------------------------------------ threads

    /** Add a thread to the start sequence. */
    public void loadThread(Runnable r, String name) {
        if (r == null)
            return;
        if (threadNames.contains(name))
            name = name + "#" + threads.size();
        threads.add(r);
        threadNames.add(name);
        if (r instanceof Console) console = (Console) r;
        if (r instanceof DatabaseManager) databaseManager = (DatabaseManager) r;
        if (r instanceof LoginHandler) loginHandler = (LoginHandler) r;
        if (r instanceof Server) servers.add((Server) r);
    }

    public void loadThread(Runnable r) {
        loadThread(r, r.getClass().getSimpleName());
    }

    /** Begin starting the loaded threads, in order. */
    public synchronized void startThreads() {
        if (startedCount == 0)
            startNext();
    }

    /**
     * Called by each thread once it is ready (port open, database connected),
     * so the launcher can start the next one.
     */
    public synchronized void nextStage() {
        stage++;
        startNext();
    }

    private void startNext() {
        if (startedCount >= threads.size()) {
            if (!announced) {
                announced = true;
                Console.output("Launcher", "Started " + threads.size() + " threads: " + String.join(", ", threadNames));
                if (console != null)
                    Console.output("Launcher", "Type 'help' for console commands.");
            }
            return;
        }
        final int index = startedCount++;
        final Runnable r = threads.get(index);
        final String name = threadNames.get(index);
        // Servers, the database manager, the login handler, the caretaker, the console and
        // NetApplications report in by themselves. A plain Runnable can't, so we do it for it.
        final boolean reports = r instanceof Server || r instanceof DatabaseManager || r instanceof LoginHandler
                || r instanceof CareTaker || r instanceof Console || r instanceof NetApplication
                || r instanceof com.db.crud.CRUDHandler;
        Thread t = new Thread(r, name);
        t.start();
        if (!reports) {
            stage++;
            startNext();
            return;
        }
        Thread watchdog = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(STAGE_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (Launcher.this) {
                    if (startedCount == index + 1 && !announced) {
                        Console.output("Launcher", name + " has not reported ready after " + (STAGE_TIMEOUT_MS / 1000) + "s; carrying on.");
                        startNext();
                    }
                }
            }
        }, "launcher-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public List<String> threadNames() { return new ArrayList<>(threadNames); }

    public Runnable getThread(String name) {
        int i = threadNames.indexOf(name);
        return i < 0 ? null : threads.get(i);
    }

    // -------------------------------------------- assembling in code

    public void addConsole() {
        if (console == null)
            loadThread(new Console(new BufferedReader(new InputStreamReader(System.in))), "Console");
    }

    public void addDatabaseManager() {
        addDatabaseManager("localhost", "jbend", "root", "");
    }

    public void addDatabaseManager(String addr, String name, String user, String pass) {
        DatabaseManager m = new DatabaseManager();
        m.setDB_url(addr);
        m.setDB_name(name);
        m.setDB_user(user);
        m.setDB_pass(pass);
        loadThread(m, "DatabaseManager");
    }

    public void addLoginHandler() { loadThread(new LoginHandler(), "LoginHandler"); }
    public void addCareTaker(long intervalMs) { loadThread(new CareTaker(intervalMs), "CareTaker"); }
    public void addTCPServer(int port) { loadThread(new Server(new TCP(port)), "TCP:" + port); }
    public void addHTTPServer(int port) { addHTTPServer(HTTP.DEFAULT_HOME_DIRECTORY, port); }
    public void addHTTPServer(String home, int port) { loadThread(new Server(new HTTP(home, port)), "HTTP:" + port); }
    public void addWebSocketServer(int port) { loadThread(new Server(new WebSocket(port)), "WebSocket:" + port); }
    /** Add a server speaking any protocol, including a subclass of your own. */
    public void addServer(Protocol p) { loadThread(new Server(p), p.getName() + ":" + p.getPort()); }

    // ------------------------------------------------------------ lookups

    /** Every server, in start order. */
    public List<Server> servers() { return new ArrayList<>(servers); }

    /** The server listening on {@code port}, or null. */
    public Server getServer(int port) {
        for (Server s : servers)
            if (s.getPort() == port)
                return s;
        return null;
    }

    private Server firstOf(int protocolIndex) {
        for (Server s : servers)
            if (s.getAPI().getIndex() == protocolIndex)
                return s;
        return null;
    }

    /** The first TCP server, or null. */
    public Server getServer() { return firstOf(Protocol.TCP); }
    /** The first HTTP server, or null. */
    public Server getWebServer() { return firstOf(Protocol.HTTP); }
    /** The first WebSocket server, or null. */
    public Server getWebsocketServer() { return firstOf(Protocol.WEBSOCKET); }
    /** The database manager, or null if there is no dataserver block. */
    public DatabaseManager databaseManager() { return databaseManager; }
    public Console console() { return console; }
    /** The login handler, or null if there is no login block. */
    public LoginHandler getLoginHandler() { return loginHandler; }

    public CryptoHandler cryptography() {
        if (cryptoHandler == null)
            cryptoHandler = new CryptoHandler();
        return cryptoHandler;
    }

    public void setApplicationName(String n) { app_id = n; }
    public String getApplicationName() { return app_id; }
    /** The application's own version, from {@code config/version.conf}. */
    public String appVersion() { return appVersion; }

    // ----------------------------------------------------------- settings

    /** A setting from the config ({@code set name value}), or the string {@code "DNE"} if it isn't there. */
    public String get(String key) {
        String v = lookup.get(key);
        return v == null ? "DNE" : v;
    }

    /** A setting from the config, or {@code fallback} if it isn't there. */
    public String setting(String key, String fallback) {
        String v = lookup.get(key);
        return v == null ? fallback : v;
    }

    public int setting(String key, int fallback) {
        try {
            return Integer.parseInt(lookup.get(key));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public void store(String key, String value) { lookup.put(key, value); }
    public boolean is(String key, String value) { return get(key).equals(value); }

    public String[] getKeys_byPrefix(String prefix) {
        List<String> out = new ArrayList<>();
        for (String k : lookup.keySet())
            if (k.startsWith(prefix))
                out.add(k);
        return out.toArray(new String[0]);
    }

    // ------------------------------------------------------------- status

    public long uptimeMillis() { return System.currentTimeMillis() - startedAt; }

    public String uptimeString() {
        long s = uptimeMillis() / 1000;
        long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
        return (d > 0 ? d + "d " : "") + (d > 0 || h > 0 ? h + "h " : "") + m + "m " + (s % 60) + "s";
    }

    public int totalConnections() {
        int n = 0;
        for (Server s : servers)
            n += s.numConnections();
        return n;
    }

    /**
     * Add a value of your own to {@code /api/status}, computed each time it is
     * asked for. The value is written as a JSON string.
     */
    public void putStatus(String key, Callable<String> value) {
        synchronized (statusEntries) {
            statusEntries.put(key, value);
        }
    }

    /** What {@code /api/status} returns. */
    public String statusJSON() {
        StringBuilder b = new StringBuilder("{");
        b.append("\"app\":\"").append(Response.jsonEscape(app_id)).append("\",");
        b.append("\"appVersion\":\"").append(Response.jsonEscape(appVersion)).append("\",");
        b.append("\"jbend\":\"").append(JBEND_VERSION).append("\",");
        b.append("\"java\":\"").append(Response.jsonEscape(System.getProperty("java.version"))).append("\",");
        b.append("\"uptimeSeconds\":").append(uptimeMillis() / 1000).append(",");
        b.append("\"servers\":[");
        for (int i = 0; i < servers.size(); i++) {
            Server s = servers.get(i);
            b.append(i > 0 ? "," : "").append("{\"protocol\":\"").append(s.getAPI().getName()).append("\",\"port\":").append(s.getPort())
                    .append(",\"running\":").append(s.isRunning()).append(",\"connections\":").append(s.numConnections())
                    .append(",\"accepted\":").append(s.totalAccepted()).append("}");
        }
        b.append("]");
        if (databaseManager != null)
            b.append(",\"database\":{\"connected\":").append(databaseManager.isConnected()).append(",\"queries\":").append(databaseManager.queriesRun())
                    .append(",\"failed\":").append(databaseManager.queryErrors()).append("}");
        if (loginHandler != null)
            b.append(",\"sessions\":").append(loginHandler.sessionCount());
        synchronized (statusEntries) {
            for (Map.Entry<String, Callable<String>> e : statusEntries.entrySet()) {
                String v;
                try {
                    v = e.getValue().call();
                } catch (Exception ex) {
                    v = "";
                }
                b.append(",\"").append(Response.jsonEscape(e.getKey())).append("\":\"").append(Response.jsonEscape(v)).append("\"");
            }
        }
        return b.append("}").toString();
    }
}
