package com.server.protocol;

import java.nio.charset.StandardCharsets;

import com.console.Console;
import com.server.entity.ServerConnection;

/**
 * A WebSocket-to-TCP bridge. Browsers cannot open plain TCP sockets, so a
 * browser client connects here over WebSocket and the bridge opens a TCP
 * connection to the real server for it, relaying bytes in both directions.
 * The TCP server needs no changes and never knows the difference.
 *
 * <pre>
 * bridge:
 * listen 8092
 * target 127.0.0.1 10018
 * </pre>
 *
 * <p>Each WebSocket message is written to the TCP side as is. Whatever the TCP
 * server sends comes back as WebSocket messages, binary by default or text
 * with {@code mode text}. TCP has no message boundaries, so a message from the
 * server may arrive split or joined: the browser client has to do the same
 * framing a TCP client would.</p>
 */
public class WebSocketBridge extends WebSocket implements Upstream.Sink {

    private final String targetHost;
    private final int targetPort;
    private boolean textMode;

    public WebSocketBridge(int port, String targetHost, int targetPort) {
        super(port);
        setName("Bridge");
        this.targetHost = targetHost;
        this.targetPort = targetPort;
    }

    /** Relay data from the TCP server as text messages instead of binary ones. Only for text protocols. */
    public void setTextMode(boolean b) { textMode = b; }

    @Override
    public void onOpen(ServerConnection c) {
        Upstream.open(c, targetHost, targetPort, this);
    }

    @Override
    public void processMessage(ServerConnection c, String message) {
        if (!Upstream.write(c, message.getBytes(StandardCharsets.UTF_8)))
            close(c, 1011);
    }

    @Override
    public void processBinaryMessage(ServerConnection c, byte[] message) {
        if (!Upstream.write(c, message))
            close(c, 1011);
    }

    @Override
    public void onClose(ServerConnection c) {
        Upstream.close(c);
    }

    public void data(ServerConnection c, byte[] bytes) {
        if (textMode)
            sendMessage(c, new String(bytes, StandardCharsets.UTF_8));
        else
            sendBytes(c, bytes);
    }

    public void closed(ServerConnection c, String reason) {
        if (!"closed".equals(reason))
            Console.output(getName(), "Upstream " + targetHost + ":" + targetPort + " for " + c.toShortString() + ": " + reason);
        close(c, 1001);
    }
}
