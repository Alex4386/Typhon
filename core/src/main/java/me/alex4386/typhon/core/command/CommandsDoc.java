package me.alex4386.typhon.core.command;

import java.util.ArrayList;
import java.util.List;

/**
 * The command table of {@code .github/docs/commands.md}, generated from the tree: a test compares
 * the page with it, so the page cannot drift from the commands.
 */
public final class CommandsDoc {
    private CommandsDoc() {}

    public static final String START = "<!-- commands: generated from the command tree, do not edit by hand -->";
    public static final String END = "<!-- end of commands -->";

    /** One row per command that runs, in tree order: usage, what it does, its permission and who has it. */
    public static List<String> table(CommandTree tree) {
        List<String> rows = new ArrayList<>();
        rows.add("| Command | What it does | Permission |");
        rows.add("|---|---|---|");
        for (Node n : tree.all()) {
            if (!n.executable()) continue;
            Permission p = n.permission();
            String who = p.grant() == Permission.Grant.EVERYONE ? " (everyone)" : "";
            // the verbs of the Paper plugin's own engines; the Fabric mod runs goto, cool, inspect and web as well, and palette alone
            HostActions.Verb v = n.verb();
            String host = v == HostActions.Verb.PALETTE ? " Fabric mod only."
                    : v != null && v != HostActions.Verb.TELEPORT && v != HostActions.Verb.COOL && v != HostActions.Verb.INSPECT
                    && v != HostActions.Verb.WEB
                    ? " Paper plugin only." : "";
            rows.add("| `" + n.usage().replace("|", "\\|") + "` | " + n.help().replace("|", "\\|") + "." + host + " | `" + p.node() + "`" + who + " |");
        }
        return rows;
    }
}
