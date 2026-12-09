package com.testkit;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.Main;
import com.db.DatabaseManager;
import com.db.ServerQuery;

/**
 * The test database. Tests that need MySQL or MariaDB call {@link #start()},
 * which skips them unless {@code JBEND_TEST_DSN} is set, and otherwise gives
 * the current launcher a running {@link DatabaseManager} connected to it.
 */
public final class TestDB {

    public static final String ENV = "JBEND_TEST_DSN";

    private static boolean unreachable; // once one test can't connect, the rest fail at once instead of waiting

    private TestDB() { }

    public static String dsn() {
        return System.getenv(ENV);
    }

    public static boolean available() {
        String d = dsn();
        return d != null && !d.isEmpty();
    }

    /** Skip the calling test unless a test database is configured. */
    public static void assume() {
        assumeTrue(available(), ENV + " is not set; skipping a test that needs MySQL or MariaDB");
    }

    /** A connected database manager, registered with the current launcher, running on its own thread. */
    public static DatabaseManager start() {
        return start("jbendtest_");
    }

    public static DatabaseManager start(String tablePrefix) {
        assume();
        DatabaseManager m = new DatabaseManager();
        if (!m.setDSN(dsn()))
            throw new AssertionError(ENV + " is not a connection string JBend understands: " + dsn());
        m.setTablePrefix(tablePrefix);
        Main.launcher.loadThread(m, "DatabaseManager");
        Main.launcher.startThreads(); // started by the launcher, as in an application
        if (unreachable)
            throw new AssertionError("The test database was unreachable earlier in this run");
        // the first connection can take a moment while a CI database container warms up;
        // a queued statement makes the manager try again (at most every 3 seconds)
        long end = System.currentTimeMillis() + 60000;
        while (!m.isConnected() && System.currentTimeMillis() < end) {
            TestKit.sleep(200);
            if (!m.isConnected() && m.pending() == 0)
                m.query(new com.db.Query(null, "SELECT 1"));
        }
        if (!m.isConnected()) {
            unreachable = true;
            throw new AssertionError("Could not connect to the test database at " + m.getURL() + ":" + m.getPort());
        }
        return m;
    }

    /** Run a statement and wait for it. Fails the test if it doesn't finish in 10 seconds. */
    public static ServerQuery run(String sql, Object... params) {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<ServerQuery> ref = new AtomicReference<>();
        ServerQuery q = new ServerQuery(sql, params) {
            public void done() {
                ref.set(this);
                done.countDown();
            }
        };
        await(done);
        return q;
    }

    /** Wait for everything queued so far to have run. */
    public static void drain() {
        run("SELECT 1");
    }

    public static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS))
                throw new AssertionError("Database work did not finish within 10 seconds");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Drop every table whose name starts with {@code prefix}. */
    public static void dropTables(String prefix) {
        ServerQuery q = run("SELECT table_name AS t FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name LIKE ?", prefix + "%");
        for (String[] row : q.response_getValues())
            run("DROP TABLE IF EXISTS `" + row[0] + "`");
    }
}
