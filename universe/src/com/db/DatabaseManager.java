package com.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.Main;
import com.console.Console;
import com.server.entity.ServerConnection;

/**
 * The database thread. Every query in a JBend application goes through one
 * queue and runs on this one thread, in order, so the network threads never
 * wait on MySQL and results come back as callbacks ({@link ServerQuery#done()}).
 *
 * <p>Statements are prepared, with values bound to {@code ?} placeholders. The
 * connection is checked before use and reopened if the database went away, so
 * a MySQL restart or an idle timeout doesn't need a JBend restart.</p>
 *
 * <p>Works with MySQL and MariaDB through the bundled Connector/J.</p>
 */
public class DatabaseManager implements Runnable {

    private String dburl = "127.0.0.1", dbname = "jbend", dbuser = "root", dbpass = "";
    private int dbport = 3306;
    private String params = "useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&useUnicode=true&serverTimezone=UTC";
    private String tablePrefix = "jbend_";

    private Connection connection;
    private final LinkedBlockingQueue<Query> queue = new LinkedBlockingQueue<>();
    private final DBFunctions quickFunctions = new DBFunctions();
    private volatile boolean reconnect;
    private long lastUsed, lastConnectAttempt;
    private long queriesRun, queryErrors;
    private boolean announced;

    public boolean awake;

    public DatabaseManager() { }

    public void run() {
        connect();
        announced = true;
        Main.launcher.nextStage(); // the servers start whether or not the database is up
        while (true) {
            Query q;
            try {
                awake = false;
                q = queue.take();
                awake = true;
            } catch (InterruptedException e) {
                return;
            }
            try {
                doQuery(q);
            } catch (Throwable t) { // a failing callback must not kill the database thread
                Console.output("Database", "Error in query callback: " + t);
                t.printStackTrace();
            }
        }
    }

    // --------------------------------------------------------------- queue

    /** Queue a statement with no callback. */
    public void query(ServerConnection c, String q) {
        Query Q = new Query(c, q);
        Q.setLog(true);
        queue.add(Q);
    }

    /** Queue a statement. Its {@link ServerQuery}, if any, is told when it has run. */
    public void query(Query Q) {
        queue.add(Q);
    }

    /** Statements waiting to run. */
    public int pending() { return queue.size(); }
    public long queriesRun() { return queriesRun; }
    public long queryErrors() { return queryErrors; }

    /** Kept for JBend 1.x code; the queue wakes the thread by itself now. */
    public static void wakeUp() { }

    // ----------------------------------------------------------- execution

    private boolean ensureConnected() {
        long now = System.currentTimeMillis();
        boolean asked = false; // a reconnect someone asked for happens now, not after the retry delay
        try {
            if (reconnect) {
                reconnect = false;
                asked = true;
                disconnect();
            }
            if (connection != null && now - lastUsed > 30000 && !connection.isValid(2))
                disconnect();
        } catch (SQLException e) {
            connection = null;
        }
        if (connection == null && (asked || now - lastConnectAttempt >= 3000))
            connect();
        return connection != null;
    }

    private void doQuery(Query Q) {
        ServerQuery sq = Q.getAttachedServerQuery();
        String sql = Q.contents();
        if (!ensureConnected()) {
            queryErrors++;
            if (sq != null)
                sq.fail("not connected to the database");
            return;
        }
        if (Q.logResults())
            Console.output("Database", "Query: " + sql);
        queriesRun++;
        for (int attempt = 0; ; attempt++) {
            try (PreparedStatement s = connection.prepareStatement(sql)) {
                Object[] p = Q.params();
                for (int i = 0; i < p.length; i++)
                    s.setObject(i + 1, p[i]);
                boolean hasRows = s.execute();
                lastUsed = System.currentTimeMillis();
                String[] cols = new String[0];
                List<String[]> rows = new ArrayList<>();
                int affected = 0;
                if (hasRows) {
                    try (ResultSet rs = s.getResultSet()) {
                        ResultSetMetaData md = rs.getMetaData();
                        cols = new String[md.getColumnCount()];
                        for (int i = 0; i < cols.length; i++)
                            cols[i] = md.getColumnLabel(i + 1);
                        while (rs.next()) {
                            String[] row = new String[cols.length];
                            for (int i = 0; i < cols.length; i++)
                                row[i] = rs.getString(i + 1);
                            rows.add(row);
                            if (Q.logResults())
                                Console.output("Database", "Row: " + String.join(", ", row));
                        }
                    }
                } else {
                    affected = s.getUpdateCount();
                }
                if (sq != null)
                    sq.complete(cols, rows, affected);
                return;
            } catch (SQLException e) {
                // a dropped connection shows up as SQL state 08xxx: reconnect and try once more
                boolean lost = e.getSQLState() != null && e.getSQLState().startsWith("08");
                if (lost && attempt == 0) {
                    disconnect();
                    connect();
                    if (connection != null)
                        continue;
                }
                queryErrors++;
                Console.output("Database", "Query failed: " + e.getMessage() + "  [" + sql + "]");
                if (sq != null)
                    sq.fail(e.getMessage());
                return;
            }
        }
    }

