package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositLedger;
import org.junit.jupiter.api.Test;

/**
 * The cooling a clast's crust and its glow share: one surface-loss solution (Carslaw &amp; Jaeger 1959,
 * §2.7), so the crust is no thicker than the surface's own temperature allows.
 */
class BombCoolingTest {
    @Test
    void theProfileMeetsItsLimits() {
        // at the surface: the surface temperature the glow uses
        for (double b : new double[] {0.01, 0.3, 1, 5}) assertEquals(BombFlight.surface(b), BombField.excess(0, b), 1e-8); // the erf approximation is good to about 1e-9
        // a surface held at the air's: erf ξ, whose share erf(1) marks the conduction limit's crust 2√(κt)
        assertEquals(DepositLedger.erf(1), BombField.excess(1, 1e9), 1e-6);
        // no surface loss: nothing has cooled
        assertEquals(1, BombField.excess(0.5, 0), 1e-9);
        // deeper is hotter, at any surface loss
        for (double b : new double[] {0.05, 0.5, 3}) {
            double last = -1;
            for (double xi = 0; xi <= 2; xi += 0.1) {
                double e = BombField.excess(xi, b);
                assertTrue(e >= last - 1e-12, "monotonic at β " + b + ", ξ " + xi);
                last = e;
            }
        }
    }

    @Test
    void aHotSurfaceHasAThinnerCrustThanTheConductionLimit() {
        // the review's case: h 700 W/m²/K, κ 1e-6 m²/s, k about 3 W/m/K, after 10 s: β about 0.73
        double kappa = 1e-6, k = 3, h = 700, t = 10, beta = h * Math.sqrt(kappa * t) / k;
        double surface = BombField.excess(0, beta);
        assertTrue(surface > 0.45, "the surface keeps about half its excess: " + surface);
        // the crust edge (share erf(1) left) lies nearer the surface than 2√(κt)
        double lo = 0, hi = 1;
        for (int i = 0; i < 40; i++) {
            double mid = 0.5 * (lo + hi);
            if (BombField.excess(mid, beta) < DepositLedger.erf(1)) lo = mid;
            else hi = mid;
        }
        assertTrue(lo < 1, "a thinner crust than the conduction limit");
    }
    /**
     * A clast that crossed the water before its flight left it with a chilled skin 2√(κ t) deep (Head &amp; Wilson 2003, section
     * 2.5): over a 3-10 s passage centimetre clasts lose most of their heat, metre clasts keep a hot core (products P15b).
     */
    @Test
    void aClastThatCrossedTheWaterHasAChilledSkin() {
        for (double soak : new double[] {3, 10}) {
            BombField.Key wet = key(soak), dry = key(0);
            assertEquals(1, BombField.coreShare(dry, 0.01, 0), 1e-12, "no flight, no water: all molten");
            double small = BombField.coreShare(wet, 0.01, 0);
            assertTrue(small < 0.05, "a 1 cm clast lost most of its heat in " + soak + " s: " + small);
            double big = BombField.coreShare(wet, 1, 0);
            assertTrue(big > 0.9 && big < 1, "a 1 m clast keeps its core: " + big);
            // the skin of the water adds to the flight's
            assertTrue(BombField.coreShare(wet, 0.1, 5) < BombField.coreShare(dry, 0.1, 5));
        }
    }

    private static BombField.Key key(double soakS) {
        return new BombField.Key(BombField.FALL, 0, 64, 0, 10, 0.05, 1, 0, Double.POSITIVE_INFINITY, 2500, 1, 0, 0, 50, 101325, 101325,
                461.5 * 1400, 1, 0.3, 1e-6, 100, 1150, Double.POSITIVE_INFINITY, 1000, me.alex4386.typhon.core.physics.Column.Air.STANDARD,
                Double.POSITIVE_INFINITY, soakS > 0, soakS, false);
    }
}
