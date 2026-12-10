package me.alex4386.typhon.core.settings;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The published defaults table (.github/docs/settings.md) and the registry say the same. */
class SettingsDocTest {
    @Test
    void everyBuiltInSettingIsInTheDocsWithItsDefault() throws IOException {
        Path doc = Path.of("..", ".github", "docs", "settings.md"); // tests run in the core project directory
        assertTrue(Files.isRegularFile(doc), "missing " + doc.toAbsolutePath());
        List<String> lines = Files.readAllLines(doc);
        for (Setting s : Settings.all()) {
            if (s.key.contains("test")) continue; // registered by other tests
            String row = "| `" + s.key + "` | " + s.defaultText + " | " + s.unit + " | "
                    + (s.apply == Setting.Apply.PINNED ? "pinned" : "live") + " | "
                    + s.scope.name().toLowerCase(java.util.Locale.ROOT) + " |";
            assertTrue(lines.stream().anyMatch(l -> l.startsWith(row)), "settings.md has no row starting with: " + row);
        }
    }
}
