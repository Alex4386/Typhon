package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureTest {
    static final double MU = 0.6, T = 15e6, PSI = Math.PI / 4 + Math.atan(MU) / 2;

    static StressField field() {
        return new StressField(CrustColumn.uniform(0, BlockKind.ROCK), 3e9, 0.25, 10);
    }

    @Test
    void principalStressesRebuildTheTensor() {
        StressTensor s = new StressTensor(-3e7, -1e7, -5e7, 4e6, -2e6, 7e6);
        double[] values = new double[3], vectors = new double[9];
        s.principal(values, vectors);
        assertTrue(values[0] <= values[1] && values[1] <= values[2]);
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                double sum = 0;
                for (int k = 0; k < 3; k++) sum += values[k] * vectors[3 * k + i] * vectors[3 * k + j];
                assertEquals(s.get(i, j), sum, 1e-6);
            }
        }
    }

    /**
     * Flat ground away from bodies: Heim's rule gives σ_h = σ_v exactly, and the regional differential
     * makes σ_H more compressive. The tie of σ_2 and σ_3 is broken by the rule, not by round-off: the
     * crack is vertical and holds σ_H, the shear plane is vertical (strike-slip), at every azimuth and
     * pore pressure.
     */
    @Test
    void aTieOfSigma2AndSigma3IsNotBrokenByRoundOff() {
        double d = 1e6;
        for (double az = 0.05; az < Math.PI; az += 0.37) {
            double he = Math.cos(az), hn = Math.sin(az);
            for (double p : new double[] {5e6, 1.23e7, 1.234e7, 3.3e7, 8.1e7}) {
                StressTensor s = new StressTensor(-p - d * he * he, -p - d * hn * hn, -p, -d * he * hn, 0, 0);
                // pore pressure past lithostatic + T: an opening crack
                Failure.Result crack = Failure.test(s, p + 2 * T, T, 2 * T, MU, 0, 0);
                assertEquals(Failure.Mode.TENSILE, crack.mode());
                assertEquals(Math.PI / 2, crack.dipRad(), 1e-9, "az " + az + " p " + p);
                double[] n = new double[3];
                Seismicity.normal(crack.strikeRad(), crack.dipRad(), n);
                assertEquals(0, n[0] * he + n[1] * hn, 1e-9, "the crack holds σ_H");
                // no strength, pore pressure just under lithostatic: shear on a vertical plane
                Failure.Result shear = Failure.test(s, p - 1e5, 0, 0, MU, 0, 0);
                assertEquals(Failure.Mode.SHEAR, shear.mode());
                assertEquals(Math.PI / 2, shear.dipRad(), 1e-9, "az " + az + " p " + p);
                assertEquals(0, Math.sin(shear.rakeRad()), 1e-9);
            }
        }
    }

    /** Anderson (1951): σ_1 vertical gives normal faults dipping 45° + φ/2, σ_1 horizontal reverse faults dipping 45° − φ/2. */
    @Test
    void andersonsFaults() {
        // σ_1 vertical, σ_3 east: normal fault striking north
        Failure.Result normal = Failure.test(new StressTensor(-1e7, -5e7, -1e8, 0, 0, 0), 0, 0, 0, MU, 1, 0);
        assertEquals(Failure.Mode.SHEAR, normal.mode());
        assertEquals(PSI, normal.dipRad(), 1e-9);
        assertEquals(-Math.PI / 2, normal.rakeRad(), 1e-9);
        assertEquals(PSI, normal.conjugateDipRad(), 1e-9);
        assertEquals(-Math.PI / 2, normal.conjugateRakeRad(), 1e-9);
        // one dips east (strike north, which is −z, 270° from +x towards +z), its conjugate west
        double east = normal(normal)[0] > 0 ? normal.strikeRad() : normal.conjugateStrikeRad();
        double west = normal(normal)[0] > 0 ? normal.conjugateStrikeRad() : normal.strikeRad();
        assertEquals(1.5 * Math.PI, east, 1e-9);
        assertEquals(0.5 * Math.PI, west, 1e-9);
        // σ_1 east, σ_3 vertical: reverse
        Failure.Result reverse = Failure.test(new StressTensor(-1e8, -5e7, -1e7, 0, 0, 0), 0, 0, 0, MU, 1, 0);
        assertEquals(Math.PI / 2 - PSI, reverse.dipRad(), 1e-9);
        assertEquals(Math.PI / 2, reverse.rakeRad(), 1e-9);
        // σ_1 east, σ_3 north: strike-slip on a vertical plane
        Failure.Result strikeSlip = Failure.test(new StressTensor(-1e8, -1e7, -5e7, 0, 0, 0), 0, 0, 0, MU, 1, 0);
        assertEquals(Math.PI / 2, strikeSlip.dipRad(), 1e-9);
        assertEquals(0, Math.abs(Math.sin(strikeSlip.rakeRad())), 1e-9);
    }

    /** The margin is c + μ (σ_m − p) − τ_m √(1 + μ²): pore pressure alone carries a stable state over the line. */
    @Test
    void porePressureAloneBreaksRock() {
        StressTensor s = new StressTensor(-4e7, -4e7, -1.2e8, 0, 0, 0);
        Failure.Result dry = Failure.test(s, 0, T, 2 * T, MU, 0, 0);
        assertFalse(dry.fails());
        double centre = 8e7, radius = 4e7, root = Math.sqrt(1 + MU * MU);
        assertEquals(2 * T + MU * centre - radius * root, dry.marginPa(), 1);
        // the pore pressure at which it fails, and just either side of it
        double critical = centre - (radius * root - 2 * T) / MU;
        assertFalse(Failure.test(s, critical - 1e4, T, 2 * T, MU, 0, 0).fails());
        Failure.Result wet = Failure.test(s, critical + 1e4, T, 2 * T, MU, 0, 0);
        assertTrue(wet.fails());
        assertEquals(Failure.Mode.SHEAR, wet.mode());
        // under a nearly even stress it opens the rock instead: effective tension past T
        Failure.Result open = Failure.test(new StressTensor(-4e7, -4e7, -4.5e7, 0, 0, 0), 4e7 + T + 1e4, T, 2 * T, MU, 0, 0);
        assertEquals(Failure.Mode.TENSILE, open.mode());
        assertTrue(open.fails());
    }

    /**
     * An inflating sphere deep in the crust fails first at its apex, where the confinement is least,
     * at the margin of Lamé's field there: σ_1 the radial ΔP + P, σ_3 the hoop P − ΔP/2. Its planes
     * lie at 45° + φ/2 from the radius.
     */
    @Test
    void anInflatingSphereFailsAtItsApex() {
        double depth = 6000, a = 500, dp = 2e8;
        StressField f = field();
        f.reservoir(0, -depth, 0, a, dp);
        StressField.Sample s = new StressField.Sample();
        double best = Double.MAX_VALUE, bestTheta = Double.NaN;
        for (int deg = 0; deg <= 180; deg += 5) {
            double t = Math.toRadians(deg), r = a * 1.0001;
            double east = r * Math.sin(t), elevation = -depth + r * Math.cos(t);
            f.at(east / 10, elevation, 0, s);
            Failure.Result result = Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN);
            if (result.marginPa() < best) {
                best = result.marginPa();
                bestTheta = deg;
            }
            if (deg % 30 == 0 && deg > 0 && deg < 180) {
                // the plane's normal is 45° + φ/2 from the radius
                double[] n = normal(result);
                double cos = Math.abs(n[0] * Math.sin(t) + n[2] * Math.cos(t));
                assertEquals(Math.cos(PSI), cos, 0.02, "plane at " + deg + "°");
            }
        }
        assertEquals(0, bestTheta, "first failure at the apex");
        double p = f.lithostaticPa(-depth + a);
        double analytic = 2 * T + MU * (p + dp / 4) - 0.75 * dp * Math.sqrt(1 + MU * MU);
        assertEquals(analytic, best, 0.02 * dp, "margin at the apex");
        assertTrue(best < 0, "this overpressure breaks it");
    }

    /**
     * A shallow deflating sphere fails first in a ring on its upper shoulder, not at its apex: the free
     * surface concentrates the shear there. σ_1 is inclined there, so both conjugate planes dip away
     * from the axis (outward, as the ring faults of Roche, Druitt &amp; Merle 2000). Which of them slips
     * is the cascade's choice ({@code SeismicityTest}).
     */
    @Test
    void aShallowDeflatingSphereFailsFirstInARing() {
        double depth = 2000, a = 800, dp = -2e8;
        StressField f = field();
        f.reservoir(0, -depth, 0, a, dp);
        StressField.Sample s = new StressField.Sample();
        double best = Double.MAX_VALUE, bestTheta = Double.NaN;
        Failure.Result first = null;
        for (int deg = 0; deg <= 90; deg += 5) {
            double t = Math.toRadians(deg), r = a * 1.0001;
            f.at(r * Math.sin(t) / 10, -depth + r * Math.cos(t), 0, s);
            Failure.Result result = Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN);
            if (result.marginPa() < best) {
                best = result.marginPa();
                bestTheta = deg;
                first = result;
            }
        }
        assertNotEquals(0, bestTheta, "not at the apex");
        assertTrue(bestTheta < 90, "on the upper half: " + bestTheta);
        assertEquals(Failure.Mode.SHEAR, first.mode());
        assertTrue(first.fails());
        // the same ring north of the axis, at the same margin
        double t = Math.toRadians(bestTheta), r = a * 1.0001;
        f.at(0, -depth + r * Math.cos(t), -r * Math.sin(t) / 10, s);
        Failure.Result north = Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN);
        assertEquals(first.marginPa(), north.marginPa(), 1e-6 * Math.abs(first.marginPa()));
        // both conjugates dip away from the axis (east here)
        assertTrue(normal(first)[0] > 0 && normal(first.conjugate())[0] > 0, "both dip outward: " + first);
        // the direction away from the source has no sign of its volume change: it only orders tied principal stresses
        f.at(r * Math.sin(t) / 10, -depth + r * Math.cos(t), 0, s);
        assertEquals(1, s.awayE, 1e-12);
        StressField g = field();
        g.reservoir(0, -depth, 0, a, -dp);
        g.at(r * Math.sin(t) / 10, -depth + r * Math.cos(t), 0, s);
        assertEquals(1, s.awayE, 1e-12);
    }

    /**
     * Conjugate planes tie: the result gives both, the steeper first, and no direction passed in picks
     * between them (the cascade does). It replaced a test of the rule that took the plane dipping towards
     * a deflating source and away from an inflating one (owner, 2026-12-12: the literature's outward
     * ring faults, decided by the cascade).
     */
    @Test
    void bothConjugatesAreGiven() {
        StressTensor normalFaulting = new StressTensor(-1e7, -5e7, -1e8, 0, 0, 0);
        Failure.Result r = Failure.test(normalFaulting, 0, 0, 0, MU, 1, 0);
        assertEquals(-1, normal(r)[0] * normal(r.conjugate())[0] / Math.pow(Math.sin(PSI), 2), 1e-9, "mirror images");
        assertEquals(r, Failure.test(normalFaulting, 0, 0, 0, MU, -1, 0), "the direction does not choose");
        // both conjugates dip east when σ_1 plunges 45° west; the steeper is given first
        double c = Math.sqrt(0.5);
        Failure.Result inclined = Failure.test(rotated(-1e8, -1e7, c), 0, 0, 0, MU, 0, 0);
        assertTrue(normal(inclined)[0] > 0 && normal(inclined.conjugate())[0] > 0, "both dip east");
        assertTrue(inclined.dipRad() > inclined.conjugateDipRad());
        assertEquals(inclined.marginPa(), inclined.conjugate().marginPa());
    }

    /** σ_1 along (−c, 0, c) and σ_3 along (c, 0, c) in east, north, up; the intermediate 5e7 along north. */
    private static StressTensor rotated(double s1, double s3, double c) {
        double[] v1 = {-c, 0, c}, v3 = {c, 0, c};
        StressTensor t = new StressTensor();
        t.ee = s1 * v1[0] * v1[0] + s3 * v3[0] * v3[0];
        t.uu = s1 * v1[2] * v1[2] + s3 * v3[2] * v3[2];
        t.eu = s1 * v1[0] * v1[2] + s3 * v3[0] * v3[2];
        t.nn = -5e7;
        return t;
    }

    /** Ahead of a dike's end the rock is pulled apart; beside its wall it is pressed. */
    @Test
    void aDikeBreaksTheRockAheadOfItsTip() {
        double strike = Math.toRadians(30), cx = Math.cos(strike), cz = Math.sin(strike);
        StressField f = field();
        f.dike(0, 0, strike, 2000, -3000, -1000, 2);
        StressField.Sample s = new StressField.Sample();
        double d = 10, elevation = -2000;
        f.at((1000 + d) * cx / 10, elevation, (1000 + d) * cz / 10, s);
        Failure.Result ahead = Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN);
        assertTrue(ahead.fails(), "ahead along strike: " + ahead);
        assertEquals(Failure.Mode.TENSILE, ahead.mode());
        // the stress across the dike's plane is tension there, against a lithostatic pressure of 52 MPa
        double ne = -Math.sin(strike), nn = -Math.cos(strike); // the normal, (−sin, cos) in x, z, as east and north
        double normalStress = s.stress.ee * ne * ne + s.stress.nn * nn * nn + 2 * s.stress.en * ne * nn;
        assertTrue(normalStress > T, "tension across the plane: " + normalStress);
        f.at(-d * cz / 10, elevation, d * cx / 10, s);
        Failure.Result beside = Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN);
        assertFalse(beside.fails(), "beside the wall");
        double across = s.stress.ee * ne * ne + s.stress.nn * nn * nn + 2 * s.stress.en * ne * nn;
        assertTrue(across < -f.lithostaticPa(elevation), "the wall is pressed");
        // above the top, tension too
        f.at(0, -1000 + d, 0, s);
        assertTrue(Failure.test(s.stress, 0, T, 2 * T, MU, s.awayE, s.awayN).fails(), "above the top");
    }

    /** The upward unit normal of a result's plane, from its strike and dip. */
    static double[] normal(Failure.Result r) {
        // strike in blocks (cos, sin) in x, z is (cos, −sin) in east, north; the dip direction is the strike turned clockwise
        double se = Math.cos(r.strikeRad()), sn = -Math.sin(r.strikeRad());
        double de = sn, dn = -se;
        return new double[] {de * Math.sin(r.dipRad()), dn * Math.sin(r.dipRad()), Math.cos(r.dipRad())};
    }
}
