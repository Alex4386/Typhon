package me.alex4386.typhon.core.water;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

/** The groundwater alone: what holds a head, how heads relax, and where every kilogram goes. */
class GroundwaterTest {
    /** 160 m underground: columns of cells 16 blocks wide, 16 × 16 of them in a patch. */
    static final GeoScale COARSE = new GeoScale(10, 160, 63, 1);
    /** 40 m underground: columns of cells 4 blocks wide, the size of a surface cell. */
    static final GeoScale FINE = new GeoScale(10, 40, 63, 1);
    static final byte ROCK = (byte) BlockKind.ROCK.ordinal();
    static final int HALF = SurfaceModel.CELL >> 1;

    static final class Rig {
        final SurfaceModel surface = new SurfaceModel(null);
        final Domains domains = new Domains();
        final ScaleDomain domain;
        final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
        final Groundwater water;

        Rig(GeoScale scale) {
            domain = domains.create(0, scale);
            water = new Groundwater(surface, domains, (x, z) -> domain, settings, null, null);
            water.bottomY(() -> -64);
        }

        /** Observes the floor of every surface cell of a rectangle of blocks, as the world's reads report it. */
        void floor(int x0, int z0, int x1, int z1, int floorY, int standingWater) {
            for (int z = (z0 & ~3) + HALF; z < z1; z += SurfaceModel.CELL) {
                for (int x = (x0 & ~3) + HALF; x < x1; x += SurfaceModel.CELL) {
                    surface.observe(x, z, floorY, standingWater > 0);
                    water.observed(x, z, floorY, standingWater, ROCK);
                }
            }
        }

        /** Runs the clock on, looking in at every time a patch is due: a look that comes late advances a patch by a few steps only. */
        void run(double toS) {
            for (double due; (due = water.nextDueS()) < toS; ) water.step(due, StepBudget.unlimited());
            water.step(toS, StepBudget.unlimited());
        }

        double imbalance() {
            double[] b = water.balanceKg();
            return Math.abs(b[0] - b[1]) / Math.max(1, b[2]);
        }
    }

