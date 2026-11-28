package com.server.login;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import com.Main;
import com.console.Console;
import com.db.DatabaseManager;
import com.db.DatabaseUtility;
import com.db.ServerQuery;
import com.server.web.Response;

/**
 * Accounts, sessions and bans.
 *
 * <ul>
 * <li>Passwords are stored as salted PBKDF2-HMAC-SHA256 hashes, never in a
 *     form that can be read back.</li>
 * <li>A successful login creates a random session token. The browser holds it
 *     in an HttpOnly cookie; the database holds only its SHA-256.</li>
 * <li>Five wrong passwords for an account from one address lock that pair out
 *     for five minutes.</li>
 * <li>Banned accounts cannot log in, and banned addresses cannot connect to
 *     any JBend server.</li>
 * </ul>
 *
 * <p>The HTTP server exposes all of this as {@code /api/register},
 * {@code /api/login}, {@code /api/logout} and {@code /api/me}. From your own
 * code, call {@link #login}, {@link #register} or {@link #verify} and get the
 * outcome in a callback.</p>
 */
public class LoginHandler extends DatabaseUtility implements Runnable {

    /** Name of the session cookie. */
    public static final String SESSION_COOKIE = "jbend_session";

    private static final int PBKDF2_ITERATIONS = 120000;
    private static final int MAX_ATTEMPTS = 5;
    private static final long LOCKOUT_MS = 5 * 60 * 1000;
    private static final int MAX_REGISTRATIONS_PER_HOUR = 5;

    /** What a login or registration attempt came to. */
    public static class Result {
        public final boolean ok;
        /** Short machine-readable outcome: ok, invalid, taken, locked, banned, bad-username, bad-password, closed, error. */
        public final String code;
        /** A sentence fit to show the user. */
        public final String message;
        public String username;
        /** The new session token, when {@code ok}. */
        public String token;
        public int privileges;

        Result(boolean ok, String code, String message) {
            this.ok = ok;
            this.code = code;
            this.message = message;
        }

        public String toJSON() {
            return "{\"ok\":" + ok + ",\"code\":\"" + code + "\",\"message\":\"" + Response.jsonEscape(message) + "\""
                    + (username != null ? ",\"user\":\"" + Response.jsonEscape(username) + "\"" : "") + "}";
        }
    }

    /** Receives the outcome of an asynchronous account operation. Called on the database thread. */
    public interface Callback {
        void result(Result r);
    }

    private static class Session {
        final String user;
        final long expires;
        Session(String u, long e) { user = u; expires = e; }
    }

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<String> bannedUsers = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Set<String> bannedIPs = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ConcurrentHashMap<String, long[]> attempts = new ConcurrentHashMap<>();      // key -> {count, lockedUntil}
    private final ConcurrentHashMap<String, long[]> registrations = new ConcurrentHashMap<>(); // ip -> {count, windowStart}
    private final SecureRandom random = new SecureRandom();

    private int sessionSeconds = 7 * 24 * 3600;
    private boolean registrationOpen = true;
    private String users = "jbend_users", sessionTable = "jbend_sessions", bans = "jbend_bans";

    public LoginHandler() { }

    /** Create the tables if they don't exist, then load bans and live sessions. */
    public void run() {
        DatabaseManager db = Main.launcher.databaseManager();
        if (db == null) {
            Console.output("Login", "A login block needs a dataserver block before it. Accounts are disabled.");
            Main.launcher.nextStage();
            return;
        }
        users = db.table("users");
        sessionTable = db.table("sessions");
        bans = db.table("bans");
        new ServerQuery(this, "CREATE TABLE IF NOT EXISTS " + users + " (id INT AUTO_INCREMENT PRIMARY KEY, username VARCHAR(32) NOT NULL UNIQUE, "
                + "password VARCHAR(255) NOT NULL, email VARCHAR(190) NOT NULL DEFAULT '', privileges INT NOT NULL DEFAULT 0, "
                + "created_at DATETIME DEFAULT CURRENT_TIMESTAMP)");
        new ServerQuery(this, "CREATE TABLE IF NOT EXISTS " + sessionTable + " (token CHAR(64) PRIMARY KEY, username VARCHAR(32) NOT NULL, expires BIGINT NOT NULL)");
        new ServerQuery(this, "CREATE TABLE IF NOT EXISTS " + bans + " (name VARCHAR(64) NOT NULL DEFAULT '', ip VARCHAR(64) NOT NULL DEFAULT '')");
        new ServerQuery(this, "DELETE FROM " + sessionTable + " WHERE expires < ?", System.currentTimeMillis());
        new ServerQuery(this, "SELECT name, ip FROM " + bans) {
            public void done() {
                for (int i = 0; i < responseSize(); i++) {
                    if (value(i, "name") != null && !value(i, "name").isEmpty())
                        bannedUsers.add(value(i, "name").toLowerCase());
                    if (value(i, "ip") != null && !value(i, "ip").isEmpty())
                        bannedIPs.add(value(i, "ip"));
                }
            }
        };
        new ServerQuery(this, "SELECT token, username, expires FROM " + sessionTable) {
            public void done() {
                for (int i = 0; i < responseSize(); i++)
                    sessions.put(value(i, "token"), new Session(value(i, "username"), Long.parseLong(value(i, "expires"))));
                if (!failed())
                    Console.output("Login", "Ready. " + sessions.size() + " live sessions, " + (bannedUsers.size() + bannedIPs.size()) + " bans.");
                Main.launcher.nextStage();
            }
        };
    }

