package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.RuntimeRig;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A caldera's floor written to blocks (products plan P21.3): the block's drop is booked into the
 * ground's deformation over the ring as it is, and the P20 writer writes it by the whole-block rule.
 */
class CalderaFloorTest {
    static final double SCALE = 10;

    /** A closed ring of 64 sectors round (3.3, −7.6), its radius 1000 ± 60 m by azimuth. */
    static Caldera.Floor ring() {
        double[] radius = new double[64];
        for (int s = 0; s < radius.length; s++) radius[s] = 1000 + 60 * Math.sin(3 * 2 * Math.PI * (s + 0.5) / radius.length);
        return new Caldera.Floor(3.3, -7.6, radius, 0, 0, 1000, SCALE);
    }

    /** What every column in the ring's box wants up (m), against the drop's share there. */
    private static double worstMiss(DeformationWriter w, Caldera.Floor floor, double dropM) {
        double[] out = new double[3], worst = {0};
        forBox(floor, (x, z) -> {
            w.wanted(x, z, out);
            worst[0] = Math.max(worst[0], Math.abs(out[2] + dropM * floor.share(x + 0.5, z + 0.5)));
        });
        return worst[0];
    }

    interface Column {
        void at(int x, int z);
    }

    private static void forBox(Caldera.Floor floor, Column c) {
        int r = (int) Math.ceil(floor.maxRadiusM() / floor.metresPerBlock()) + 40;
        int x0 = (int) Math.floor(floor.axisX()) - r, z0 = (int) Math.floor(floor.axisZ()) - r;
        for (int z = z0; z <= z0 + 2 * r; z++) for (int x = x0; x <= x0 + 2 * r; x++) c.at(x, z);
    }

    /**
     * A 2 km ring at 10 m a block: the column field is the drop inside the ring and nothing outside,
     * with the ring's sharp edge (a scarp), not the cells' 16-block blur. Written by the whole-block
     * rule, every column is within a block of it.
     */
    @Test
    void aTwoKilometreRingIsWrittenWithinABlockPerColumn() {
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        Caldera.Floor floor = ring();
        double total = 0;
        for (double slip : new double[] {3.6, 4.1, 2.7, 3.3, 0.9}) {
            d.caldera(floor, slip);
            total += slip;
        }
        w.scan(StepBudget.unlimited());
        double miss = worstMiss(w, floor, total);
        System.out.printf("ring: %.1f m dropped, worst column off by %.2g m; %d columns owe %d blocks%n", total, miss, w.owedColumns(), w.owedBlocks());
        assertTrue(miss < 1e-3, "the column field is the drop's share: off by " + miss + " m");
        // a scarp: the columns either side of the ring step by the whole drop
        double[] in = new double[3], out = new double[3];
        int r = (int) Math.floor(floor.radiusAt(0) / SCALE);
        w.wanted((int) Math.floor(3.3) + r - 1, (int) Math.floor(-7.6), in);
        w.wanted((int) Math.floor(3.3) + r + 2, (int) Math.floor(-7.6), out);
        assertEquals(-total, in[2], 1e-3);
        assertEquals(0, out[2], 1e-3);
        // written as owed: what is written is within a block of what each column wants
        List<int[]> owed = new ArrayList<>();
        w.forEachOwed((x, z, up, east, north) -> owed.add(new int[] {x, z, up}));
        for (int[] o : owed) w.wrote(o[0], o[1], o[2], 0, 0);
        double[] wanted = new double[3];
        int[] written = new int[3];
        double[] worst = {0};
        long[] blocks = {0};
        forBox(floor, (x, z) -> {
            w.wanted(x, z, wanted);
            w.written(x, z, written);
            worst[0] = Math.max(worst[0], Math.abs(wanted[2] / SCALE - written[0]));
            blocks[0] += Math.abs(written[0]);
        });
        System.out.printf("written: %d columns, %d blocks; worst %.3f block%n", owed.size(), blocks[0], worst[0]);
        assertTrue(worst[0] < 1, "within a block per column: " + worst[0]);
        assertEquals(0, w.owedBlocks());
        // about the ring's area in columns, a block each for 14.6 m at 10 m a block
        double area = Math.PI * 1000 * 1000 / (SCALE * SCALE);
        assertEquals(area, owed.size(), 0.05 * area);
    }

