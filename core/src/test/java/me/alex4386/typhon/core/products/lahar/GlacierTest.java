package me.alex4386.typhon.core.products.lahar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.IceCover;
import org.junit.jupiter.api.Test;

/** The snow and ice a vent erupts under (products P26d): counted from the floor down, sunk a block at a time through the writer. */
class GlacierTest {
    /** A column of rock up to Y 60, ice from 61 to 100 and snow from 101 to 103 at x = 0; elsewhere rock to 60. */
    static final class World implements Glacier.World {
        final Long2IntOpenHashMap floor = new Long2IntOpenHashMap();
        int reads, kinds;

        World() {
            floor.defaultReturnValue(HostWorld.UNKNOWN);
            floor.put(Keys.column(0, 0), 103);
            floor.put(Keys.column(1, 0), 60);
        }

        @Override
        public int floorY(int x, int z) {
            reads++;
            return floor.get(Keys.column(x, z));
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            kinds++;
            if (y > floor.get(Keys.column(x, z))) return BlockKind.AIR;
            if (x != 0) return BlockKind.ROCK;
            return y > 100 ? BlockKind.SNOW : y > 60 ? BlockKind.ICE : BlockKind.ROCK;
        }

        @Override
        public void lowered(int x, int z, int floorY, BlockKind kind) {
            floor.put(Keys.column(x, z), floorY);
        }

        @Override
        public double airC(int x, int z) {
            return 4;
        }
    }

    @Test
    void theIceIsCountedFromTheFloorDownAndKeptWhileTheFloorStays() {
        World w = new World();
        Glacier g = new Glacier(w);
        int f = g.frozen(0, 0);
        assertEquals(3, f & 0xFFFF, "snow blocks");
        assertEquals(40, f >>> 16, "ice blocks");
        assertEquals(3 * IceCover.FIRN + 40 * IceCover.ICE, IceCover.kgPerM2(f, 1), 1e-9);
        int kinds = w.kinds;
        assertEquals(f, g.frozen(0, 0));
        assertEquals(kinds, w.kinds, "kept: no blocks read again");
        assertEquals(0, g.frozen(1, 0), "rock");
        assertEquals(0, g.frozen(5, 5), "not read yet");
        assertEquals(0, g.iceC(0, 0), "ice is at most 0 °C");
    }

    @Test
    void aSunkBlockGoesThroughTheAlterationClass() {
        World w = new World();
        Glacier g = new Glacier(w);
        BlockWriter writer = new BlockWriter();
        g.writer(writer);
        g.frozen(0, 0);
        assertEquals(IceCover.FIRN, g.top(0, 0));
        for (int i = 0; i < 4; i++) assertTrue(g.sink(0, 0));
        assertEquals(99, w.floor.get(Keys.column(0, 0)), "the reads hold the column four blocks lower");
        int f = g.frozen(0, 0);
        assertEquals(0, f & 0xFFFF);
        assertEquals(39, f >>> 16, "the count went with the floor");
        assertEquals(IceCover.ICE, g.top(0, 0));
        assertFalse(g.sink(1, 0), "rock does not sink");
        assertEquals(0, g.top(1, 0));
        writer.newTick(2 * 8);
        g.step(StepBudget.unlimited());
        assertTrue(g.handed > 0 && g.handed <= 4);
        writer.newTick(Integer.MAX_VALUE);
        g.step(StepBudget.unlimited());
        assertEquals(4, g.handed);
        assertEquals(0, g.waiting());
        // snow and ice sink to air; nothing else does
        assertEquals("minecraft:air", AlterationTable.target(Alteration.SINK_ICE, "minecraft:ice"));
        assertEquals("minecraft:air", AlterationTable.target(Alteration.SINK_ICE, "minecraft:snow_block"));
        assertEquals(null, AlterationTable.target(Alteration.SINK_ICE, "minecraft:stone"));
    }
}
