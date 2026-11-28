package com.db;

import java.util.ArrayList;
import java.util.List;

import com.Main;
import com.console.Console;
import com.server.Server;
import com.server.entity.ServerConnection;
import com.server.protocol.HTTP;
import com.server.web.Cookie;
import com.server.web.Response;

/**
 * A database query with its follow-up code attached. Creating one queues the
 * SQL; when the database thread has run it, {@link #done()} is called with the
 * result available. Queries started inside {@code done()} chain naturally:
 *
 * <pre>
 * new ServerQuery(this, c, "SELECT x, y FROM players WHERE username = ?", name) {
 *     public void done() {
 *         if (failed()) { c.sendMessage("error"); return; }
 *         if (responseSize() == 0) { c.sendMessage("no such player"); return; }
 *         c.sendMessage("pos:" + value(0, "x") + "," + value(0, "y"));
 *     }
 * };
 * </pre>
 *
 * <p>Always pass values as {@code ?} parameters. Never build SQL by joining
 * strings that came from a client.</p>
 *
 * <p>{@code done()} runs on the database thread. Sending to connections from
 * there is fine. Game state shared with another thread needs the usual care.</p>
 */
public class ServerQuery {

    public static final int REGISTER_REQUEST = 132;
    public static final int LOGIN_REQUEST = 332;
    public static final int CHECK_FOR_USER = 240;

    private Server fromServer;
    private int type = -1;
    private DatabaseUtility util;
    private Query query;
    private String payload = "";
    private final String[] extra_data = {"", "", "", "", ""};
    private final ArrayList<Cookie> outgoingCookies = new ArrayList<>();
    private String returnValue = "null";

    private String[] columns = new String[0];
    private List<String[]> rows = new ArrayList<>();
    private int affectedRows;
    private String error;
    private boolean completed;

    // ---------------------------------------------------------- constructors

    /** Run {@code sql} with {@code params} bound to its {@code ?} placeholders, on behalf of a connection. */
    public ServerQuery(DatabaseUtility U, ServerConnection c, String sql, Object... params) {
        init(U, c == null ? null : c.getServer(), c, -1, sql, "", null, params, false);
    }

    /** Run {@code sql} with {@code params} bound to its {@code ?} placeholders. */
    public ServerQuery(DatabaseUtility U, String sql, Object... params) {
        init(U, null, null, -1, sql, "", null, params, false);
    }

    /** As above, for code that has no {@link DatabaseUtility} of its own, such as an HTTP handler. */
    public ServerQuery(ServerConnection c, String sql, Object... params) {
        init(null, c == null ? null : c.getServer(), c, -1, sql, "", null, params, false);
    }

    /** Run {@code sql} with {@code params}, tied to no connection and no utility. */
    public ServerQuery(String sql, Object... params) {
        init(null, null, null, -1, sql, "", null, params, false);
    }

    public ServerQuery(ServerQuery S, ServerConnection c, String q) {
        init(S.util(), c == null ? null : c.getServer(), c, -1, q, "", null, null, false);
    }

    public ServerQuery(DatabaseUtility U, ServerConnection c, String q) {
        init(U, c == null ? null : c.getServer(), c, -1, q, "", null, null, false);
    }

    public ServerQuery(DatabaseUtility U, String q) {
        init(U, null, null, -1, q, "", null, null, false);
    }

    /** As {@link #ServerQuery(DatabaseUtility, String)}, optionally printing the statement and its rows to the console. */
    public ServerQuery(DatabaseUtility U, String q, boolean log) {
        init(U, null, null, -1, q, "", null, null, log);
    }

    public ServerQuery(DatabaseUtility U, ServerConnection c, int type, String q) {
        init(U, c == null ? null : c.getServer(), c, type, q, "", null, null, false);
    }

    public ServerQuery(DatabaseUtility U, Server s, ServerConnection c, int type, String q) {
        init(U, s, c, type, q, "", null, null, false);
    }

    public ServerQuery(DatabaseUtility U, Server s, ServerConnection c, int type, String q, String p) {
        init(U, s, c, type, q, p, null, null, false);
    }

    public ServerQuery(DatabaseUtility U, Server s, ServerConnection c, int type, String q, String p, String[] x) {
        init(U, s, c, type, q, p, x, null, false);
    }

    private void init(DatabaseUtility U, Server s, ServerConnection c, int type, String sql, String p, String[] x, Object[] params, boolean log) {
        util = U;
        fromServer = s;
        this.type = type;
        payload = p;
        if (x != null)
            for (int i = 0; i < x.length && i < 5; i++)
                extra_data[i] = x[i];
        query = new Query(c, this, sql);
        query.setParams(params);
        query.setLog(log);
        if (util != null)
            synchronized (util.pendingRequests()) { util.pendingRequests().add(this); }
        DatabaseManager db = Main.launcher == null ? null : Main.launcher.databaseManager();
        if (db == null) {
            Console.output("Database", "No dataserver is configured; query dropped: " + sql);
            return;
        }
        db.query(query);
    }

    // ------------------------------------------- called by DatabaseManager

    void complete(String[] cols, List<String[]> rws, int affected) {
        columns = cols;
        rows = rws;
        affectedRows = affected;
        finishUp();
    }

