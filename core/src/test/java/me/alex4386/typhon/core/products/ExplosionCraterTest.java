package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

/**
 * The crater of discrete phreatomagmatic explosions (products plan P14b): Sonder et al. 2015's
 * single-blast fit as Sonder et al. 2022 print it (eq. 11), the contained limit of Graettinger et al.
 * 2014, and the size of one explosion against Graettinger &amp; Valentine 2017's ranges.
 */
class ExplosionCraterTest {
    /** Eq. 11 past the optimum, written out with the paper's values. */
    private static double decay(double dBar) {
        double s = (dBar - 3.85e-3) * 7.51e-3 / 1.72e-5;
        return 7.51e-3 / Math.sqrt(1 + s * s);
    }

    @Test
    void theScaledRadiusFollowsTheFit() {
        assertEquals(2.38e-3, ExplosionCrater.scaledRadius(0), 1e-15, "r̄0 at the surface: the parabola's sign put back");
        assertEquals(7.51e-3, ExplosionCrater.scaledRadius(3.85e-3), 1e-15, "r̄max at d̄opt");
        assertEquals(decay(2 * 3.85e-3), ExplosionCrater.scaledRadius(2 * 3.85e-3), 1e-15, "the decay at twice d̄opt");
        assertEquals(3.84e-3, ExplosionCrater.scaledRadius(2 * 3.85e-3), 0.01e-3, "about half of r̄max there");
        // halfway up the parabola: r̄max − (r̄max − r̄0) / 4
        assertEquals(7.51e-3 - (7.51e-3 - 2.38e-3) / 4, ExplosionCrater.scaledRadius(3.85e-3 / 2), 1e-15);
        double below = ExplosionCrater.scaledRadius(3.85e-3 * (1 - 1e-9)), above = ExplosionCrater.scaledRadius(3.85e-3 * (1 + 1e-9));
        assertEquals(7.51e-3, below, 1e-12, "continuous at d̄opt from below");
        assertEquals(7.51e-3, above, 1e-12, "and from above");
        // Goto et al. 2001: the largest crater 0.014 E^(1/3) across
        assertEquals(0.014, 2 * ExplosionCrater.R_MAX, 0.0015);
    }

    @Test
    void aContainedExplosionDigsNothingAndLeavesBrecciaDownToIt() {
        double energy = 1e10, scale = Math.cbrt(energy);
        ExplosionCrater crater = new ExplosionCrater();
        ExplosionCrater.Blast first = crater.blast(ExplosionCrater.D_OPT * scale, energy);
        assertTrue(first.grew() && !first.contained(), "an explosion at the optimal depth makes a crater");
        double radius = crater.radiusM, floor = crater.depthM;
        assertEquals(ExplosionCrater.R_MAX * scale, radius, 1e-9 * radius);

        double depth = floor + ExplosionCrater.CONTAINED * scale * 1.01;
        ExplosionCrater.Blast deep = crater.blast(depth, energy);
        assertTrue(deep.contained(), "past 8e-3 below the crater's floor: " + deep.scaledDepth());
        assertEquals(0, deep.dugM3(), "nothing dug, so nothing thrown");
        assertEquals(0, deep.radiusM());
        assertFalse(deep.grew());
        assertEquals(radius, crater.radiusM, "the crater is as it was");
        assertEquals(floor, crater.depthM);
        assertEquals(floor, deep.brecciaTopDepthM(), "the breccia starts at the crater's floor");
        assertEquals(depth, deep.brecciaBottomDepthM(), "and reaches the explosion");

        // just above the limit it still digs, if its crater is the wider
        ExplosionCrater fresh = new ExplosionCrater();
        assertTrue(fresh.blast(ExplosionCrater.CONTAINED * scale * 0.99, energy).grew());
    }

