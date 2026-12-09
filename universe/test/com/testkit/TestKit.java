package com.testkit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.server.Server;
import com.server.protocol.Protocol;

/** Small helpers the tests share. */
public final class TestKit {

    private static final List<Server> started = new ArrayList<>();
    private static final List<Thread> threads = new ArrayList<>();

    private TestKit() { }

    /** A port nothing is listening on right now. */
    public static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            s.setReuseAddress(true);
            return s.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Start a server for {@code p} on its own thread and wait until its port is open. */
    public static Server start(Protocol p) {
        return start(new Server(p));
    }

    public static Server start(Server s) {
        Thread t = new Thread(s, "test-" + s.getAPI().getName() + ":" + s.getPort());
        t.setDaemon(true);
        synchronized (started) {
            started.add(s);
            threads.add(t);
        }
        t.start();
        await(s::isRunning, 5000, "server on port " + s.getPort() + " to start");
        return s;
    }

    /**
     * Add a thread to an application whose launcher has already started, and
     * have the launcher start it, as it would the next block of a config file.
     */
    public static void launch(Runnable r, String name) {
        com.Main.launcher.loadThread(r, name);
        com.Main.launcher.nextStage();
    }

    /** Stop every server started with {@link #start}. Called after each test. */
    public static void stopAll() {
        List<Server> copy;
        List<Thread> ts;
        synchronized (started) {
            copy = new ArrayList<>(started);
            ts = new ArrayList<>(threads);
            started.clear();
            threads.clear();
        }
        for (Server s : copy)
            s.stop();
        for (Thread t : ts) {
            try {
                t.join(2000); // so its last log line lands in this test's log
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Wait until {@code condition} holds, failing the test after {@code ms}. */
    public static void await(BooleanSupplier condition, long ms, String what) {
        if (!awaitQuietly(condition, ms))
            throw new AssertionError("Timed out after " + ms + "ms waiting for " + what);
    }

    /** Wait until {@code condition} holds or {@code ms} pass. Returns whether it held. */
    public static boolean awaitQuietly(BooleanSupplier condition, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean())
                return true;
            sleep(10);
        }
        return condition.getAsBoolean();
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Write a file (creating its directories) and return its path. */
    public static Path write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, text.getBytes(StandardCharsets.UTF_8));
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++)
            b.append(c);
        return b.toString();
    }
}
