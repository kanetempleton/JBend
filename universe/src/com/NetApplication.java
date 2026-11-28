package com;

/**
 * Your application's own thread, if it needs one: a game loop, a scheduler,
 * anything that should run alongside the servers. Name the class in an
 * {@code app} block of {@code application.conf}:
 *
 * <pre>
 * app:
 * class com.game.Engine
 * </pre>
 *
 * <p>The launcher creates it (it needs a public no-argument constructor) and
 * starts it once every server before it in the file is up. Any
 * {@code Runnable} works there; extending this class just gives you a name and
 * a ticking loop for free.</p>
 */
public abstract class NetApplication implements Runnable {

    private volatile boolean running = true;

    /** A short name for the log. */
    public abstract String getAppName();

    /** Called once, on the application's thread, before the first tick. */
    public void start() { }

    /** Called over and over, {@link #tickMillis()} apart, until {@link #stop()}. */
    public abstract void runApplication();

    /** Milliseconds between calls to {@link #runApplication()}. Default 1000. */
    public int tickMillis() { return 1000; }

    public void stop() { running = false; }

    public final void run() {
        try {
            start();
        } finally {
            Main.launcher.nextStage();
        }
        while (running) {
            try {
                runApplication();
            } catch (Exception e) {
                e.printStackTrace();
            }
            try {
                Thread.sleep(Math.max(1, tickMillis()));
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