    /** A strip of land between two lakes along x, closed along z: the classic problem of a mound between two rivers. */
    private static Rig strip(double speed, double moundM) {
        Rig rig = new Rig(COARSE);
        rig.water.farField = false;
        rig.water.quietM = 0;
        rig.domain.transportSpeeds(speed, 1);
        WaterPatch p = rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 103, 0);
        rig.floor(0, 0, 16, 256, 99, 1); // its water stands at 380 m
        rig.floor(240, 0, 256, 256, 98, 1); // and at 370 m
        rig.run(1e-3);
        // the land starts between the two levels, not at the estimate far below them
        for (int i = 0; i < p.cells; i++) {
            if (p.flags[i] != 0) continue;
            p.budget.seatedKg += Groundwater.WATER_DENSITY * p.yield[i] * p.areaM2 * (375 - p.head[i]);
            p.head[i] = 375;
        }
        // rain for a mound of the height asked for: R = 8 T m / L²
        int c = 8 * 16 + 8;
        double t = transmissivity(rig, p, c, 375), length = 15 * 160;
        double rain = 8 * t * moundM / (length * length);
        assertTrue(rain < p.kTop[c], "all of the rain infiltrates");
        rig.settings.set(Settings.WATER_RAIN_MAX, rain * Groundwater.YEAR_S / Groundwater.UNKNOWN_DOWNFALL);
        return rig;
    }

    private static double transmissivity(Rig rig, WaterPatch p, int c, double head) {
        double surface = p.surfM[c], base = surface - rig.domain.scale.elevationM(-64);
        return rig.water.transmissivity(p.kTop[c], p.tDeep[c], surface - head, base);
    }

    /** Time (s) in which a disturbance across the strip decays by e. */
    private static double relaxationS(Rig rig) {
        WaterPatch p = rig.water.patch(0, 0);
        int c = 8 * 16 + 8;
        double length = 15 * 160;
        return p.yield[c] * length * length / (Math.PI * Math.PI * transmissivity(rig, p, c, 375));
    }

    /** Recharge takes no more than the surface's infiltration capacity where one is known (products P26b). */
    @Test
    void rechargeTakesNoMoreThanTheSurfacesCapacity() {
        Rig rig = strip(1, 6);
        rig.run(1e-3);
        WaterPatch p = rig.water.patch(0, 0);
        int c = 8 * 16 + 8, x = p.x(c), z = p.z(c);
        double kTop = p.kTop[c], full = rig.water.recharge(x, z, kTop);
        assertTrue(full > 0 && full < kTop, "all of the rain infiltrates");
        rig.water.surfaceCapacity((cx, cz) -> full / 4);
        assertEquals(full / 4, rig.water.recharge(x, z, kTop), 1e-12 * full, "a sealed surface takes in only its capacity");
        rig.water.surfaceCapacity((cx, cz) -> 10 * full);
        assertEquals(full, rig.water.recharge(x, z, kTop), 0, "a capacity over the rain changes nothing");
        rig.water.surfaceCapacity((cx, cz) -> Double.NaN);
        assertEquals(full, rig.water.recharge(x, z, kTop), 0, "none known: the ground's conductivity alone");
    }

    @Test
    void betweenTwoFixedHeadsTheTableIsTheAnalyticParabola() {
        Rig rig = strip(1, 6);
        WaterPatch p = rig.water.patch(0, 0);
        rig.run(60 * relaxationS(rig));
        int row = 5 * 16;
        assertEquals(380, p.head[row], 1e-9, "the lake holds its level");
        assertEquals(370, p.head[row + 15], 1e-9);
        assertTrue((p.flags[row] & WaterPatch.FIXED_SURFACE) != 0 && p.flags[row + 7] == 0);
        // d/dx(T(h) dh/dx) = −R: the potential Φ = ∫T dh is a parabola in x between its two ends
        double recharge = p.recharge[row + 7], length = 15 * 160;
        assertTrue(recharge > 0);
        double[] potential = new double[4001]; // Φ(h) from 360 m in steps of 1 cm
        for (int i = 1; i < potential.length; i++) {
            double h = 360 + (i - 0.5) * 0.01;
            potential[i] = potential[i - 1] + transmissivity(rig, p, row + 7, h) * 0.01;
        }
        double left = potential[2000], right = potential[1000], worst = 0, highest = 0;
        for (int ix = 1; ix < 15; ix++) {
            double x = ix * 160, want = left + (right - left) * x / length + recharge * x * (length - x) / 2;
            int i = Arrays.binarySearch(potential, want);
            if (i < 0) i = -i - 2;
            double exact = 360 + (i + (want - potential[i]) / (potential[i + 1] - potential[i])) * 0.01;
            worst = Math.max(worst, Math.abs(p.head[row + ix] - exact));
            highest = Math.max(highest, p.head[row + ix]);
            assertEquals(p.head[row + ix], p.head[11 * 16 + ix], 1e-3, "one-dimensional");
        }
        assertTrue(highest > 381, "the rain raises a mound over both lakes: " + highest);
        assertTrue(worst < 0.05, "worst departure from the parabola: " + worst + " m");
        assertTrue(rig.imbalance() < 1e-9, "water: " + rig.imbalance());
        WaterBudget b = p.budget;
        assertTrue(b.rainKg > 0 && b.fixedKg < 0, "what rains on the strip leaves through the lakes");
    }

    @Test
    void hydrothermalSpeedScalesTheTimeToTheSteadyStateAndNotTheState() {
        Rig slow = strip(1, 6), fast = strip(64, 6);
        double t = 0.4 * relaxationS(slow);
        slow.run(t);
        fast.run(t / 64);
        WaterPatch a = slow.water.patch(0, 0), b = fast.water.patch(0, 0);
        double moved = 0;
        for (int c = 0; c < a.cells; c++) {
            assertEquals(a.head[c], b.head[c], 1e-6, "the same problem sixty-four times as fast");
            moved = Math.max(moved, Math.abs(a.head[c] - 375));
        }
        assertTrue(moved > 1);
        // and with a speed that is no power of two: the same steady state, rain included
        Rig other = strip(100, 6);
        slow.run(60 * relaxationS(slow));
        other.run(60 * relaxationS(slow) / 100);
        WaterPatch o = other.water.patch(0, 0);
        for (int c = 0; c < a.cells; c++) assertEquals(a.head[c], o.head[c], 1e-3);
        assertTrue(other.imbalance() < 1e-9);
    }

    @Test
    void aBucketOrAPuddleHoldsNoHeadALakeDoes() {
        Rig rig = new Rig(FINE);
        WaterPatch p = rig.water.claim(0, 0);
        assertNotNull(p);
        assertEquals(64 * 64, p.cells);
        rig.floor(0, 0, 256, 256, 100, 0);
        rig.floor(40, 40, 44, 44, 100, 1); // a bucket of water: one surface cell
        rig.floor(80, 40, 92, 44, 100, 1); // a puddle three cells long
        rig.floor(120, 120, 136, 136, 95, 3); // a pond of sixteen cells, three blocks deep
        rig.run(1);
        assertEquals(0, rig.water.flags(42, 42), "a bucket");
        for (int x = 80; x < 92; x += 4) assertEquals(0, rig.water.flags(x, 42), "a puddle below water.minBodyCells");
        double before = p.head[p.cell(42, 42)];
        assertTrue(before < 360, "under high ground the table starts water.initialDepth down: " + before);
        for (int z = 120; z < 136; z += 4) {
            for (int x = 120; x < 136; x += 4) {
                assertEquals(WaterPatch.FIXED_SURFACE, rig.water.flags(x, z));
                assertEquals(rig.domain.scale.elevationM(95 + 1 + 3), rig.water.headM(x, z), 1e-9, "the head is the water's surface");
                assertEquals(0, rig.water.tableDepthM(x, z));
            }
        }
        assertEquals(0, rig.water.flags(116, 124));
        // one more cell and the puddle is a body
        rig.floor(92, 40, 96, 44, 100, 1);
        rig.run(2);
        for (int x = 80; x < 96; x += 4) assertEquals(WaterPatch.FIXED_SURFACE, rig.water.flags(x, 42));
        assertEquals(390, rig.water.headM(82, 42), 1e-9, "one block of water over ground at 380 m");
        // and drained again it lets go
        rig.floor(80, 40, 96, 44, 100, 0);
        rig.run(3);
        for (int x = 80; x < 96; x += 4) assertEquals(0, rig.water.flags(x, 42));
        assertTrue(rig.imbalance() < 1e-9, "seating and unseating is booked: " + rig.imbalance());
    }

    @Test
    void surfaceWaterComesBeforeAFloodedCaveAndThatBeforeTheRain() {
        Rig rig = new Rig(COARSE);
        rig.water.farField = false;
        WaterPatch p = rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 100, 0);
        rig.floor(0, 0, 32, 32, 98, 1); // a lake at 370 m over the chunks 0..1
        int[] waterY = new int[256];
        boolean[] open = new boolean[256], closed = new boolean[256];
        Arrays.fill(waterY, 70); // water up to y 70: its surface at 80 m
        Arrays.fill(open, true);
        rig.water.aquifers(Keys.section(0, 4, 0), waterY, open); // under the lake
        rig.water.aquifers(Keys.section(5, 4, 5), waterY, open); // a cave with air over its water
        rig.water.aquifers(Keys.section(9, 4, 9), waterY, closed); // a cave filled to its roof
        rig.run(1);
        int lake = p.cell(8, 8), cave = p.cell(88, 88), full = p.cell(152, 152), land = p.cell(200, 40);
        assertEquals(WaterPatch.FIXED_SURFACE, rig.water.flags(8, 8), "surface water wins over the cave under it");
        assertEquals(370, p.head[lake], 1e-9);
        assertEquals(WaterPatch.FIXED_AQUIFER, rig.water.flags(88, 88));
        assertEquals(80, p.head[cave], 1e-9, "a water surface in a cave is the water table");
        assertEquals(WaterPatch.AQUIFER_FLOOR, rig.water.flags(152, 152), "a fully flooded cave holds nothing down");
        assertEquals(0, rig.water.flags(200, 40));
        double start = p.head[land];
        assertTrue(start > 80 && p.head[full] > 80, "the estimate starts above the caves here: " + start);

        // the fully flooded cave is one-sided: the head over it may stand higher, never lower
        int[][] pumped = {{152, 152}, {136, 152}, {168, 152}, {152, 136}, {152, 168}};
        for (int[] at : pumped) {
            int c = p.cell(at[0], at[1]);
            rig.water.withdrawKg(at[0], at[1], (p.head[c] - 60) * Groundwater.WATER_DENSITY * p.yield[c] * p.areaM2, WaterBudget.Use.POOL);
        }
        assertEquals(60, p.head[full], 1e-6, "pumped under the level of the cave, and the ground around it too");
        rig.run(p.stepS());
        assertEquals(80, p.head[full], 1e-9, "the cave fills it up again");
        assertTrue(p.budget.fixedKg > 0);
        // while the open cave beside it keeps its level whatever is taken
        rig.water.withdrawKg(88, 88, 1e9, WaterBudget.Use.POOL);
        assertEquals(80, p.head[cave], 1e-9);

        // rain moves only what nothing holds
        rig.run(3e10);
        assertEquals(370, p.head[lake], 1e-9);
        assertEquals(80, p.head[cave], 1e-9);
        assertTrue(p.head[full] >= 80);
        assertTrue(p.budget.rainKg > 0, "it rained");
        assertTrue(Math.abs(p.head[land] - start) > 1e-3, "and the free ground followed");

        // the cave is drained: its column is free again
        Arrays.fill(waterY, Integer.MIN_VALUE);
        rig.water.aquifers(Keys.section(5, 4, 5), waterY, closed);
        rig.run(3.1e10);
        assertEquals(0, rig.water.flags(88, 88));
        assertTrue(rig.imbalance() < 1e-9, "water: " + rig.imbalance());
    }

    @Test
    void groundNobodyHasSeenKeepsItsEstimate() {
        Rig rig = new Rig(COARSE);
        double estimate = rig.water.headM(100, 100);
        WaterPatch p = rig.water.claim(100, 100);
        rig.run(1e9);
        assertEquals(p.cells, rig.water.stats().cellsAwaitingLoad(), "every cell is assumed");
        assertEquals(WaterPatch.ASSUMED, rig.water.flags(100, 100));
        assertEquals(estimate, rig.water.headM(100, 100), 1e-6, "a patch changes nothing by existing");
        assertEquals(0, rig.water.balanceKg()[0], "and stores nothing that is counted");
        rig.floor(0, 0, 256, 256, 100, 0);
        rig.run(1.1e9);
        assertEquals(0, rig.water.flags(100, 100));
        assertEquals(0, rig.water.stats().cellsAwaitingLoad());
        assertTrue(rig.water.balanceKg()[0] != 0 && rig.imbalance() < 1e-9, "seen ground is seated");
    }

    /**
     * A patch is derived again a row at a time when its ground is seen. Between the steps its cells are
     * held as their flags say: a save in the middle writes the flags, and a load takes what holds a
     * cell from them. A cell seen for the first time is seated when its flag says it is seen.
     */
    @Test
    void aPatchHalfDerivedIsHeldAsItsFlagsSay() {
        Rig rig = new Rig(COARSE);
        WaterPatch p = rig.water.claim(100, 100);
        rig.run(1e9);
        assertEquals(WaterPatch.ASSUMED, rig.water.flags(100, 100));
        rig.floor(0, 0, 256, 256, 100, 0);
        int steps = 0;
        double clock = 1e9;
        do {
            clock += 1;
            rig.water.step(clock, StepBudget.ofUnits(32));
            for (int c = 0; c < p.cells; c++)
                assertEquals(Groundwater.fixOf(p.flags[c]), p.fix[c], "cell " + c + " after " + steps + " steps, phase " + p.derivePhase);
            assertTrue(rig.imbalance() < 1e-9, "every kilogram is booked after " + steps + " steps");
            assertTrue(++steps < 10_000, "the derive does not end");
        } while (p.stale);
        assertTrue(steps > 2, "a small budget takes several steps: " + steps);
        assertEquals(0, rig.water.flags(100, 100));
        assertTrue(rig.water.balanceKg()[0] != 0, "seen ground is seated");
    }

    /**
     * A patch heat reached is claimed within the step budget. A derive started again while it is
     * claimed (here: the settings change once it is part of the field) seats none of its cells twice.
     */
    @Test
    void aClaimDerivedAgainSeatsItsCellsOnce() {
        Rig rig = new Rig(COARSE);
        rig.floor(0, 0, 256, 256, 100, 0);
        rig.water.heatAt(Keys.section(8, 0, 8));
        boolean changed = false;
        int steps = 0;
        double clock = 1;
        while (!changed || rig.water.patchCount() == 0 || rig.water.patch(100, 100).stale) {
            clock += 1;
            rig.water.step(clock, StepBudget.ofUnits(32));
            if (!changed && rig.water.patchCount() > 0) {
                rig.settings.set(Settings.WATER_INITIAL_DEPTH, 35);
                changed = true;
            }
            assertTrue(++steps < 10_000, "the claim does not end");
        }
        assertTrue(rig.water.balanceKg()[0] != 0, "seen ground is seated");
        assertTrue(rig.imbalance() < 1e-9, "every kilogram is booked once: stores " + rig.water.balanceKg()[0] + " against "
                + rig.water.balanceKg()[1]);
    }

    @Test
    void aWithdrawalWhereNoPatchIsWaitsForTheStepToClaimIt() {
        Rig rig = new Rig(COARSE);
        rig.water.farField = false;
        rig.settings.set(Settings.WATER_RAIN_MAX, 0);
        rig.floor(0, 0, 256, 256, 100, 0);
        long key = me.alex4386.typhon.core.platform.Keys.region(0, 0, 0);
        rig.water.withdrawKg(136, 136, 5e6, WaterBudget.Use.CONDUIT);
        assertNull(rig.water.budget(key), "no patch is derived on the caller's thread");
        rig.water.step(1, StepBudget.unlimited());
        assertNotNull(rig.water.budget(key), "the step claimed it");
        assertEquals(5e6, rig.water.budget(key).conduitKg, 1e-6, "and the water owed was taken");
        assertTrue(rig.imbalance() < 1e-9);
    }

    @Test
    void aMoundRelaxesThePatchSleepsAndAWithdrawalWakesIt() {
        Rig rig = new Rig(COARSE);
        rig.water.farField = false;
        rig.settings.set(Settings.WATER_RAIN_MAX, 0);
        WaterPatch p = rig.water.claim(0, 0);
        rig.floor(0, 0, 256, 256, 100, 0);
        rig.run(1);
        int centre = 8 * 16 + 8;
        double flat = p.head[centre], cellKg = Groundwater.WATER_DENSITY * p.yield[centre] * p.areaM2;
        for (int c = 0; c < p.cells; c++) assertEquals(flat, p.head[c], 1e-9, "flat ground, flat table");
        rig.water.withdrawKg(136, 136, 12 * cellKg, WaterBudget.Use.CONDUIT);
        assertEquals(flat - 12, p.head[centre], 1e-9, "twelve metres of water out of one cell");
        double base = p.stepS(), stored = rig.water.storedKg(p), clock = 1, depth = 12;
        for (int i = 0; i < 40; i++) {
            rig.run(clock += 20 * base);
            double now = flat - p.head[centre];
            assertTrue(now <= depth + 1e-12, "the cone only fills");
            depth = now;
            assertEquals(stored, rig.water.storedKg(p), Math.abs(stored) * 1e-12, "nothing comes or goes in a closed box");
        }
        rig.run(clock += 1e5 * base);
        double high = Arrays.stream(p.head).max().getAsDouble(), low = Arrays.stream(p.head).min().getAsDouble();
        assertTrue(high - low < 0.5, "the cone has spread over the patch: " + (high - low) + " m");
        assertEquals(flat - 12.0 / p.cells, (high + low) / 2, 0.3);
        assertTrue(rig.imbalance() < 1e-9);

        // asleep: longer and longer steps, hardly any work
        assertTrue(p.stepS() >= 64 * base, "a quiet patch lengthens its step: " + p.stepS() + " s against " + base);
        long steps = rig.water.steps();
        rig.run(clock *= 4);
        assertTrue(rig.water.steps() - steps <= 4, "sleeping costs nothing: " + (rig.water.steps() - steps) + " steps");
        // awake: the next look is one base step away
        rig.water.withdrawKg(40, 40, 5 * cellKg, WaterBudget.Use.CONDUIT);
        assertEquals(base, p.stepS(), "back at the base step");
        assertTrue(rig.water.nextDueS() <= clock + base, "due at once");
        double cone = p.head[p.cell(40, 40)];
        rig.run(clock + 50 * base);
        assertTrue(p.head[p.cell(40, 40)] > cone + 1, "and the new cone fills");
        assertTrue(rig.imbalance() < 1e-9);
    }

    @Test
    void everyKilogramIsBooked() {
        Rig rig = new Rig(COARSE);
        WaterPatch a = rig.water.claim(0, 0), b = rig.water.claim(256, 0);
        rig.floor(0, 0, 512, 256, 100, 0);
        rig.floor(0, 0, 256, 128, 110, 0); // a plateau
        rig.floor(300, 100, 364, 164, 97, 2); // a lake
        int[] waterY = new int[256];
        Arrays.fill(waterY, 80);
        rig.water.aquifers(Keys.section(3, 5, 12), waterY, new boolean[256]);
        double clock = 0;
        for (int i = 0; i < 200; i++) {
            rig.run(clock += 3e7);
            if (i % 7 == 0) rig.water.withdrawKg(250, 60, 4e8, WaterBudget.Use.CONDUIT);
            if (i % 11 == 0) rig.water.withdrawKg(330, 130, 1e8, WaterBudget.Use.POOL);
            if (i == 50) rig.floor(100, 100, 132, 132, 99, 1);
            if (i == 120) rig.domain.transportSpeeds(8, 1);
        }
        WaterBudget sum = rig.water.totalBudget();
        assertTrue(sum.rainKg > 0 && sum.fixedKg != 0 && sum.edgeKg != 0 && sum.conduitKg > 0 && sum.poolsKg > 0, "every path was used");
        assertTrue(a.budget.faceKg != 0, "water crossed between the patches");
        assertEquals(a.budget.faceKg, -b.budget.faceKg, Math.abs(a.budget.faceKg) * 1e-12, "what one patch gave the other took");
        double[] balance = rig.water.balanceKg();
        assertTrue(Math.abs(balance[0] - balance[1]) < 1e-9 * balance[2],
                "stores " + balance[0] + " kg against " + balance[1] + " kg booked, of " + balance[2] + " kg moved");
    }

    @Test
    void readingsFollowTheTable() {
        Rig rig = new Rig(COARSE);
        rig.floor(0, 0, 256, 256, 100, 0);
        double head = rig.water.headM(8, 8), surface = 380;
        assertEquals(surface - head, rig.water.tableDepthM(8, 8), 1e-9);
        assertEquals(0, rig.water.patchCount(), "reading makes no patch");
        int tableY = (int) Math.floor(rig.domain.scale.yAtElevation(head));
        assertEquals(1, rig.water.saturation(8, tableY - 3, 8), 1e-9, "well below the table");
        assertEquals(0, rig.water.saturation(8, tableY + 3, 8), 1e-9, "well above it");
        assertEquals(100, rig.water.boilingPointC(8, 100, 8), 3, "near a hundred degrees in the open");
        double deep = rig.water.boilingPointC(8, 55, 8);
        assertTrue(deep > 300, "under " + (head + 8 * 160) + " m of water it boils far hotter: " + deep);
        Shallow shallow = new Shallow();
        rig.water.shallow(8, 8, shallow);
        assertTrue(Double.isNaN(shallow.shallowC) && shallow.steamFluxKgPerM2S == 0);
        assertEquals(Shallow.saturation(10, surface - head), shallow.saturation, 1e-9);
        assertEquals(0, rig.water.darcyM3PerS(Keys.column(8, 8), Keys.column(24, 8)), "no patch, no flow to tell");
        assertTrue(rig.water.conduitAquifer(8, 8, head, head - 200).openInflowKgPerS(5, 1000) > 0, "an open conduit below the table takes water in");
        assertNull(rig.water.conduitAquifer(8, 8, head + 50, head + 10), "one above it crosses no saturated ground");
        assertTrue(rig.water.scrubLengthM(8, 8, 500) > 200 && rig.water.scrubLengthM(8, 8, 5) == 0);
        assertTrue(rig.water.pathConductivity(8, 8, 3000) < rig.water.pathConductivity(8, 8, 30), "deep paths are tighter");
    }
}
