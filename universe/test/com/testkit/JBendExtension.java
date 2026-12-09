package com.testkit;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import com.Launcher;
import com.Main;
import com.server.Server;

/**
 * Gives every test a clean slate: a fresh {@link Launcher} in {@code Main.launcher}
 * (JBend reaches it statically), the server log captured instead of printed, and
 * every server the test started stopped afterwards. A failing test gets its log
 * printed, so a failure in CI comes with the server's side of the story.
 */
public class JBendExtension implements BeforeEachCallback, AfterEachCallback {

    private static final PrintStream REAL_OUT = System.out;
    private static volatile ByteArrayOutputStream captured = new ByteArrayOutputStream();

    /**
     * Everything printed goes to the current test's buffer. The stream stays in place between
     * tests, so a line a background thread prints late lands in a buffer instead of the console.
     */
    private static final PrintStream CAPTURE = new PrintStream(new java.io.OutputStream() {
        @Override public void write(int b) { captured.write(b); }
        @Override public void write(byte[] b, int off, int len) { captured.write(b, off, len); }
    }, true);

    @Override
    public void beforeEach(ExtensionContext context) {
        captured = new ByteArrayOutputStream();
        System.setOut(CAPTURE);
        System.setErr(CAPTURE);
        Main.launcher = new Launcher();
        Server.DEBUG_LEVEL = 0;
    }

    @Override
    public void afterEach(ExtensionContext context) {
        TestKit.stopAll();
        for (Server s : Main.launcher.servers()) // ones the launcher started itself
            s.stop();
        TestKit.sleep(Main.launcher.servers().isEmpty() ? 0 : 300);
        // a test skipped by an assumption (no test database) is not a failure: no log for it
        if (context.getExecutionException().filter(e -> !(e instanceof org.opentest4j.TestAbortedException)).isPresent()) {
            REAL_OUT.println("---- log of " + context.getDisplayName() + " ----");
            REAL_OUT.print(log());
            REAL_OUT.println("---- end of log ----");
        }
    }

    /** Everything printed since the test began. */
    public static synchronized String log() {
        return new String(captured.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Forget what has been printed so far, to look only at what comes next. */
    public static synchronized void clearLog() {
        captured.reset();
    }
}
