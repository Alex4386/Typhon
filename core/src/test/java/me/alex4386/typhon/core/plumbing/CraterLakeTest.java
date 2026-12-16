package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import org.junit.jupiter.api.Test;

/**
 * Standing water reaches a vent over the rim of the depression it lies in (products P15b): the weir's head is the water's
 * surface over the depression's spill level (the terrain's filled ground, G5). A depression whose spill level stands above
 * the water holds a closed lake: the vent draws it down a block at a time, and is dry when it is gone.
 */
class CraterLakeTest {
    static final int Y = PlumbingRig.VENT_Y;

    /** A rig over ground of {@code floor} (the floor block's Y per column) and standing water of {@code water} blocks. */
    static final class World implements PlumbingWorld.StandingWater {
        final PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        final Long2IntOpenHashMap floor = new Long2IntOpenHashMap(), water = new Long2IntOpenHashMap();
        long drained;

        World(java.util.function.IntBinaryOperator floors, java.util.function.IntBinaryOperator waters) {
            for (int x = -80; x < 80; x++) {
                for (int z = -80; z < 80; z++) {
                    floor.put(Keys.column(x, z), floors.applyAsInt(x, z));
                    int w = waters.applyAsInt(x, z);
                    if (w > 0) water.put(Keys.column(x, z), w);
                }
            }
            rig.world.terrain.sources((x, z) -> floor.containsKey(Keys.column(x, z)) ? floor.get(Keys.column(x, z)) : HostWorld.UNKNOWN,
                    (x, z) -> HostWorld.UNKNOWN, (x, z) -> Y);
            rig.world.standingWater(this);
            rig.world.terrain.require(-64, -64, 63, 63);
            for (int i = 0; i < 200 && !rig.world.terrain.settled(); i++) rig.world.terrain.step(i, StepBudget.unlimited());
            assertTrue(rig.world.terrain.settled(), "the terrain is worked out");
        }

        @Override
        public int blocks(int x, int z) {
            return water.get(Keys.column(x, z));
        }

        @Override
        public int floorY(int x, int z) {
            long k = Keys.column(x, z);
            return floor.containsKey(k) ? floor.get(k) : HostWorld.UNKNOWN;
        }

        @Override
        public boolean drain(int x, int z) {
            long k = Keys.column(x, z);
            int w = water.get(k);
            if (w <= 0) return false;
            if (w == 1) water.remove(k);
            else water.put(k, w - 1);
            drained++;
            return true;
        }

        double rimHeadM() {
            return rig.plumbing.rimHeadM(0, 0, rig.domain);
        }

        long lakeBlocks() {
            long n = 0;
            for (int w : water.values()) n += w;
            return n;
        }
    }

    /** A crater: the vent's floor {@code deep} blocks under the rim's, out to {@code radius} columns, flat ground at the rim's floor beyond. */
    static int crater(int x, int z, int radius, int deep, int rimFloor) {
        return Math.hypot(x, z) <= radius ? rimFloor - deep : rimFloor;
    }

    @Test
    void theWeirsHeadIsTheWaterOverTheRim() {
        // the sea three blocks over flat ground: the spill level is the vent's own floor, the head the whole depth
        World flat = new World((x, z) -> Y, (x, z) -> 3);
        assertEquals(30, flat.rimHeadM(), 1e-9);
        // a submerged crater two blocks deep: the water over the vent is 50 m, over its rim 30 m
        World cone = new World((x, z) -> crater(x, z, 3, 2, Y), (x, z) -> Math.hypot(x, z) <= 3 ? 5 : 3);
        assertEquals(30, cone.rimHeadM(), 1e-9);
        VentEnvironment env = cone.rig.plumbing.environment(open(cone), cone.rig.domain);
        assertEquals(50, env.waterDepthM(), 1e-9, "the water's pressure is still the depth over the vent");
        assertEquals(30, env.weirHeadM(), 1e-9, "the weir runs over the rim");
        // a crater whose rim stands over its water: a closed lake, which runs in over the vent's own edge
        World lake = new World((x, z) -> crater(x, z, 3, 3, Y + 2), (x, z) -> Math.hypot(x, z) <= 3 ? 2 : 0);
        assertTrue(Double.isNaN(lake.rimHeadM()), "a closed lake");
        assertEquals(20, lake.rig.plumbing.environment(open(lake), lake.rig.domain).weirHeadM(), 1e-9);
    }

    @Test
    void aClosedCraterLakeIsDrawnDownUntilTheVentIsDry() {
        World w = new World((x, z) -> crater(x, z, 3, 3, Y + 2), (x, z) -> Math.hypot(x, z) <= 3 ? 2 : 0);
        ConduitState c = open(w);
        long before = w.lakeBlocks();
        assertTrue(before > 0);
        double blockKg = w.rig.config.waterDensityKgPerM3 * PlumbingRig.SCALE.cubicMetresPerBlock(), drawn = 0;
        boolean wasWet = false;
        int i = 0;
        for (; i < 20_000 && w.lakeBlocks() > 0; i++) {
            w.rig.tick(60);
            VentOutput o = c.lastOutput;
            if (o != null && c.system.erupting) {
                drawn += o.rimWaterKgPerS * 60;
                wasWet |= o.wetKgPerS > 0;
            }
            // one block of the lake per block's mass drawn, the rest owed
            long taken = before - w.lakeBlocks();
            assertEquals(taken, w.rig.plumbing.lakeBlocksTaken);
            if (w.lakeBlocks() > 0) assertEquals(Math.floor(drawn / blockKg + 1e-9), taken, 1e-9, "at tick " + i);
        }
        assertEquals(0, w.lakeBlocks(), "the lake is gone after " + i + " ticks");
        assertTrue(wasWet, "the water fragmented magma while it lasted");
        for (int k = 0; k < 10; k++) w.rig.tick(60);
        VentOutput dry = c.lastOutput;
        assertNotNull(dry);
        assertEquals(0, dry.rimWaterKgPerS, "no water reaches the vent");
        assertEquals(0, dry.wetKgPerS, "the vent is dry");
    }

    @Test
    void aDryVentHasNoRimHead() {
        World w = new World((x, z) -> crater(x, z, 3, 3, Y + 2), (x, z) -> 0);
        ConduitState c = open(w);
        VentEnvironment env = w.rig.plumbing.environment(c, w.rig.domain);
        assertTrue(Double.isNaN(env.rimHeadM()));
        assertEquals(0, env.weirHeadM());
        assertEquals(new VentEnvironment(0, env.aquiferInflowKgPerS(), env.air(), env.pondDepthM(), env.slotPondDepthM(), env.aquiferDepthM()), env,
                "the surroundings of a dry vent are as they were");
        for (int k = 0; k < 20; k++) w.rig.tick(60);
        assertEquals(0, w.rig.plumbing.lakeBlocksTaken);
    }

    private static ConduitState open(World w) {
        ConduitState c = w.rig.plumbing.open("main", 0, Y, 0, Plumbing.FeedChoice.MANUAL);
        assertNotNull(c);
        return c;
    }
}
