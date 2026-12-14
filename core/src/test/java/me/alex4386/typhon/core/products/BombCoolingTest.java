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
}
