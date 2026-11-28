package com.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

import com.Main;
import com.console.Console;
import com.db.DatabaseLock;
import com.db.DatabaseManager;
import com.server.entity.ServerConnection;
import com.server.protocol.Protocol;
import com.util.ConnectionManager;

/**
 * A non-blocking TCP server: one thread, one {@link Selector}, any number of
 * connections. Everything JBend serves (plain TCP, HTTP, WebSocket, the bridge,
 * the proxy) is one of these with a different {@link Protocol} plugged in.
 *
 * <p>The server only moves bytes. When data arrives it hands the bytes to its
 * protocol ({@link Protocol#receive}); whatever the protocol sends back is
 * queued on the connection and written as the socket allows, so a slow client
 * never stalls the others and a large response is never cut short.</p>
 *
 * <p>Sending to a connection and dropping one are safe from any thread.
 * Database callbacks and game loops do both.</p>
 */
public class Server implements Runnable {

    /** Size of the buffer one read can fill. Larger messages arrive over several reads. */
    public static final int MESSAGE_BUFFER_SIZE = 16384;
    /** Default cap on simultaneous connections for one server. */
    public static final int MAX_CONNECTIONS = 1000;
    /** How long {@code select()} waits before the server does its housekeeping, in milliseconds. */
    public static final int SELECT_TIMEOUT_MS = 250;
    /** A connection with more than this many unsent bytes queued is dropped. */
    public static final int MAX_QUEUED_BYTES = 32 * 1024 * 1024;

    private static final int DEFAULT_PING_TTR = 5000;
    private static final int DEFAULT_PING_GAP_TIME = 30000;

    public static DatabaseLock dbLock = new DatabaseLock();
    /** 0 = quiet, 1 = connections, 2 = every message. Set with {@code debug} in the config or the console. */
    public static int DEBUG_LEVEL = 0;

    private final int port;
    private final Protocol activeProtocol;
    private String bindAddress;          // null = every interface
    private int maxConnections = MAX_CONNECTIONS;

    private ServerSocketChannel socketChannel;
    private Selector selector;
    private final ByteBuffer buffer;

    private final Object tableLock = new Object();
    private ServerConnection[] connections;
    private final LinkedList<Integer> recycledIDs = new LinkedList<>();
    private int numConnections, nextConnectionID;

    private final ConnectionManager connectionManager;
    private long lastTickTime;
    private volatile boolean running;
    private volatile boolean started;
    private long startedAt;
    private long totalAccepted;

    public Server(Protocol protocol) {
        this(protocol, MESSAGE_BUFFER_SIZE);
    }

    public Server(Protocol protocol, int bufSize) {
        activeProtocol = protocol;
        port = protocol.getPort();
        buffer = ByteBuffer.allocate(Math.max(1024, bufSize));
        connectionManager = new ConnectionManager(protocol.getName());
        connections = new ServerConnection[maxConnections];
        protocol.setServer(this);
    }

    /** Listen on one address only, for example {@code 127.0.0.1} when a reverse proxy sits in front. */
    public void setBindAddress(String address) {
        bindAddress = (address == null || address.isEmpty() || address.equals("*") || address.equals("0.0.0.0")) ? null : address;
    }

    public String getBindAddress() {
        return bindAddress == null ? "0.0.0.0" : bindAddress;
    }

    /** Change the connection cap. Only has an effect before the server starts. */
    public void setMaxConnections(int max) {
        if (started || max < 1)
            return;
        maxConnections = max;
        connections = new ServerConnection[max];
    }

    public int getMaxConnections() {
        return maxConnections;
    }

    public void run() {
        startServer();
    }

