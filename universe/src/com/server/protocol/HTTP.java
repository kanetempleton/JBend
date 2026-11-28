package com.server.protocol;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.Main;
import com.console.Console;
import com.server.entity.ServerConnection;
import com.server.login.LoginHandler;
import com.server.web.Cookie;
import com.server.web.Request;
import com.server.web.Response;

/**
 * An HTTP/1.1 server written from the socket up: request parsing, keep-alive,
 * static files, routes, cookies and sessions, and a small JSON API for
 * accounts.
 *
 * <p>What it does with a request, in order:</p>
 * <ol>
 * <li>{@link #handle} is asked first. Override it to add pages and endpoints of
 *     your own; return null for anything you don't handle.</li>
 * <li>Requests under {@code /api/} go to the built-in endpoints
 *     ({@code /api/status}, and {@code /api/login}, {@code /api/register},
 *     {@code /api/logout}, {@code /api/me} when a login block is configured).</li>
 * <li>Routes ({@code routes.cfg} or {@code route} lines in the config) map a
 *     URL to a file.</li>
 * <li>Everything else is served as a static file from the home directory or a
 *     mounted directory. A path can never escape those directories.</li>
 * </ol>
 */
public class HTTP extends Protocol {

    public static final String DEFAULT_HOME_DIRECTORY = "res/front/";
    public static final int MAX_HEADER = 16 * 1024;
    public static final int MAX_FILE = 64 * 1024 * 1024;
    private static final byte[] CRLFCRLF = {'\r', '\n', '\r', '\n'};

    /** Status line and content type for JBend 1.x code that builds responses by hand. */
    public static final String HTTP_OK = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n";
    public static final String HTTP_OK_JS = "HTTP/1.1 200 OK\r\nContent-Type: text/javascript; charset=utf-8\r\nConnection: close\r\n";
    public static final String HTTP_OK_CSS = "HTTP/1.1 200 OK\r\nContent-Type: text/css; charset=utf-8\r\nConnection: close\r\n";
    public static final String HTTP_BAD_REQUEST = "HTTP/1.1 400 Bad Request\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n";
    public static final String HTTP_NOT_FOUND = "HTTP/1.1 404 Not Found\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n";

    protected String indexDirectory;
    private final Map<String, String> routes = new LinkedHashMap<>();
    private final Map<String, String> mounts = new LinkedHashMap<>();
    private final Map<String, String> vars = new HashMap<>();
    private final Map<String, Integer> upgrades = new LinkedHashMap<>();
    private int maxBody = 1024 * 1024;
    private int idleTimeoutMs = 30000;
    private boolean statusEndpoint = true;
    private String routesFile = "routes.cfg";

    private static final Map<String, String> MIME = new HashMap<>();
    static {
        String[][] m = {
            {"html", "text/html; charset=utf-8"}, {"htm", "text/html; charset=utf-8"}, {"css", "text/css; charset=utf-8"},
            {"js", "text/javascript; charset=utf-8"}, {"mjs", "text/javascript; charset=utf-8"}, {"json", "application/json; charset=utf-8"},
            {"txt", "text/plain; charset=utf-8"}, {"md", "text/plain; charset=utf-8"}, {"xml", "application/xml"}, {"svg", "image/svg+xml"},
            {"png", "image/png"}, {"jpg", "image/jpeg"}, {"jpeg", "image/jpeg"}, {"gif", "image/gif"}, {"webp", "image/webp"},
            {"ico", "image/x-icon"}, {"bmp", "image/bmp"}, {"pdf", "application/pdf"}, {"wasm", "application/wasm"},
            {"woff", "font/woff"}, {"woff2", "font/woff2"}, {"ttf", "font/ttf"}, {"mp3", "audio/mpeg"}, {"ogg", "audio/ogg"},
            {"wav", "audio/wav"}, {"mp4", "video/mp4"}, {"zip", "application/zip"}, {"jar", "application/java-archive"},
        };
        for (String[] e : m)
            MIME.put(e[0], e[1]);
    }

