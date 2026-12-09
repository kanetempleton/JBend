package com.db;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.testkit.JBendExtension;
import com.testkit.TestDB;
import com.testkit.TestKit;

/** The database thread against a real MySQL or MariaDB. Runs when JBEND_TEST_DSN is set. */
@Tag("database")
@ExtendWith(JBendExtension.class)
class DatabaseIntegrationTest {

    private DatabaseManager db;

    @BeforeEach
    void connect() {
        db = TestDB.start();
        TestDB.dropTables("jbendtest_");
        TestDB.run("CREATE TABLE jbendtest_items (id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64), qty INT, note TEXT NULL)");
    }

    @Test
    void connectsAndReportsReady() {
        assertTrue(db.isConnected());
        assertTrue(JBendExtension.log().contains("[Database] Connected to "));
    }

    @Test
    void preparedParametersAndRows() {
        assertEquals(1, TestDB.run("INSERT INTO jbendtest_items (name, qty) VALUES (?, ?)", "apple", 3).affectedRows());
        TestDB.run("INSERT INTO jbendtest_items (name, qty, note) VALUES (?, ?, ?)", "pear", 5, "ripe");
        ServerQuery q = TestDB.run("SELECT id, name, qty, note AS remark FROM jbendtest_items ORDER BY id");
        assertFalse(q.failed());
        assertTrue(q.completed());
        assertEquals(2, q.responseSize());
        assertArrayEquals(new String[]{"id", "name", "qty", "remark"}, q.response_getFields(), "column labels, aliases included");
        assertEquals("apple", q.value(0, "name"));
        assertEquals("apple", q.value("NAME"), "column names match case-insensitively");
        assertEquals("5", q.value(1, "qty"));
        assertNull(q.value(0, "remark"), "SQL NULL is Java null");
        assertEquals("-", q.responseParamValue(0, "remark"));
        assertEquals("ripe", q.value(1, "remark"));
    }

    @Test
    void parametersAreNeverSql() {
        String evil = "x'); DROP TABLE jbendtest_items; --";
        TestDB.run("INSERT INTO jbendtest_items (name, qty) VALUES (?, ?)", evil, 1);
        ServerQuery q = TestDB.run("SELECT name FROM jbendtest_items WHERE name = ?", evil);
        assertEquals(evil, q.value("name"));
        assertEquals(1, TestDB.run("SELECT COUNT(*) FROM jbendtest_items").count(), "the table is still there");
    }

    @Test
    void unicodeRoundTrips() {
        TestDB.run("INSERT INTO jbendtest_items (name, qty) VALUES (?, 1)", "café üñî");
        assertEquals("café üñî", TestDB.run("SELECT name FROM jbendtest_items").value("name"));
    }

    @Test
    void updatesReportAffectedRows() {
        for (int i = 0; i < 4; i++)
            TestDB.run("INSERT INTO jbendtest_items (name, qty) VALUES (?, ?)", "n" + i, i);
        assertEquals(2, TestDB.run("UPDATE jbendtest_items SET qty = 0 WHERE qty >= ?", 2).affectedRows());
        assertEquals(4, TestDB.run("DELETE FROM jbendtest_items").affectedRows());
        assertEquals(0, TestDB.run("SELECT * FROM jbendtest_items").responseSize());
    }

    @Test
    void aBadStatementFailsWithItsMessage() {
        long before = db.queryErrors();
        ServerQuery q = TestDB.run("SELECT nope FROM jbendtest_items");
        assertTrue(q.failed());
        assertTrue(q.completed());
        assertTrue(q.error().toLowerCase().contains("nope"), q.error());
        assertEquals(0, q.responseSize());
        assertEquals(before + 1, db.queryErrors());
        assertTrue(JBendExtension.log().contains("Query failed:"));
        assertFalse(TestDB.run("SELECT 1").failed(), "the next query is fine");
    }

    @Test
    void queriesRunOneAtATimeInOrder() {
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(50);
        for (int i = 0; i < 50; i++) {
            final int n = i;
            new ServerQuery("INSERT INTO jbendtest_items (name, qty) VALUES (?, ?)", "q", n) {
                public void done() {
                    order.add(n);
                    done.countDown();
                }
            };
        }
        TestDB.await(done);
        for (int i = 0; i < 50; i++)
            assertEquals(i, order.get(i));
        ServerQuery q = TestDB.run("SELECT qty FROM jbendtest_items ORDER BY id");
        for (int i = 0; i < 50; i++)
            assertEquals(String.valueOf(i), q.value(i, "qty"));
    }

