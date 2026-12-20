package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.HostWorld;

import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * The parts of a column move on Paper (products P20d) that need no server: the guard that refuses a move asked by a
 * thread that does not own the chunk (on Folia each region moves only its own chunks' columns, in its own serve), and
 * which entities go with the column. The world here answers nothing, so a refused move that touched it would fail.
 */
class TyphonColumnMovesTest {
    private final List<String> asked = new ArrayList<>();

    /** A world that answers no question: any call fails the test. */
    private World world() {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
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
    void aMoveFromAThreadThatDoesNotOwnTheChunkIsRefusedAndTouchesNothing() {
        World world = world();
        long refused = TyphonColumnMoves.refused;
        int top = TyphonColumnMoves.shift(world, -17, 33, 64, 2, (w, cx, cz) -> {
            asked.add(cx + "," + cz);
            return false;
        });
        assertEquals(HostWorld.UNKNOWN, top);
        assertEquals(List.of("-2,2"), asked, "the owner is asked for the column's chunk");
        assertEquals(refused + 1, TyphonColumnMoves.refused);
    }

    @Test
    void noMoveIsMadeWhileThePluginShutsDownOrForNoBlocks() {
        World world = world();
        TyphonPlugin.isShuttingdown = true;
        assertEquals(HostWorld.UNKNOWN, TyphonColumnMoves.shift(world, 0, 0, 64, 1, (w, cx, cz) -> true));
        TyphonPlugin.isShuttingdown = false;
        assertEquals(HostWorld.UNKNOWN, TyphonColumnMoves.shift(world, 0, 0, 64, 0, (w, cx, cz) -> true));
    }

    @Test
    void entitiesStandingInTheColumnGoWithIt() {
        // the column at x = -3, z = 5 moved from y 60, its top at 70
        assertTrue(TyphonColumnMoves.carried(-2.5, 71.0, 5.5, -3, 5, 60, 70), "standing on the top");
        assertTrue(TyphonColumnMoves.carried(-2.01, 64.2, 5.99, -3, 5, 60, 70), "inside a build of the column");
        assertTrue(TyphonColumnMoves.carried(-3.0, 60.0, 5.0, -3, 5, 60, 70), "at the insertion point");
        assertFalse(TyphonColumnMoves.carried(-2.5, 59.9, 5.5, -3, 5, 60, 70), "under the insertion point");
        assertFalse(TyphonColumnMoves.carried(-2.5, 72.0, 5.5, -3, 5, 60, 70), "flying over the top");
        assertFalse(TyphonColumnMoves.carried(-1.5, 71.0, 5.5, -3, 5, 60, 70), "in the next column");
        assertFalse(TyphonColumnMoves.carried(-2.5, 71.0, 6.0, -3, 5, 60, 70), "on the edge to the next column");
    }
}
