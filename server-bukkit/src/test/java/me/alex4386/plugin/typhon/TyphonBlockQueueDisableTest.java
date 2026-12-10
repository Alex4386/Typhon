package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * While the plugin is being disabled the block queue registers no task (the server throws
 * IllegalPluginAccessException for one, which used to abort the shutdown of every volcano after a
 * bomb in flight): the block is set at once. There is no server here, so a task being registered
 * would fail this test too. The material is null because Bukkit's {@code Material} needs the
 * registries of a live server.
 */
class TyphonBlockQueueDisableTest {
    private final List<String> calls = new ArrayList<>();

    private Block block() {
        UUID uid = UUID.randomUUID();
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> uid;
                    default -> throw new UnsupportedOperationException(method.toString());
                });
        return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setType" -> {
                        calls.add("setType");
                        yield null;
                    }
                    case "getWorld" -> world;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.toString());
                });
    }

    @AfterEach
    void reset() {
        TyphonPlugin.isShuttingdown = false;
    }

    @Test
    void aBlockQueuedWhileThePluginIsDisabledIsSetAtOnce() {
        TyphonPlugin.isShuttingdown = true;
        TyphonBlockQueue queue = new TyphonBlockQueue();

        queue.add(block(), null, landed -> calls.add("callback"));
        assertEquals(List.of("setType", "callback"), calls);
        queue.addImmediate(block(), null);
        assertEquals(List.of("setType", "callback", "setType"), calls);
        assertEquals(0, queue.unprocessedCount());
    }
}