    @Test
    void aWiderCraterDigsTheRoomBetweenTheCones() {
        ExplosionCrater crater = new ExplosionCrater();
        double small = 1e9, big = 1e11;
        ExplosionCrater.Blast a = crater.blast(ExplosionCrater.D_OPT * Math.cbrt(small), small);
        double r0 = crater.radiusM, h0 = crater.depthM;
        assertEquals(Math.PI / 3 * r0 * r0 * h0, a.dugM3(), 1e-9 * a.dugM3(), "the first cone whole");
        ExplosionCrater.Blast same = crater.blast(ExplosionCrater.D_OPT * Math.cbrt(small) + h0, small);
        assertTrue(same.grew(), "the same explosion under the floor widens it (Sonder et al. 2022 eq. 12)");
        assertEquals(r0 + ExplosionCrater.LEFT * r0, crater.radiusM, 1e-12 * r0, "one step: r1 + e^(-1/n0) r");
        r0 = crater.radiusM;
        h0 = crater.depthM;
        ExplosionCrater.Blast b = crater.blast(h0 + ExplosionCrater.D_OPT * Math.cbrt(big), big);
        assertTrue(b.grew());
        assertEquals(Math.PI / 3 * (b.radiusM() * b.radiusM() * b.coneDepthM() - r0 * r0 * h0), b.dugM3(), 1e-9 * b.dugM3());
        assertTrue(b.coneDepthM() <= b.radiusM() * ExplosionCrater.WALL_TAN + 1e-9, "walls no steeper than the repose");
        // the old cone lies inside the new one: at every radius the new one is the deeper
        for (double r = 0; r <= b.radiusM(); r += b.radiusM() / 64) {
            assertTrue(ExplosionCrater.coneM(r, b.radiusM(), b.coneDepthM()) >= ExplosionCrater.coneM(r, r0, h0) - 1e-9, "at " + r);
        }
    }

    @Test
    void oneBlastOnFreshGroundIsTheSingleBlastFit() {
        double energy = 1e11, scale = Math.cbrt(energy);
        for (double dBar : new double[] {0.5e-3, 2e-3, ExplosionCrater.D_OPT, 6e-3, 7.9e-3}) {
            ExplosionCrater crater = new ExplosionCrater();
            ExplosionCrater.Blast b = crater.blast(dBar * scale, energy);
            assertEquals(ExplosionCrater.scaledRadius(dBar) * scale, b.radiusM(), 1e-12 * b.radiusM(), "at " + dBar);
            assertEquals(b.radiusM(), crater.radiusM);
            assertEquals(Math.min(dBar * scale, b.radiusM() * ExplosionCrater.WALL_TAN), b.coneDepthM(), 1e-12 * b.coneDepthM());
        }
    }

    /** Sonder et al. 2022 eq. 24: r∞ ≈ 1.49 r̄1 E^(1/3), 0.85 m for their 0.44 MJ charges, whose one-blast crater is 0.57 m. */
    @Test
    void theLimitIsSonder2022Eq24() {
        assertEquals(1.49, ExplosionCrater.LIMIT, 0.005);
        double energy = 4.37e5, scale = Math.cbrt(energy);
        assertEquals(0.57, ExplosionCrater.R_MAX * scale, 0.005);
        assertEquals(0.85, ExplosionCrater.LIMIT * ExplosionCrater.R_MAX * scale, 0.005);
        assertEquals(34, ExplosionCrater.SETTLED, "e^(-n/n0) under 2^-53");
        assertTrue(Math.exp(-ExplosionCrater.SETTLED / ExplosionCrater.N0) < Math.ulp(1.0) / 2);
    }

