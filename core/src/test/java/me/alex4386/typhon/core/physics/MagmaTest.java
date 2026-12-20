package me.alex4386.typhon.core.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The crystal law of {@link Magma#viscosity}: Costa et al. (2009) eqs. 1–5 and 11, Table 1 row 7. */
class MagmaTest {
    static final double PHI_STAR = 0.592, XI = 4.75e-4, B = 2.5, DELTA = 13 - 7.462;

    @Test
    void diluteLimitIsEinstein() {
        // eq. 5: 1 + Bφ as φ → 0; the next term is of order φ², so the slope is B within a few φ
        for (double phi : new double[] {1e-4, 1e-3, 1e-2}) {
            double slope = (Magma.costaRelativeViscosity(phi) - 1) / phi;
            assertEquals(B, slope, 3 * phi * B, "φ " + phi);
        }
        assertEquals(1, Magma.relativeViscosity(0));
        assertEquals(1, Magma.relativeViscosity(Double.NaN));
    }

    @Test
    void belowTheCriticalFractionItTendsToKriegerDougherty() {
        // eq. 4: (1 − φ/φ*)^(−Bφ*), approached as φ falls; the erf's cubic term takes it 2 % under at φ 0.2
        double previous = Double.MAX_VALUE;
        for (double phi : new double[] {0.2, 0.1, 0.05, 0.01}) {
            double kd = Math.pow(1 - phi / PHI_STAR, -B * PHI_STAR);
            double off = Math.abs(Magma.costaRelativeViscosity(phi) / kd - 1);
            assertTrue(off < (phi <= 0.1 ? 0.01 : 0.02), "φ " + phi + " off " + off);
            assertTrue(off < previous, "closer as φ falls, φ " + phi);
            previous = off;
        }
    }

    @Test
    void atTheCriticalFractionItIsEquationThree() {
        // η* = 2 [1 − (1 − ξ) erf(√π / (1 − ξ))]^(−Bφ*): about 1.3e3 for row 7
        double z = Math.sqrt(Math.PI) / (1 - XI);
        double expected = 2 * Math.pow(XI + (1 - XI) * TephraFall.erfc(z), -B * PHI_STAR);
        assertEquals(expected, Magma.costaRelativeViscosity(PHI_STAR), 1e-9 * expected);
        assertEquals(1293, expected, 1);
    }

    @Test
    void finiteAndRisingUpToSolidMatchingTheAsymptote() {
        double previous = 0;
        for (int i = 0; i <= 1000; i++) {
            double eta = Magma.costaRelativeViscosity(i / 1000.0);
            assertTrue(Double.isFinite(eta) && eta > previous, "φ " + i / 1000.0);
            previous = eta;
        }
        // eq. 11: (1/ξ)^(Bφ*) (1 + φ*^(−δ)) at φ = 1
        double asymptote = Math.pow(1 / XI, B * PHI_STAR) * (1 + Math.pow(PHI_STAR, -DELTA));
        assertEquals(asymptote, Magma.costaRelativeViscosity(1), 1e-3 * asymptote);
        assertEquals(Magma.costaRelativeViscosity(1), Magma.relativeViscosity(1.5));
    }

    @Test
    void theTableFollowsTheLaw() {
        for (int i = 0; i <= 10_000; i++) {
            double phi = i / 10_000.0, exact = Magma.costaRelativeViscosity(phi);
            assertEquals(exact, Magma.relativeViscosity(phi), 1e-4 * exact, "φ " + phi);
        }
    }

    @Test
    void bulkViscosityIsTheMeltTimesTheLawUnderTheCeiling() {
        double melt = Magma.meltViscosity(60, 950, 0.5);
        double bulk = melt * Magma.relativeViscosity(0.45);
        assertEquals(bulk, Magma.viscosity(60, 950, 0.45, 0.5), 1e-12 * bulk);
        // the 1e14 Pa·s numeric cap stays: a cold, crystal-rich rhyolite reaches it
        assertEquals(1e14, Magma.viscosity(75, 700, 0.9, 0));
    }
}
