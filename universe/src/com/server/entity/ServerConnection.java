package com.server.entity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;

import com.server.Server;
import com.server.protocol.WebSocket;
import com.server.web.Cookie;

/**
 * One client connected to a {@link Server}.
 *
 * <p>Application code mostly uses three things: {@link #sendMessage(String)},
 * {@link #disconnect()}, and the attribute map ({@link #set} / {@link #get}),
 * which is where a protocol or a game keeps per-connection state such as the
 * logged-in user.</p>
 */
public class ServerConnection {

    private final Server serverOf;
    private final SocketChannel channel;
    private final Socket socket;
    private final String ip;
    private final int port;
    private final long connectedAt;
    private SelectionKey key;

    private int connectionID = -1;
    private int state;
    private boolean needsReply;
    private boolean isWelcome;
    private String name = "";
    private ArrayList<Cookie> cookies = new ArrayList<>();
    private final HashMap<String, Object> attributes = new HashMap<>();

    // bytes received but not yet a complete message; owned by the protocol
    private final ByteArrayOutputStream inbound = new ByteArrayOutputStream();

    // outgoing bytes waiting for the socket
    private final ArrayDeque<ByteBuffer> outbound = new ArrayDeque<>();
    private final Object writeLock = new Object();
    private long queuedBytes;
    private volatile boolean closing, closed;
    private long closingSince;

    private boolean ping;
    private long ttr, nextPing;
    private String pong = "";
    private long lastActivity;
    private long bytesIn, bytesOut;

    public ServerConnection(Server of, SocketChannel ch) {
        serverOf = of;
        channel = ch;
        socket = ch.socket();
        ip = socket.getInetAddress().getHostAddress();
        port = socket.getPort();
        connectedAt = lastActivity = System.currentTimeMillis();
    }

    // ------------------------------------------------------------ messaging

    /** Send a message the way this connection's protocol sends messages (framed for WebSocket, raw for TCP). */
    public void sendMessage(String s) {
        serverOf.getAPI().sendMessage(this, s);
    }

    public void sendText(String s) {
        serverOf.getAPI().sendText(this, s);
    }

    /** Send raw bytes, with no framing. */
    public void sendBytes(byte[] b) {
        serverOf.send(this, b);
    }

    /** Close after everything already queued has been written. */
    public void disconnect() {
        serverOf.dropConnection(this);
    }

    public void disconnect(Server s) {
        serverOf.dropConnection(this);
    }

    /** Close right now, discarding anything unsent. */
    public void kill() {
        serverOf.dropNow(this);
    }

    public void pong(String dat) {
        serverOf.pong(this, dat);
    }

    // -------------------------------------------------- per-connection state

    /** Attach a value to this connection, for example the player it belongs to. */
    public void set(String key, Object value) {
        synchronized (attributes) {
            if (value == null)
                attributes.remove(key);
            else
                attributes.put(key, value);
        }
    }

    public Object get(String key) {
        synchronized (attributes) {
            return attributes.get(key);
        }
    }

    public String getString(String key) {
        Object o = get(key);
        return o == null ? null : o.toString();
    }

    public boolean has(String key) {
        return get(key) != null;
    }

    /** The account this connection is logged in as, or null. Set by HTTP sessions and by WebSocket logins. */
    public String getUser() {
        return getString("user");
    }

    public void setUser(String user) {
        set("user", user);
    }

    public String getCookie(String x) {
        for (Cookie c : cookies)
            if (c.field().equals(x))
                return c.value();
        return null;
    }

    public ArrayList<Cookie> getCookies() { return cookies; }
    public void setCookies(ArrayList<Cookie> c) { cookies = c == null ? new ArrayList<Cookie>() : c; }

    // ------------------------------------------- used by Server and Protocol

    /** Bytes received so far that don't yet make a whole message. Protocols append to and consume from this. */
    public ByteArrayOutputStream inbound() { return inbound; }

    public Object writeLock() { return writeLock; }

    /** Server use only; hold {@link #writeLock()}. */
    public void queue(ByteBuffer b) {
        outbound.addLast(b);
        queuedBytes += b.remaining();
    }

    public long queuedBytes() { return queuedBytes; }

    /** Server use only; hold {@link #writeLock()}. Returns true when nothing is left to write. */
    public boolean writeQueued() throws IOException {
        while (!outbound.isEmpty()) {
            ByteBuffer b = outbound.peekFirst();
            int n = channel.write(b);
            queuedBytes -= n;
            bytesOut += n;
            if (b.hasRemaining())
                return false; // socket is full; the server will call again when it drains
            outbound.removeFirst();
        }
        return true;
    }

    public void setClosing() {
        if (!closing) {
            closing = true;
            closingSince = System.currentTimeMillis();
        }
    }

    public boolean isClosing() { return closing; }
    public long closingSince() { return closingSince; }
    public void markClosed() { closed = true; }
    /** True once the connection has been dropped. Sends to a closed connection are ignored. */
    public boolean isClosed() { return closed; }
    public void touch() { lastActivity = System.currentTimeMillis(); }
    public void countIn(int n) { bytesIn += n; }
    public SelectionKey getKey() { return key; }
    public void setKey(SelectionKey k) { key = k; }
    public SocketChannel getChannel() { return channel; }

    // ------------------------------------------------------------- accessors

    public Socket getSocket() { return socket; }
    public Server getServer() { return serverOf; }
    public int getConnectionID() { return connectionID; }
    public void setConnectionID(int id) { connectionID = id; }
    /** The address the socket connected from. Behind a reverse proxy this is the proxy; see {@link #getClientIP()}. */
    public String getIP() { return ip; }
    /** The visitor's address: the forwarded address when a trusted proxy supplied one, otherwise {@link #getIP()}. */
    public String getClientIP() {
        String f = getString("forwarded-for");
        return f == null ? ip : f;
    }
    public int getPort() { return port; }
    public int getState() { return state; }
    public void setState(int s) { state = s; }
    public boolean isActive() { return state == WebSocket.ACTIVE; }
    public boolean needsReply() { return needsReply; }
    public void setNeedsReply(boolean b) { needsReply = b; }
    public String getName() { return name; }
    public void setName(String n) { name = n; }
    public boolean isWelcome() { return isWelcome; }
    public void setWelcome(boolean b) { isWelcome = b; }
    public long connectedAt() { return connectedAt; }
    public long lastActivity() { return lastActivity; }
    public long idleMillis() { return System.currentTimeMillis() - lastActivity; }

    public void setPing(boolean b) { ping = b; }
    public boolean getPing() { return ping; }
    public void setTTR(long r) { ttr = r; }
    public long getTTR() { return ttr; }
    public void setPong(String s) { pong = s; }
    public String getPong() { return pong; }
    public void setNextPing(long l) { nextPing = l; }
    public long getNextPing() { return nextPing; }

    @Override
    public String toString() {
        long secs = (System.currentTimeMillis() - connectedAt) / 1000;
        String who = getUser() != null ? " user=" + getUser() : (name.isEmpty() ? "" : " name=" + name);
        return "[" + connectionID + "] " + getClientIP() + ":" + port + who + " up " + secs + "s, in " + bytesIn + "B, out " + bytesOut + "B";
    }

    public String toShortString() {
        return "[" + connectionID + "] " + getClientIP() + (getUser() != null ? " (" + getUser() + ")" : "");
    }
}
