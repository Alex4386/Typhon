package me.alex4386.typhon.core.command;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * No old command or node name is mentioned outside the rename tables of the changelog: every
 * tracked source and document is searched. The design notes ({@code docs/v1}, {@code docs/ai})
 * describe the history and are left out.
 */
class OldNamesTest {
    /** The old colon node keys, and the old command words as they were typed. */
    static final Pattern OLD = Pattern.compile("\\b(erupt|lavaflow|vent|bombs|explosion|succession|ash|autostart|magma):[a-zA-Z]"
            + "|[ /]mainvent\\b|[ /]subvent\\b|typhon successor|/typhon succession|quickcool|bluemap_rerender|enable-world|disable-world"
            + "|gaia worlds|gaia bubble|debug inspect|magmachamber|lavadome|updaterate| autostart (enable|disable)");

    @Test
    void noOldNameIsMentionedOutsideTheRenameTables() throws IOException, InterruptedException {
        Path root = Path.of("..").toAbsolutePath().normalize();
        Process git;
        try {
            git = new ProcessBuilder("git", "ls-files").directory(root.toFile()).redirectErrorStream(true).start();
        } catch (IOException e) {
            assumeTrue(false, "git is not available: " + e.getMessage());
            return;
        }
        List<String> files = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        assumeTrue(git.waitFor() == 0 && !files.isEmpty(), "not a git checkout");
        List<String> found = new ArrayList<>();
        for (String name : files) {
            if (name.startsWith("docs/v1/") || name.startsWith("docs/ai/") || name.equals("CHANGELOG.md") || name.endsWith("package-lock.json")
                    || name.endsWith("OldNamesTest.java") || name.endsWith("CommandTreeTest.java")) continue;
            if (!(name.endsWith(".java") || name.endsWith(".md") || name.endsWith(".ts") || name.endsWith(".tsx") || name.endsWith(".yml")
                    || name.endsWith(".json") || name.endsWith(".kts"))) continue;
            Path file = root.resolve(name);
            if (!Files.isRegularFile(file)) continue;
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (java.nio.charset.MalformedInputException e) {
                continue; // not text
            }
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = OLD.matcher(lines.get(i));
                if (m.find()) found.add(name + ":" + (i + 1) + ": " + m.group());
            }
        }
        assertTrue(found.isEmpty(), "old names outside the rename tables:\n" + String.join("\n", found));
    }
}
