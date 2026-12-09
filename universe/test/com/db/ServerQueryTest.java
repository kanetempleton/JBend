package com.db;

import static com.testkit.TestKit.await;
import static com.testkit.TestKit.freePort;
import static com.testkit.TestKit.start;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.Main;
import com.server.Server;
import com.server.entity.ServerConnection;
import com.server.protocol.HTTP;
import com.server.protocol.TCP;
import com.server.web.Cookie;
import com.testkit.Http;
import com.testkit.JBendExtension;
import com.testkit.RawClient;

/** ServerQuery's results and bookkeeping, with a recorded database answering. */
@ExtendWith(JBendExtension.class)
class ServerQueryTest {

    private RecordingDatabase db;

    /** A utility that records what serverAction saw. */
    static class Util extends DatabaseUtility {
        final List<ServerQuery> actions = new ArrayList<>();
        Util() { super("things"); }
        @Override public void serverAction(ServerQuery q) { actions.add(q); }
    }

    @BeforeEach
    void install() {
        db = RecordingDatabase.install();
    }

    private static final String[] COLS = {"id", "Name", "qty"};

    private ServerQuery answered(String[]... rows) {
        ServerQuery q = new ServerQuery("SELECT id, Name, qty FROM t");
        db.answer(COLS, rows);
        return q;
    }

    @Test
    void queuesItsSqlAndParameters() {
        ServerQuery q = new ServerQuery("SELECT * FROM t WHERE a = ? AND b = ?", 1, "x");
        Query sent = db.queries.get(0);
        assertEquals("SELECT * FROM t WHERE a = ? AND b = ?", sent.contents());
        assertArrayEquals(new Object[]{1, "x"}, sent.params());
        assertSame(q, sent.getAttachedServerQuery());
        assertFalse(q.completed());
        assertFalse(q.failed());
    }

    @Test
    void withoutADatabaseTheQueryIsDroppedWithAMessage() {
        Main.launcher = new com.Launcher();
        ServerQuery q = new ServerQuery("SELECT 1");
        assertFalse(q.completed());
        assertTrue(JBendExtension.log().contains("No dataserver is configured; query dropped: SELECT 1"));
        Main.launcher = null;
        new ServerQuery("SELECT 2"); // no launcher at all: still no exception
        Main.launcher = new com.Launcher();
    }

    @Test
    void rowsAndValues() {
        ServerQuery q = answered(new String[]{"1", "apple", "3"}, new String[]{"2", null, "5"});
        assertTrue(q.completed());
        assertEquals(2, q.responseSize());
        assertEquals("apple", q.value("name"));
        assertEquals("apple", q.value(0, "NAME"));
        assertNull(q.value(1, "name"));
        assertNull(q.value(0, "missing"));
        assertNull(q.value(5, "name"));
        assertNull(q.value(-1, "name"));
        assertEquals("-", q.responseParamValue(1, "name"));
        assertEquals("3", q.responseParamValue(0, "qty"));
        assertArrayEquals(COLS, q.response_getFields());
        assertEquals(2, q.response_getValues().length);
        assertEquals(1, q.responseIndex("id", "2"));
        assertEquals(-1, q.responseIndex("id", "9"));
        assertEquals(-1, q.responseIndex("id", null));
    }

    @Test
    void count() {
        ServerQuery q = new ServerQuery("SELECT COUNT(*) FROM t");
        db.answer(new String[]{"COUNT(*)"}, new String[]{" 42 "});
        assertEquals(42, q.count());
        assertEquals(-1, answered().count(), "no rows");
        ServerQuery n = new ServerQuery("SELECT x");
        db.answer(new String[]{"x"}, new String[]{null});
        assertEquals(-1, n.count());
        ServerQuery t = new ServerQuery("SELECT x");
        db.answer(new String[]{"x"}, new String[]{"many"});
        assertEquals(-1, t.count());
    }

