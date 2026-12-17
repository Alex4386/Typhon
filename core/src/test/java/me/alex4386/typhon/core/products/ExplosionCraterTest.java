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
        assertFalse(same.grew(), "the same explosion under the floor makes no wider crater");
        ExplosionCrater.Blast b = crater.blast(h0 + ExplosionCrater.D_OPT * Math.cbrt(big), big);
        assertTrue(b.grew());
        assertEquals(Math.PI / 3 * (b.radiusM() * b.radiusM() * b.coneDepthM() - r0 * r0 * h0), b.dugM3(), 1e-9 * b.dugM3());
        assertTrue(b.coneDepthM() <= b.radiusM() * ExplosionCrater.WALL_TAN + 1e-9, "walls no steeper than the repose");
        // the old cone lies inside the new one: at every radius the new one is the deeper
        for (double r = 0; r <= b.radiusM(); r += b.radiusM() / 64) {
            assertTrue(ExplosionCrater.coneM(r, b.radiusM(), b.coneDepthM()) >= ExplosionCrater.coneM(r, r0, h0) - 1e-9, "at " + r);
        }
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