    // -------------------------------------------------------------- config

    /** How long a login lasts, in seconds. Default one week. */
    public void setSessionSeconds(int s) { sessionSeconds = Math.max(60, s); }
    public int sessionSeconds() { return sessionSeconds; }
    /** Allow or refuse new registrations. */
    public void setRegistrationOpen(boolean b) { registrationOpen = b; }

    // ------------------------------------------------------------ accounts

    /** Create an account and log it in. */
    public void register(final String username, final String password, final String email, final String ip, final Callback cb) {
        if (!registrationOpen) {
            cb.result(new Result(false, "closed", "Registration is closed."));
            return;
        }
        if (username == null || !username.matches("[A-Za-z0-9_]{3,20}")) {
            cb.result(new Result(false, "bad-username", "Usernames are 3 to 20 letters, digits or underscores."));
            return;
        }
        if (password == null || password.length() < 6 || password.length() > 72) {
            cb.result(new Result(false, "bad-password", "Passwords are 6 to 72 characters."));
            return;
        }
        long now = System.currentTimeMillis();
        long[] reg = registrations.get(ip);
        if (reg != null && now - reg[1] < 3600000 && reg[0] >= MAX_REGISTRATIONS_PER_HOUR) {
            cb.result(new Result(false, "locked", "Too many accounts created from this address. Try again later."));
            return;
        }
        final String mail = email == null ? "" : (email.length() > 190 ? email.substring(0, 190) : email);
        new ServerQuery(this, "SELECT COUNT(*) FROM " + users + " WHERE username = ?", username) {
            public void done() {
                if (failed()) {
                    cb.result(new Result(false, "error", "The account service is unavailable right now."));
                    return;
                }
                if (count() > 0) {
                    cb.result(new Result(false, "taken", "That username is taken."));
                    return;
                }
                new ServerQuery(LoginHandler.this, "INSERT INTO " + users + " (username, password, email) VALUES (?, ?, ?)", username, hash(password), mail) {
                    public void done() {
                        if (failed()) {
                            cb.result(new Result(false, "taken", "That username is taken."));
                            return;
                        }
                        long t = System.currentTimeMillis();
                        long[] r = registrations.get(ip);
                        if (r == null || t - r[1] >= 3600000)
                            registrations.put(ip, new long[]{1, t});
                        else
                            r[0]++;
                        Console.output("Login", "New account: " + username);
                        Result res = new Result(true, "ok", "Account created.");
                        res.username = username;
                        res.token = openSession(username);
                        cb.result(res);
                    }
                };
            }
        };
    }

    /** Check a username and password and, if they match, open a session. */
    public void login(final String username, final String password, final String ip, final Callback cb) {
        check(username, password, ip, true, cb);
    }

    /** Check a username and password without opening a session. For logins that don't use cookies, such as a game socket. */
    public void verify(final String username, final String password, final String ip, final Callback cb) {
        check(username, password, ip, false, cb);
    }

