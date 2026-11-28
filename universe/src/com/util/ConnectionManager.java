package com.util;

import java.util.concurrent.ConcurrentHashMap;

import com.console.Console;

/**
 * Connection flood protection for one server. An address that opens more than
 * {@link #MAX_PER_WINDOW} connections inside {@link #WINDOW_MS} is refused for
 * {@link #BAN_MS}.
 */
public class ConnectionManager {

    public static final int MAX_PER_WINDOW = 120;
    public static final long WINDOW_MS = 10000;
    public static final long BAN_MS = 5 * 60 * 1000;

    private final String owner;
    private final ConcurrentHashMap<String, long[]> seen = new ConcurrentHashMap<>(); // ip -> {count, windowStart, bannedUntil}
    private long lastSweep;

    public ConnectionManager(String owner) {
        this.owner = owner;
    }

    public ConnectionManager() {
        this("Server");
    }

    /** Note a new connection. Returns the count in the current window, or -1 if the address is being refused. */
    public int recordConnectionAttempt(String ip) {
        long now = System.currentTimeMillis();
        if (now - lastSweep > 60000) { // forget addresses we haven't seen for a while
            lastSweep = now;
            for (java.util.Map.Entry<String, long[]> e : seen.entrySet())
                if (now - e.getValue()[1] > WINDOW_MS && e.getValue()[2] < now)
                    seen.remove(e.getKey());
        }
        long[] s = seen.get(ip);
        if (s == null) {
            seen.put(ip, new long[]{1, now, 0});
            return 1;
        }
        if (s[2] > now)
            return -1;
        if (now - s[1] > WINDOW_MS) {
            s[0] = 0;
            s[1] = now;
        }
        if (++s[0] > MAX_PER_WINDOW) {
            s[2] = now + BAN_MS;
            Console.output(owner, "Too many connections from " + ip + "; refusing it for 5 minutes.");
            return -1;
        }
        return (int) s[0];
    }

    public boolean isRefused(String ip) {
        long[] s = seen.get(ip);
        return s != null && s[2] > System.currentTimeMillis();
    }

    public void forgive(String ip) {
        seen.remove(ip);
    }
}
