package com.util;

import com.Main;
import com.console.Console;
import com.db.DatabaseManager;
import com.db.DatabaseUtility;
import com.db.ServerQuery;

/**
 * A background thread that keeps a long-running server healthy. Every interval
 * it runs a trivial query, which keeps the database connection from idling out
 * (and reopens it if it already has), and prints one line of vital signs to the
 * log.
 */
public class CareTaker extends DatabaseUtility implements Runnable {

    private final long intervalMs;

    /** @param intervalMs time between checks, in milliseconds; at least one second */
    public CareTaker(long intervalMs) {
        this.intervalMs = Math.max(1000, intervalMs);
    }

    public void run() {
        Console.output("CareTaker", "Checking in every " + (intervalMs / 1000) + "s.");
        Main.launcher.nextStage();
        while (true) {
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException e) {
                return;
            }
            final DatabaseManager db = Main.launcher.databaseManager();
            if (db != null) {
                new ServerQuery(this, "SELECT 1") {
                    public void done() {
                        if (failed())
                            Console.output("CareTaker", "Database check failed: " + error());
                    }
                };
            }
            Runtime rt = Runtime.getRuntime();
            long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            Console.output("CareTaker", "up " + Main.launcher.uptimeString() + ", " + Main.launcher.totalConnections() + " connections, "
                    + usedMb + " MB heap" + (db != null ? ", " + db.queriesRun() + " queries (" + db.queryErrors() + " failed)" : ""));
        }
    }

    public void serverAction(ServerQuery q) { }
}