    /**
     * A save halfway (the floor's rows half added, the quads half scanned) and a load: the writer owes
     * the same blocks per column as one that ran through.
     */
    @Test
    void aReloadCatchesUpTheSame(@TempDir Path dir) throws Exception {
        Caldera.Floor floor = ring();
        TreeMap<Long, Integer> through = new TreeMap<>();
        {
            Deformation d = new Deformation(null);
            DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
            d.caldera(floor, 3.6);
            d.caldera(floor, 8.2);
            w.scan(StepBudget.unlimited());
            w.forEachOwed((x, z, up, east, north) -> through.put(me.alex4386.typhon.core.platform.Keys.column(x, z), up));
        }
        StoreIo io = StoreIo.inline((level, message) -> {});
        try (WorldStore store = WorldStore.open(dir, io)) {
            Deformation d = new Deformation(store);
            d.deferred = true;
            DeformationWriter w = new DeformationWriter(d, store, (x, z) -> SCALE);
            d.caldera(floor, 3.6);
            d.drain(StepBudget.unlimited());
            w.scan(StepBudget.unlimited());
            d.caldera(floor, 8.2);
            d.drain(StepBudget.ofUnits(200));
            w.scan(StepBudget.ofUnits(30));
            assertTrue(d.pendingSources() > 0 && w.pendingQuads() > 0, "stopped halfway");
            d.beforeSave();
            w.beforeSave();
            store.save();
        }
        TreeMap<Long, Integer> reloaded = new TreeMap<>();
        try (WorldStore store = WorldStore.open(dir, io)) {
            Deformation d = new Deformation(store);
            DeformationWriter w = new DeformationWriter(d, store, (x, z) -> SCALE);
            w.scan(StepBudget.unlimited());
            w.forEachOwed((x, z, up, east, north) -> reloaded.put(me.alex4386.typhon.core.platform.Keys.column(x, z), up));
            assertTrue(worstMiss(w, floor, 11.8) < 1e-3, "the field after the load");
        }
        assertTrue(through.size() > 20_000, "columns owing: " + through.size());
        assertEquals(through, reloaded);
    }

    /**
     * An arc (a trapdoor): the floor tilts toward the arc, the far side hinged; its mean over the
     * block is the block's drop.
     */
    @Test
    void aTrapdoorTiltsTowardItsArc() {
        Caldera c = new Caldera(1);
        int n = 48;
        c.linked = new boolean[n];
        c.surfaceRadiusM = new double[n];
        c.surfaceM = new double[n];
        c.roofRadiusM = new double[n];
        c.roofM = new double[n];
        for (int s = 0; s < n; s++) {
            double az = (s + 0.5) / n * 2 * Math.PI;
            // linked on the east, +x
            c.linked[s] = Math.cos(az) > 0.2;
            c.surfaceRadiusM[s] = c.linked[s] ? 600 : Double.NaN;
            c.roofRadiusM[s] = c.linked[s] ? 700 : Double.NaN;
        }
        assertEquals(Caldera.Shape.ARC, c.shape());
        Caldera.Floor floor = c.floor(0.5, 0.5, SCALE);
        assertNotNull(floor);
        assertEquals(1, floor.dirX(), 1e-9);
        assertEquals(0, floor.dirZ(), 1e-9);
        Deformation d = new Deformation(null);
        DeformationWriter w = new DeformationWriter(d, null, (x, z) -> SCALE);
        d.caldera(floor, 5);
        w.scan(StepBudget.unlimited());
        double[] east = new double[3], west = new double[3], middle = new double[3];
        w.wanted(55, 0, east);
        w.wanted(-55, 0, west);
        w.wanted(0, 0, middle);
        System.out.printf("trapdoor: east %.2f m, middle %.2f m, west %.2f m%n", east[2], middle[2], west[2]);
        assertTrue(east[2] < -8.5, "the arc's side drops nearly twice the mean: " + east[2]);
        assertTrue(west[2] > -1, "the hinge's side hardly: " + west[2]);
        assertEquals(-5, middle[2], 0.1);
        double sum = 0;
        int inside = 0;
        for (int z = -70; z <= 70; z++)
            for (int x = -70; x <= 70; x++) {
                if (Math.hypot(x, z) * SCALE >= 590) continue;
                w.wanted(x, z, middle);
                sum += middle[2];
                inside++;
            }
        assertEquals(-5, sum / inside, 0.1, "the mean is the block's drop");
        assertTrue(worstMiss(w, floor, 5) < 1e-3);
    }

