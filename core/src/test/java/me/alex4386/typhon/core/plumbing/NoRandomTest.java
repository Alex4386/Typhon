package me.alex4386.typhon.core.plumbing;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Nothing below the ground is rolled: the plumbing, the conduit physics and the fields use no random generator. */
class NoRandomTest {
    private static final String[] PACKAGES = {"plumbing", "physics", "field", "heat", "water", "gas", "express", "engine", "command", "geo", "terrain"};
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
}
