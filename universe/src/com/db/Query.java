package com.db;

import com.server.entity.ServerConnection;

/**
 * One SQL statement waiting in the {@link DatabaseManager}'s queue, with the
 * values for its {@code ?} placeholders and the {@link ServerQuery} to notify
 * when it has run.
 */
public class Query {

    private final ServerConnection from;
    private final String query;
    private Object[] params = new Object[0];
    private ServerQuery partOf;
    private boolean logResults;

    public Query(ServerConnection c, String q) {
        this(c, null, q);
    }

    public Query(ServerConnection c, ServerQuery p, String q) {
        from = c;
        query = q;
        partOf = p;
    }

    public ServerConnection from() { return from; }
    public String contents() { return query; }
    public Object[] params() { return params; }
    public void setParams(Object[] p) { params = p == null ? new Object[0] : p; }
    public ServerQuery getAttachedServerQuery() { return partOf; }
    public void attachToServerQuery(ServerQuery sq) { partOf = sq; }
    public void setLog(boolean b) { logResults = b; }
    public boolean logResults() { return logResults; }
}
