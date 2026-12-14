package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nothing is rolled: the plumbing, the conduit physics, the fields and the products (deposits, bombs,
 * tephra, flows, the air, displays) use no random generator, and no product blows up the world with the
 * game's explosions: physics decides what happens.
 */
class NoRandomTest {
    private static final String[] PACKAGES = {"plumbing", "physics", "field", "heat", "water", "gas", "express", "engine", "command", "geo", "terrain",
            "deposit", "products", "atmos", "display", "lava", "stress", "world", "visual", "inspect"};
    private static final String[] FORBIDDEN = {"java.util.Random", "RandomGenerator", "ThreadLocalRandom", "Math.random", "SecureRandom", "SplittableRandom"};

    @Test
    void noRandomGeneratorInTheSubsurface() throws IOException {
        Path root = Path.of("src/main/java/me/alex4386/typhon/core");
        assertTrue(Files.isDirectory(root.resolve("plumbing")), "run from the core module: " + root.toAbsolutePath());
        List<String> found = new ArrayList<>();
        int files = 0;
        for (String name : PACKAGES) {
            Path dir = root.resolve(name);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    files++;
                    String text = Files.readString(file);
                    for (String word : FORBIDDEN) if (text.contains(word)) found.add(file.getFileName() + ": " + word);
                }
            }
        }
        assertTrue(files > 30, "only " + files + " files read");
        assertTrue(found.isEmpty(), "random generators below the ground: " + found);
    }

    /** The v0 plugin's explosions, which the products stage deletes (P3, P4); nothing else may add one. */
    private static final List<String> LEGACY_EXPLOSIONS = List.of("VolcanoBomb.java", "VolcanoBombs.java", "VolcanoExplosion.java",
            "VolcanoAutoStart.java", "VolcanoVent.java");

    @Test
    void noGameExplosionsInProductCode() throws IOException {
        List<String> found = new ArrayList<>();
        int files = 0;
        for (String module : new String[] {".", "../fabric", "../server-bukkit", "../paper-nms"}) {
            Path dir = Path.of(module, "src", "main", "java");
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    files++;
                    if (LEGACY_EXPLOSIONS.contains(file.getFileName().toString())) continue;
                    String text = Files.readString(file);
                    if (text.contains("createExplosion") || text.contains(".explode(")) found.add(module + ": " + file.getFileName());
                }
            }
        }
        assertTrue(files > 100, "only " + files + " files read");
        assertTrue(found.isEmpty(), "game explosions: " + found);
    }
}
