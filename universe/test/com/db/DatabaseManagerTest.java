package com.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.testkit.JBendExtension;

/** Configuration of the database manager. Needs no database. */
@ExtendWith(JBendExtension.class)
class DatabaseManagerTest {

    private static DatabaseManager dsn(String s) {
        DatabaseManager m = new DatabaseManager();
        assertTrue(m.setDSN(s), s);
        return m;
    }

    @Test
    void defaults() {
        DatabaseManager m = new DatabaseManager();
        assertEquals("127.0.0.1", m.getURL());
        assertEquals(3306, m.getPort());
        assertEquals("jbend", m.getDatabaseName());
        assertEquals("root", m.getDatabaseUser());
        assertEquals("jbend_", m.getTablePrefix());
        assertFalse(m.isConnected());
        assertEquals(0, m.pending());
        assertEquals(0, m.queriesRun());
        assertEquals(0, m.queryErrors());
        assertTrue(m.getFullURL().startsWith("jdbc:mysql://127.0.0.1:3306/jbend?useSSL=false"));
    }

    @Test
    void goStyleDsn() {
        DatabaseManager m = dsn("kane:s3cret@tcp(db.example.com:3307)/game");
        assertEquals("kane", m.getDatabaseUser());
        assertEquals("db.example.com", m.getURL());
        assertEquals(3307, m.getPort());
        assertEquals("game", m.getDatabaseName());
        assertEquals("jdbc:mysql://db.example.com:3307/game?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&useUnicode=true&serverTimezone=UTC", m.getFullURL());
    }

    @Test
    void goStyleDsnVariants() {
        DatabaseManager m = dsn("user@tcp(host)/db?parseTime=true");
        assertEquals("user", m.getDatabaseUser());
        assertEquals("host", m.getURL());
        assertEquals(3306, m.getPort(), "port defaults");
        assertEquals("db", m.getDatabaseName(), "driver options after ? are ignored");
        DatabaseManager n = dsn("  u:p:with:colons@tcp(h:1)/d  ");
        assertEquals("u", n.getDatabaseUser());
        assertEquals("d", n.getDatabaseName());
        assertEquals(1, n.getPort());
    }

    @Test
    void urlStyleDsn() {
        DatabaseManager m = dsn("mysql://app:pw@10.0.0.2:3308/shop");
        assertEquals("app", m.getDatabaseUser());
        assertEquals("10.0.0.2", m.getURL());
        assertEquals(3308, m.getPort());
        assertEquals("shop", m.getDatabaseName());
        assertEquals("shop", dsn("jdbc:mariadb://h/shop?x=1").getDatabaseName());
        DatabaseManager anon = dsn("mysql://h/d");
        assertEquals("root", anon.getDatabaseUser(), "no user: the default stays");
    }

    @Test
    void passwordWithSpecialCharacters() {
        DatabaseManager m = dsn("mysql://u:p%40ss;w0rd@h:1/d");
        assertEquals("u", m.getDatabaseUser());
        assertEquals("h", m.getURL());
    }

    @Test
    void unreadableDsns() {
        DatabaseManager m = new DatabaseManager();
        assertFalse(m.setDSN(null));
        assertFalse(m.setDSN(""));
        assertFalse(m.setDSN("just-a-word"));
        assertFalse(m.setDSN("postgres://u@h/d"));
        assertEquals("127.0.0.1", m.getURL(), "nothing changes on failure");
    }

    @Test
    void hostAndPortSetters() {
        DatabaseManager m = new DatabaseManager();
        m.setDatabaseURL("db:3310", -1);
        assertEquals("db", m.getURL());
        assertEquals(3310, m.getPort());
        m.setDatabaseURL("other", 4000);
        assertEquals("other", m.getURL());
        assertEquals(4000, m.getPort());
        m.setDatabaseURL("x:notaport", -1);
        assertEquals("x", m.getURL());
        assertEquals(4000, m.getPort(), "a bad port keeps the old one");
        m.setDatabaseURL(null, 5);
        assertEquals("x", m.getURL());
        assertEquals(5, m.getPort());
        m.setDB_url("legacy:9");
        m.setDB_name("n");
        m.setDB_user("u");
        m.setDB_pass("p");
        assertEquals("legacy", m.getURL());
        assertEquals("n", m.getDatabaseName());
        assertEquals("u", m.getDatabaseUser());
        m.setCurrentDatabase("other_db");
        assertEquals("other_db", m.getDatabaseName());
    }

    @Test
    void credentials() {
        DatabaseManager m = new DatabaseManager();
        m.setLoginCredentials("me", null);
        assertEquals("me", m.getDatabaseUser());
        m.setLoginCredentials(null, "pw");
        assertEquals("me", m.getDatabaseUser());
    }

    @Test
    void tablePrefixIsSanitised() {
        DatabaseManager m = new DatabaseManager();
        assertEquals("jbend_users", m.table("users"));
        m.setTablePrefix("my-app; DROP TABLE x;--");
        assertEquals("myappDROPTABLEx", m.getTablePrefix());
        m.setTablePrefix(null);
        assertEquals("", m.getTablePrefix());
        assertEquals("users", m.table("users"));
    }

    @Test
    void queriesWaitInTheQueue() {
        DatabaseManager m = new DatabaseManager();
        m.query(null, "SELECT 1");
        m.query(new Query(null, "SELECT 2"));
        assertEquals(2, m.pending());
        DatabaseManager.wakeUp();
        assertTrue(m.quickFunctions() != null);
    }

    @Test
    void legacyResponseValues() {
        assertEquals("1", DatabaseManager.getValue("a=1,b=2", "a"));
        assertEquals("2", DatabaseManager.getValue("a=1,b=2", "b"));
        assertEquals("x=y", DatabaseManager.getValue("a=x=y", "a"));
        assertNull(DatabaseManager.getValue("a=1", "c"));
        assertNull(DatabaseManager.getValue(null, "a"));
        assertNull(DatabaseManager.getValue("=1", ""));
    }

    @Test
    void queryCarriesItsParameters() {
        Query q = new Query(null, "SELECT ?");
        assertEquals(0, q.params().length);
        q.setParams(new Object[]{1, "a"});
        assertEquals(2, q.params().length);
        q.setParams(null);
        assertEquals(0, q.params().length);
        assertEquals("SELECT ?", q.contents());
        assertNull(q.from());
        assertNull(q.getAttachedServerQuery());
        assertFalse(q.logResults());
        q.setLog(true);
        assertTrue(q.logResults());
        new DatabaseLock();
    }
}