    @Test
    void legacyResponseFormats() {
        ServerQuery q = answered(new String[]{"1", "apple", "3"}, new String[]{"2", "pear", "5"});
        assertEquals("id=2,Name=pear,qty=5", q.getResponse(), "the last row, as 1.x returned it");
        assertEquals("[id=1] [Name=apple] [qty=3] ", q.getResponse(0));
        assertNull(q.getResponse(2));
        assertEquals(List.of("[id=1] [Name=apple] [qty=3] ", "[id=2] [Name=pear] [qty=5] "), q.getResponses());
        assertArrayEquals(new String[][]{COLS, {"1", "apple", "3"}}, q.responseParams(0));
        assertArrayEquals(new String[][]{{"not"}, {"found"}}, q.responseParams(7));
        assertEquals("", answered().getResponse());
        ServerQuery c = new ServerQuery("SELECT COUNT(*) FROM t");
        db.answer(new String[]{"COUNT(*)"}, new String[]{"9"});
        assertEquals("9", c.getResponse(), "COUNT(*) comes back as a bare number");
    }

    @Test
    void affectedRows() {
        ServerQuery q = new ServerQuery("DELETE FROM t");
        db.changed(3);
        assertEquals(3, q.affectedRows());
        assertEquals(0, q.responseSize());
    }

    @Test
    void failure() {
        ServerQuery q = new ServerQuery("SELECT broken");
        db.fail("Unknown column 'broken'");
        assertTrue(q.failed());
        assertTrue(q.completed());
        assertEquals("Unknown column 'broken'", q.error());
        ServerQuery n = new ServerQuery("SELECT broken");
        db.fail(null);
        assertEquals("query failed", n.error());
    }

    @Test
    void doneRunsOnceWithTheResult() {
        List<String> seen = new ArrayList<>();
        new ServerQuery("SELECT 1") {
            public void done() { seen.add(value("x")); }
        };
        db.answer(new String[]{"x"}, new String[]{"1"});
        assertEquals(List.of("1"), seen);
    }

    @Test
    void utilitiesTrackPendingQueriesAndGetServerAction() {
        Util u = new Util();
        ServerQuery q = new ServerQuery(u, "SELECT 1");
        assertEquals(List.of(q), u.pendingRequests());
        db.answer(new String[]{"x"}, new String[]{"1"});
        assertTrue(u.pendingRequests().isEmpty());
        assertEquals(List.of(q), u.actions);
        assertSame(u, q.util());
        assertSame(u, q.getUtil());
        assertTrue(u.readyRequests().isEmpty());
        u.pop();
        assertEquals("things", u.getTable());
        u.setTable("other");
        assertEquals("other", u.getTable());
    }

    @Test
    void everyConstructorQueuesItsStatement() {
        Util u = new Util();
        Server s = start(new TCP(freePort()));
        try (RawClient client = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            ServerConnection c = s.getConnections().get(0);
            ServerQuery a = new ServerQuery(u, c, "SELECT ?", 1);
            assertSame(c, a.fromConnection());
            assertSame(s, a.fromServer(), "the connection's server");
            ServerQuery b = new ServerQuery(c, "SELECT ?", 2);
            assertSame(c, b.fromConnection());
            new ServerQuery(a, c, "S3");
            new ServerQuery(u, c, "S4");
            new ServerQuery(u, "S5");
            ServerQuery t = new ServerQuery(u, c, ServerQuery.LOGIN_REQUEST, "S6");
            assertEquals(ServerQuery.LOGIN_REQUEST, t.type());
            assertSame(s, t.fromServer());
            ServerQuery x = new ServerQuery(u, s, c, ServerQuery.REGISTER_REQUEST, "S7", "payload", new String[]{"a", "b", "c", "d", "e", "f"});
            assertEquals("payload", x.getPayload());
            assertEquals("b", x.getExtraData(1));
            assertEquals("e", x.getExtraData(4));
            assertEquals("", x.getExtraData(5));
            assertEquals("", x.getExtraData(-1));
            x.setExtraData(0, "z");
            x.setExtraData(9, "ignored");
            assertEquals("z", x.getExtraData(0));
            x.setPayload("p2");
            assertEquals("p2", x.getPayload());
            new ServerQuery(u, s, c, ServerQuery.CHECK_FOR_USER, "S8");
            new ServerQuery(u, s, c, 1, "S9", "p");
            new ServerQuery((DatabaseUtility) null, (ServerConnection) null, "S10");
            assertEquals(10, db.queries.size());
            assertEquals("S9", db.queries.get(8).contents());
            assertEquals("null", x.getReturnValue());
            x.setReturnValue("r");
            assertEquals("r", x.getReturnValue());
            x.finish("ignored");
            x.appendResponse("ignored");
            x.close();
            assertTrue(client.closedWithin(2000), "close() disconnects the connection the query was for");
        }
    }