    /**
     * Blasts one after another at one scaled depth under the floor: the crater follows eq. 13,
     * r∞ (1 − e^(−n/n0)), grows with each toward r∞ and never past it, and is near it after 3 or 4 blasts
     * as Sonder et al. 2022 note.
     */
    @Test
    void manyBlastsAtOneScaledDepthGrowTowardTheLimitAndNotPast() {
        double energy = 1e10, scale = Math.cbrt(energy);
        for (double dBar : new double[] {2e-3, ExplosionCrater.D_OPT, 6e-3}) {
            ExplosionCrater crater = new ExplosionCrater();
            double r1 = ExplosionCrater.scaledRadius(dBar) * scale, limit = ExplosionCrater.LIMIT * r1, last = 0;
            for (int n = 1; n <= 60; n++) {
                ExplosionCrater.Blast b = crater.blast(crater.depthM + dBar * scale, energy);
                assertEquals(dBar, b.scaledDepth(), 1e-12, "scaled from the floor");
                assertFalse(b.contained());
                assertEquals(limit * (1 - Math.pow(ExplosionCrater.LEFT, n)), crater.radiusM, 1e-12 * limit, "eq. 13 after " + n);
                assertTrue(crater.radiusM <= limit * (1 + 1e-12), "never past r∞: " + crater.radiusM + " against " + limit);
                assertTrue(crater.radiusM >= last, "never shrinks");
                if (n <= 20) assertTrue(b.grew() && crater.radiusM > last, "blast " + n + " widens it");
                if (b.grew()) assertEquals(ExplosionCrater.dug(b.radiusM(), b.coneDepthM(), b.oldRadiusM(), b.oldDepthM()), b.dugM3());
                if (n == 4) assertTrue(crater.radiusM > 0.98 * limit, "near r∞ after 4: " + crater.radiusM / limit);
                last = crater.radiusM;
            }
            assertEquals(limit, crater.radiusM, 1e-12 * limit, "at r∞");
        }
    }

    /**
     * Blasts at one depth below the original ground: the first digs down to it, the rest are at the floor,
     * d̄ = 0, and their r∞ (1.49 r̄0) is under the first crater. The crater stays as it is, as Sonder et al.
     * 2022 read Goto et al. 2001's repeated blasts.
     */
    @Test
    void blastsAtTheSameDepthUnderTheOriginalGroundDoNotWidenIt() {
        double energy = 1e10, depth = ExplosionCrater.D_OPT * Math.cbrt(energy);
        ExplosionCrater crater = new ExplosionCrater();
        assertTrue(crater.blast(depth, energy).grew());
        assertEquals(depth, crater.depthM, 1e-9, "dug down to it");
        double r = crater.radiusM;
        for (int i = 0; i < 5; i++) {
            ExplosionCrater.Blast b = crater.blast(depth, energy);
            assertFalse(b.grew());
            assertEquals(0, b.scaledDepth());
            assertEquals(r, b.radiusM(), "the crater after it: as it was");
        }
        assertEquals(r, crater.radiusM);
    }

    /** A crater wider than a small blast's r∞ is left as it is; a blast whose r∞ is wider widens it, not to its own r1 alone. */
    @Test
    void aSmallBlastLeavesAWideCraterAsItIs() {
        ExplosionCrater crater = new ExplosionCrater();
        double big = 1e12, small = 1e9;
        crater.blast(ExplosionCrater.D_OPT * Math.cbrt(big), big);
        double r = crater.radiusM, h = crater.depthM;
        ExplosionCrater.Blast b = crater.blast(h + ExplosionCrater.D_OPT * Math.cbrt(small), small);
        assertTrue(ExplosionCrater.LIMIT * ExplosionCrater.R_MAX * Math.cbrt(small) < r);
        assertFalse(b.grew());
        assertEquals(0, b.dugM3());
        assertEquals(r, crater.radiusM);
        assertEquals(h, crater.depthM);
        // a blast of 0.8 the big one's radius: alone it would dig nothing, with eq. 12 it widens the crater
        double mid = big * 0.512;
        ExplosionCrater.Blast m = crater.blast(h + ExplosionCrater.D_OPT * Math.cbrt(mid), mid);
        assertTrue(m.grew());
        assertEquals(0.8 * r + ExplosionCrater.LEFT * r, crater.radiusM, 1e-9 * r);
    }

