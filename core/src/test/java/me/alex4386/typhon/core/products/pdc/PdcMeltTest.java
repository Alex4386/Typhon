package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.DenseCurrent;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.lahar.Lahars;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.Terrain;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

/**
 * Density currents melting snow and ice (products plan P26c): the melt of a Nevado del Ruiz-sized current against Thouret et
 * al. 2007 (read), the heat books, and the meltwater handed to the lahars.
 */
class PdcMeltTest {
    /** Snow and ice the Ruiz cap held where the currents ran (kg/m²): 5 m of firn over 50 m of ice, more than any current melts. */
    static final double CAP_KG_PER_M2 = 5 * Pdc.FIRN_DENSITY + 50 * Pdc.ICE_DENSITY;
    /** The ice cap's radius (m): the 18 km² most affected in 1985 (Thouret et al. 2007, Table 2). */
    static final double CAP_RADIUS_M = Math.sqrt(18e6 / Math.PI);

    /**
     * A cone with its vent at the middle: 20° out to the cap's edge, 8° beyond (flag: Ruiz's summit plateau and its steep
     * glaciers are not drawn). Snow and ice over the cap only.
     */
    static DenseLayer.Input ruiz(double volumeM3, double durationS, double tempC, boolean snowy) {
        int nx = 100, nz = 100;
        double cellM = 80, cx = nx * cellM / 2, cz = nz * cellM / 2;
        float[] ground = new float[nx * nz], frozen = new float[nx * nz], perKg = new float[nx * nz];
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                double r = Math.hypot((i + 0.5) * cellM - cx, (k + 0.5) * cellM - cz);
                double drop = Math.min(r, CAP_RADIUS_M) * Math.tan(Math.toRadians(20)) + Math.max(0, r - CAP_RADIUS_M) * Math.tan(Math.toRadians(8));
                ground[c] = (float) (5000 - drop);
                frozen[c] = r <= CAP_RADIUS_M ? (float) CAP_KG_PER_M2 : 0;
                perKg[c] = (float) Pdc.meltJPerKg(-5);
            }
        double clast = 2400, rho = DenseCurrent.bulkDensity(clast), heat = 1100;
        double rate = volumeM3 * rho / durationS;
        DenseLayer.Snow snow = snowy ? new DenseLayer.Snow(frozen, perKg, heat, DenseLayer.CONTACT_MELT_KG_PER_M2S) : null;
        return new DenseLayer.Input(nx, nz, cellM, 0, 0, ground, new boolean[nx * nz], rate, durationS, cx, cz, DenseLayer.ringRadiusM(cellM),
                DenseLayer.entrySpeed(100), rho, tempC, clast, 60, DenseLayer.retardingStress(DenseLayer.RETARDING_STRESS_PA, rho),
                DenseLayer.VELOCITY_COEFF, durationS + Pdc.MAX_FLOW_S, DenseLayer.standardSurge(nx, nz, cellM, ground, cx, cz, tempC, clast), null, snow);
    }

    /** Meltwater (m³) and the span it formed over (s). */
    static double[] water(DenseLayer.Result r, double cellM) {
        DenseLayer.Melt m = r.melt();
        double first = Double.POSITIVE_INFINITY, last = Double.NEGATIVE_INFINITY;
        for (int c = 0; c < m.startS().length; c++) {
            if (!(m.waterKgPerM2()[c] > 0)) continue;
            first = Math.min(first, m.startS()[c]);
            last = Math.max(last, m.endS()[c]);
        }
        return new double[]{m.meltKg() / 1000, last - first};
    }

    @Test
    void aRuizSizedCurrentMeltsWhatTheIceCapLostIn1985() {
        // 1.5e7 m³ of pyroclastics, the middle of the 10–20e6 m³ of 13 November 1985, over 20 minutes at 600 °C (flag: the
        // currents' temperature and duration are not known; Thouret et al. 2007 give hot, above 400 °C)
        double volume = 1.5e7;
        DenseLayer.Result r = DenseLayer.solve(ruiz(volume, 1200, 600, true));
        double[] w = water(r, 80);
        System.out.printf("meltwater %.4g m3 over %.0f s; heat %.4g J, in the deposits %.4g, under water %.4g, left %.4g, flowing %.4g, risen %.4g%n",
                w[0], w[1], r.melt().meltJ(), r.melt().depositJ(), r.melt().underWaterJ(), r.melt().leftJ(), r.melt().flowingJ(), r.melt().risenJ());
        // Ruiz: 22–43e6 m³ of water in 20–90 min from 10–20e6 m³ of pyroclastics; scaled to this volume by the middle of theirs.
        // The dense layer alone melts about 8.5e6 m³ (1.1e7 over 45 min, 1.2e7 over 90): it touches a cell only while it passes,
        // and the surges, which covered at least 17 km² of the cap, melt nothing here (flag). The band asserted runs a factor
        // of 3 below the lowest estimate (flag).
        double scale = volume / 1.5e7;
        assertTrue(w[0] >= 22e6 * scale / 3 && w[0] <= 43e6 * scale, "meltwater within a factor of 3 below the Ruiz band: " + w[0]);
        assertTrue(w[1] >= 0.5 * 20 * 60 && w[1] <= 90 * 60, "melt over 20–90 min (half the shortest allowed): " + w[1] + " s");
        assertEquals(0, r.melt().imbalanceJ(), 1e-9 * r.melt().meltJ(), "the melt's heat is the layer's cooling");
    }

    @Test
    void theMeltIsLimitedByTheCurrentsHeat() {
        // a current barely above 0 °C has little heat to give: its melt is its heat over the heat a kg takes, not the contact rate's
        DenseLayer.Result cold = DenseLayer.solve(ruiz(2e6, 300, 20, true));
        DenseLayer.Melt m = cold.melt();
        double clast = 2400, rho = DenseCurrent.bulkDensity(clast);
        double heatIn = 2e6 * rho * 1100 * 20;
        assertTrue(m.meltJ() <= heatIn * (1 + 1e-9), "never more than its heat above 0 °C: " + m.meltJ() + " of " + heatIn);
        assertTrue(m.meltJ() > 0.3 * heatIn, "much of it goes: " + m.meltJ() / heatIn);
        for (float k : m.coolingK()) assertTrue(k <= 20 + 1e-3, "no deposit cooled below 0 °C: " + k);
        assertEquals(0, m.imbalanceJ(), 1e-9 * m.meltJ());
    }

    @Test
    void snowChangesNothingButTheHeat() {
        // the melt takes heat, not mass or momentum: the flow and its deposits are the same bit for bit, and with no snow there
        // is no melt record at all
        DenseLayer.Result dry = DenseLayer.solve(ruiz(2e6, 300, 600, false)), snowy = DenseLayer.solve(ruiz(2e6, 300, 600, true));
        assertNull(dry.melt());
        assertNotNull(snowy.melt());
        assertArrayEquals(dry.depositM(), snowy.depositM());
        assertArrayEquals(dry.arrivalS(), snowy.arrivalS());
        assertEquals(dry.books().depositedKg(), snowy.books().depositedKg());
        assertTrue(snowy.melt().meltKg() > 0);
    }

    @Test
    void noSnowNoMelt() {
        DenseLayer.Input in = ruiz(2e6, 300, 600, true);
        Arrays.fill(in.snow().frozenKgPerM2(), 0);
        DenseLayer.Result r = DenseLayer.solve(in);
        assertEquals(0, r.melt().meltKg());
        for (float k : r.melt().coolingK()) assertEquals(0, k);
    }

    /**
     * The cone of {@link PdcApplyTest}'s rig under firn three blocks deep (or bare), its air at −5 °C, its meltwater handed to
     * lahars it holds. Heights come from {@link #surfaceY}; nothing is held by the terrain.
     */
    static final class SnowRig implements Pdc.World, Lahars.World, DepositLedger.Context {
        final DepositLedger ledger = new DepositLedger(new WorldReads(new TestWorld()), null, this);
        final ApplyQueue queue = new ApplyQueue();
        final Solvers solvers = new Solvers(Runnable::run);
        final Pdc pdc = new Pdc(solvers, ledger, this);
        final Lahars lahars = new Lahars(solvers, ledger, this);
        final TerrainView empty = new Terrain(null).snapshot();
        final boolean snowy;
        double clock, heatJ;

        SnowRig(boolean snowy) {
            this.snowy = snowy;
            pdc.lahars(lahars);
        }

        void run() {
            clock += 5;
            pdc.add(PdcApplyTest.UID, "main", 0, 100, 0, PdcApplyTest.SCALE, 5, 4e6, 50, 800, 1500, 1200, 60, 0.3);
            pdc.flush();
            for (int i = 0; i < 10_000 && (pdc.busy() || i == 0); i++) {
                clock += 1;
                pdc.step(clock, StepBudget.unlimited());
                for (int k = 0; k < 3; k++) solvers.step(StepBudget.unlimited(), queue);
                queue.drain(StepBudget.unlimited());
                pdc.step(clock, StepBudget.unlimited());
            }
        }

        @Override
        public int frozen(int x, int z) {
            return snowy ? 3 : 0;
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
            double r = Math.hypot(x + 0.5, z + 0.5) * PdcApplyTest.SCALE.metresPerBlock();
            return 101 + Math.max(0, 600 - r) * Math.tan(Math.toRadians(8)) / PdcApplyTest.SCALE.metresPerBlock();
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
            return -5;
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
        public int seaLevelY() {
            return HostWorld.UNKNOWN;
        }

        @Override
        public double rainPerDownfall() {
            return 0;
        }

        @Override
        public double downfall(int x, int z) {
            return 1;
        }

        @Override
        public double groundCapacity(int x, int z) {
            return Double.NaN;
        }

        @Override
        public GeoScale scale(int x, int z) {
            return PdcApplyTest.SCALE;
        }

        @Override
        public double ambientC(int x, int z) {
            return -5;
        }

        @Override
        public double diffusivity() {
            return 1e-6;
        }
    }

    @Test
    void theHeatTheMeltTookIsNotGivenToTheGround() {
        SnowRig dry = new SnowRig(false), snowy = new SnowRig(true);
        dry.run();
        snowy.run();
        assertEquals(dry.pdc.bookedKg, snowy.pdc.bookedKg, "the same deposits");
        assertTrue(snowy.pdc.meltKg > 0 && snowy.pdc.meltDepositJ > 0, "the current melted snow: " + snowy.pdc.meltKg + " kg");
        // the deposits' heat over the air: the heat field's and the melt's share of it
        assertEquals(dry.heatJ, snowy.heatJ + snowy.pdc.meltDepositJ, 1e-5 * dry.heatJ, "heat field + melt = the deposits' heat");
        assertTrue(snowy.pdc.meltDepositJ <= snowy.pdc.meltJ * (1 + 1e-5), "the deposits' share is part of the melt's heat");
        // all of its meltwater went to the lahars, once the phase was booked
        assertEquals(1, snowy.lahars.meltsIn);
        assertEquals(snowy.pdc.meltKg / 1000, snowy.pdc.meltHandedM3, 1e-5 * snowy.pdc.meltHandedM3);
        assertEquals(snowy.pdc.meltHandedM3, snowy.lahars.meltInM3, 1e-9 * snowy.pdc.meltHandedM3);
        assertEquals(0, dry.lahars.meltsIn, "no snow, no melt");
        System.out.printf("melt %.4g kg, %.4g J; the deposits gave %.4g J of it; the heat field got %.4g J of %.4g J%n", snowy.pdc.meltKg, snowy.pdc.meltJ,
                snowy.pdc.meltDepositJ, snowy.heatJ, dry.heatJ);
    }
}
