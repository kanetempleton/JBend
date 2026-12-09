package com.server.protocol;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static com.testkit.TestKit.write;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.Main;
import com.server.Server;
import com.server.entity.ServerConnection;
import com.server.web.Cookie;
import com.server.web.Request;
import com.server.web.Response;
import com.testkit.Http;
import com.testkit.Http.Reply;
import com.testkit.JBendExtension;
import com.testkit.RawClient;
import com.testkit.TestKit;

@ExtendWith(JBendExtension.class)
class HTTPTest {

    @TempDir
    Path tmp;
    Path home;

    @BeforeEach
    void site() throws Exception {
        home = tmp.resolve("front");
        write(home.resolve("index.html"), "<h1>home</h1>");
        write(home.resolve("about/index.html"), "<p>about</p>");
        write(home.resolve("style.css"), "body{}");
        write(home.resolve("app.js"), "var ws = '{{jbend:ws}}';");
        write(home.resolve("page.html"), "<p>{{jbend:greeting}}, {{jbend:missing}}</p>");
        write(home.resolve("notes.txt"), "plain");
        write(home.resolve("data.bin"), "raw");
        write(home.resolve("noext"), "x");
        write(home.resolve(".env"), "SECRET=1");
        write(home.resolve(".git/config"), "[core]");
        write(home.resolve("pages/dev/index.html"), "dev notes");
        Files.write(home.resolve("logo.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 1, 2, (byte) 255});
        write(tmp.resolve("secret.txt"), "outside the web root");
        write(tmp.resolve("docs/guide.html"), "guide");
        write(tmp.resolve("docs/deep/page.html"), "deep");
        write(tmp.resolve("other/x.html"), "other");
    }

    private Server serve(HTTP h) {
        return start(h);
    }

    private HTTP http() {
        return new HTTP(home.toString(), freePort());
    }

    private Server serve() {
        return serve(http());
    }

    // ------------------------------------------------------------ static files

    @Test
    void servesIndexForRoot() {
        Server s = serve();
        Reply r = Http.get(s.getPort(), "/");
        assertEquals(200, r.status);
        assertEquals("OK", r.reason);
        assertEquals("<h1>home</h1>", r.text());
        assertEquals("text/html; charset=utf-8", r.header("Content-Type"));
        assertEquals("13", r.header("Content-Length"));
        assertEquals("nosniff", r.header("X-Content-Type-Options"));
        assertEquals("JBend/" + com.Launcher.JBEND_VERSION, r.header("Server"));
        assertEquals("close", r.header("Connection"));
        assertEquals("no-cache", r.header("Cache-Control"));
    }

    @Test
    void contentTypesByExtension() {
        Server s = serve();
        assertEquals("text/css; charset=utf-8", Http.get(s.getPort(), "/style.css").header("Content-Type"));
        assertEquals("text/javascript; charset=utf-8", Http.get(s.getPort(), "/app.js").header("Content-Type"));
        assertEquals("text/plain; charset=utf-8", Http.get(s.getPort(), "/notes.txt").header("Content-Type"));
        assertEquals("application/octet-stream", Http.get(s.getPort(), "/data.bin").header("Content-Type"));
        assertEquals("application/octet-stream", Http.get(s.getPort(), "/noext").header("Content-Type"));
        Reply png = Http.get(s.getPort(), "/logo.png");
        assertEquals("image/png", png.header("Content-Type"));
        assertEquals("max-age=3600", png.header("Cache-Control"));
        assertArrayEquals(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 1, 2, (byte) 255}, png.body);
    }

    @Test
    void largeFileIsServedWhole() throws Exception {
        byte[] big = new byte[3 * 1024 * 1024 + 7];
        for (int i = 0; i < big.length; i++)
            big[i] = (byte) i;
        Files.write(home.resolve("big.zip"), big);
        Server s = serve();
        Reply r = Http.get(s.getPort(), "/big.zip");
        assertEquals("application/zip", r.header("Content-Type"));
        assertArrayEquals(big, r.body);
    }

    @Test
    void directoryServesItsIndex() {
        Server s = serve();
        assertEquals("<p>about</p>", Http.get(s.getPort(), "/about/").text());
    }

    @Test
    void directoryWithoutSlashRedirectsKeepingTheQuery() {
        Server s = serve();
        Reply r = Http.get(s.getPort(), "/about?x=1");
        assertEquals(302, r.status);
        assertEquals("about/?x=1", r.header("Location"));
        assertEquals("about/", Http.get(s.getPort(), "/about").header("Location"));
    }

    @Test
    void missingFileIs404WithEscapedPath() {
        Server s = serve();
        Reply r = Http.get(s.getPort(), "/nope%3Cscript%3E.html");
        assertEquals(404, r.status);
        assertTrue(r.text().contains("404 Not Found"));
        assertTrue(r.text().contains("/nope&lt;script&gt;.html"));
        assertFalse(r.text().contains("<script>"));
    }

    @Test
    void customErrorPage() {
        write(home.resolve("pages/status/404.html"), "<h1>lost?</h1>");
        Server s = serve();
        Reply r = Http.get(s.getPort(), "/nowhere");
        assertEquals(404, r.status);
        assertEquals("<h1>lost?</h1>", r.text());
    }

    @Test
    void directoryWithoutIndexIs404() {
        write(home.resolve("empty/readme.md"), "x");
        Server s = serve();
        assertEquals(404, Http.get(s.getPort(), "/empty/").status);
        assertEquals("text/plain; charset=utf-8", Http.get(s.getPort(), "/empty/readme.md").header("Content-Type"));
    }

    @Test
    void pathTraversalIsRefused() {
        Server s = serve();
        for (String path : new String[]{"/../secret.txt", "/%2e%2e/secret.txt", "/about/../../secret.txt", "/..%2fsecret.txt", "/%2e%2e%2fsecret.txt"}) {
            Reply r = Http.get(s.getPort(), path);
            assertEquals(404, r.status, path);
            assertFalse(r.text().contains("outside the web root"), path);
        }
    }

    @Test
    void dotFilesAndDirectoriesAreNeverServed() {
        Server s = serve();
        assertEquals(404, Http.get(s.getPort(), "/.env").status);
        assertEquals(404, Http.get(s.getPort(), "/.git/config").status);
        assertEquals(404, Http.get(s.getPort(), "/about/../.env").status);
    }

    @Test
    void nullByteIsRefused() {
        Server s = serve();
        assertEquals(404, Http.get(s.getPort(), "/index.html%00.png").status);
    }

    @Test
    void headSendsHeadersOnly() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("HEAD", "/", null));
            Reply r = c.readResponse(true);
            assertEquals(200, r.status);
            assertEquals("13", r.header("Content-Length"), "the length of the body that a GET would send");
            assertEquals(0, c.readAll().length, "but no body");
        }
    }

    // ---------------------------------------------------------- routes, mounts

    @Test
    void routesMapUrlsToFiles() {
        HTTP h = http();
        h.addRoute("/dev", "/pages/dev/index.html");
        Server s = serve(h);
        assertEquals("dev notes", Http.get(s.getPort(), "/dev").text());
        assertEquals("dev notes", Http.get(s.getPort(), "/dev?x=1").text());
        assertEquals("/dev -> /pages/dev/index.html", h.routeList().get(0));
    }

    @Test
    void routesFileIsLoadedAtStartup() {
        Path routes = write(tmp.resolve("routes.cfg"), "# comment\n\n/d -> /pages/dev/index.html\nnot a route\n  /home ->   /index.html  \n");
        HTTP h = http();
        h.setRoutesFile(routes.toString());
        Server s = serve(h);
        assertEquals(2, h.routeList().size());
        assertEquals("dev notes", Http.get(s.getPort(), "/d").text());
        assertEquals("<h1>home</h1>", Http.get(s.getPort(), "/home").text());
        assertTrue(JBendExtension.log().contains("Loaded 2 routes"));
    }

    @Test
    void missingRoutesFileIsFine() {
        HTTP h = http();
        h.setRoutesFile(tmp.resolve("none.cfg").toString());
        Server s = serve(h);
        assertEquals(0, h.routeList().size());
        assertEquals(200, Http.get(s.getPort(), "/").status);
    }

    @Test
    void mountsServeOtherDirectories() {
        HTTP h = http();
        h.mount("/docs/", tmp.resolve("docs").toString());
        h.mount("docs/deep", tmp.resolve("other").toString()); // longer prefix wins
        Server s = serve(h);
        assertEquals("guide", Http.get(s.getPort(), "/docs/guide.html").text());
        assertEquals("other", Http.get(s.getPort(), "/docs/deep/x.html").text());
        assertEquals(404, Http.get(s.getPort(), "/docs/deep/page.html").status);
        assertEquals(404, Http.get(s.getPort(), "/docs/../secret.txt").status);
        assertEquals("<h1>home</h1>", Http.get(s.getPort(), "/").text(), "the home directory still serves the rest");
        assertEquals(404, Http.get(s.getPort(), "/docsguide.html").status, "a mount matches whole path segments only");
    }

    @Test
    void rootMountReplacesHome() {
        HTTP h = http();
        h.mount("/", tmp.resolve("docs").toString());
        Server s = serve(h);
        assertEquals("guide", Http.get(s.getPort(), "/guide.html").text());
        assertEquals(404, Http.get(s.getPort(), "/style.css").status);
    }

    // ---------------------------------------------------------- page variables

    @Test
    void pageVariablesAreFilledIntoTextFiles() {
        HTTP h = http();
        h.setVar("greeting", "Hello");
        h.setVar("ws", "wss://example.com/ws");
        assertEquals("Hello", h.getVar("greeting"));
        Server s = serve(h);
        assertEquals("<p>Hello, {{jbend:missing}}</p>", Http.get(s.getPort(), "/page.html").text());
        assertEquals("var ws = 'wss://example.com/ws';", Http.get(s.getPort(), "/app.js").text());
    }

    @Test
    void withoutVariablesFilesAreUntouched() {
        Server s = serve();
        assertEquals("<p>{{jbend:greeting}}, {{jbend:missing}}</p>", Http.get(s.getPort(), "/page.html").text());
    }

    // -------------------------------------------------------------- handle()

    @Test
    void handleHookAnswersFirst() {
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public Response handle(ServerConnection c, Request req) {
                if (req.path.equals("/hello"))
                    return Response.text("Hello, " + req.param("name", "world") + "!");
                if (req.path.equals("/"))
                    return Response.html("overridden").header("X-Mine", "1").cookie(new Cookie("seen", "1").setHttpOnly(true));
                return null;
            }
        };
        Server s = serve(h);
        assertEquals("Hello, world!", Http.get(s.getPort(), "/hello").text());
        assertEquals("Hello, Kane!", Http.get(s.getPort(), "/hello?name=Kane").text());
        Reply r = Http.get(s.getPort(), "/");
        assertEquals("overridden", r.text());
        assertEquals("1", r.header("X-Mine"));
        assertEquals("seen=1; Path=/; HttpOnly; SameSite=Lax", r.header("Set-Cookie"));
        assertEquals("body{}", Http.get(s.getPort(), "/style.css").text(), "null falls through to files");
    }

    @Test
    void anExceptionInHandleIs500AndTheServerLives() {
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public Response handle(ServerConnection c, Request req) {
                if (req.path.equals("/boom"))
                    throw new IllegalStateException("kaboom");
                return null;
            }
        };
        Server s = serve(h);
        Reply r = Http.get(s.getPort(), "/boom");
        assertEquals(500, r.status);
        assertTrue(r.text().contains("Something went wrong"));
        assertFalse(r.text().contains("kaboom"), "no internals leak to the visitor");
        assertEquals(200, Http.get(s.getPort(), "/").status);
    }

    @Test
    void deferredResponseIsSentLaterFromAnotherThread() {
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public Response handle(final ServerConnection c, Request req) {
                if (!req.path.equals("/slow"))
                    return null;
                final HTTP self = this;
                new Thread(() -> {
                    TestKit.sleep(300);
                    self.respond(c, Response.json("{\"late\":true}").withStatus(201));
                }).start();
                return Response.DEFERRED;
            }
        };
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("GET", "/slow", null, "Connection: keep-alive"));
            c.send(Http.raw("GET", "/", null)); // ignored: nothing more is read on a pending connection
            Reply r = c.readResponse();
            assertEquals(201, r.status);
            assertEquals("{\"late\":true}", r.text());
            assertEquals("close", r.header("Connection"));
            assertTrue(c.closedWithin(2000));
        }
    }

    @Test
    void respondToAClosedConnectionIsIgnored() {
        HTTP h = http();
        h.respond(null, Response.text("x"));
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection sc = s.getConnections().get(0);
            sc.kill();
            h.respond(sc, Response.text("x"));
        }
    }

    // ------------------------------------------------------------- protocol

    @Test
    void keepAliveServesSeveralRequestsOnOneConnection() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            for (int i = 0; i < 3; i++) {
                c.send(Http.raw("GET", "/style.css", null, "Connection: keep-alive"));
                Reply r = c.readResponse();
                assertEquals("body{}", r.text());
                assertEquals("keep-alive", r.header("Connection"));
            }
            assertEquals(1, s.totalAccepted());
        }
    }

    @Test
    void http11KeepsAliveByDefault() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\nHost: x\r\n\r\n");
            assertEquals("keep-alive", c.readResponse().header("Connection"));
            assertFalse(c.closedWithin(200));
        }
    }

    @Test
    void http10ClosesUnlessAskedToKeepAlive() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("GET / HTTP/1.0\r\n\r\n");
            assertEquals("close", c.readResponse().header("Connection"));
            assertTrue(c.closedWithin(2000));
        }
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("GET / HTTP/1.0\r\nConnection: Keep-Alive\r\n\r\n");
            assertEquals("keep-alive", c.readResponse().header("Connection"));
        }
    }

    @Test
    void pipelinedRequestsAreAnsweredInOrder() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("GET", "/style.css", null, "Connection: keep-alive")
                    + Http.raw("GET", "/notes.txt", null, "Connection: keep-alive")
                    + Http.raw("GET", "/", null));
            assertEquals("body{}", c.readResponse().text());
            assertEquals("plain", c.readResponse().text());
            assertEquals("<h1>home</h1>", c.readResponse().text());
            assertTrue(c.closedWithin(2000));
        }
    }

    @Test
    void aRequestTrickledByteByByteWorks() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.trickle(Http.raw("GET", "/notes.txt", null).getBytes(), 1);
            assertEquals("plain", c.readResponse().text());
        }
    }

    @Test
    void postBodyIsReadByContentLength() {
        AtomicReference<Request> seen = new AtomicReference<>();
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public Response handle(ServerConnection c, Request req) {
                seen.set(req);
                return Response.text("got " + req.body.length);
            }
        };
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            String head = "POST /form HTTP/1.1\r\nHost: x\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 15\r\nConnection: close\r\n\r\n";
            c.send(head + "name=K");
            TestKit.sleep(100);
            c.send("ane&x=1"); // body in two pieces
            c.send("12"); // finishes the 15 bytes
            assertEquals("got 15", c.readResponse().text());
        }
        assertEquals("Kane", seen.get().param("name"));
        assertEquals("112", seen.get().param("x"));
    }

    @Test
    void malformedRequestsAre400() {
        Server s = serve();
        String[] bad = {
            "NONSENSE\r\n\r\n",
            "GET /\r\n\r\n",
            "GET / FTP/1.0\r\n\r\n",
            "POST / HTTP/1.1\r\nContent-Length: abc\r\n\r\n",
            "POST / HTTP/1.1\r\nContent-Length: -5\r\n\r\n",
            "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n",
        };
        for (String req : bad) {
            try (RawClient c = new RawClient(s.getPort())) {
                c.send(req);
                Reply r = c.readResponse();
                assertEquals(400, r.status, req);
                assertEquals("close", r.header("Connection"));
                assertTrue(c.closedWithin(2000));
            }
        }
    }

    @Test
    void oversizedBodyIs413() {
        HTTP h = http();
        h.setMaxBody(10);
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("POST / HTTP/1.1\r\nContent-Length: 11\r\n\r\n");
            assertEquals(413, c.readResponse().status);
        }
    }

    @Test
    void oversizedHeadersAre431() {
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send("GET / HTTP/1.1\r\nX-Big: " + TestKit.repeat('a', HTTP.MAX_HEADER + 10));
            Reply r = c.readResponse();
            assertEquals(431, r.status);
            assertEquals("Request Header Fields Too Large", r.reason);
        }
    }

    @Test
    void unsupportedMethodIs405WithAllow() {
        Server s = serve();
        Reply r = Http.request(s.getPort(), "PUT", "/", "x");
        assertEquals(405, r.status);
        assertEquals("GET, HEAD, POST", r.header("Allow"));
        assertEquals(405, Http.request(s.getPort(), "DELETE", "/", null).status);
    }

    @Test
    void postToAStaticPathIs404() {
        Server s = serve();
        Reply r = Http.postForm(s.getPort(), "/index.html", "a=1");
        assertEquals(404, r.status);
        assertEquals("Nothing accepts POST at /index.html", r.text());
    }

    @Test
    void idleKeepAliveConnectionIsClosed() {
        HTTP h = http();
        h.setIdleTimeout(500);
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("GET", "/", null, "Connection: keep-alive"));
            c.readResponse();
            assertTrue(c.closedWithin(4000));
        }
    }

    @Test
    void forwardedForIsTrustedFromLoopback() {
        AtomicReference<String> ip = new AtomicReference<>();
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public Response handle(ServerConnection c, Request req) {
                ip.set(c.getClientIP());
                return Response.text("ok");
            }
        };
        Server s = serve(h);
        Http.get(s.getPort(), "/", "X-Forwarded-For: 203.0.113.7, 10.0.0.1");
        assertEquals("203.0.113.7", ip.get());
    }

    @Test
    void aBannedForwardedAddressIsDropped() {
        com.server.login.LoginHandler lh = new com.server.login.LoginHandler();
        Main.launcher.loadThread(lh, "LoginHandler");
        lh.banIP("203.0.113.66");
        Server s = serve();
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("GET", "/", null, "X-Forwarded-For: 203.0.113.66"));
            assertEquals(0, c.readAll().length);
        }
        assertEquals(200, Http.get(s.getPort(), "/", "X-Forwarded-For: 203.0.113.67").status);
    }

    // ------------------------------------------------------------- built-in API

    @Test
    void statusEndpointDescribesTheApplication() {
        Main.launcher.setApplicationName("test-app");
        Main.launcher.putStatus("players", () -> "3");
        Main.launcher.putStatus("broken", () -> { throw new IllegalStateException(); });
        HTTP h = http();
        Server s = new Server(h);
        Main.launcher.loadThread(s, "web");
        Main.launcher.startThreads();
        await(s::isRunning, 3000, "the launcher to start the server");
        Reply r = Http.get(s.getPort(), "/api/status");
        assertEquals(200, r.status);
        assertEquals("application/json; charset=utf-8", r.header("Content-Type"));
        assertEquals("no-store", r.header("Cache-Control"));
        String j = r.text();
        assertTrue(j.startsWith("{\"app\":\"test-app\","), j);
        assertTrue(j.contains("\"jbend\":\"" + com.Launcher.JBEND_VERSION + "\""), j);
        assertTrue(j.contains("{\"protocol\":\"HTTP\",\"port\":" + s.getPort() + ",\"running\":true,\"connections\":1,\"accepted\":1}"), j);
        assertTrue(j.contains("\"players\":\"3\""), j);
        assertTrue(j.contains("\"broken\":\"\""), j);
        assertFalse(j.contains("\"database\""), "no database block, no database section");
        assertFalse(j.contains("\"sessions\""));
    }

    @Test
    void statusEndpointCanBeTurnedOff() {
        HTTP h = http();
        h.setStatusEndpoint(false);
        Server s = serve(h);
        assertEquals(404, Http.get(s.getPort(), "/api/status").status);
    }

    @Test
    void accountEndpointsDontExistWithoutALoginBlock() {
        Server s = serve();
        assertEquals(404, Http.get(s.getPort(), "/api/me").status);
        assertEquals(404, Http.postForm(s.getPort(), "/api/login", "username=a&password=b").status);
        assertEquals(404, Http.postForm(s.getPort(), "/api/register", "username=a&password=b").status);
        assertEquals(404, Http.postForm(s.getPort(), "/api/logout", "").status);
        assertEquals(404, Http.get(s.getPort(), "/api/anything").status);
    }

    @Test
    void accountEndpointsRefuseWrongMethodsAndForeignOrigins() {
        Main.launcher.loadThread(new com.server.login.LoginHandler(), "LoginHandler");
        Server s = serve();
        Reply me = Http.get(s.getPort(), "/api/me");
        assertEquals("{\"user\":null}", me.text());
        assertEquals(405, Http.get(s.getPort(), "/api/login").status);
        assertEquals("POST", Http.get(s.getPort(), "/api/register").header("Allow"));
        assertEquals(405, Http.get(s.getPort(), "/api/logout").status);
        Reply cross = Http.postForm(s.getPort(), "/api/login", "username=a&password=bbbbbb", "Origin: https://evil.example");
        assertEquals(403, cross.status);
        assertTrue(cross.text().contains("\"code\":\"origin\""));
        Reply out = Http.postForm(s.getPort(), "/api/logout", "");
        assertEquals("{\"ok\":true}", out.text());
        assertTrue(out.header("Set-Cookie").startsWith("jbend_session=; Path=/; Max-Age=0; HttpOnly"));
    }

    @Test
    void registrationValidationAnswersWithoutADatabase() {
        Main.launcher.loadThread(new com.server.login.LoginHandler(), "LoginHandler");
        Server s = serve();
        Reply r = Http.postForm(s.getPort(), "/api/register", "username=x&password=secret1");
        assertEquals(400, r.status);
        assertTrue(r.text().contains("\"code\":\"bad-username\""), r.text());
        Reply login = Http.postForm(s.getPort(), "/api/login", "username=&password=");
        assertEquals(400, login.status);
        assertTrue(login.text().contains("\"code\":\"invalid\""));
    }

    @Test
    void sameOriginRules() {
        HTTP h = http();
        assertTrue(h.sameOrigin(req("host", "example.com")), "no Origin header: not a browser cross-site request");
        assertTrue(h.sameOrigin(req("origin", "https://example.com", "host", "example.com")));
        assertTrue(h.sameOrigin(req("origin", "http://example.com:8080", "host", "example.com:8080")));
        assertTrue(h.sameOrigin(req("origin", "http://EXAMPLE.com", "host", "example.com:443")), "ports and case aside, same host");
        assertTrue(h.sameOrigin(req("origin", "https://example.com", "host", "127.0.0.1:8080", "x-forwarded-host", "example.com")));
        assertFalse(h.sameOrigin(req("origin", "https://evil.com", "host", "example.com")));
        assertFalse(h.sameOrigin(req("origin", "https://example.com.evil.com", "host", "example.com")));
        assertFalse(h.sameOrigin(req("origin", "null", "host", "example.com")), "sandboxed pages send Origin: null");
        assertFalse(h.sameOrigin(req("origin", "https://example.com")), "no Host to compare with");
    }

    private static Request req(String... pairs) {
        Map<String, String> h = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            h.put(pairs[i], pairs[i + 1]);
        return new Request("POST", "/api/login", "HTTP/1.1", h, null);
    }

    // ------------------------------------------------------------ 1.x hooks

    @Test
    void legacyProcessGetCanWriteTheWholeResponse() {
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public byte[] processGET(ServerConnection c, String uri, String resource, String[] f, String[] v) {
                if (!uri.equals("/legacy"))
                    return null;
                return (HTTP_OK + "\r\n" + "fields=" + String.join(",", f) + " values=" + String.join(",", v)).getBytes(StandardCharsets.UTF_8);
            }
        };
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("GET", "/legacy?a=1&b=2", null, "Connection: keep-alive"));
            String all = new String(c.readAll(), StandardCharsets.UTF_8);
            assertTrue(all.startsWith("HTTP/1.1 200 OK\r\n"));
            assertTrue(all.endsWith("fields=a,b values=1,2"));
        }
        assertEquals(200, Http.get(s.getPort(), "/").status);
    }

    @Test
    void legacyProcessPostGetsThePacketNumber() {
        HTTP h = new HTTP(home.toString(), freePort()) {
            @Override public void processPOST(ServerConnection c, String uri, int packet, String[] f, String[] v) {
                c.sendMessage(HTTP_OK + "\r\npacket " + packet + " at " + uri + " with " + f.length + " fields");
                c.disconnect();
            }
        };
        Server s = serve(h);
        try (RawClient c = new RawClient(s.getPort())) {
            c.send(Http.raw("POST", "/submit", "packet=132&name=x", "Content-Type: application/x-www-form-urlencoded"));
            String all = new String(c.readAll(), StandardCharsets.UTF_8);
            assertTrue(all.endsWith("packet 132 at /submit with 2 fields"), all);
        }
        assertEquals(404, Http.postForm(s.getPort(), "/submit", "packet=abc").status, "not a number: not a packet");
    }

    @Test
    void legacyHelpers() {
        HTTP h = http();
        h.addRoute("/d", "/pages/dev/index.html");
        assertEquals("dev notes", h.fileHTML("/d"));
        assertEquals("body{}", h.fileHTML_noTags("/style.css"));
        assertEquals("", h.fileHTML("/missing.html"));
        assertEquals("HDR\r\nab", h.multiHTMLResponse("HDR", new String[]{"a", "b"}));
        assertEquals("HDR\r\n", h.multiHTMLResponse_noTags("HDR", new String[0]));
        String page = HTTP.HTML_RedirectPage("T<", "/x?a=1&b=2");
        assertTrue(page.contains("<title>T&lt;</title>"));
        assertTrue(page.contains("url=/x?a=1&amp;b=2"));
        assertTrue(HTTP.HTTP_NOT_FOUND.startsWith("HTTP/1.1 404"));
        assertEquals(home.toString(), h.getHome());
    }

    @Test
    void defaultsAndIdentity() {
        HTTP h = new HTTP(81);
        assertEquals(HTTP.DEFAULT_HOME_DIRECTORY, h.getHome());
        assertEquals(HTTP.DEFAULT_HOME_DIRECTORY, new HTTP("", 81).getHome());
        assertEquals(HTTP.DEFAULT_HOME_DIRECTORY, new HTTP(null, 81).getHome());
        assertEquals("HTTP", h.getName());
        assertEquals(Protocol.HTTP, h.getIndex());
        assertNull(h.getVar("x"));
    }

    @Test
    void theShippedWebRootServes() {
        // tests run in universe/, where res/front is the default home
        Server s = start(new HTTP(freePort()));
        Reply r = Http.get(s.getPort(), "/");
        assertEquals(200, r.status);
        assertTrue(r.text().toLowerCase().contains("<html"));
    }
}
