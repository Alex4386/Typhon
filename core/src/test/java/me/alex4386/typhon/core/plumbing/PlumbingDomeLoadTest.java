package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A dome's weight on its conduit (products P16d; Huppert et al. 1982 sec. 5d, read in full). At Soufrière in 1979 the extrusion
 * rate fell about linearly with the dome's height and growth stopped when the lava column stood at hydrostatic balance: h_f 130 m
 * at 2500 kg/m³, 3.2 MPa at the crater floor (their eqs. 5.6–5.9, Fig. 13).
 */
class PlumbingDomeLoadTest {
    static final double SOUFRIERE_HF_M = 130, SOUFRIERE_DENSITY = 2500;

    /** A lava column h deep and 2500 kg/m³ dense over the vent column only. */
    static PlumbingWorld.StandingLava dome(double h) {
        return new PlumbingWorld.StandingLava() {
            @Override
            public double depthM(int x, int z) {
                return x == 0 && z == 0 ? h : 0;
            }

            @Override
            public double densityKgPerM3(int x, int z) {
                return x == 0 && z == 0 ? SOUFRIERE_DENSITY : Double.NaN;
            }
        };
    }

    @Test
    void theRateFallsLinearlyWithTheDomesHeightAndStopsAtHydrostaticBalance() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("crater", 0, 0);
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        ConduitInput in = new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, rig.config);
        Magma lava = new Magma(55, 1000, 0.1, 0.45);
        double g = Magma.GRAVITY;
        // the overpressure that leaves Soufrière's 3.2 MPa to drive the lava at the crater floor
        double driving = SOUFRIERE_DENSITY * g * SOUFRIERE_HF_M;
        double overpressure = driving - (c.crustDensityKgPerM3 - lava.density()) * g * c.lengthM;
        VentOutput free = Conduit.solve(in, lava, overpressure, rig.plumbing.environment(c, rig.domain));
        assertEquals(driving, free.drivingPressurePa, 1e-6 * driving, "no dome yet");
        assertTrue(free.massRateKgPerS > 0 && free.fountainKgPerS == 0, "an effusive vent");
        double last = free.massRateKgPerS;
        for (double h = 20; h <= 120; h += 20) {
            rig.world.standingLava(dome(h));
            VentEnvironment env = rig.plumbing.environment(c, rig.domain);
            assertEquals(h, env.pondDepthM(), 1e-9);
            assertEquals(SOUFRIERE_DENSITY, env.pondDensityKgPerM3(), "the dome's own density, from the world");
            VentOutput o = Conduit.solve(in, lava, overpressure, env);
            double linear = free.massRateKgPerS * (1 - h / SOUFRIERE_HF_M);
            System.out.printf("dome %.0f m: %.3g m3/s (linear %.3g)%n", h, o.drainM3PerS, linear / lava.density());
            assertEquals(linear, o.massRateKgPerS, 0.02 * free.massRateKgPerS, "Q = K (h_f - h) at " + h + " m");
            assertTrue(o.massRateKgPerS < last);
            last = o.massRateKgPerS;
        }
        rig.world.standingLava(dome(SOUFRIERE_HF_M - 1));
        assertTrue(Conduit.solve(in, lava, overpressure, rig.plumbing.environment(c, rig.domain)).massRateKgPerS > 0, "a metre short of h_f");
        rig.world.standingLava(dome(SOUFRIERE_HF_M + 1));
        assertEquals(0, Conduit.solve(in, lava, overpressure, rig.plumbing.environment(c, rig.domain)).massRateKgPerS,
                "at hydrostatic balance it stops: physics ends the dome, not a timer");
    }

    /** A fissure's slots take the standing lava's density as the mean over their columns by depth, to 10 kg/m³. */
    @Test
    void aFissureWeighsItsLavaByDepth() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40);
        rig.plumbing.ventLine = vent -> Plumbing.Line.of("fissure", 60, 0);
        ConduitState c = rig.plumbing.open("main", 0, PlumbingRig.VENT_Y, 0, Plumbing.FeedChoice.MANUAL);
        // 1 m of light lava at z < 0 and 3 m of dense lava at z >= 0 (the strike runs along z)
        rig.world.standingLava(new PlumbingWorld.StandingLava() {
            @Override
            public double depthM(int x, int z) {
                return z >= 0 ? 3 : 1;
            }

            @Override
            public double densityKgPerM3(int x, int z) {
                return z >= 0 ? 2400 : 1200;
            }
        });
        VentEnvironment env = rig.plumbing.environment(c, rig.domain);
        double density = env.pondDensityKgPerM3();
        assertTrue(density > 1200 + 0.6 * 1200 && density < 2400, density + " kg/m³: nearer the deeper lava's");
        assertEquals(0, density % 10, "to 10 kg/m³");
        rig.world.standingLava((x, z) -> 2);
        assertTrue(Double.isNaN(rig.plumbing.environment(c, rig.domain).pondDensityKgPerM3()), "not known: the conduit takes the magma's");
    }
}