    @Test
    void queriesStartedInsideDoneChain() {
        CountDownLatch done = new CountDownLatch(1);
        final String[] got = new String[1];
        new ServerQuery("INSERT INTO jbendtest_items (name, qty) VALUES (?, ?)", "chained", 7) {
            public void done() {
                new ServerQuery("SELECT qty FROM jbendtest_items WHERE name = ?", "chained") {
                    public void done() {
                        got[0] = value("qty");
                        done.countDown();
                    }
                };
            }
        };
        TestDB.await(done);
        assertEquals("7", got[0]);
    }

    @Test
    void aThrowingCallbackDoesNotKillTheDatabaseThread() {
        new ServerQuery("SELECT 1") {
            public void done() {
                throw new IllegalStateException("callback bug");
            }
        };
        assertFalse(TestDB.run("SELECT 1").failed());
        assertTrue(JBendExtension.log().contains("Error in query callback: java.lang.IllegalStateException: callback bug"));
    }

    @Test
    void reconnectsWhenTheConnectionIsKilled() {
        String id = TestDB.run("SELECT CONNECTION_ID() AS id").value("id");
        // a second connection kills the first, as a database restart or wait_timeout would
        try (java.sql.Connection other = java.sql.DriverManager.getConnection(db.getFullURL(), db.getDatabaseUser(), password())) {
            other.createStatement().execute("KILL " + id);
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
        ServerQuery q = TestDB.run("SELECT COUNT(*) FROM jbendtest_items");
        assertFalse(q.failed(), "the query after the kill is retried on a new connection: " + q.error());
        assertEquals(0, q.count());
        assertTrue(db.isConnected());
        assertTrue(!id.equals(TestDB.run("SELECT CONNECTION_ID() AS id").value("id")));
    }

    @Test
    void resetConnectionReconnectsBeforeTheNextQuery() {
        String id = TestDB.run("SELECT CONNECTION_ID() AS id").value("id");
        db.resetConnection();
        assertTrue(!id.equals(TestDB.run("SELECT CONNECTION_ID() AS id").value("id")));
        db.disconnectFromDatabase();
        assertFalse(TestDB.run("SELECT 1").failed());
    }

    @Test
    void failsCleanlyWhenTheDatabaseIsUnreachable() {
        DatabaseManager dead = new DatabaseManager();
        dead.setDSN("root:x@tcp(127.0.0.1:" + TestKit.freePort() + ")/nothing");
        CountDownLatch done = new CountDownLatch(1);
        final ServerQuery[] got = new ServerQuery[1];
        com.Main.launcher = new com.Launcher();
        com.Main.launcher.loadThread(dead, "DatabaseManager");
        com.Main.launcher.startThreads();
        new ServerQuery("SELECT 1") {
            public void done() {
                got[0] = this;
                done.countDown();
            }
        };
        TestDB.await(done);
        assertTrue(got[0].failed());
        assertEquals("not connected to the database", got[0].error());
        assertFalse(dead.isConnected());
        assertTrue(JBendExtension.log().contains("Starting anyway. Queries will fail until the database is reachable."));
    }

    @Test
    void loggedQueriesPrintTheirRows() {
        TestDB.run("INSERT INTO jbendtest_items (name, qty) VALUES ('logged', 1)");
        CountDownLatch done = new CountDownLatch(1);
        new ServerQuery((DatabaseUtility) null, "SELECT name, qty FROM jbendtest_items", true) {
            public void done() { done.countDown(); }
        };
        TestDB.await(done);
        assertTrue(JBendExtension.log().contains("[Database] Query: SELECT name, qty FROM jbendtest_items"));
        assertTrue(JBendExtension.log().contains("[Database] Row: logged, 1"));
    }

    @Test
    void consoleStyleQueryHasNoCallback() {
        db.query(null, "INSERT INTO jbendtest_items (name, qty) VALUES ('from console', 1)");
        assertEquals(1, TestDB.run("SELECT COUNT(*) FROM jbendtest_items").count());
    }

    private static String password() {
        String dsn = TestDB.dsn();
        int at = dsn.lastIndexOf('@');
        String userPass = dsn.substring(dsn.indexOf("://") >= 0 ? dsn.indexOf("://") + 3 : 0, at);
        int colon = userPass.indexOf(':');
        return colon < 0 ? "" : userPass.substring(colon + 1);
    }
}
