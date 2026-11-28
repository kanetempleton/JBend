package com.server.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import com.server.Server;
import com.server.entity.ServerConnection;

/**
 * What a {@link Server} speaks. The server moves bytes; a protocol decides
 * where one message ends and the next begins, and what to do with each.
 *
 * <p>To make a server of your own, extend one of the protocols that ship with
 * JBend ({@link TCP}, {@link HTTP}, {@link WebSocket}) and override its message
 * hook, or extend this class and implement {@link #receive}. Name the class in
 * a {@code handler} line of {@code application.conf} and the launcher builds
 * it for you.</p>
 */
public abstract class Protocol {

    public static final int HTTP = 0;
    public static final int TCP = 1;
    public static final int WEBSOCKET = 2;
    public static final int PROXY = 3;

    private Server server;
    private int port;
    private String name;
    private int index;

    public Protocol() { }

    public Protocol(String name, int index, int port) {
        this.name = name;
        this.index = index;
        this.port = port;
    }

    // -------------------------------------------------------------- hooks

    /**
     * Bytes arrived for a connection. They may be part of a message, exactly
     * one, or several: TCP is a stream. Implementations collect what they need
     * in {@link ServerConnection#inbound()} and act on every complete message.
     */
    public abstract void receive(ServerConnection c, byte[] data);

    /** A complete text message, for protocols that are message based. */
    public abstract void processMessage(ServerConnection c, String data);

    /** Called once on the server thread, right before the port is opened. */
    public void onServerStart() { }

    /** A connection was accepted. */
    public void onConnect(ServerConnection c) { }

    /** A connection has closed, from either side. Runs exactly once per connection. */
    public void onDisconnect(ServerConnection c) { }

    /** Called about once a second per connection for timeouts and keep-alives. */
    public void onTick(ServerConnection c, long now) { }

    // ------------------------------------------------------------- sending

    /** Send a message in this protocol's format. The default is the raw UTF-8 text. */
    public void sendMessage(ServerConnection c, String s) {
        if (s != null)
            server.send(c, s.getBytes(StandardCharsets.UTF_8));
    }

    public void sendText(ServerConnection c, String s) {
        sendMessage(c, s);
    }

    public void sendBytes(ServerConnection c, byte[] b) {
        server.send(c, b);
    }

    // ------------------------------------------------------------- helpers

    /** Position of the first {@code needle} in {@code hay} at or after {@code from}, or -1. */
    protected static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++)
                if (hay[i + j] != needle[j])
                    continue outer;
            return i;
        }
        return -1;
    }

    /** Drop the first {@code n} bytes of a connection's inbound buffer, keeping the rest. */
    protected static void consume(ServerConnection c, byte[] all, int n) {
        ByteArrayOutputStream in = c.inbound();
        in.reset();
        if (n < all.length)
            in.write(all, n, all.length - n);
    }

    public Server getServer() { return server; }
    public void setServer(Server s) { server = s; }
    public int getPort() { return port; }
    public void setPort(int p) { port = p; }
    public String getName() { return name; }
    public void setName(String n) { name = n; }
    public int getIndex() { return index; }
}