    private void check(final String username, final String password, final String ip, final boolean session, final Callback cb) {
        if (username == null || password == null || username.isEmpty() || username.length() > 32 || password.length() > 72) {
            cb.result(new Result(false, "invalid", "Wrong username or password."));
            return;
        }
        final String key = username.toLowerCase() + "|" + ip;
        long[] a = attempts.get(key);
        if (a != null && a[1] > System.currentTimeMillis()) {
            cb.result(new Result(false, "locked", "Too many failed attempts. Try again in a few minutes."));
            return;
        }
        if (bannedUsers.contains(username.toLowerCase())) {
            cb.result(new Result(false, "banned", "This account is banned."));
            return;
        }
        new ServerQuery(this, "SELECT username, password, privileges FROM " + users + " WHERE username = ?", username) {
            public void done() {
                if (failed()) {
                    cb.result(new Result(false, "error", "The account service is unavailable right now."));
                    return;
                }
                if (responseSize() == 0 || !matches(password, value("password"))) {
                    long[] at = attempts.get(key);
                    if (at == null)
                        attempts.put(key, at = new long[]{0, 0});
                    if (++at[0] >= MAX_ATTEMPTS) {
                        at[0] = 0;
                        at[1] = System.currentTimeMillis() + LOCKOUT_MS;
                        Console.output("Login", "Locked " + username + " from " + ip + " for 5 minutes.");
                    }
                    cb.result(new Result(false, "invalid", "Wrong username or password."));
                    return;
                }
                attempts.remove(key);
                Result res = new Result(true, "ok", "Logged in.");
                res.username = value("username");
                try {
                    res.privileges = Integer.parseInt(value("privileges"));
                } catch (NumberFormatException e) { /* stays 0 */ }
                if (session)
                    res.token = openSession(res.username);
                cb.result(res);
            }
        };
    }

    // ------------------------------------------------------------ sessions

    private String openSession(String username) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = hex(raw);
        long expires = System.currentTimeMillis() + sessionSeconds * 1000L;
        String stored = sha256(token);
        sessions.put(stored, new Session(username, expires));
        new ServerQuery(this, "INSERT INTO " + sessionTable + " (token, username, expires) VALUES (?, ?, ?)", stored, username, expires);
        return token;
    }

    /** The account a session token belongs to, or null if the token is missing, unknown or expired. */
    public String sessionUser(String token) {
        if (token == null || token.length() != 64)
            return null;
        String stored = sha256(token);
        Session s = sessions.get(stored);
        if (s == null)
            return null;
        if (s.expires < System.currentTimeMillis() || bannedUsers.contains(s.user.toLowerCase())) {
            sessions.remove(stored);
            return null;
        }
        return s.user;
    }

    /** End a session. */
    public void logout(String token) {
        if (token == null || token.length() != 64)
            return;
        String stored = sha256(token);
        if (sessions.remove(stored) != null)
            new ServerQuery(this, "DELETE FROM " + sessionTable + " WHERE token = ?", stored);
    }

    public int sessionCount() { return sessions.size(); }

    // ---------------------------------------------------------------- bans

    public boolean ipBanned(String ip) { return ip != null && bannedIPs.contains(ip); }
    public boolean userBanned(String name) { return name != null && bannedUsers.contains(name.toLowerCase()); }

    public void banUser(String name) {
        if (bannedUsers.add(name.toLowerCase()))
            new ServerQuery(this, "INSERT INTO " + bans + " (name, ip) VALUES (?, '')", name.toLowerCase());
    }

    public void banIP(String ip) {
        if (bannedIPs.add(ip))
            new ServerQuery(this, "INSERT INTO " + bans + " (name, ip) VALUES ('', ?)", ip);
    }

    public void unbanUser(String name) {
        if (bannedUsers.remove(name.toLowerCase()))
            new ServerQuery(this, "DELETE FROM " + bans + " WHERE name = ?", name.toLowerCase());
    }

    public void unbanIP(String ip) {
        if (bannedIPs.remove(ip))
            new ServerQuery(this, "DELETE FROM " + bans + " WHERE ip = ?", ip);
    }

    public Set<String> bannedUsers() { return new HashSet<>(bannedUsers); }
    public Set<String> bannedIPs() { return new HashSet<>(bannedIPs); }

    // -------------------------------------------------------------- hashing

    /** Hash a password for storage: {@code pbkdf2$iterations$salt$hash}, salt and hash in Base64. */
    public String hash(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        return "pbkdf2$" + PBKDF2_ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(pbkdf2(password, salt, PBKDF2_ITERATIONS));
    }

    /** True if {@code password} is the one {@code stored} was made from. */
    public static boolean matches(String password, String stored) {
        if (password == null || stored == null)
            return false;
        String[] p = stored.split("\\$");
        if (p.length != 4 || !p[0].equals("pbkdf2"))
            return false;
        try {
            byte[] expected = Base64.getDecoder().decode(p[3]);
            byte[] actual = pbkdf2(password, Base64.getDecoder().decode(p[2]), Integer.parseInt(p[1]));
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 is not available in this JVM", e);
        }
    }

    private static String sha256(String s) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b)
            s.append(String.format("%02x", x));
        return s.toString();
    }

    public void serverAction(ServerQuery q) { }
}
