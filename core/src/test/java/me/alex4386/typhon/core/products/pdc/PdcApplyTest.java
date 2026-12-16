package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.Terrain;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** How the density currents' flows come back and are booked: at each cell's arrival, at once when late, and merged while they wait. */
class PdcApplyTest {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final long UID = 5;

    /** A cone of 8° around the vent, flat ground beyond 600 m, nothing held by the terrain: heights come from {@link #surfaceY}. */
    static final class Rig implements Pdc.World, DepositLedger.Context {
        final DepositLedger ledger = new DepositLedger(new WorldReads(new TestWorld()), null, this);
        final ApplyQueue queue = new ApplyQueue();
        final Solvers solvers;
        final Pdc pdc;
        final TerrainView empty = new Terrain(null).snapshot();
        double clock, heatJ;

        Rig(Executor workers) {
            solvers = new Solvers(workers);
            pdc = new Pdc(solvers, ledger, this);
        }

        /** {@code seconds} of collapse at a rate from 50 m, as one step. */
        void collapse(double rateKgPerS, double seconds) {
            clock += seconds;
            pdc.add(UID, "main", 0, 100, 0, SCALE, seconds, rateKgPerS, 50, 800, 1500, 1200, 60, 0.3);
        }

        /** {@link #step} with the booking held to {@code units} of work a call, so that it spans several steps; the snapshots are not held. */
        void step(long units) {
            pdc.step(clock, StepBudget.ofUnits(units));
            for (int i = 0; i < 3; i++) solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            pdc.step(clock, StepBudget.ofUnits(units));
        }

        /** The PDC layers the ledger lists around the vent: per column, each layer's kind, thickness, temperature and time. */
        List<String> layers() {
            List<String> out = new ArrayList<>();
            for (int x = -200; x < 200; x++) {
                for (int z = -200; z < 200; z++) {
                    var g = ledger.stored(x, (int) Math.floor(surfaceY(x, z)) - 1, z);
                    if (g == null) continue;
                    StringBuilder b = new StringBuilder(x + "," + z);
                    for (int l = 0; l < g.layers(); l++)
                        b.append('|').append(g.kind(l)).append(' ').append(Float.floatToIntBits(g.thicknessM(l))).append(' ').append(Double.doubleToLongBits(g.depositedAtS(l)));
                    out.add(b.toString());
                }
            }
            return out;
        }

        void step() {
            pdc.step(clock, StepBudget.unlimited());
            // the snapshot, then the result of a worker that ran at once
            for (int i = 0; i < 3; i++) solvers.step(StepBudget.unlimited(), queue);
            queue.drain(StepBudget.unlimited());
            pdc.step(clock, StepBudget.unlimited());
        }

        @Override
        public double clockS() {
            return clock;
        }

        @Override
        public void require(int x0, int z0, int x1, int z1) {}

        @Override
        public TerrainView terrain() {
            return empty;
        }

        @Override
        public boolean onDisk(int x0, int z0, int x1, int z1) {
            return false;
        }

        @Override
        public double surfaceY(int x, int z) {
            double r = Math.hypot(x + 0.5, z + 0.5) * SCALE.metresPerBlock();
            return 101 + Math.max(0, 600 - r) * Math.tan(Math.toRadians(8)) / SCALE.metresPerBlock();
        }

        @Override
        public boolean wet(int x, int z) {
            return false;
        }

        @Override
        public int floorY(int x, int z) {
            return HostWorld.UNKNOWN;
        }

        @Override
        public double airC(int x, int z) {
            return 15;
        }

        @Override
        public void heat(int x, int z, double joules) {
            heatJ += joules;
        }

        @Override
        public double displayM() {
            return 0;
        }

        @Override
        public double ambientC(int x, int z) {
            return 15;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }

        void assertBooksClose() {
            double sum = pdc.bookedKg + pdc.surgeBookedKg + pdc.underWaterKg + pdc.loftedKg + pdc.leftKg + pdc.unsettledKg + pdc.failedKg + pdc.roundedKg + pdc.inFlightKg();
            assertEquals(pdc.collapsedKg, sum, 1e-9 * pdc.collapsedKg, "collapsed = booked + .. + in flight");
        }
    }

    /** A worker that runs what it is given only when told. */
    static final class Stalled implements Executor {
        final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void release() {
            List<Runnable> now = new ArrayList<>(queued);
            queued.clear();
            now.forEach(Runnable::run);
        }
    }

