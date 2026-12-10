package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.testing.BenchmarkReport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;

/**
 * What a command costs on the server thread: building the tree, dispatching a line, completing a
 * token, the schema the web API serves, and a guided start (one style solve and the sizing of its decline).
 */
@Tag("benchmark")
class CommandBenchmark {
    @Test
    void commandCost() throws IOException {
        CommandTreeTest.TestHost host = new CommandTreeTest.TestHost();
        try {
            CommandTree tree = TyphonCommands.build(host);
            CommandTreeTest.TestSender console = CommandTreeTest.TestSender.console();
            tree.dispatch(console, "typhon", new String[] {"create", "Etna", "guided", "at", "0", "100", "0", "w"});
            BenchmarkReport report = new BenchmarkReport("CommandBenchmark", String.format("%-44s %12s", "what", "µs"));
            report.row("%-44s %12.1f", "build the tree", BenchmarkReport.best(20, () -> TyphonCommands.build(host)) / 1e3);
            report.row("%-44s %12.1f", "dispatch /volcano Etna", BenchmarkReport.best(50, () -> tree.dispatch(console, "volcano", new String[] {"Etna"})) / 1e3);
            report.row("%-44s %12.1f", "dispatch /volcano Etna plumbing", BenchmarkReport.best(50,
                    () -> tree.dispatch(console, "volcano", new String[] {"Etna", "plumbing"})) / 1e3);
            report.row("%-44s %12.1f", "complete /volcano Etna vent main set m", BenchmarkReport.best(50,
                    () -> tree.complete(console, "volcano", new String[] {"Etna", "vent", "main", "set", "m"})) / 1e3);
            report.row("%-44s %12.1f", "schema (web)", BenchmarkReport.best(20, tree::schema) / 1e3);
            report.row("%-44s %12.1f", "guided start hawaiian for 6h (solve + size)", BenchmarkReport.best(5, () -> {
                tree.dispatch(console, "volcano", new String[] {"Etna", "start", "hawaiian", "for", "6h"});
                tree.dispatch(console, "volcano", new String[] {"Etna", "stop"});
            }) / 1e3);
            tree.dispatch(console, "volcano", new String[] {"Etna", "start", "hawaiian", "for", "6h"});
            report.row("%-44s %12.1f", "extend 2d (resize the decline)", BenchmarkReport.best(20, () -> {
                tree.dispatch(console, "volcano", new String[] {"Etna", "vent", "main", "extend", "2d"});
            }) / 1e3);
            report.write();
        } finally {
            host.runtime.close();
        }
    }
}
