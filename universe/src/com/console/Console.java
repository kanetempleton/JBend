package com.console;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.Main;
import com.db.DatabaseManager;
import com.server.Server;
import com.server.login.LoginHandler;
import com.server.protocol.HTTP;

/**
 * The operator's console: type commands into the terminal the server runs in.
 * Type {@code help} for the list.
 *
 * <p>Applications add commands of their own with {@link #register}:</p>
 *
 * <pre>
 * Console.register("players", "", "List the players in the game", args -&gt; game.listPlayers());
 * </pre>
 *
 * <p>When there is no terminal (under systemd, or with input redirected from
 * {@code /dev/null}) the console simply stops reading; logging through
 * {@link #output} keeps working.</p>
 */
public class Console implements Runnable {

    /** A console command's code. {@code args[0]} is the command name. */
    public interface Handler {
        void run(String[] args);
    }

    private static class Entry {
        final String usage, help;
        final Handler handler;
        Entry(String u, String h, Handler x) { usage = u; help = h; handler = x; }
    }

    private static final Map<String, Entry> commands = new TreeMap<>();
    private final BufferedReader reader;

    public Console(BufferedReader br) {
        reader = br;
        registerBuiltIns();
    }

    /** Add a command, or replace one with the same name. */
    public static void register(String name, String usage, String help, Handler h) {
        synchronized (commands) {
            commands.put(name.toLowerCase(), new Entry(usage, help, h));
        }
    }

    // ------------------------------------------------------------- logging

    /** Print a line to the log, tagged with where it came from. */
    public static void output(String from, String msg) {
        System.out.println("[" + from + "] " + msg);
    }

    public static void output(String msg) {
        System.out.println("[JBend] " + msg);
    }

    public static void log(String msg) {
        output(msg);
    }

    // ----------------------------------------------------------------- run

    public void run() {
        Main.launcher.nextStage();
        try {
            String line;
            while ((line = reader.readLine()) != null)
                processCommand(line);
        } catch (IOException e) {
            // no terminal; nothing to read
        }
    }

    /** Run one command line, exactly as if it had been typed. */
    public static void processCommand(String line) {
        line = line.trim();
        if (line.isEmpty())
            return;
        String[] args = line.split("\\s+");
        Entry e;
        synchronized (commands) {
            e = commands.get(args[0].toLowerCase());
        }
        if (e == null) {
            output("Console", "Unknown command '" + args[0] + "'. Type 'help'.");
            return;
        }
        try {
            e.handler.run(args);
        } catch (Exception ex) {
            output("Console", "Command failed: " + ex);
        }
    }

    // ------------------------------------------------------------ built-ins

    private static List<Server> pick(String[] args, int at) {
        List<Server> all = Main.launcher.servers();
        if (args.length <= at || args[at].equalsIgnoreCase("all"))
            return all;
        List<Server> out = new ArrayList<>();
        for (Server s : all)
            if (String.valueOf(s.getPort()).equals(args[at]) || s.getAPI().getName().equalsIgnoreCase(args[at]))
                out.add(s);
        if (out.isEmpty())
            output("Console", "No server on port or named '" + args[at] + "'.");
        return out;
    }