    @Test
    void sendHttpAnswersTheWaitingRequest() {
        HTTP h = new HTTP(freePort()) {
            @Override public com.server.web.Response handle(ServerConnection c, com.server.web.Request req) {
                ServerQuery q = new ServerQuery(c, "SELECT name FROM users");
                q.addCookie(new Cookie("seen", "1"));
                return com.server.web.Response.DEFERRED;
            }
        };
        Server s = start(h);
        Thread answer = new Thread(() -> {
            com.testkit.TestKit.await(() -> !db.queries.isEmpty(), 2000, "the query");
            ServerQuery q = db.queries.get(0).getAttachedServerQuery();
            db.answer(new String[]{"name"}, new String[]{"kane"});
            q.sendHTTP("<p>" + q.value("name") + "</p>");
        });
        answer.start();
        Http.Reply r = Http.get(s.getPort(), "/list");
        assertEquals("<p>kane</p>", r.text());
        assertEquals("seen=1; Path=/; SameSite=Lax", r.header("Set-Cookie"));
        new ServerQuery("SELECT 1").sendHTTP("no connection: nothing happens");
    }

    @Test
    void sendHttpIgnoresNonHttpConnections() {
        Server s = start(new TCP(freePort()));
        try (RawClient client = new RawClient(s.getPort())) {
            await(() -> s.numConnections() == 1, 2000, "connection");
            new ServerQuery(s.getConnections().get(0), "SELECT 1").sendHTTP("x");
            assertTrue(client.silentFor(200));
        }
    }

    @Test
    void htmlTableFromASelect() {
        Util u = new Util();
        ServerQuery q = u.select_html_table(new String[]{"id", "name"});
        assertEquals("SELECT id,name FROM things", db.lastSql());
        db.answer(new String[]{"id", "name"}, new String[]{"1", "a<b"}, new String[]{"2", null});
        assertEquals("<table><tr><th>id</th><th>name</th></tr><tr><th>1</th><th>a<b</th></tr><tr><th>2</th><th>-</th></tr></table>", q.getReturnValue());
    }

    @Test
    void htmlTableWithConditions() {
        Util u = new Util();
        u.select_html_table(new String[]{"id"}, new String[]{"status"}, new String[]{"'open'"});
        assertEquals("SELECT id FROM things WHERE status='open';", db.lastSql());
        u.select_html_table(new String[]{"id"}, new String[]{"a", "b"}, new String[]{"1"});
        assertEquals("SELECT id FROM things", db.lastSql(), "mismatched conditions are left off");
        u.select_html_table(new String[]{"id"}, new String[]{""}, new String[]{""});
        assertEquals("SELECT id FROM things", db.lastSql());
    }

    @Test
    void quickFunctionsBuildStatements() {
        DBFunctions f = new DBFunctions();
        f.createTable("t", "a INT");
        assertEquals("create table if not exists t(a INT)", db.lastSql());
        f.updateTable("t", "a=1", "a=0");
        assertEquals("update t set a=1 where a=0", db.lastSql());
        f.insertRecord("t", "1");
        assertEquals("insert into t values(1)", db.lastSql());
        db.changed(1); // their callbacks do nothing
        f.serverAction(null);
    }
}