    @Test
    void cellsAreBookedAsTheClockReachesTheirArrival() {
        Rig rig = new Rig(Runnable::run);
        rig.collapse(4e6, 5);
        rig.pdc.flush();
        rig.step();
        assertEquals(1, rig.pdc.flows, "the flow came back the same tick");
        assertTrue(rig.pdc.pendingKg > 0, "cells wait for their time");
        long before = rig.pdc.cellsBooked;
        double pendingBefore = rig.pdc.pendingKg;
        // the phase began at 0: what arrived in its first minute is booked at once, the rest as the clock reaches it
        long booked = rig.pdc.cellsBooked;
        double lastBooked = rig.pdc.bookedKg + rig.pdc.surgeBookedKg;
        int steps = 0;
        while (rig.pdc.busy() && steps++ < 10_000) {
            rig.clock += 1;
            rig.step();
            assertTrue(rig.pdc.bookedKg + rig.pdc.surgeBookedKg >= lastBooked);
            lastBooked = rig.pdc.bookedKg + rig.pdc.surgeBookedKg;
            rig.assertBooksClose();
        }
        assertTrue(rig.pdc.cellsBooked > booked, "later cells were booked as the clock went on: " + before + " then " + rig.pdc.cellsBooked);
        assertTrue(steps > 1, "the booking took more than one step: " + steps);
        assertEquals(0, rig.pdc.pendingKg, 1e-9 * pendingBefore, "all booked");
        assertTrue(rig.heatJ > 0 && rig.heatJ == rig.pdc.heatJ, "the hot deposit warmed the ground");
        // on the ground: the dense layer's own and what settled from the surge it made (products P12b split the book)
        assertTrue(rig.pdc.bookedKg + rig.pdc.surgeBookedKg > 0.5 * rig.pdc.collapsedKg, "most of it rests on the cone and around it: "
                + rig.pdc.bookedKg + " dense, " + rig.pdc.surgeBookedKg + " from the surge");
        System.out.printf("collapsed %.4g kg, booked %.4g, left %.4g, unsettled %.4g; %d cells in %d steps%n", rig.pdc.collapsedKg, rig.pdc.bookedKg,
                rig.pdc.leftKg, rig.pdc.unsettledKg, rig.pdc.cellsBooked, steps);
    }

