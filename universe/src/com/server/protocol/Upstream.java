package com.server.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

import com.server.entity.ServerConnection;

/**
 * An outgoing TCP connection made on behalf of an incoming one. The bridge
 * and the proxy use it to relay a client to another server. Data that arrives
 * from the client before the upstream connection is ready is held and sent
 * once it is.
 */
public class Upstream {

    /** Where data coming back from the upstream server goes. */
    public interface Sink {
        void data(ServerConnection c, byte[] bytes);
        /** The upstream side closed, or could not be reached. */
        void closed(ServerConnection c, String reason);
    }

    private static final String KEY = "upstream";

    private final ServerConnection client;
    private Socket socket;
    private OutputStream out;
    private ByteArrayOutputStream held = new ByteArrayOutputStream();
    private boolean closed;

    private Upstream(ServerConnection c) {
        client = c;
    }

    /** Connect to {@code host:port} for this client and start relaying what comes back into {@code sink}. */
    public static void open(final ServerConnection c, final String host, final int port, final Sink sink) {
        final Upstream u = new Upstream(c);
        c.set(KEY, u);
        Thread t = new Thread(new Runnable() {
            public void run() {
                u.pump(host, port, sink);
            }
        }, "upstream-" + port + "-" + c.getConnectionID());
        t.setDaemon(true);
        t.start();
    }

    private void pump(String host, int port, Sink sink) {
        String reason = "closed";
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 3000);
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            synchronized (this) {
                if (closed) {
                    s.close();
                    return;
                }
                socket = s;
                out = s.getOutputStream();
                if (held.size() > 0) {
                    out.write(held.toByteArray());
                    out.flush();
                }
                held = null;
            }
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                byte[] chunk = new byte[n];
                System.arraycopy(buf, 0, chunk, 0, n);
                sink.data(client, chunk);
            }
        } catch (IOException e) {
            reason = e.getMessage() == null ? "error" : e.getMessage();
        }
        boolean wasOpen;
        synchronized (this) {
            wasOpen = !closed;
        }
        close(client);
        if (wasOpen)
            sink.closed(client, reason);
    }

    /** Send bytes from the client to its upstream server. Returns false if there is no upstream any more. */
    public static boolean write(ServerConnection c, byte[] data) {
        Object o = c.get(KEY);
        if (!(o instanceof Upstream))
            return false;
        Upstream u = (Upstream) o;
        synchronized (u) {
            if (u.closed)
                return false;
            try {
                if (u.out == null) {
                    if (u.held.size() + data.length > 1024 * 1024)
                        return false;
                    u.held.write(data);
                } else {
                    u.out.write(data);
                    u.out.flush();
                }
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    /** Close a client's upstream connection, if it has one. */
    public static void close(ServerConnection c) {
        Object o = c.get(KEY);
        if (!(o instanceof Upstream))
            return;
        Upstream u = (Upstream) o;
        synchronized (u) {
            u.closed = true;
            try {
                if (u.socket != null)
                    u.socket.close();
            } catch (IOException e) { /* closing anyway */ }
        }
    }
}
