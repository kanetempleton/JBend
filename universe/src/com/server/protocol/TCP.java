package com.server.protocol;

import java.nio.charset.StandardCharsets;

import com.server.Server;
import com.server.entity.ServerConnection;

/**
 * Line-based TCP: every line a client sends (ending in {@code \n}; a trailing
 * {@code \r} is removed) is one message, and every message the server sends
 * gets a newline appended.
 *
 * <p>Out of the box it is an echo server, which is handy for checking that a
 * port is reachable ({@code nc localhost 43594}). Override
 * {@link #processMessage} to make it do something:</p>
 *
 * <pre>
 * public class Chat extends TCP {
 *     public Chat(int port) { super(port); }
 *     public void processMessage(ServerConnection c, String line) {
 *         getServer().broadcast(c.getConnectionID() + ": " + line);
 *     }
 * }
 * </pre>
 *
 * <p>For a binary or differently framed protocol, override
 * {@link #receive} instead and do your own framing.</p>
 */
public class TCP extends Protocol {

    /** Longest line accepted before the connection is dropped. */
    public static final int MAX_LINE = 64 * 1024;

    private String greeting; // if set, the first line a client sends must equal this

    public TCP(int port) {
        super("TCP", Protocol.TCP, port);
    }

    /**
     * Require every client to send this exact line first. A cheap way to turn
     * away port scanners and stray HTTP requests.
     */
    public void setGreeting(String g) {
        greeting = (g == null || g.isEmpty()) ? null : g;
    }

    @Override
    public void receive(ServerConnection c, byte[] data) {
        c.countIn(data.length);
        c.inbound().write(data, 0, data.length);
        byte[] all = c.inbound().toByteArray();
        int start = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] != '\n')
                continue;
            int end = (i > start && all[i - 1] == '\r') ? i - 1 : i;
            String line = new String(all, start, end - start, StandardCharsets.UTF_8);
            start = i + 1;
            handleLine(c, line);
            if (c.isClosed() || c.isClosing())
                return;
        }
        consume(c, all, start);
        if (all.length - start > MAX_LINE) {
            sendMessage(c, "Line too long.");
            c.disconnect();
        }
    }

    private void handleLine(ServerConnection c, String line) {
        if (greeting != null && !c.isWelcome()) {
            if (line.equals(greeting)) {
                c.setWelcome(true);
            } else {
                sendMessage(c, "You are not welcome.");
                c.disconnect();
            }
            return;
        }
        if (line.startsWith("pong::")) {
            c.pong(line.substring(6));
            return;
        }
        processMessage(c, line);
    }

    /** One line from a client. The default echoes it back. */
    @Override
    public void processMessage(ServerConnection c, String data) {
        getServer().debug(2, "TCP " + c.toShortString() + ": " + data);
        sendMessage(c, data);
    }

    @Override
    public void sendMessage(ServerConnection c, String s) {
        if (s != null)
            getServer().send(c, (s + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