    void fail(String message) {
        error = message == null ? "query failed" : message;
        finishUp();
    }

    private void finishUp() {
        completed = true;
        if (util != null) {
            synchronized (util.pendingRequests()) { util.pendingRequests().remove(this); }
            util.serverAction(this);
        }
        done();
    }

    /** Kept for JBend 1.x subclasses that call it. */
    public void finish(String re) { }

    /** Override this: it runs once the query has finished, successfully or not. */
    public void done() { }

    // --------------------------------------------------------------- result

    /** True if the statement could not be run. {@link #error()} says why. */
    public boolean failed() { return error != null; }
    public String error() { return error; }
    public boolean completed() { return completed; }

    /** Number of rows a SELECT returned. */
    public int responseSize() { return rows.size(); }

    /** Number of rows an INSERT, UPDATE or DELETE changed. */
    public int affectedRows() { return affectedRows; }

    /** Column names of the result, in order. */
    public String[] response_getFields() { return columns; }

    /** Every row of the result as strings; NULL comes back as Java null. */
    public String[][] response_getValues() { return rows.toArray(new String[0][]); }

    /** The value of {@code field} in row {@code i}, or null if there is no such row or column. */
    public String value(int i, String field) {
        if (i < 0 || i >= rows.size())
            return null;
        for (int j = 0; j < columns.length; j++)
            if (columns[j].equalsIgnoreCase(field))
                return rows.get(i)[j];
        return null;
    }

    /** The value of {@code field} in the first row, or null. */
    public String value(String field) { return value(0, field); }

    /** The first column of the first row as a number, for {@code SELECT COUNT(*)} and the like. -1 if there is none. */
    public long count() {
        if (rows.isEmpty() || columns.length == 0 || rows.get(0)[0] == null)
            return -1;
        try {
            return Long.parseLong(rows.get(0)[0].trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** As {@link #value(int, String)}, but never null: a missing or NULL value is {@code "-"} (JBend 1.x behaviour). */
    public String responseParamValue(int i, String field) {
        String v = value(i, field);
        return (v == null || v.isEmpty()) ? "-" : v;
    }

    /** Index of the first row where {@code field} equals {@code val}, or -1. */
    public int responseIndex(String field, String val) {
        for (int i = 0; i < rows.size(); i++)
            if (val != null && val.equals(value(i, field)))
                return i;
        return -1;
    }

    public String[][] responseParams(int i) {
        if (i < 0 || i >= rows.size())
            return new String[][]{{"not"}, {"found"}};
        return new String[][]{columns, rows.get(i)};
    }

    /** JBend 1.x format: the last row as {@code col=value,col=value}; a bare number for {@code COUNT(*)}. Empty if no rows. */
    public String getResponse() {
        if (rows.isEmpty())
            return "";
        String[] row = rows.get(rows.size() - 1);
        StringBuilder b = new StringBuilder();
        for (int j = 0; j < columns.length; j++) {
            if (j > 0)
                b.append(',');
            b.append(columns[j]).append('=').append(row[j]);
        }
        String r = b.toString();
        return r.startsWith("COUNT(*)=") ? r.substring(9) : r;
    }

    /** JBend 1.x format: row {@code i} as {@code [col=value] [col=value] }. */
    public String getResponse(int i) {
        if (i < 0 || i >= rows.size())
            return null;
        StringBuilder b = new StringBuilder();
        for (int j = 0; j < columns.length; j++)
            b.append('[').append(columns[j]).append('=').append(rows.get(i)[j]).append("] ");
        return b.toString();
    }

    public ArrayList<String> getResponses() {
        ArrayList<String> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++)
            out.add(getResponse(i));
        return out;
    }

    public void appendResponse(String r) { }

    // ------------------------------------------------------------- context

    public int type() { return type; }
    public Server fromServer() { return fromServer; }
    /** The connection this query was made for, or null. */
    public ServerConnection fromConnection() { return query.from(); }
    public DatabaseUtility util() { return util; }
    public DatabaseUtility getUtil() { return util; }
    public String getPayload() { return payload; }
    public void setPayload(String p) { payload = p; }
    public String getExtraData(int i) { return (i < 0 || i >= 5) ? "" : extra_data[i]; }
    public void setExtraData(int i, String to) { if (i >= 0 && i < 5) extra_data[i] = to; }
    public void setReturnValue(String r) { returnValue = r; }
    public String getReturnValue() { return returnValue; }

    /** Add a cookie to the response {@link #sendHTTP} will send. */
    public void addCookie(Cookie c) { outgoingCookies.add(c); }

    /** Answer the HTTP request this query was made for with an HTML body, then close the connection. */
    public void sendHTTP(String body) {
        ServerConnection c = fromConnection();
        if (c == null || !(c.getServer().getAPI() instanceof HTTP))
            return;
        Response r = Response.html(body);
        for (Cookie co : outgoingCookies)
            r.cookie(co);
        ((HTTP) c.getServer().getAPI()).respond(c, r);
    }

    public void close() {
        if (fromConnection() != null)
            fromConnection().disconnect();
    }
}
