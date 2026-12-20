package me.alex4386.typhon.core.plumbing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Aquifer;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.ConduitHole;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import org.junit.jupiter.api.Test;

/**
 * The pressure hold over a conduit whose hole holds water (products wet-fill). Two pressures carry a flux the water can break
 * up: a lower one whose column stands with its top under the table, broken up there, and a higher one whose column reaches
 * the vent. A column under the water takes the lower, at the shallowest level whose water breaks up the flux. A flux more than the water can
 * break up at any level is carried to the vent, as without water. The hold keeps the state the conduit is in: one flowing
 * to the vent stays there where that carries the flux, one under the water takes the lower.
 */
class ManualHoldWetFillTest {
    static final ConduitConfig C = new ConduitConfig();

    static Aquifer ground(double tableM, double lengthM, double k) {
        int n = 64;
        double step = (lengthM - tableM) / n;
        double[] d = new double[n], l = new double[n], kk = new double[n], h = new double[n];
        for (int i = 0; i < n; i++) {
            d[i] = tableM + (i + 0.5) * step;
            l[i] = step;
            kk[i] = k;
            h[i] = d[i] - tableM;
        }
        return new Aquifer(d, l, kk, h);
    }

    @Test
    void theHoldTakesTheShallowestLevelWhoseWaterBreaksUpTheFlux() {
        double length = 1000, r = 2, table = 20;
        Magma m = new Magma(50, 1150, 0.5, 0.05);
        ConduitInput in = new ConduitInput(length, r, m.density() - 100, C);
        VentEnvironment env = VentEnvironment.DRY.withAquifer(ground(table, length, 1e-5), 0, Double.NaN)
                .withHole(ConduitHole.flooded(table, C.waterDensityKgPerM3).withDrawn(true));
        // the flux the water breaks up with the level 300 m down
        double flux = Conduit.drain(in, m, Conduit.standingOverpressurePa(in, m, env, 300), env).drainM3PerS;
        assertTrue(flux > 0);

        ManualHold hold = new ManualHold();
        hold.fluxM3PerS = flux;
        hold.solve(in, m, env, 0);
        assertTrue(hold.matched());
        double level = Conduit.pressure(in, m, hold.overpressurePa(), env).levelM();
        // the ratio R* is solved on pressures quantised to 1 %, so the water's reach steps a little with the level: the
        // shallowest level that carries the flux lies at or a little over 300 m
        assertTrue(level <= 300 + 1e-6 && level > 290, "the level whose water breaks up the flux: " + level + " m");
        assertTrue(Conduit.drain(in, m, hold.overpressurePa(), env).drainM3PerS >= flux * (1 - 1e-9));
        assertTrue(Conduit.drain(in, m, Conduit.standingOverpressurePa(in, m, env, level - 1), env).drainM3PerS < flux, "shallower, too little water");
        assertTrue(hold.overpressurePa() < Conduit.standingOverpressurePa(in, m, env, 0), "under the pressure that lifts the column to the vent");

        // more than the water breaks up at any level: carried to the vent
        ManualHold more = new ManualHold();
        double deepest = Conduit.drain(in, m, Conduit.standingOverpressurePa(in, m, env, length * (1 - 1e-6)), env).drainM3PerS;
        more.fluxM3PerS = 2 * deepest;
        more.solve(in, m, env, 0);
        assertTrue(more.matched());
        assertEquals(0, Conduit.pressure(in, m, more.overpressurePa(), env).levelM(), "the column reaches the vent");
        assertEquals(2 * deepest, Conduit.drain(in, m, more.overpressurePa(), env).drainM3PerS, 1e-6 * deepest);

        // a conduit already flowing to the vent keeps flowing there: the vent's state carries the flux too
        ManualHold kept = new ManualHold();
        kept.fluxM3PerS = flux;
        kept.reachesVent = true;
        kept.solve(in, m, env, 0);
        assertTrue(kept.matched());
        assertEquals(0, Conduit.pressure(in, m, kept.overpressurePa(), env).levelM(), "it stays reaching the vent");
        assertEquals(flux, Conduit.drain(in, m, kept.overpressurePa(), env).drainM3PerS, 1e-6 * flux);

        // at rest the hole has no wet-fill state: the flux is carried to the vent
        ManualHold rest = new ManualHold();
        rest.fluxM3PerS = flux;
        VentEnvironment still = env.withHole(ConduitHole.flooded(table, C.waterDensityKgPerM3));
        rest.solve(in, m, still, 0);
        assertEquals(0, Conduit.pressure(in, m, rest.overpressurePa(), still).levelM());
    }
}