    /**
     * Bind the port and serve until {@link #stop()}. Tells the launcher to
     * start the next thread once the port is open, or has failed to open, so
     * one bad port doesn't hold up everything after it.
     */
    public void startServer() {
        String name = activeProtocol.getName();
        try {
            activeProtocol.onServerStart();
            socketChannel = ServerSocketChannel.open();
            socketChannel.socket().setReuseAddress(true);
            InetSocketAddress addr = bindAddress == null ? new InetSocketAddress(port) : new InetSocketAddress(bindAddress, port);
            socketChannel.socket().bind(addr);
            socketChannel.configureBlocking(false);
            selector = Selector.open();
            socketChannel.register(selector, SelectionKey.OP_ACCEPT);
        } catch (Exception e) {
            Console.output(name, "Could not start on " + getBindAddress() + ":" + port + ": " + e.getMessage());
            Main.launcher.nextStage();
            return;
        }
        Console.output(name, "Listening on " + getBindAddress() + ":" + port);
        running = true;
        started = true;
        startedAt = System.currentTimeMillis();
        lastTickTime = startedAt;
        Main.launcher.nextStage();

        while (running) {
            try {
                selector.select(SELECT_TIMEOUT_MS);
                Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    try {
                        if (!key.isValid())
                            continue;
                        if (key.isAcceptable()) {
                            accept();
                        } else {
                            if (key.isValid() && key.isReadable())
                                read(key);
                            if (key.isValid() && key.isWritable())
                                flush((ServerConnection) key.attachment());
                        }
                    } catch (CancelledKeyException e) {
                        // the connection was dropped while we were looking at it
                    }
                }
                tick();
            } catch (IOException e) {
                Console.output(name, "Selector error: " + e.getMessage());
            } catch (Exception e) {
                // one bad connection must never take the server down
                e.printStackTrace();
            }
        }
        try {
            socketChannel.close();
            selector.close();
        } catch (IOException e) { /* shutting down anyway */ }
        Console.output(name, "Stopped.");
    }

    /** Stop accepting and close every connection. */
    public void stop() {
        dropAllConnections();
        running = false;
        if (selector != null)
            selector.wakeup();
    }

    // ------------------------------------------------------------ accepting

    private void accept() throws IOException {
        SocketChannel sc = socketChannel.accept();
        if (sc == null)
            return;
        totalAccepted++;
        String ip = sc.socket().getInetAddress().getHostAddress();
        boolean local = sc.socket().getInetAddress().isLoopbackAddress();

        if (Main.launcher.getLoginHandler() != null && Main.launcher.getLoginHandler().ipBanned(ip)) {
            Console.output(activeProtocol.getName(), "Refused banned address " + ip);
            sc.close();
            return;
        }
        // Flood protection per address. Loopback is exempt: behind a reverse
        // proxy every visitor arrives from 127.0.0.1.
        if (!local && connectionManager.recordConnectionAttempt(ip) < 0) {
            sc.close();
            return;
        }

        sc.configureBlocking(false);
        sc.socket().setTcpNoDelay(true);
        ServerConnection c = new ServerConnection(this, sc);
        if (!register(c)) {
            Console.output(activeProtocol.getName(), "Server is full (" + maxConnections + "). Refused " + ip);
            sc.close();
            return;
        }
        c.setKey(sc.register(selector, SelectionKey.OP_READ, c));
        c.setNextPing(System.currentTimeMillis() + DEFAULT_PING_GAP_TIME);
        debug(1, "Connection " + c.getConnectionID() + " opened from " + ip);
        activeProtocol.onConnect(c);
    }

    private boolean register(ServerConnection c) {
        synchronized (tableLock) {
            int id;
            if (nextConnectionID < maxConnections)
                id = nextConnectionID++;
            else if (!recycledIDs.isEmpty())
                id = recycledIDs.removeFirst();
            else
                return false;
            connections[id] = c;
            c.setConnectionID(id);
            numConnections++;
            return true;
        }
    }

    // -------------------------------------------------------------- reading

    private void read(SelectionKey key) {
        ServerConnection c = (ServerConnection) key.attachment();
        SocketChannel sc = (SocketChannel) key.channel();
        int n;
        try {
            buffer.clear();
            n = sc.read(buffer);
        } catch (IOException e) {
            n = -1;
        }
        if (n < 0) { // the other side closed, or the socket broke
            dropNow(c);
            return;
        }
        if (n == 0)
            return;
        byte[] data = new byte[n];
        buffer.flip();
        buffer.get(data);
        c.touch();
        try {
            activeProtocol.receive(c, data);
        } catch (Exception e) {
            Console.output(activeProtocol.getName(), "Error handling data from " + c.toShortString() + ": " + e);
            e.printStackTrace();
            dropNow(c);
        }
    }

    // -------------------------------------------------------------- writing

    /**
     * Queue bytes for a connection and write as much as the socket takes right
     * now. The rest goes out from the server thread as the socket drains.
     */
    public void send(ServerConnection c, byte[] data) {
        if (c == null || data == null || data.length == 0 || c.isClosed())
            return;
        boolean overflow;
        synchronized (c.writeLock()) {
            c.queue(ByteBuffer.wrap(data));
            overflow = c.queuedBytes() > MAX_QUEUED_BYTES;
        }
        if (overflow) {
            Console.output(activeProtocol.getName(), "Dropping " + c.toShortString() + ": it isn't reading what it is sent.");
            dropNow(c);
            return;
        }
        flush(c);
    }

    private void flush(ServerConnection c) {
        if (c == null)
            return;
        boolean done;
        try {
            synchronized (c.writeLock()) {
                done = c.writeQueued();
            }
        } catch (IOException e) {
            dropNow(c);
            return;
        }
        SelectionKey key = c.getKey();
        if (key == null || !key.isValid())
            return;
        try {
            if (done) {
                if ((key.interestOps() & SelectionKey.OP_WRITE) != 0)
                    key.interestOps(SelectionKey.OP_READ);
                if (c.isClosing())
                    dropNow(c);
            } else if ((key.interestOps() & SelectionKey.OP_WRITE) == 0) {
                key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
                selector.wakeup();
            }
        } catch (CancelledKeyException e) { /* dropped meanwhile */ }
    }

    /** Send text (UTF-8) straight to a socket. Kept for code written against JBend 1.x. */
    public void messageToClient(Socket s, String mes) {
        if (mes != null)
            messageToClient(s, mes.getBytes(StandardCharsets.UTF_8));
    }

    /** Send bytes straight to a socket. Kept for code written against JBend 1.x. */
    public void messageToClient(Socket s, byte[] mes) {
        send(getConnection(s), mes);
    }

    /** Send raw text to a connection, bypassing the protocol's framing. */
    public void messageToClient(ServerConnection c, String msg) {
        if (msg != null)
            send(c, msg.getBytes(StandardCharsets.UTF_8));
    }

    /** Send a message through this server's protocol, so a WebSocket server frames it, and so on. */
    public void sendMessage(ServerConnection c, String s) {
        activeProtocol.sendMessage(c, s);
    }

    /** Send a message to every open connection through the protocol. */
    public void broadcast(String s) {
        for (ServerConnection c : getConnections())
            activeProtocol.sendMessage(c, s);
    }

    // ------------------------------------------------------------- dropping

    /**
     * Close a connection once everything queued for it has been written. This
     * is what "send the response, then disconnect" needs.
     */
    public void dropConnection(ServerConnection c) {
        if (c == null || c.isClosed())
            return;
        boolean pending;
        synchronized (c.writeLock()) {
            pending = c.queuedBytes() > 0;
            if (pending)
                c.setClosing();
        }
        if (pending)
            flush(c);
        else
            dropNow(c);
    }

    /** Close a connection immediately, discarding anything not yet written. */
    public void dropNow(ServerConnection c) {
        if (c == null)
            return;
        synchronized (tableLock) {
            if (c.isClosed())
                return;
            c.markClosed();
            int id = c.getConnectionID();
            if (id >= 0 && id < connections.length && connections[id] == c) {
                connections[id] = null;
                numConnections--;
                recycledIDs.addLast(id);
            }
        }
        SelectionKey key = c.getKey();
        if (key != null)
            key.cancel();
        try {
            c.getChannel().close();
        } catch (IOException e) { /* already gone */ }
        debug(1, "Connection " + c.getConnectionID() + " closed");
        try {
            activeProtocol.onDisconnect(c);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public int kickConnection(int id) {
        return kickConnection(getConnectionFromID(id));
    }

    public int kickConnection(ServerConnection c) {
        if (c == null)
            return 0;
        Console.output(activeProtocol.getName(), "Kicking " + c.toShortString());
        dropNow(c);
        return 1;
    }

    public void dropAllConnections() {
        for (ServerConnection c : getConnections())
            dropNow(c);
    }

    // -------------------------------------------------------------- lookups

    public ServerConnection getConnectionFromID(int id) {
        synchronized (tableLock) {
            if (id < 0 || id >= connections.length)
                return null;
            return connections[id];
        }
    }

    /** A snapshot of the open connections. Safe to iterate from any thread. */
    public List<ServerConnection> getConnections() {
        List<ServerConnection> out = new ArrayList<>();
        synchronized (tableLock) {
            for (ServerConnection c : connections)
                if (c != null)
                    out.add(c);
        }
        return out;
    }

    private ServerConnection getConnection(Socket s) {
        if (s == null)
            return null;
        synchronized (tableLock) {
            for (ServerConnection c : connections)
                if (c != null && c.getSocket() == s)
                    return c;
        }
        return null;
    }

    public int numConnections() {
        return numConnections;
    }

    public long totalAccepted() {
        return totalAccepted;
    }

    /** Milliseconds since the port was opened, or 0 if it isn't open. */
    public long uptimeMillis() {
        return started ? System.currentTimeMillis() - startedAt : 0;
    }

    public boolean isRunning() {
        return running;
    }

    // -------------------------------------------- application-level ping/pong

    private void ping(ServerConnection c) {
        sendMessage(c, "pingfromserver");
        c.setPing(true);
        c.setTTR(System.currentTimeMillis() + DEFAULT_PING_TTR);
        c.setPong("iamalive");
        c.setNextPing(0);
    }

    /** A client answered a ping. The wrong answer gets it kicked. */
    public void pong(ServerConnection c, String reply) {
        if (!c.getPing())
            return;
        if (reply.equals(c.getPong())) {
            c.setPing(false);
            c.setTTR(0);
            c.setPong("");
            c.setNextPing(System.currentTimeMillis() + DEFAULT_PING_GAP_TIME);
        } else {
            Console.output(activeProtocol.getName(), "Wrong pong (" + reply + ") from " + c.toShortString());
            kickConnection(c);
        }
    }

    public void pongCheck(ServerConnection c) {
        if (c == null || c.getTTR() == 0 || !c.getPing())
            return;
        if (System.currentTimeMillis() >= c.getTTR()) {
            Console.output(activeProtocol.getName(), "No pong in time from " + c.toShortString());
            kickConnection(c);
        }
    }

    /** Ping every connection now (console command {@code ping}). Those that don't answer within 5 seconds are kicked. */
    public void pingpongCheck() {
        for (ServerConnection c : getConnections())
            ping(c);
    }

    // --------------------------------------------------------- housekeeping

    private void tick() {
        long now = System.currentTimeMillis();
        if (now - lastTickTime < 1000)
            return;
        lastTickTime = now;
        for (ServerConnection c : getConnections()) {
            if (c.isClosing() && now - c.closingSince() > 15000) { // never drained
                dropNow(c);
                continue;
            }
            pongCheck(c);
            if (!c.isClosed())
                activeProtocol.onTick(c, now);
        }
    }

    // ----------------------------------------------------------------- misc

    public void debug(int l, String m) {
        if (DEBUG_LEVEL >= l)
            Console.output(activeProtocol.getName(), m);
    }

    public static void debug_global(int l, String m) {
        if (DEBUG_LEVEL >= l)
            Console.output("Server", m);
    }

    /** Console command {@code connections}: list this server's connections. */
    public void printConnectionsInfo(String[] rBuf) {
        List<ServerConnection> list = getConnections();
        rBuf[0] += "<br>" + activeProtocol.getName() + " :" + port + " connections:<br>";
        Console.output(activeProtocol.getName(), "port " + port + ": " + list.size() + " open, " + totalAccepted + " accepted since start");
        for (ServerConnection c : list) {
            rBuf[0] += c.toString() + "<br>";
            Console.output(activeProtocol.getName(), "  " + c.toString());
        }
        rBuf[0] += "total connections: " + list.size() + "<br><br>";
    }

    public int getPort() { return port; }
    /** The protocol this server speaks. */
    public Protocol getAPI() { return activeProtocol; }
    public DatabaseManager getDatabaseManager() { return Main.launcher.databaseManager(); }
}
