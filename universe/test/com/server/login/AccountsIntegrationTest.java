package com.server.login;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.Main;
import com.db.DatabaseManager;
import com.db.ServerQuery;
import com.server.Server;
import com.server.entity.ServerConnection;
import com.server.protocol.HTTP;
import com.server.protocol.WebSocket;
import com.testkit.Http;
import com.testkit.Http.Reply;
import com.testkit.JBendExtension;
import com.testkit.TestDB;
import com.testkit.TestKit;
import com.testkit.WsClient;

/** Accounts, sessions, lockouts and bans with a real database, through the API and the WebSocket server. */
@Tag("database")
@ExtendWith(JBendExtension.class)
class AccountsIntegrationTest {

    @TempDir
    Path tmp;

    private DatabaseManager db;
    private LoginHandler lh;

    @BeforeEach
    void setUp() {
        db = TestDB.start("jbendtest_");
        TestDB.dropTables("jbendtest_");
        lh = startLogin();
    }

    /** A login handler started by the launcher; waits until it has created its tables and loaded sessions and bans. */
    private LoginHandler startLogin() {
        LoginHandler h = new LoginHandler();
        JBendExtension.clearLog();
        TestKit.launch(h, "LoginHandler");
        await(() -> JBendExtension.log().contains("[Login] Ready."), 10000, "the login handler to load");
        TestDB.drain();
        return h;
    }

