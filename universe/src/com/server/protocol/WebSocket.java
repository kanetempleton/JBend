package com.server.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import com.Main;
import com.console.Console;
import com.server.entity.ServerConnection;
import com.server.web.Cookie;

/**
 * A WebSocket server (RFC 6455) written from the socket up: the HTTP upgrade
 * handshake, frame decoding with masking and fragmentation, frames of any
 * length, ping/pong keep-alives and a clean close.
 *
 * <p>Override {@link #processCustomMessage} to handle text messages:</p>
 *
 * <pre>
 * public class GameSocket extends WebSocket {
 *     public GameSocket(int port) { super(port); }
 *     public void processCustomMessage(ServerConnection c, String msg) {
 *         c.sendMessage("you said " + msg);
 *     }
 * }
 * </pre>
 *
 * <p>If the browser sent a JBend session cookie with the handshake, the
 * connection already knows who it is: {@link ServerConnection#getUser()}.</p>
 */
public class WebSocket extends Protocol {

    /** Connection state: TCP connected, upgrade handshake not done yet. */
    public static final int HANDSHAKE = 0;
    /** Connection state: handshake complete, frames flowing. */
    public static final int ACTIVE = 1;

    /** Largest message (after reassembly) a client may send, in bytes. */
    public static final int MAX_MESSAGE = 1024 * 1024;
    private static final int MAX_HANDSHAKE = 16 * 1024;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final byte[] CRLFCRLF = {'\r', '\n', '\r', '\n'};

    private static final int OP_CONT = 0, OP_TEXT = 1, OP_BINARY = 2, OP_CLOSE = 8, OP_PING = 9, OP_PONG = 10;

    private final List<String> allowedOrigins = new ArrayList<>();
    private int pingIntervalMs = 25000;
    private int idleTimeoutMs = 0; // 0 = never

    public WebSocket(int port) {
        super("WebSocket", Protocol.WEBSOCKET, port);
    }

    /**
     * Only accept handshakes from pages on this host (and its subdomains).
     * Call it once per allowed host. With no origins set, any page may connect.
     * Requests without an Origin header (non-browser clients) are always allowed.
     */
    public void allowOrigin(String host) {
        if (host != null && !host.isEmpty())
            allowedOrigins.add(host.toLowerCase(Locale.ROOT));
    }

    /** How often the server pings idle clients, in milliseconds. 0 turns pings off. */
    public void setPingInterval(int ms) { pingIntervalMs = ms; }

    /** Drop clients that have sent no message for this long, in milliseconds. 0 means never. */
    public void setIdleTimeout(int ms) { idleTimeoutMs = ms; }

    // --------------------------------------------------------------- hooks

    /** A text message arrived. This is the method to override. */
    public void processCustomMessage(ServerConnection c, String message) {
        sendMessage(c, message); // echo, until you override it
    }

    /** A binary message arrived. Ignored unless overridden. */
    public void processBinaryMessage(ServerConnection c, byte[] message) { }

    /** The handshake finished and the connection can now send and receive. */
    public void onOpen(ServerConnection c) { }

    /** The connection closed. Runs once, whether or not the handshake ever completed. */
    public void onClose(ServerConnection c) { }

    @Override
    public void onDisconnect(ServerConnection c) {
        onClose(c);
    }

    @Override
    public void processMessage(ServerConnection c, String data) {
        if (data.startsWith("pong::")) { // answer to the console's `ping` command
            c.pong(data.substring(6));
            return;
        }
        processCustomMessage(c, data);
    }

    // ------------------------------------------------------------- receive

    @Override
    public void receive(ServerConnection c, byte[] data) {
        c.countIn(data.length);
        c.inbound().write(data, 0, data.length);
        if (c.getState() == HANDSHAKE) {
            if (!handshake(c))
                return;
        }
        byte[] all = c.inbound().toByteArray();
        int pos = 0;
        while (!c.isClosed() && !c.isClosing()) {
            int used = readFrame(c, all, pos);
            if (used <= 0)
                break;
            pos += used;
        }
        if (!c.isClosed())
            consume(c, all, pos);
    }