    /** Several blasts told as one: the crater before the first and after the last; the rooms add up. */
    @Test
    void blastsInARowAddUpToOneWidening() {
        double energy = 1e10, scale = Math.cbrt(energy);
        ExplosionCrater crater = new ExplosionCrater();
        crater.blast(ExplosionCrater.D_OPT * scale, energy);
        ExplosionCrater.Blast first = null, last = null;
        double sum = 0;
        for (int i = 0; i < 6; i++) {
            last = crater.blast(crater.depthM + 6e-3 * scale, energy);
            if (first == null) first = last;
            sum += last.dugM3();
        }
        ExplosionCrater.Blast w = ExplosionCrater.widened(first, last);
        assertTrue(w != null && w.grew());
        assertEquals(first.oldRadiusM(), w.oldRadiusM());
        assertEquals(first.oldDepthM(), w.oldDepthM());
        assertEquals(crater.radiusM, w.radiusM());
        assertEquals(crater.depthM, w.coneDepthM());
        assertEquals(sum, w.dugM3(), 1e-9 * sum);
        ExplosionCrater.Blast none = crater.blast(crater.depthM + 9e-3 * scale, energy);
        assertTrue(none.contained());
        assertEquals(null, ExplosionCrater.widened(none, none));
    }

    /**
     * The room one explosion empties under the crater's fill (products maar-fill): its single-blast crater's cone, nothing at or
     * over the fill's top, nothing once contained.
     */
    @Test
    void anExplosionEmptiesItsSingleBlastCratersRoomUnderTheFill() {
        double e = 1e10, d = 0.003 * Math.cbrt(e);
        double r = ExplosionCrater.scaledRadius(0.003) * Math.cbrt(e), h = Math.min(d, r * ExplosionCrater.WALL_TAN);
        assertEquals(Math.PI / 3 * r * r * h, ExplosionCrater.emptiedM3(d, e), 1e-9 * r * r * h);
        assertEquals(0, ExplosionCrater.emptiedM3(0, e), "at the fill's top");
        assertEquals(0, ExplosionCrater.emptiedM3(-5, e), "over it");
        assertEquals(0, ExplosionCrater.emptiedM3(ExplosionCrater.CONTAINED * Math.cbrt(e), e), "contained");
        assertTrue(ExplosionCrater.emptiedM3(0.5 * d, e) > 0);
    }

    /** One explosion's energy for a wet basalt conduit of radius {@code r}: its work per wet kg from a solved conduit. */
    private static double eventEnergy(double r) {
        VentOutput o = Conduit.solve(new ConduitInput(2000, r, 2700, new ConduitConfig()), new Magma(50, 1200, 0.5, 0.05), 3e7,
                new VentEnvironment(0, 1000).withAquiferDepth(150));
        assertTrue(o.wetKgPerS > 0 && o.wetWorkW > 0, "wet");
        return ExplosionCrater.eventEnergyJ(r, o.magmaDensityKgPerM3, o.wetWorkW / o.wetKgPerS);
    }

    /** Valentine et al. 2014, as Graettinger &amp; Valentine 2017 cite them: most ring-building explosions 1e9–1e12 J. */
    @Test
    void oneExplosionOfAOneMetreConduitIsInTheObservedRange() {
        double e = eventEnergy(1);
        assertTrue(e >= 1e9 && e <= 1e12, e + " J");
    }

    /**
     * Graettinger &amp; Valentine 2017, Table 5: one near-optimal ring bed of the Teshim and Triplets
     * tephra rings (craters 800–1000 m across) took 5.96e11–3.06e13 J, from ½mv² of its ejecta. A wide
     * conduit is checked against these ring beds (owner decision of 2026-12-17), not against the
     * 1e9–1e12 J of most ring-building explosions.
     */
    @Test
    void oneExplosionOfATenMetreConduitIsInTheObservedRange() {
        double e = eventEnergy(10);
        assertTrue(e >= 5.96e11 && e <= 3.06e13, e + " J");
    }
}
