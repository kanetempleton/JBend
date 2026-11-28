package com.server.protocol;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;

import com.console.Console;
import com.server.entity.ServerConnection;

/**
 * A reverse proxy that picks a backend by the request's {@code Host} header,
 * so several sites or applications can share one public port:
 *
 * <pre>
 * proxy:
 * listen 80
 * map example.com 8080
 * map game.example.com 8081
 * default 8080
 * </pre>
 *
 * <p>It reads the first request's headers to find the host, connects to the
 * mapped port on this machine, and from then on relays bytes both ways
 * untouched, which means WebSocket upgrades pass straight through.</p>
 */
public class TCPProxy extends Protocol implements Upstream.Sink {

    private static final byte[] CRLFCRLF = {'\r', '\n', '\r', '\n'};
    private final HashMap<String, Integer> portMap = new HashMap<>();
    private int defaultPort = -1;
    private String backendHost = "127.0.0.1";

    public TCPProxy(int port) {
        super("Proxy", Protocol.PROXY, port);
    }

    /** Send requests for {@code host} to {@code port} on the backend machine. */
    public void mapPort(String host, int port) {
        portMap.put(host.toLowerCase(Locale.ROOT), port);
        Console.output(getName(), host + " -> " + backendHost + ":" + port);
    }

    /** Where requests for unmapped hosts go. Without a default they get a 502. */
    public void setDefaultPort(int port) { defaultPort = port; }
    /** The machine the backends run on. Default 127.0.0.1. */
    public void setBackendHost(String h) { backendHost = h; }

    public int forwardPort(String host) {
        Integer p = host == null ? null : portMap.get(host.toLowerCase(Locale.ROOT));
        return p != null ? p : defaultPort;
    }

    @Override
    public void receive(ServerConnection c, byte[] data) {
        c.countIn(data.length);
        if (c.has("proxied")) {
            if (!Upstream.write(c, data))
                c.kill();
            return;
        }
        c.inbound().write(data, 0, data.length);
        byte[] all = c.inbound().toByteArray();
        int end = indexOf(all, CRLFCRLF, 0);
        if (end < 0) {
            if (all.length > 16 * 1024)
                c.kill();
            return;
        }
        String host = null;
        for (String line : new String(all, 0, end, StandardCharsets.ISO_8859_1).split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("host:")) {
                host = line.substring(5).trim();
                int colon = host.lastIndexOf(':');
                if (colon > 0 && !host.endsWith("]"))
                    host = host.substring(0, colon);
            }
        }
        int port = forwardPort(host);
        if (port <= 0 || port == getPort()) {
            String body = "No backend is mapped for this host.";
            getServer().send(c, ("HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain\r\nContent-Length: " + body.length()
                    + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1));
            c.disconnect();
            return;
        }
        getServer().debug(1, "Proxy " + host + " -> " + port);
        c.inbound().reset();
        c.set("proxied", Boolean.TRUE);
        Upstream.open(c, backendHost, port, this);
        Upstream.write(c, all);
    }

    @Override
    public void processMessage(ServerConnection c, String data) { }

    @Override
    public void onDisconnect(ServerConnection c) {
        Upstream.close(c);
    }

    public void data(ServerConnection c, byte[] bytes) {
        getServer().send(c, bytes);
    }

    public void closed(ServerConnection c, String reason) {
        c.disconnect();
    }
}
