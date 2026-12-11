package me.alex4386.typhon.remote;

import java.io.Console;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * The server process's terminal, past the logging framework: a line printed here is not in
 * latest.log. Paper and Fabric send what the console is told to their logger, so a link with its
 * secret would end up in the log file; this is used for it instead.
 */
public final class ConsoleOut {
    private ConsoleOut() {}

    /**
     * Whether the process runs in a terminal. Without one (a panel or a service manager reading the
     * output) the output may be recorded anyway, so a host should not count on it.
     */
    public static boolean available() {
        Console c = System.console();
        return c != null && c.isTerminal();
    }

    /** Prints a line straight to the process's standard output. */
    public static void print(String line) {
        // a new stream on the descriptor: System.out is the logger's on Paper and Fabric. Not closed,
        // which would close the descriptor.
        @SuppressWarnings("resource")
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        out.println(line);
        out.flush();
    }
}