    public HTTP(String indDir, int prt) {
        super("HTTP", Protocol.HTTP, prt);
        indexDirectory = (indDir == null || indDir.isEmpty()) ? DEFAULT_HOME_DIRECTORY : indDir;
    }

    public HTTP(int port) {
        this(DEFAULT_HOME_DIRECTORY, port);
    }

    // ------------------------------------------------------- configuration

    /** Serve {@code resource} (a path inside the home directory) when {@code uri} is requested. */
    public void addRoute(String uri, String resource) {
        routes.put(uri, resource);
    }

    /** Serve the files in {@code directory} under the URL prefix {@code prefix}, for example {@code mount("/docs", "../docs")}. */
    public void mount(String prefix, String directory) {
        String p = prefix.startsWith("/") ? prefix : "/" + prefix;
        if (p.length() > 1 && p.endsWith("/"))
            p = p.substring(0, p.length() - 1);
        mounts.put(p, directory);
    }

    /**
     * Hand WebSocket handshakes for {@code path} to the WebSocket server (or
     * bridge) listening on {@code port} on this machine. Pages can then open
     * their socket on the same host and port they were loaded from, which is
     * what you want behind a reverse proxy or a single open port.
     */
    public void addUpgrade(String path, int port) {
        upgrades.put(path, port);
    }

    /**
     * Define a page variable. Wherever a served HTML, JS or CSS file contains
     * <code>{{jbend:name}}</code> it is replaced by the value. Useful for things
     * the page can't know, like a WebSocket address.
     */
    public void setVar(String name, String value) { vars.put(name, value); }
    public String getVar(String name) { return vars.get(name); }

    /** Largest request body accepted, in bytes. Default 1 MB. */
    public void setMaxBody(int bytes) { maxBody = bytes; }
    public void setIdleTimeout(int ms) { idleTimeoutMs = ms; }
    /** Turn the {@code /api/status} endpoint on or off. */
    public void setStatusEndpoint(boolean on) { statusEndpoint = on; }
    /** The routes file to load at startup. Default {@code routes.cfg}; a missing file is fine. */
    public void setRoutesFile(String f) { routesFile = f; }
    public String getHome() { return indexDirectory; }

    @Override
    public void onServerStart() {
        loadRoutes();
    }

