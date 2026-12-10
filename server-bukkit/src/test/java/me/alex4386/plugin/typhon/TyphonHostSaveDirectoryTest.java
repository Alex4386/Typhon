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
    void theSaveFolderIsTheDimensionFolderOfTheWorldsKey() throws Exception {
        Path level = Files.createDirectories(dir.resolve("a"));
        assertEquals(level.resolve("dimensions").resolve("minecraft").resolve("overworld"),
                TyphonHost.saveDirectory(world(level, World.Environment.NORMAL, "overworld")));
        assertEquals(level.resolve("dimensions").resolve("minecraft").resolve("the_nether"),
                TyphonHost.saveDirectory(world(level, World.Environment.NETHER, "the_nether")));
        assertEquals(level.resolve("dimensions").resolve("minecraft").resolve("the_end"),
                TyphonHost.saveDirectory(world(level, World.Environment.THE_END, "the_end")));
        // a key with a path of several parts, as a datapack dimension has
        assertEquals(level.resolve("dimensions").resolve("minecraft").resolve("moons").resolve("io"),
                TyphonHost.saveDirectory(world(level, World.Environment.CUSTOM, "moons/io")));

        // a server that already answers with the dimension's folder
        Path own = Files.createDirectories(dir.resolve("b").resolve("dimensions").resolve("minecraft").resolve("the_nether"));
        assertEquals(own, TyphonHost.saveDirectory(world(own, World.Environment.NETHER, "the_nether")));
    }

    @Test
    void aFreshWorldAndTheSameWorldAfterItsFirstSaveHaveTheSameFolder() throws Exception {
        Path level = Files.createDirectories(dir.resolve("c"));
        World world = world(level, World.Environment.NETHER, "the_nether");
        Path fresh = TyphonHost.saveDirectory(world);

        // the first save: chunks appear, in this layout and in the ones older servers used
        Files.createDirectories(fresh.resolve("region"));
        Files.createDirectories(level.resolve("region"));
        Files.createDirectories(level.resolve("DIM-1").resolve("region"));
        assertEquals(fresh, TyphonHost.saveDirectory(world), "a running world's data does not move");
        // a restart: the folder is worked out again, and what the first session wrote is found
        TyphonHost.forget(world);
        assertEquals(fresh, TyphonHost.saveDirectory(world), "nor does it move over a restart");
        assertEquals(fresh, TyphonHost.saveDirectory(world(level, World.Environment.NETHER, "the_nether")));
    }
}