    private void registerBuiltIns() {
        register("help", "", "List the commands", args -> {
            synchronized (commands) {
                for (Map.Entry<String, Entry> c : commands.entrySet())
                    System.out.println(String.format("  %-34s %s", c.getKey() + (c.getValue().usage.isEmpty() ? "" : " " + c.getValue().usage), c.getValue().help));
            }
        });
        register("status", "", "Uptime, servers, database and sessions", args -> {
            output("Console", Main.launcher.getApplicationName() + " " + Main.launcher.appVersion() + " on JBend " + com.Launcher.JBEND_VERSION + ", up " + Main.launcher.uptimeString());
            for (Server s : Main.launcher.servers())
                output("Console", String.format("  %-10s %s:%d  %s, %d open, %d accepted", s.getAPI().getName(), s.getBindAddress(), s.getPort(),
                        s.isRunning() ? "running" : "NOT RUNNING", s.numConnections(), s.totalAccepted()));
            DatabaseManager db = Main.launcher.databaseManager();
            if (db != null)
                output("Console", "  database   " + db.getDatabaseName() + "@" + db.getURL() + ":" + db.getPort() + "  " + (db.isConnected() ? "connected" : "NOT CONNECTED")
                        + ", " + db.queriesRun() + " queries, " + db.queryErrors() + " failed, " + db.pending() + " waiting");
            LoginHandler lh = Main.launcher.getLoginHandler();
            if (lh != null)
                output("Console", "  login      " + lh.sessionCount() + " sessions");
        });
        register("threads", "", "The launcher's threads, in start order", args -> {
            for (String t : Main.launcher.threadNames())
                output("Console", "  " + t);
        });
        register("connections", "[port|name]", "List open connections", args -> {
            String[] buf = {""};
            for (Server s : pick(args, 1))
                s.printConnectionsInfo(buf);
        });
        register("kick", "<port|name> <id|all>", "Close a connection, or all of a server's", args -> {
            if (args.length < 3) {
                output("Console", "Usage: kick <port|name> <id|all>");
                return;
            }
            for (Server s : pick(args, 1)) {
                if (args[2].equalsIgnoreCase("all"))
                    s.dropAllConnections();
                else if (s.kickConnection(Integer.parseInt(args[2])) == 0)
                    output("Console", "No connection " + args[2] + " on port " + s.getPort() + ".");
            }
        });
        register("ping", "[port|name]", "Ping clients; drop those that don't answer in 5s", args -> {
            for (Server s : pick(args, 1))
                if (!(s.getAPI() instanceof HTTP))
                    s.pingpongCheck();
        });
        register("ban", "user|ip <value>", "Ban an account or an address", args -> banCommand(args, true));
        register("unban", "user|ip <value>", "Lift a ban", args -> banCommand(args, false));
        register("bans", "", "List bans", args -> {
            LoginHandler lh = Main.launcher.getLoginHandler();
            if (lh == null) {
                output("Console", "No login block is configured.");
                return;
            }
            output("Console", "Banned users: " + lh.bannedUsers());
            output("Console", "Banned addresses: " + lh.bannedIPs());
        });
        register("mysql", "info | reconnect | <sql>", "Database details, reconnect, or run a statement", args -> {
            DatabaseManager db = Main.launcher.databaseManager();
            if (db == null) {
                output("Console", "No dataserver block is configured.");
                return;
            }
            if (args.length < 2 || args[1].equalsIgnoreCase("info")) {
                output("Console", db.getDatabaseName() + " at " + db.getURL() + ":" + db.getPort() + " as " + db.getDatabaseUser() + ", "
                        + (db.isConnected() ? "connected" : "not connected") + ", table prefix '" + db.getTablePrefix() + "'");
            } else if (args[1].equalsIgnoreCase("reconnect")) {
                db.connectToDatabase();
            } else {
                db.query(null, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            }
        });
        register("routes", "", "The web server's routes", args -> {
            for (Server s : Main.launcher.servers())
                if (s.getAPI() instanceof HTTP)
                    for (String r : ((HTTP) s.getAPI()).routeList())
                        output("Console", "  :" + s.getPort() + " " + r);
        });
        register("debug", "<0|1|2>", "Log nothing extra, connections, or every message", args -> {
            if (args.length > 1)
                Server.DEBUG_LEVEL = Integer.parseInt(args[1]);
            output("Console", "Debug level " + Server.DEBUG_LEVEL);
        });
        register("stop", "", "Shut the application down", args -> {
            output("Console", "Stopping.");
            for (Server s : Main.launcher.servers())
                s.stop();
            System.exit(0);
        });
    }

    private static void banCommand(String[] args, boolean ban) {
        LoginHandler lh = Main.launcher.getLoginHandler();
        if (lh == null) {
            output("Console", "No login block is configured.");
            return;
        }
        if (args.length < 3 || !(args[1].equalsIgnoreCase("user") || args[1].equalsIgnoreCase("ip"))) {
            output("Console", "Usage: " + args[0] + " user|ip <value>");
            return;
        }
        boolean user = args[1].equalsIgnoreCase("user");
        if (ban && user) lh.banUser(args[2]);
        else if (ban) lh.banIP(args[2]);
        else if (user) lh.unbanUser(args[2]);
        else lh.unbanIP(args[2]);
        output("Console", (ban ? "Banned " : "Unbanned ") + args[1] + " " + args[2] + ".");
        if (ban) // a ban takes effect on live connections too
            for (Server s : Main.launcher.servers())
                for (com.server.entity.ServerConnection c : s.getConnections())
                    if (user ? args[2].equalsIgnoreCase(c.getUser()) : args[2].equals(c.getClientIP()))
                        s.dropNow(c);
    }
}
