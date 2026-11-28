package com;

/**
 * The entry point, and deliberately almost empty. Everything a JBend
 * application does is described in {@code config/application.conf}: which
 * servers to start, on which ports, with which handlers, and against which
 * database. See the documentation for the file's format.
 *
 * <pre>
 * java -cp ... com.Main                    reads config/application.conf
 * java -cp ... com.Main path/to/other.conf reads that file instead
 * </pre>
 */
public class Main {

    public static Launcher launcher;

    public static void main(String[] args) {
        launcher = new Launcher(args.length > 0 ? args[0] : Launcher.DEFAULT_CONFIG);
        launcher.startThreads();
    }
}