    @Test
    void noLayerIsBookedBeforeItsArrival() {
        Rig rig = new Rig(Runnable::run);
        rig.collapse(4e6, 5);
        rig.pdc.flush();
        rig.step();
        double tookUpAt = rig.clock, latest = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 5000 && rig.pdc.busy(); i++) {
            rig.clock += 1;
            rig.step();
            // every layer the ledger lists so far arrived at or before the clock
            for (int x = -200; x < 200; x += 3) {
                for (int z = -200; z < 200; z += 3) {
                    var g = rig.ledger.stored(x, (int) Math.floor(rig.surfaceY(x, z)) - 1, z);
                    if (g == null) continue;
                    for (int l = 0; l < g.layers(); l++) {
                        double at = g.depositedAtS(l);
                        assertTrue(at <= rig.clock, "a layer of " + at + " s booked at " + rig.clock + " s");
                        latest = Math.max(latest, at);
                    }
                }
            }
        }
        assertTrue(latest > tookUpAt, "some cells arrived after the flow came back and waited for their time: " + latest);
    }

    @Test
    void aLateResultIsBookedAtOnce() {
        Stalled stalled = new Stalled();
        Rig rig = new Rig(stalled);
        rig.collapse(2e5, 60);
        rig.pdc.flush();
        rig.step();
        assertEquals(0, rig.pdc.flows, "still on the worker");
        // the worker comes back long after every cell's arrival
        rig.clock = 100_000;
        stalled.release();
        rig.step();
        assertEquals(1, rig.pdc.flows);
        assertTrue(rig.pdc.cellsBooked > 0);
        assertEquals(0, rig.pdc.pendingKg, 1e-9 * rig.pdc.collapsedKg, "every cell booked in the step it came back");
        assertTrue(!rig.pdc.busy());
        rig.assertBooksClose();
    }

    @Test
    void phasesThatWaitMergeAndKeepTheirMass() {
        Stalled stalled = new Stalled();
        Rig rig = new Rig(stalled); // the first phase's flow stays on the worker: the phases closed after it wait
        double fed = 0;
        for (int i = 0; i < 6; i++) {
            double rate = 1e5 * (1 + i); // each step's rate moves by more than the change that closes a phase
            rig.collapse(rate, 30);
            fed += rate * 30;
            rig.step();
            assertTrue(rig.pdc.waiting() <= Tephra.MAX_WAITING, "waiting " + rig.pdc.waiting());
        }
        rig.pdc.flush();
        rig.step();
        assertTrue(rig.pdc.phasesMerged > 0, "phases merged while they waited");
        assertEquals(6, rig.pdc.phases);
        assertEquals(fed, rig.pdc.collapsedKg, 1e-9 * fed);
        rig.assertBooksClose();
        for (int i = 0; i < 10_000 && rig.pdc.busy(); i++) {
            rig.clock += 10;
            stalled.release();
            rig.step();
        }
        assertTrue(!rig.pdc.busy());
        assertEquals(rig.pdc.phases - rig.pdc.phasesMerged, rig.pdc.flows, "one flow per phase left after merging");
        assertEquals(0, rig.pdc.inFlightKg(), 1e-9 * fed);
        rig.assertBooksClose();
        assertTrue(rig.pdc.bookedKg + rig.pdc.surgeBookedKg + rig.pdc.loftedKg + rig.pdc.leftKg + rig.pdc.unsettledKg > 0.99 * fed,
                "the merged phases kept their mass");
    }

    @Test
    void theSurgesSedimentWarmsTheGroundAtTheSurgesTemperature() {
        Rig rig = new Rig(Runnable::run);
        // half the solids come from a column whose collapsing core cooled to 400 °C by the air it took in; the phase is at 1000 °C
        double share = 0.5, solids = 0.05, cp = 1200, phaseC = 1000, surgeC = 400;
        double[] w = new double[Pdc.WEIGHTS];
        w[Pdc.W_HEIGHT] = 300;
        w[Pdc.W_TEMP] = phaseC;
        w[Pdc.W_DENSITY] = 1500;
        w[Pdc.W_HEAT] = cp;
        w[Pdc.W_SILICA] = 62;
        w[Pdc.W_LAPILLI] = 0.3;
        w[Pdc.W_FINE_M] = DiluteLayer.FITTED_DIAMETER_M;
        w[Pdc.W_BETA] = 0.5;
        w[Pdc.W_DRAG] = 1;
        w[Pdc.W_LAMBDA] = 1;
        w[Pdc.W_COLUMN] = share;
        w[Pdc.W_SURGE_KG] = share / solids;
        w[Pdc.W_SURGE_M3] = share / (solids * 3);
        w[Pdc.W_SURGE_C] = share * surgeC;
        w[Pdc.W_SURGE_H] = share * 300;
        rig.clock += 60;
        rig.pdc.add(UID, "main", 0, 100, 0, SCALE, 60, 2e6, w, null);
        rig.pdc.flush();
        for (int i = 0; i < 10_000 && (i == 0 || rig.pdc.busy()); i++) {
            rig.clock += 5;
            rig.step();
        }
        assertTrue(!rig.pdc.busy());
        assertTrue(rig.pdc.surgeBookedKg > 0, "the surge's sediment rests on land: " + rig.pdc.bookedKg + " dense, " + rig.pdc.surgeBookedKg);
        // the surge's sediment is booked at the temperature it settled at, after the air the surge took in (Dellino et al.
        // 2019): rewritten for the owner's decision that the surge cools; it was the collapse's temperature throughout
        double air = rig.airC(0, 0);
        double dense = cp * rig.pdc.bookedKg * (phaseC - air), surgeMeanC = air + (rig.heatJ - dense) / (cp * rig.pdc.surgeBookedKg);
        System.out.printf("surge sediment at %.1f C on average (entered at %.0f C, air %.1f C)%n", surgeMeanC, surgeC, air);
        // its clasts came from the collapse (400 °C) and from the dense layer (1000 °C): no hotter than the hotter of them
        assertTrue(surgeMeanC <= phaseC + 1e-6 && surgeMeanC > air, "the surge's sediment between the air's and its sources' temperature: " + surgeMeanC);
        rig.assertBooksClose();
    }

    /** Two live phases of one vent, with the engines held to {@code units} a step and the worker released every {@code every} steps. */
    static Rig livePhases(long units, int every) {
        Stalled stalled = new Stalled();
        Rig rig = new Rig(stalled);
        int steps = 0;
        // two phases of a strong collapse: the first's flow still books cells near the vent when the second closes
        for (int i = 0; i < 40; i++) {
            rig.collapse(3e6, 30);
            if (steps++ % every == 0) stalled.release();
            rig.step(units);
        }
        rig.pdc.flush();
        for (int i = 0; i < 200_000 && rig.pdc.busy(); i++) {
            rig.clock += 30;
            if (steps++ % every == 0) stalled.release();
            rig.step(units);
        }
        assertTrue(!rig.pdc.busy());
        return rig;
    }

    @Test
    void livePhasesRunOverTheSameGroundWhateverTheWorkers() {
        Rig a = livePhases(Long.MAX_VALUE / 4, 1);
        Rig b = livePhases(300, 7);
        Rig c = livePhases(300, 45); // the first flow comes back after the second phase closed
        assertTrue(a.pdc.flows >= 2 && b.pdc.flows == a.pdc.flows && c.pdc.flows == a.pdc.flows, "flows " + a.pdc.flows + ", " + b.pdc.flows + ", " + c.pdc.flows);
        List<String> layers = a.layers();
        assertTrue(!layers.isEmpty());
        assertEquals(layers, b.layers(), "the ledger's layers bit for bit, a slow worker and a tight budget");
        assertEquals(layers, c.layers(), "and another");
        assertEquals(a.pdc.bookedKg, b.pdc.bookedKg, 0);
        assertEquals(a.pdc.surgeBookedKg, b.pdc.surgeBookedKg, 0);
        assertEquals(a.pdc.heatJ, c.pdc.heatJ, 0);
    }
}