    /** Read the routes file: one {@code /uri -> /resource} per line, {@code #} for comments. */
    public void loadRoutes() {
        File f = new File(routesFile);
        if (!f.isFile())
            return;
        try {
            int n = 0;
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || !line.contains("->"))
                    continue;
                String[] parts = line.split("->", 2);
                addRoute(parts[0].trim(), parts[1].trim());
                n++;
            }
            Console.output(getName(), "Loaded " + n + " routes from " + routesFile);
        } catch (IOException e) {
            Console.output(getName(), "Could not read " + routesFile + ": " + e.getMessage());
        }
    }

    // --------------------------------------------------------------- hooks

    /**
     * Your application's requests. Return a {@link Response}, or null to let
     * JBend carry on with its API, routes and static files. To answer later
     * (after a database query, say) return {@link Response#DEFERRED} and call
     * {@link #respond} when the answer is ready.
     */
    public Response handle(ServerConnection c, Request req) {
        return null;
    }

    /**
     * JBend 1.x hook, still honoured: return the bytes of a complete HTTP
     * response (status line, headers, body) to answer a GET yourself, or null.
     */
    public byte[] processGET(ServerConnection c, String uri, String resource, String[] paramFields, String[] paramValues) {
        return null;
    }

    /**
     * JBend 1.x hook, still honoured: called for a form POST that carries a
     * numeric {@code packet} field. Answer with {@code c.sendMessage(...)} and
     * {@code c.disconnect()}, as 1.x code does.
     */
    public void processPOST(ServerConnection c, String uri, int packetID, String[] fields, String[] values) { }

    // ------------------------------------------------------------- receive

    @Override
    public void receive(ServerConnection c, byte[] data) {
        c.countIn(data.length);
        if (c.has("upgraded")) { // this connection was handed to a WebSocket server; just relay
            if (!Upstream.write(c, data))
                c.kill();
            return;
        }
        if (c.has("http-pending")) // an answer is on its way; nothing more is read on this connection
            return;
        c.inbound().write(data, 0, data.length);
        while (!c.isClosed() && !c.isClosing() && !c.has("http-pending")) {
            byte[] all = c.inbound().toByteArray();
            if (all.length == 0)
                return;
            int headEnd = indexOf(all, CRLFCRLF, 0);
            if (headEnd < 0) {
                if (all.length > MAX_HEADER)
                    finish(c, null, Response.status(431, "Request headers too large."), false);
                return;
            }
            String head = new String(all, 0, headEnd, StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\r\n");
            String[] start = lines[0].split(" ");
            if (start.length != 3 || !start[2].startsWith("HTTP/")) {
                finish(c, null, Response.status(400, "Bad request."), false);
                return;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0)
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
            }
            int length = 0;
            if (headers.containsKey("content-length")) {
                try {
                    length = Integer.parseInt(headers.get("content-length"));
                } catch (NumberFormatException e) {
                    length = -1;
                }
            }
            if (length < 0 || headers.containsKey("transfer-encoding")) {
                finish(c, null, Response.status(400, "Bad request."), false);
                return;
            }
            if (length > maxBody) {
                finish(c, null, Response.status(413, "Request body too large."), false);
                return;
            }
            int total = headEnd + 4 + length;
            if (all.length < total)
                return; // body still arriving
            byte[] body = new byte[length];
            System.arraycopy(all, headEnd + 4, body, 0, length);
            consume(c, all, total);

            Request req = new Request(start[0], start[1], start[2], headers, body);
            if ("websocket".equalsIgnoreCase(headers.get("upgrade"))) {
                Integer wsPort = upgrades.get(req.path);
                if (wsPort == null) {
                    finish(c, req, Response.status(404, "No WebSocket at " + req.path), false);
                    return;
                }
                // Replay the handshake to the WebSocket server, adding the visitor's address, then relay both ways.
                String fwd = headers.containsKey("x-forwarded-for") ? "" : "X-Forwarded-For: " + c.getIP() + "\r\n";
                byte[] replay = (head + "\r\n" + fwd + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
                c.set("upgraded", Boolean.TRUE);
                Upstream.open(c, "127.0.0.1", wsPort, new Upstream.Sink() {
                    public void data(ServerConnection cc, byte[] bytes) { getServer().send(cc, bytes); }
                    public void closed(ServerConnection cc, String reason) { cc.disconnect(); }
                });
                Upstream.write(c, replay);
                byte[] rest = c.inbound().toByteArray();
                c.inbound().reset();
                if (rest.length > 0)
                    Upstream.write(c, rest);
                return;
            }
            String conn = headers.get("connection");
            boolean keepAlive = start[2].equals("HTTP/1.1") ? !"close".equalsIgnoreCase(conn) : "keep-alive".equalsIgnoreCase(conn);
            if (c.getSocket().getInetAddress().isLoopbackAddress() && headers.get("x-forwarded-for") != null)
                c.set("forwarded-for", headers.get("x-forwarded-for").split(",")[0].trim());
            c.setCookies(req.cookies());
            LoginHandler login = Main.launcher.getLoginHandler();
            if (login != null && login.ipBanned(c.getClientIP())) { // a banned visitor arriving through the proxy
                c.kill();
                return;
            }
            if (login != null) {
                req.setUser(login.sessionUser(req.cookie(LoginHandler.SESSION_COOKIE)));
                c.setUser(req.user());
            }
            getServer().debug(2, c.toShortString() + " " + req);
            dispatch(c, req, keepAlive);
        }
    }

    @Override
    public void processMessage(ServerConnection c, String data) { }

    @Override
    public void onDisconnect(ServerConnection c) {
        Upstream.close(c);
    }

    private void dispatch(ServerConnection c, Request req, boolean keepAlive) {
        c.set("http-request", req);
        Response r;
        try {
            r = route(c, req);
        } catch (Exception e) {
            Console.output(getName(), "Error handling " + req + ": " + e);
            e.printStackTrace();
            r = errorPage(500, "Something went wrong on the server.");
        }
        if (r == null) // a 1.x hook wrote the response itself
            return;
        if (r == Response.DEFERRED) {
            c.set("http-pending", Boolean.TRUE);
            return;
        }
        finish(c, req, r, keepAlive);
    }

    private Response route(ServerConnection c, Request req) {
        Response r = handle(c, req);
        if (r != null)
            return r;

        boolean get = req.is("GET") || req.is("HEAD");
        if (!get && !req.is("POST"))
            return Response.status(405, "Method not allowed.").header("Allow", "GET, HEAD, POST");

        if (req.path.startsWith("/api/")) {
            r = api(c, req);
            if (r != null)
                return r;
        }

        String[] f = req.params().keySet().toArray(new String[0]);
        String[] v = req.params().values().toArray(new String[0]);
        String resource = routes.containsKey(req.path) ? routes.get(req.path) : req.path;

        if (req.is("POST")) {
            String packet = req.param("packet");
            if (packet != null && packet.matches("\\d{1,9}")) {
                processPOST(c, req.path, Integer.parseInt(packet), f, v);
                c.set("http-pending", Boolean.TRUE);
                return null;
            }
            return Response.status(404, "Nothing accepts POST at " + req.path);
        }

        byte[] raw = processGET(c, req.path, resource, f, v);
        if (raw != null) {
            getServer().send(c, raw);
            c.disconnect();
            return null;
        }
        return serveFile(req, resource);
    }

    // -------------------------------------------------------- static files

    /** The file or directory a URL path names inside the home directory or a mount, or null if it would escape or doesn't exist. */
    protected File locate(String urlPath) {
        if (urlPath.indexOf('\0') >= 0)
            return null;
        String root = indexDirectory;
        String rel = urlPath;
        String best = "";
        for (Map.Entry<String, String> m : mounts.entrySet()) {
            String p = m.getKey();
            if ((urlPath.equals(p) || urlPath.startsWith(p + "/") || p.equals("/")) && p.length() > best.length()) {
                best = p;
                root = m.getValue();
                rel = p.equals("/") ? urlPath : urlPath.substring(p.length());
            }
        }
        try {
            File base = new File(root).getCanonicalFile();
            File target = new File(base, rel).getCanonicalFile();
            if (!target.getPath().equals(base.getPath()) && !target.getPath().startsWith(base.getPath() + File.separator))
                return null; // tried to climb out with ../
            for (File p = target; p != null && !p.equals(base); p = p.getParentFile())
                if (p.getName().startsWith(".")) // .git, .env and friends are never served
                    return null;
            return target.exists() ? target : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Resolve a URL path to a file to serve (a directory gives its index.html), or null. */
    protected File resolve(String urlPath) {
        File target = locate(urlPath);
        if (target != null && target.isDirectory())
            target = new File(target, "index.html");
        return target != null && target.isFile() ? target : null;
    }

    private Response serveFile(Request req, String resource) {
        File at = locate(resource);
        // a directory asked for without its trailing slash: redirect, so relative links on the page work
        if (at != null && at.isDirectory() && !req.path.endsWith("/"))
            return Response.redirect(lastSegment(req.path) + "/" + (req.query.isEmpty() ? "" : "?" + req.query));
        File file = resolve(resource);
        if (file == null)
            return errorPage(404, "There is nothing at " + Response.htmlEscape(req.path) + ".");
        if (file.length() > MAX_FILE)
            return errorPage(500, "That file is too large to serve.");
        String name = file.getName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String type = MIME.get(dot >= 0 ? name.substring(dot + 1) : "");
        if (type == null)
            type = "application/octet-stream";
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (!vars.isEmpty() && type.startsWith("text/") && bytes.length < 2 * 1024 * 1024) {
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.contains("{{jbend:")) {
                    for (Map.Entry<String, String> e : vars.entrySet())
                        text = text.replace("{{jbend:" + e.getKey() + "}}", e.getValue());
                    bytes = text.getBytes(StandardCharsets.UTF_8);
                }
            }
            return Response.bytes(type, bytes).header("Cache-Control", type.startsWith("image/") || type.startsWith("font/") ? "max-age=3600" : "no-cache");
        } catch (IOException e) {
            return errorPage(500, "Could not read that file.");
        }
    }

    private static String lastSegment(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    /** An error page. Uses {@code pages/status/<code>.html} from the home directory if it exists. */
    protected Response errorPage(int code, String message) {
        File custom = resolve("/pages/status/" + code + ".html");
        if (custom != null) {
            try {
                return Response.error(code, new String(Files.readAllBytes(custom.toPath()), StandardCharsets.UTF_8));
            } catch (IOException e) { /* fall through to the built-in page */ }
        }
        return Response.error(code, "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>" + code + " " + Response.reason(code)
                + "</title></head><body style=\"font-family:monospace;padding:2em\"><h1>" + code + " " + Response.reason(code) + "</h1><p>" + message
                + "</p><hr><p>JBend " + com.Launcher.JBEND_VERSION + "</p></body></html>");
    }

    // ------------------------------------------------------- built-in API

    private Response api(final ServerConnection c, final Request req) {
        final LoginHandler login = Main.launcher.getLoginHandler();
        switch (req.path) {
            case "/api/status":
                return statusEndpoint ? Response.json(Main.launcher.statusJSON()).header("Cache-Control", "no-store") : null;
            case "/api/me":
                if (login == null)
                    return null;
                return Response.json(req.user() == null ? "{\"user\":null}" : "{\"user\":\"" + Response.jsonEscape(req.user()) + "\"}").header("Cache-Control", "no-store");
            case "/api/login":
            case "/api/register": {
                if (login == null)
                    return null;
                if (!req.is("POST"))
                    return Response.status(405, "POST only.").header("Allow", "POST");
                if (!sameOrigin(req))
                    return Response.json("{\"ok\":false,\"code\":\"origin\",\"message\":\"Cross-site request refused.\"}").withStatus(403);
                final boolean secure = "https".equalsIgnoreCase(req.header("x-forwarded-proto"));
                LoginHandler.Callback cb = new LoginHandler.Callback() {
                    public void result(LoginHandler.Result res) {
                        Response out = Response.json(res.toJSON()).header("Cache-Control", "no-store");
                        if (res.ok && res.token != null)
                            out.cookie(new Cookie(LoginHandler.SESSION_COOKIE, res.token).setAge(login.sessionSeconds()).setHttpOnly(true).setSecure(secure));
                        respond(c, res.ok ? out : out.withStatus(res.code.equals("error") ? 500 : (res.code.equals("locked") ? 429 : 400)));
                    }
                };
                if (req.path.equals("/api/login"))
                    login.login(req.param("username", ""), req.param("password", ""), c.getClientIP(), cb);
                else
                    login.register(req.param("username", ""), req.param("password", ""), req.param("email", ""), c.getClientIP(), cb);
                return Response.DEFERRED;
            }
            case "/api/logout":
                if (login == null)
                    return null;
                if (!req.is("POST"))
                    return Response.status(405, "POST only.").header("Allow", "POST");
                login.logout(req.cookie(LoginHandler.SESSION_COOKIE));
                return Response.json("{\"ok\":true}").cookie(new Cookie(LoginHandler.SESSION_COOKIE, "").setAge(0).setHttpOnly(true));
            default:
                return null;
        }
    }

    /** True unless the request carries an Origin header naming a different host than it was sent to. */
    protected boolean sameOrigin(Request req) {
        String origin = req.header("origin");
        if (origin == null || origin.equals("null"))
            return origin == null;
        String host = req.header("x-forwarded-host") != null ? req.header("x-forwarded-host") : req.header("host");
        if (host == null)
            return false;
        String o = origin.replaceFirst("^[a-zA-Z]+://", "");
        return o.equalsIgnoreCase(host) || o.split(":")[0].equalsIgnoreCase(host.split(":")[0]);
    }

    // -------------------------------------------------------------- output

    /**
     * Send the answer to a request that returned {@link Response#DEFERRED}.
     * Safe to call from any thread. The connection is closed afterwards.
     */
    public void respond(ServerConnection c, Response r) {
        if (c == null || c.isClosed())
            return;
        Object req = c.get("http-request");
        finish(c, req instanceof Request ? (Request) req : null, r, false);
    }

    private void finish(ServerConnection c, Request req, Response r, boolean keepAlive) {
        boolean head = req != null && req.is("HEAD");
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(r.status()).append(' ').append(Response.reason(r.status())).append("\r\n");
        for (Map.Entry<String, String> e : r.headers().entrySet())
            h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        for (Cookie ck : r.cookies())
            h.append(ck.header());
        h.append("Content-Length: ").append(r.body().length).append("\r\n");
        h.append("X-Content-Type-Options: nosniff\r\n");
        h.append("Server: JBend/").append(com.Launcher.JBEND_VERSION).append("\r\n");
        h.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
        byte[] hb = h.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[hb.length + (head ? 0 : r.body().length)];
        System.arraycopy(hb, 0, out, 0, hb.length);
        if (!head)
            System.arraycopy(r.body(), 0, out, hb.length, r.body().length);
        getServer().send(c, out);
        if (!keepAlive)
            c.disconnect();
    }

    /** JBend 1.x style: write a hand-built response as is. */
    @Override
    public void sendMessage(ServerConnection c, String s) {
        if (s != null)
            getServer().send(c, s.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void onTick(ServerConnection c, long now) {
        if (c.has("upgraded"))
            return;
        int limit = c.has("http-pending") ? 60000 : idleTimeoutMs;
        if (c.idleMillis() > limit)
            c.kill();
    }

    // ------------------------------------- helpers kept from JBend 1.x

    /** The contents of a file under the home directory as text, or an empty string. */
    public String fileHTML(String uri) {
        File f = resolve(routes.containsKey(uri) ? routes.get(uri) : uri);
        if (f == null)
            return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    public String fileHTML_noTags(String uri) {
        return fileHTML(uri);
    }

    /** A complete response: {@code header} (one of the {@code HTTP_OK} constants) followed by the HTML pieces joined together. */
    public String multiHTMLResponse(String header, String[] html) {
        StringBuilder b = new StringBuilder(header).append("\r\n");
        for (String part : html)
            b.append(part);
        return b.toString();
    }

    public String multiHTMLResponse_noTags(String header, String[] html) {
        return multiHTMLResponse(header, html);
    }

    /** A tiny page that sends the browser somewhere else. */
    public static String HTML_RedirectPage(String title, String redirectTo) {
        return "<!DOCTYPE html><html><head><title>" + Response.htmlEscape(title) + "</title><meta http-equiv=\"refresh\" content=\"0; url="
                + Response.htmlEscape(redirectTo) + "\"></head><body></body></html>";
    }

    public List<String> routeList() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : routes.entrySet())
            out.add(e.getKey() + " -> " + e.getValue());
        return out;
    }
}