    private static LoginHandler.Result await(Consumer<LoginHandler.Callback> op) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<LoginHandler.Result> r = new AtomicReference<>();
        op.accept(res -> {
            r.set(res);
            done.countDown();
        });
        TestDB.await(done);
        return r.get();
    }

    @Test
    void createsItsTablesWithThePrefix() {
        ServerQuery q = TestDB.run("SELECT table_name AS t FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name LIKE 'jbendtest_%' ORDER BY table_name");
        assertEquals(3, q.responseSize());
        assertEquals("jbendtest_bans", q.value(0, "t"));
        assertEquals("jbendtest_sessions", q.value(1, "t"));
        assertEquals("jbendtest_users", q.value(2, "t"));
    }

    @Test
    void registerLoginAndSessions() {
        LoginHandler.Result reg = await(cb -> lh.register("kane_t", "correct horse", "kane@example.com", "10.0.0.1", cb));
        assertTrue(reg.ok, reg.toJSON());
        assertEquals("kane_t", reg.username);
        assertEquals(64, reg.token.length());
        assertEquals("kane_t", lh.sessionUser(reg.token), "registering logs you in");

        ServerQuery row = TestDB.run("SELECT username, password, email, privileges FROM jbendtest_users");
        assertEquals("kane@example.com", row.value("email"));
        assertTrue(row.value("password").startsWith("pbkdf2$"), "the password is stored hashed");
        assertFalse(row.value("password").contains("correct horse"));

        LoginHandler.Result login = await(cb -> lh.login("kane_t", "correct horse", "10.0.0.1", cb));
        assertTrue(login.ok);
        assertEquals(0, login.privileges);
        assertNotEquals(reg.token, login.token, "each login gets its own session");
        assertEquals(2, lh.sessionCount());

        TestDB.drain();
        ServerQuery sess = TestDB.run("SELECT token FROM jbendtest_sessions");
        assertEquals(2, sess.responseSize());
        for (String[] t : sess.response_getValues())
            assertNotEquals(login.token, t[0], "the database holds only a hash of each token");

        lh.logout(login.token);
        assertNull(lh.sessionUser(login.token));
        assertEquals("kane_t", lh.sessionUser(reg.token));
        TestDB.drain();
        assertEquals(1, TestDB.run("SELECT COUNT(*) FROM jbendtest_sessions").count());
    }

    @Test
    void usernamesAreUniqueCaseInsensitively() {
        assertTrue(await(cb -> lh.register("Alice", "password1", "", "1.1.1.1", cb)).ok);
        assertEquals("taken", await(cb -> lh.register("Alice", "password2", "", "1.1.1.2", cb)).code);
        assertEquals("taken", await(cb -> lh.register("alice", "password2", "", "1.1.1.3", cb)).code);
    }

    @Test
    void wrongPasswordsAndUnknownUsersLookTheSame() {
        await(cb -> lh.register("bob", "password1", "", "1.1.1.1", cb));
        LoginHandler.Result wrong = await(cb -> lh.login("bob", "password2", "2.2.2.2", cb));
        LoginHandler.Result unknown = await(cb -> lh.login("nobody", "password2", "2.2.2.2", cb));
        assertEquals("invalid", wrong.code);
        assertEquals(wrong.toJSON(), unknown.toJSON(), "no hint about which usernames exist");
    }

    @Test
    void verifyChecksWithoutOpeningASession() {
        await(cb -> lh.register("gamer", "password1", "", "1.1.1.1", cb));
        int sessions = lh.sessionCount();
        LoginHandler.Result r = await(cb -> lh.verify("gamer", "password1", "1.1.1.1", cb));
        assertTrue(r.ok);
        assertNull(r.token);
        assertEquals(sessions, lh.sessionCount());
    }

    @Test
    void privilegesComeFromTheTable() {
        await(cb -> lh.register("admin1", "password1", "", "1.1.1.1", cb));
        TestDB.run("UPDATE jbendtest_users SET privileges = 3 WHERE username = 'admin1'");
        assertEquals(3, await(cb -> lh.login("admin1", "password1", "1.1.1.1", cb)).privileges);
    }

    @Test
    void fiveWrongPasswordsLockTheAccountForThatAddressOnly() {
        await(cb -> lh.register("target", "password1", "", "1.1.1.1", cb));
        for (int i = 0; i < 5; i++)
            assertEquals("invalid", await(cb -> lh.login("target", "guess", "6.6.6.6", cb)).code);
        assertEquals("locked", await(cb -> lh.login("target", "password1", "6.6.6.6", cb)).code, "even the right password, from there");
        assertEquals("locked", await(cb -> lh.login("TARGET", "password1", "6.6.6.6", cb)).code);
        assertTrue(await(cb -> lh.login("target", "password1", "7.7.7.7", cb)).ok, "the owner elsewhere is not locked out");
        assertTrue(JBendExtension.log().contains("Locked target from 6.6.6.6 for 5 minutes."));
    }

    @Test
    void aSuccessfulLoginResetsTheCount() {
        await(cb -> lh.register("forgetful", "password1", "", "1.1.1.1", cb));
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++)
                await(cb -> lh.login("forgetful", "nope", "3.3.3.3", cb));
            assertTrue(await(cb -> lh.login("forgetful", "password1", "3.3.3.3", cb)).ok);
        }
    }

    @Test
    void registrationsPerAddressAreLimited() {
        for (int i = 0; i < 5; i++) {
            final int n = i;
            assertTrue(await(cb -> lh.register("user" + n, "password1", "", "9.9.9.9", cb)).ok);
        }
        LoginHandler.Result sixth = await(cb -> lh.register("user5", "password1", "", "9.9.9.9", cb));
        assertEquals("locked", sixth.code);
        assertTrue(await(cb -> lh.register("user5", "password1", "", "9.9.9.10", cb)).ok);
    }

    @Test
    void bansArePersistedAndSessionsSurviveARestart() {
        LoginHandler.Result r = await(cb -> lh.register("stays", "password1", "", "1.1.1.1", cb));
        await(cb -> lh.register("griefer", "password1", "", "1.1.1.1", cb));
        lh.banUser("Griefer");
        lh.banIP("203.0.113.9");
        TestDB.drain();

        LoginHandler again = startLogin(); // a restart: everything is read back from the database
        assertEquals("stays", again.sessionUser(r.token));
        assertTrue(again.userBanned("griefer"));
        assertTrue(again.ipBanned("203.0.113.9"));
        assertEquals("banned", await(cb -> again.login("griefer", "password1", "1.1.1.1", cb)).code);

        again.unbanUser("griefer");
        again.unbanIP("203.0.113.9");
        TestDB.drain();
        assertEquals(0, TestDB.run("SELECT COUNT(*) FROM jbendtest_bans").count());
    }

    @Test
    void banningAUserEndsTheirSessions() {
        LoginHandler.Result r = await(cb -> lh.register("soon_banned", "password1", "", "1.1.1.1", cb));
        lh.banUser("soon_banned");
        assertNull(lh.sessionUser(r.token));
    }

    @Test
    void expiredSessionsAreRefusedAndCleanedAtStartup() {
        lh.setSessionSeconds(60);
        LoginHandler.Result r = await(cb -> lh.register("shortlived", "password1", "", "1.1.1.1", cb));
        TestDB.drain();
        TestDB.run("UPDATE jbendtest_sessions SET expires = ?", System.currentTimeMillis() - 1000);
        LoginHandler again = startLogin();
        assertNull(again.sessionUser(r.token));
        assertEquals(0, TestDB.run("SELECT COUNT(*) FROM jbendtest_sessions").count(), "deleted at startup");
    }

    @Test
    void longEmailsAreTrimmed() {
        assertTrue(await(cb -> lh.register("mailer", "password1", TestKit.repeat('e', 300), "1.1.1.1", cb)).ok);
        assertEquals(190, TestDB.run("SELECT email FROM jbendtest_users").value("email").length());
    }

    @Test
    void theDatabaseGoingAwayIsReportedAsUnavailable() {
        TestDB.run("DROP TABLE jbendtest_users");
        LoginHandler.Result r = await(cb -> lh.login("anyone", "password1", "1.1.1.1", cb));
        assertEquals("error", r.code);
        assertEquals("The account service is unavailable right now.", r.message);
        assertEquals("error", await(cb -> lh.register("anyone", "password1", "", "1.1.1.1", cb)).code);
    }

    // ----------------------------------------------------------- over HTTP

    private Server web() {
        Server s = new Server(new HTTP(tmp.toString(), freePort()));
        TestKit.start(s);
        return s;
    }

    private static String cookieValue(Reply r) {
        String c = r.header("Set-Cookie");
        assertNotNull(c, "a session cookie");
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    @Test
    void theJsonApiEndToEnd() {
        Server s = web();
        Reply reg = Http.postForm(s.getPort(), "/api/register", "username=webuser&password=hunter22&email=w%40x.com");
        assertEquals(200, reg.status, reg.toString());
        assertEquals("{\"ok\":true,\"code\":\"ok\",\"message\":\"Account created.\",\"user\":\"webuser\"}", reg.text());
        assertEquals("no-store", reg.header("Cache-Control"));
        String set = reg.header("Set-Cookie");
        assertTrue(set.startsWith("jbend_session="), set);
        assertTrue(set.contains("; Max-Age=604800; HttpOnly; SameSite=Lax"), set);
        assertFalse(set.contains("Secure"), "plain http: no Secure flag");

        String token = cookieValue(reg);
        assertEquals("{\"user\":\"webuser\"}", Http.get(s.getPort(), "/api/me", "Cookie: jbend_session=" + token).text());
        assertEquals("{\"user\":null}", Http.get(s.getPort(), "/api/me").text());

        Reply bad = Http.postForm(s.getPort(), "/api/login", "username=webuser&password=wrong");
        assertEquals(400, bad.status);
        assertNull(bad.header("Set-Cookie"));

        Reply login = Http.postForm(s.getPort(), "/api/login", "username=webuser&password=hunter22", "X-Forwarded-Proto: https", "Origin: https://localhost");
        assertEquals(200, login.status);
        assertTrue(login.header("Set-Cookie").contains("; Secure"), "behind an https proxy the cookie is Secure");

        Reply out = Http.postForm(s.getPort(), "/api/logout", "", "Cookie: jbend_session=" + token);
        assertEquals(200, out.status);
        assertEquals("{\"user\":null}", Http.get(s.getPort(), "/api/me", "Cookie: jbend_session=" + token).text());
    }

    @Test
    void apiStatusCodes() {
        Server s = web();
        assertEquals(400, Http.postForm(s.getPort(), "/api/register", "username=ab&password=hunter22").status);
        Http.postForm(s.getPort(), "/api/register", "username=dupe&password=hunter22");
        Reply taken = Http.postForm(s.getPort(), "/api/register", "username=dupe&password=hunter22");
        assertEquals(400, taken.status);
        assertTrue(taken.text().contains("\"code\":\"taken\""));
        for (int i = 0; i < 5; i++)
            Http.postForm(s.getPort(), "/api/login", "username=dupe&password=nope");
        Reply locked = Http.postForm(s.getPort(), "/api/login", "username=dupe&password=hunter22");
        assertEquals(429, locked.status);
        TestDB.run("DROP TABLE jbendtest_users");
        assertEquals(500, Http.postForm(s.getPort(), "/api/login", "username=other&password=hunter22").status);
    }

    @Test
    void statusShowsTheDatabaseAndSessions() {
        Server s = new Server(new HTTP(tmp.toString(), freePort()));
        TestKit.launch(s, "web");
        await(s::isRunning, 3000, "the web server");
        String j = Http.get(s.getPort(), "/api/status").text();
        assertTrue(j.contains("\"database\":{\"connected\":true,\"queries\":"), j);
        assertTrue(j.contains(",\"sessions\":0"), j);
    }

    @Test
    void aWebSocketKnowsWhoIsLoggedIn() {
        LoginHandler.Result r = await(cb -> lh.register("player1", "password1", "", "1.1.1.1", cb));
        AtomicReference<String> user = new AtomicReference<>();
        WebSocket game = new WebSocket(freePort()) {
            @Override public void onOpen(ServerConnection c) { user.set(c.getUser() == null ? "guest" : c.getUser()); }
        };
        Server ws = TestKit.start(game);
        try (WsClient c = WsClient.open(ws.getPort(), "/", "Cookie: jbend_session=" + r.token)) {
            await(() -> user.get() != null, 2000, "open");
        }
        assertEquals("player1", user.get());
        user.set(null);
        try (WsClient c = WsClient.open(ws.getPort(), "/", "Cookie: jbend_session=" + TestKit.repeat('0', 64))) {
            await(() -> user.get() != null, 2000, "open");
        }
        assertEquals("guest", user.get());
    }

    private static void await(java.util.function.BooleanSupplier c, long ms, String what) {
        TestKit.await(c, ms, what);
    }
}
