package me.alex4386.typhon.core.testing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A table of measured numbers: printed, and written to {@code build/reports/benchmarks/<name>.txt}.
 * Benchmarks report; they never assert a timing.
 */
public final class BenchmarkReport {
    private final String name;
    private final List<String> lines = new ArrayList<>();

    public BenchmarkReport(String name, String header) {
        this.name = name;
        lines.add(name + " (" + System.getProperty("java.vm.name") + " " + Runtime.version() + ", "
                + Runtime.getRuntime().availableProcessors() + " processors)");
        lines.add(header);
    }

    public void row(String format, Object... values) {
        lines.add(String.format(Locale.ROOT, format, values));
    }

    /** Runs the task a few times unmeasured, then returns the best time of {@code rounds} runs, in nanoseconds. */
    public static long best(int rounds, Runnable task) {
        for (int i = 0; i < 3; i++) task.run();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < rounds; i++) {
            long start = System.nanoTime();
            task.run();
            best = Math.min(best, System.nanoTime() - start);
        }
        return best;
    }

    public void write() throws IOException {
        String text = String.join(System.lineSeparator(), lines) + System.lineSeparator();
        System.out.print(text);
        Path directory = Path.of("build", "reports", "benchmarks");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(name + ".txt"), text);
    }
}