    /** Returns true once the handshake is complete and any bytes after it are left in the inbound buffer. */
    private boolean handshake(ServerConnection c) {
        byte[] all = c.inbound().toByteArray();
        int end = indexOf(all, CRLFCRLF, 0);
        if (end < 0) {
            if (all.length > MAX_HANDSHAKE)
                c.kill();
            return false;
        }
        String head = new String(all, 0, end, StandardCharsets.ISO_8859_1);
        consume(c, all, end + 4);
        String[] lines = head.split("\r\n");
        HashMap<String, String> h = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0)
                h.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
        }
        String key = h.get("sec-websocket-key");
        String upgrade = h.get("upgrade");
        if (!lines[0].startsWith("GET ") || key == null || upgrade == null || !upgrade.equalsIgnoreCase("websocket")) {
            reject(c, "400 Bad Request", "This port speaks WebSocket.");
            return false;
        }
        if (!originAllowed(h.get("origin"))) {
            Console.output(getName(), "Refused handshake from origin " + h.get("origin"));
            reject(c, "403 Forbidden", "Origin not allowed.");
            return false;
        }
        String[] reqLine = lines[0].split(" ");
        c.set("path", reqLine.length > 1 ? reqLine[1] : "/");
        if (c.getSocket().getInetAddress().isLoopbackAddress() && h.get("x-forwarded-for") != null)
            c.set("forwarded-for", h.get("x-forwarded-for").split(",")[0].trim());
        c.setCookies(Cookie.parseHeader(h.get("cookie")));
        if (Main.launcher.getLoginHandler() != null && Main.launcher.getLoginHandler().ipBanned(c.getClientIP())) {
            c.kill();
            return false;
        }
        if (Main.launcher.getLoginHandler() != null) {
            String user = Main.launcher.getLoginHandler().sessionUser(c.getCookie(com.server.login.LoginHandler.SESSION_COOKIE));
            if (user != null)
                c.setUser(user);
        }

        String accept;
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            accept = Base64.getEncoder().encodeToString(sha1.digest((key + GUID).getBytes(StandardCharsets.ISO_8859_1)));
        } catch (Exception e) {
            c.kill();
            return false;
        }
        StringBuilder resp = new StringBuilder("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ")
                .append(accept).append("\r\n");
        String proto = h.get("sec-websocket-protocol");
        if (proto != null) // agree to the first subprotocol offered; some clients insist on one
            resp.append("Sec-WebSocket-Protocol: ").append(proto.split(",")[0].trim()).append("\r\n");
        resp.append("\r\n");
        getServer().send(c, resp.toString().getBytes(StandardCharsets.ISO_8859_1));
        c.setState(ACTIVE);
        c.set("ws-last-ping", System.currentTimeMillis());
        getServer().debug(1, "WebSocket open " + c.toShortString() + " " + c.get("path"));
        onOpen(c);
        return !c.isClosed();
    }

    private boolean originAllowed(String origin) {
        if (allowedOrigins.isEmpty() || origin == null)
            return true;
        String host = origin.toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "");
        int colon = host.indexOf(':');
        if (colon >= 0)
            host = host.substring(0, colon);
        for (String a : allowedOrigins)
            if (host.equals(a) || host.endsWith("." + a))
                return true;
        return false;
    }

    private void reject(ServerConnection c, String status, String body) {
        String r = "HTTP/1.1 " + status + "\r\nContent-Type: text/plain\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body;
        getServer().send(c, r.getBytes(StandardCharsets.ISO_8859_1));
        c.disconnect();
    }

    /**
     * Decode one frame starting at {@code pos}. Returns the number of bytes it
     * occupied, or 0 if the frame isn't all here yet.
     */
    private int readFrame(ServerConnection c, byte[] b, int pos) {
        int avail = b.length - pos;
        if (avail < 2)
            return 0;
        boolean fin = (b[pos] & 0x80) != 0;
        int opcode = b[pos] & 0x0F;
        boolean masked = (b[pos + 1] & 0x80) != 0;
        long len = b[pos + 1] & 0x7F;
        int header = 2;
        if (len == 126) {
            if (avail < 4)
                return 0;
            len = ((b[pos + 2] & 0xFF) << 8) | (b[pos + 3] & 0xFF);
            header = 4;
        } else if (len == 127) {
            if (avail < 10)
                return 0;
            len = 0;
            for (int i = 0; i < 8; i++)
                len = (len << 8) | (b[pos + 2 + i] & 0xFF);
            header = 10;
        }
        if (!masked || len < 0 || len > MAX_MESSAGE) { // clients must mask; oversized frames are refused
            close(c, masked ? 1009 : 1002);
            return -1;
        }
        if (avail < header + 4 + len)
            return 0;
        int n = (int) len;
        byte[] payload = new byte[n];
        int maskAt = pos + header;
        for (int i = 0; i < n; i++)
            payload[i] = (byte) (b[maskAt + 4 + i] ^ b[maskAt + (i & 3)]);
        int used = header + 4 + n;

        switch (opcode) {
            case OP_TEXT:
            case OP_BINARY:
            case OP_CONT: {
                ByteArrayOutputStream part = (ByteArrayOutputStream) c.get("ws-partial");
                if (opcode != OP_CONT) {
                    if (fin) { // the common case: one whole message in one frame
                        deliver(c, opcode, payload);
                        break;
                    }
                    part = new ByteArrayOutputStream();
                    c.set("ws-partial", part);
                    c.set("ws-partial-op", opcode);
                } else if (part == null) {
                    close(c, 1002);
                    return -1;
                }
                part.write(payload, 0, n);
                if (part.size() > MAX_MESSAGE) {
                    close(c, 1009);
                    return -1;
                }
                if (fin) {
                    int op = (Integer) c.get("ws-partial-op");
                    c.set("ws-partial", null);
                    deliver(c, op, part.toByteArray());
                }
                break;
            }
            case OP_PING:
                getServer().send(c, encode(OP_PONG, payload));
                break;
            case OP_PONG:
                break;
            case OP_CLOSE:
                getServer().send(c, encode(OP_CLOSE, n >= 2 ? new byte[]{payload[0], payload[1]} : new byte[0]));
                c.disconnect();
                return -1;
            default:
                close(c, 1002);
                return -1;
        }
        return used;
    }

    private void deliver(ServerConnection c, int opcode, byte[] payload) {
        c.set("ws-last-message", System.currentTimeMillis());
        if (opcode == OP_TEXT) {
            String msg = new String(payload, StandardCharsets.UTF_8);
            getServer().debug(2, "WS " + c.toShortString() + ": " + msg);
            processMessage(c, msg);
        } else {
            processBinaryMessage(c, payload);
        }
    }

    // ---------------------------------------------------------------- send

    /** Send a text message. Ignored until the handshake has completed. */
    @Override
    public void sendMessage(ServerConnection c, String s) {
        if (c == null || s == null || c.getState() != ACTIVE)
            return;
        getServer().send(c, encode(OP_TEXT, s.getBytes(StandardCharsets.UTF_8)));
    }

    /** Send a binary message. */
    @Override
    public void sendBytes(ServerConnection c, byte[] b) {
        if (c == null || b == null || c.getState() != ACTIVE)
            return;
        getServer().send(c, encode(OP_BINARY, b));
    }

    /** Close the connection with a WebSocket status code (1000 = normal). */
    public void close(ServerConnection c, int code) {
        if (c.getState() == ACTIVE)
            getServer().send(c, encode(OP_CLOSE, new byte[]{(byte) (code >> 8), (byte) code}));
        c.disconnect();
    }

    /** Build one unmasked server-to-client frame. */
    public static byte[] encode(int opcode, byte[] payload) {
        int n = payload.length;
        int header = n < 126 ? 2 : (n < 65536 ? 4 : 10);
        byte[] out = new byte[header + n];
        out[0] = (byte) (0x80 | opcode);
        if (n < 126) {
            out[1] = (byte) n;
        } else if (n < 65536) {
            out[1] = 126;
            out[2] = (byte) (n >> 8);
            out[3] = (byte) n;
        } else {
            out[1] = 127;
            for (int i = 0; i < 8; i++)
                out[2 + i] = (byte) ((long) n >> (8 * (7 - i)));
        }
        System.arraycopy(payload, 0, out, header, n);
        return out;
    }

    // ---------------------------------------------------------- keep-alive

    @Override
    public void onTick(ServerConnection c, long now) {
        if (c.getState() != ACTIVE) {
            if (now - c.connectedAt() > 10000) // never finished the handshake
                c.kill();
            return;
        }
        Long lastMessage = (Long) c.get("ws-last-message"); // pongs don't count as activity; messages do
        if (idleTimeoutMs > 0 && now - (lastMessage == null ? c.connectedAt() : lastMessage) > idleTimeoutMs) {
            close(c, 1001);
            return;
        }
        if (pingIntervalMs > 0) {
            Long last = (Long) c.get("ws-last-ping");
            if (last == null || now - last >= pingIntervalMs) {
                c.set("ws-last-ping", now);
                getServer().send(c, encode(OP_PING, new byte[0]));
            }
        }
    }
}