    /**
     * In the plumbing (the body of {@code CalderaPistonTest}'s plumbing case): the drop is booked over
     * the ring, and the cells the block pressed out book no point source of their own, so the ground
     * away from the ring does not move.
     */
    @Test
    void thePlumbingBooksTheDropOverItsRing() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(80);
        Plumbing p = rig.plumbing;
        p.intrude(Plumbing.Intrusion.SILL, 1e8, 400);
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        Reservoir r = p.reservoirs().get(0);
        assertTrue(p.holdPressure(r.id, -0.9 * r.lithostaticPa));
        for (int i = 0; i < 5; i++) rig.tick(60);
        Caldera c = p.caldera(r.id);
        assertNotNull(c);
        assertTrue(c.shape() != Caldera.Shape.NONE, "a ring or an arc links");
        p.holdPressure(r.id, Double.NaN);
        r.settleAt(-r.lithostaticPa / 3);
        PlumbingWorld world = rig.world;
        world.deformation.drain(StepBudget.unlimited());
        world.written.scan(StepBudget.unlimited());
        Caldera.Floor floor = c.floor(r.centreX, r.centreZ, PlumbingRig.SCALE.horizontalMetresPerBlock());
        assertNotNull(floor);
        int ax = (int) Math.floor(r.centreX), az = (int) Math.floor(r.centreZ);
        int farX = ax + (int) Math.ceil(3 * floor.maxRadiusM() / PlumbingRig.SCALE.horizontalMetresPerBlock());
        double[] v = new double[3];
        world.written.wanted(ax, az, v);
        double axisBefore = v[2];
        world.written.wanted(farX, az, v);
        double farBefore = v[2];
        for (int i = 0; i < 60; i++) p.stepCalderas(1, StepBudget.unlimited());
        world.deformation.drain(StepBudget.unlimited());
        world.written.scan(StepBudget.unlimited());
        world.written.wanted(ax, az, v);
        double axis = v[2] - axisBefore;
        world.written.wanted(farX, az, v);
        double far = v[2] - farBefore;
        System.out.printf("plumbing: %s, drop %.2f m, booked %.2f m; axis %+.2f m, %d blocks out %+.4f m%n", c.shape(), c.dropM(), c.bookedM(), axis,
                farX - ax, far);
        assertTrue(c.dropM() > 0, "the block dropped");
        // booked once it is a quarter block from what was booked
        assertEquals(c.dropM(), c.bookedM(), Plumbing.FLOOR_LAG_BLOCKS * PlumbingRig.SCALE.horizontalMetresPerBlock(), "booked as it dropped");
        assertEquals(-c.bookedM() * floor.share(ax + 0.5, az + 0.5), axis, 1e-3, "the ground over the block drops by its share");
        assertEquals(0, far, 1e-4, "away from the ring nothing moves");
    }

    /**
     * A body under a linked ring, pressed to its rupture limit: its dike starts where the ring leaves the
     * body, on a failed ring plane the magma opens, not in the intact rock over the body's top (Delaney
     * et al. 1986, as {@code DikePlane} takes a failed plane). Whether it reaches the ground on the ring is
     * the stress field's to say: here, a sill 300 m down at 1.3 times its limit, it turns into a sill
     * part way up (products P21.3 as built).
     */
    @Test
    void aDikeLeavingTheBodyStartsOnItsRing() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(120);
        Plumbing p = rig.plumbing;
        p.intrude(Plumbing.Intrusion.SILL, 1e8, 400);
        for (int i = 0; i < 400 && p.reservoirs().isEmpty(); i++) rig.tick(60);
        Reservoir r = p.reservoirs().get(0);
        assertTrue(p.holdPressure(r.id, -0.9 * r.lithostaticPa));
        for (int i = 0; i < 5; i++) rig.tick(60);
        Caldera c = p.caldera(r.id);
        assertNotNull(c);
        assertTrue(c.shape() != Caldera.Shape.NONE, "a ring or an arc links");
        p.holdPressure(r.id, Double.NaN);
        assertTrue(p.dikes().isEmpty());
        p.mode(ControlMode.DYNAMICS);
        r.settleAt(1.3 * r.ruptureLimitPa);
        for (int i = 0; i < 60 && p.dikes().isEmpty(); i++) rig.tick(60);
        assertTrue(!p.dikes().isEmpty(), "the body sent a dike");
        Dike d = p.dikes().get(0);
        double cell = (1 << rig.domain.grid.shift) * PlumbingRig.SCALE.horizontalMetresPerBlock();
        double from = Math.hypot(d.baseX - r.centreX, d.baseZ - r.centreZ) * PlumbingRig.SCALE.horizontalMetresPerBlock();
        System.out.printf("ring %s, %.0f m where it leaves the body; the dike starts %.0f m from the axis, %s %s, tip %.0f m%n", c.shape(),
                c.roofRadiusM(), from, d.state, d.arrest, d.tipM);
        assertEquals(c.roofRadiusM(), from, 2 * cell, "it starts on the ring, not over the body's top");
    }

    /**
     * In a world: a floor dropped 2.5 blocks round the main vent is written in whole blocks, two; the
     * main vent and a vent inside the ring go down with it, one outside stays.
     */
    @Test
    void ventsInsideTheRingGoDownWithTheFloor() throws Exception {
        try (RuntimeRig rig = new RuntimeRig(96)) {
            WorldVolcano v = rig.volcano;
            double mpb = v.domain().scale.horizontalMetresPerBlock();
            rig.tick(5);
            v.addVent("in", 8, 100, 4, "crater", 0, 0);
            v.addVent("out", 40, 100, 0, "crater", 0, 0);
            double[] radius = new double[24];
            java.util.Arrays.fill(radius, 20 * mpb);
            Caldera.Floor floor = new Caldera.Floor(0.5, 0.5, radius, 0, 0, 20 * mpb, mpb);
            rig.runtime.plumbing.deformation.caldera(floor, 2.5 * mpb);
            DeformationWriter w = rig.runtime.plumbing.written;
            int ticks = 0;
            for (; ticks < 3000; ticks++) {
                rig.tick(1);
                if (ticks > 5 && w.owedColumns() == 0 && w.movesInFlight() == 0 && rig.runtime.plumbing.deformation.pendingSources() == 0
                        && w.pendingQuads() == 0) break;
            }
            System.out.printf("floor written in %d ticks; main vent %d, in %d, out %d; ground at 0,0: %d, 30,0: %d%n", ticks, v.record.ventY,
                    v.vent("in").y(), v.vent("out").y(), rig.world.surfaceY(0, 0), rig.world.surfaceY(30, 0));
            assertEquals(0, w.owedColumns(), "the floor is written");
            assertEquals(98, rig.world.surfaceY(0, 0), "two whole blocks of 2.5");
            assertEquals(100, rig.world.surfaceY(30, 0), "outside the ring");
            assertEquals(98, v.record.ventY);
            assertEquals(98, v.plumbing.ventY);
            assertEquals(98, v.vent("in").y());
            assertEquals(100, v.vent("out").y());
        }
    }
}