    // ---------------------------------------------------------- connection

    private void connect() {
        lastConnectAttempt = System.currentTimeMillis();
        try {
            DriverManager.setLoginTimeout(5);
            connection = DriverManager.getConnection(getFullURL(), dbuser, dbpass);
            lastUsed = System.currentTimeMillis();
            Console.output("Database", "Connected to " + dbname + " at " + dburl + ":" + dbport + " as " + dbuser);
        } catch (SQLException e) {
            connection = null;
            Console.output("Database", "Could not connect to " + dbname + " at " + dburl + ":" + dbport + ": " + e.getMessage());
            if (!announced)
                Console.output("Database", "Starting anyway. Queries will fail until the database is reachable.");
        }
    }

    private void disconnect() {
        if (connection == null)
            return;
        try {
            connection.close();
        } catch (SQLException e) { /* it was broken anyway */ }
        connection = null;
    }

    /** True if the last attempt to reach the database succeeded. */
    public boolean isConnected() { return connection != null; }

    public void connectToDatabase() { reconnect = true; queue.add(new Query(null, "SELECT 1")); }
    public void disconnectFromDatabase() { reconnect = true; }
    /** Close and reopen the connection before the next query. */
    public void resetConnection() { reconnect = true; }

    // -------------------------------------------------------------- config

    private static final Pattern GO_DSN = Pattern.compile("^([^:@/]*)(?::(.*))?@(?:tcp)?\\(?([^:()/]+)(?::(\\d+))?\\)?/([^?]+)(?:\\?(.*))?$");
    private static final Pattern URL_DSN = Pattern.compile("^(?:jdbc:)?(?:mysql|mariadb)://(?:([^:@/]*)(?::([^@]*))?@)?([^:/?]+)(?::(\\d+))?/([^?]+)(?:\\?(.*))?$");

    /**
     * Configure everything from one connection string. Both common shapes work:
     * <ul>
     * <li>{@code user:password@tcp(host:3306)/database} (the Go MySQL driver's format)</li>
     * <li>{@code mysql://user:password@host:3306/database}</li>
     * </ul>
     * Returns false if the string is neither.
     */
    public boolean setDSN(String dsn) {
        if (dsn == null)
            return false;
        dsn = dsn.trim();
        Matcher m = URL_DSN.matcher(dsn);
        if (!m.matches() && !dsn.contains("://")) // another scheme, like postgres://, is not a Go DSN either
            m = GO_DSN.matcher(dsn);
        if (!m.matches())
            return false;
        if (m.group(1) != null && !m.group(1).isEmpty())
            dbuser = m.group(1);
        if (m.group(2) != null)
            dbpass = m.group(2);
        dburl = m.group(3);
        if (m.group(4) != null)
            dbport = Integer.parseInt(m.group(4));
        dbname = m.group(5);
        return true;
    }

    public void setDatabaseURL(String host, int port) {
        if (host != null) {
            if (host.contains(":")) {
                String[] hp = host.split(":");
                dburl = hp[0];
                try { dbport = Integer.parseInt(hp[1]); } catch (NumberFormatException e) { /* keep the default */ }
            } else {
                dburl = host;
            }
        }
        if (port != -1)
            dbport = port;
    }

    public void setCurrentDatabase(String name) { dbname = name; reconnect = true; }

    public void setLoginCredentials(String user, String pass) {
        if (user != null)
            dbuser = user;
        if (pass != null)
            dbpass = pass;
    }

    public void setDB_url(String url) { setDatabaseURL(url, -1); }
    public void setDB_name(String name) { dbname = name; }
    public void setDB_user(String usr) { dbuser = usr; }
    public void setDB_pass(String pass) { dbpass = pass; }

    /**
     * Prefix for the tables JBend creates for itself (accounts, sessions, bans).
     * The default is {@code jbend_}, so JBend can share a database with another
     * application that already has a {@code users} table.
     */
    public void setTablePrefix(String p) { tablePrefix = p == null ? "" : p.replaceAll("[^A-Za-z0-9_]", ""); }
    public String getTablePrefix() { return tablePrefix; }
    /** The real name of one of JBend's own tables: {@code table("users")} is {@code jbend_users} by default. */
    public String table(String name) { return tablePrefix + name; }

    public String getFullURL() {
        return "jdbc:mysql://" + dburl + ":" + dbport + "/" + dbname + "?" + params;
    }

    public String getURL() { return dburl; }
    public String getDatabaseName() { return dbname; }
    public String getDatabaseUser() { return dbuser; }
    public int getPort() { return dbport; }
    public DBFunctions quickFunctions() { return quickFunctions; }

    /** Pull one value out of a JBend 1.x style response string ({@code a=1,b=2}). */
    public static String getValue(String s, String field) {
        if (s == null)
            return null;
        for (String part : s.split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(field))
                return part.substring(eq + 1);
        }
        return null;
    }
}
