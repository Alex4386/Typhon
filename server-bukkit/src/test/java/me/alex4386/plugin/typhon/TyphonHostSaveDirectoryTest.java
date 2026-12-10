package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Where the plugin puts a world's {@code typhon} folder. The block side of the plugin's
 * {@code HostWorld} cannot run here: Bukkit's {@code Material} needs the registries of a live server.
 */
class TyphonHostSaveDirectoryTest {
    @TempDir
    Path dir;

    /** A Bukkit world as far as the resolver asks: a folder, a key, an environment. */
    private static World world(Path path, World.Environment environment, String key) {
        UUID uid = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorldPath" -> path;
                    case "getKey" -> NamespacedKey.minecraft(key);
                    case "getEnvironment" -> environment;
                    case "getUID" -> uid;
                    case "toString" -> "world";
                    default -> throw new UnsupportedOperationException(method.toString());
                });
    }

    @Test
    void theSaveFolderIsTheOneHoldingTheRegionFiles() throws Exception {
        Path fresh = Files.createDirectories(dir.resolve("a"));
        assertEquals(fresh, TyphonHost.saveDirectory(world(fresh, World.Environment.NORMAL, "overworld")),
                "nothing saved yet: the world folder");

        Path rooted = Files.createDirectories(dir.resolve("b"));
        Files.createDirectories(rooted.resolve("region"));
        Files.createDirectories(rooted.resolve("DIM-1").resolve("region"));
        assertEquals(rooted, TyphonHost.saveDirectory(world(rooted, World.Environment.NORMAL, "overworld")));

        Path nether = Files.createDirectories(dir.resolve("c"));
        Files.createDirectories(nether.resolve("DIM-1").resolve("region"));
        assertEquals(nether.resolve("DIM-1"),
                TyphonHost.saveDirectory(world(nether, World.Environment.NETHER, "the_nether")));

        Path keyed = Files.createDirectories(dir.resolve("d"));
        Path folder = keyed.resolve("dimensions").resolve("minecraft").resolve("the_end");
        Files.createDirectories(folder.resolve("region"));
        Files.createDirectories(keyed.resolve("DIM1").resolve("region"));
        assertEquals(folder, TyphonHost.saveDirectory(world(keyed, World.Environment.THE_END, "the_end")),
                "the keyed folder wins where both exist");
    }

    @Test
    void theFolderIsLookedForOncePerWorld() throws Exception {
        Path root = Files.createDirectories(dir.resolve("e"));
        World world = world(root, World.Environment.NETHER, "the_nether");
        assertEquals(root, TyphonHost.saveDirectory(world));
        Files.createDirectories(root.resolve("DIM-1").resolve("region"));
        assertEquals(root, TyphonHost.saveDirectory(world), "a running world's data does not move");
        TyphonHost.forget(world);
        assertEquals(root.resolve("DIM-1"), TyphonHost.saveDirectory(world), "looked for again once the world was unloaded");
    }
}
