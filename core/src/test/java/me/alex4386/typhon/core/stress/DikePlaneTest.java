package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.platform.BlockKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S8 step 3: a dike opens normal to σ3 at its tip, or along a failed plane the magma can open. */
class DikePlaneTest {
    private static final double MU = 3e9, NU = 0.25, BLOCK_M = 10;

    /** Difference of two strikes as lines (mod π), in rad from 0 to π/2. */
    private static double lineAngle(double a, double b) {
        double d = Math.abs(Math.IEEEremainder(a - b, Math.PI));
        return Math.min(d, Math.PI - d);
    }

    private static double[] choose(StressField f, double x, double elevationM, double z, double overpressurePa, StressCells.Cell failed,
                                   double strike, double dip) {
        StressField.Sample s = new StressField.Sample();
        f.at(x, elevationM, z, s);
        return DikePlane.choose(s.stress, f.lithostaticPa(x, elevationM, z) + overpressurePa, failed, strike, dip);
    }

    /** On flat ground σ_H is the regional azimuth: the dike holds it and strikes along it, whatever plane it came in. */
    @Test
    void onFlatGroundADikeStrikesAlongTheRegionalAzimuth() {
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, BLOCK_M);
        double azimuth = Math.toRadians(35);
        f.regional(azimuth, 1e6, 0.5);
        for (double from : new double[] {azimuth, 0, Math.toRadians(100)}) {
            double[] plane = choose(f, 0, -2000, 0, 5e6, null, from, Math.PI / 2);
            assertTrue(lineAngle(plane[0], azimuth) < 1e-6, "strike " + Math.toDegrees(plane[0]) + " from " + Math.toDegrees(from));
            assertEquals(Math.PI / 2, plane[1], 1e-6, "vertical");
            assertEquals(0, plane[2]);
        }
        // no differential and nothing else: nothing turns it
        StressField quiet = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, BLOCK_M);
        double[] kept = choose(quiet, 0, -2000, 0, 5e6, null, 1.0, Math.PI / 2);
        assertEquals(1.0, kept[0]);
        assertEquals(Math.PI / 2, kept[1]);
    }

    /**
     * A cone 1.5 km high and 4 km in radius, with σ_H along z. Under its flank the load's shear tilts σ3
     * out of the horizontal (Heim's rule leaves no σ_v − σ_h to hold it there): the plane dips away from
     * the summit and a dike rising in it moves towards the summit (Pinel &amp; Jaupart 2000; Muller, Ito
     * &amp; Martel 2001). With a pressurised chamber below, the chamber's hoop tension turns it radial
     * (Nakamura 1977), against the regional azimuth that alone would strike it along z.
     */
    @Test
    void underAnEdificeADikeLeansToTheSummitAndTurnsRadialOverItsChamber() {
        double azimuth = Math.PI / 2;
        StressField cone = edifice();
        cone.regional(azimuth, 1e6, 0.5);
        double[] move = new double[2];
        for (int[] p : new int[][] {{50, 0}, {-50, 0}, {35, -35}}) {
            double[] plane = choose(cone, p[0], -2000, p[1], 5e6, null, azimuth, Math.PI / 2);
            assertTrue(plane[1] < Math.toRadians(80), "leans: dip " + Math.toDegrees(plane[1]) + " at " + p[0] + ", " + p[1]);
            DikePlane.upDip(plane[0], plane[1], 100, 40, move);
            assertTrue(move[0] * p[0] + move[1] * p[1] < 0, "rises towards the summit from " + p[0] + ", " + p[1]);
        }
        // where σ_H is radial (north of the summit) nothing tilts it: vertical and radial
        double[] north = choose(cone, 0, -2000, 50, 5e6, null, azimuth, Math.PI / 2);
        assertEquals(Math.PI / 2, north[1], 1e-6);
        assertTrue(lineAngle(north[0], Math.PI / 2) < 1e-6);
        // the same point on flat ground: vertical, along the regional azimuth
        StressField flat = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, 40);
        flat.regional(azimuth, 1e6, 0.5);
        double[] plain = choose(flat, 50, -2000, 0, 5e6, null, 0, Math.PI / 2);
        assertEquals(Math.PI / 2, plain[1], 1e-6);
        assertTrue(lineAngle(plain[0], azimuth) < 1e-6);
        // a chamber 1.5 km in radius at 5 km, 10 MPa over: at its shoulder the strike is radial
        StressField chamber = edifice();
        chamber.regional(azimuth, 1e6, 0.5);
        chamber.reservoir(0, -5000, 0, 1500, 10e6);
        for (int[] p : new int[][] {{25, 0}, {50, 0}, {-50, 0}}) {
            double[] plane = choose(chamber, p[0], -3000, p[1], 5e6, null, azimuth, Math.PI / 2);
            assertTrue(lineAngle(plane[0], Math.atan2(p[1], p[0])) < Math.toRadians(5), "radial: strike " + Math.toDegrees(plane[0]));
            assertTrue(plane[1] > Math.toRadians(85), "steep: dip " + Math.toDegrees(plane[1]));
        }
    }

    /** A failed plane on the path is taken when the magma can open it (P > σ_n), and only then. */
    @Test
    void nearAFaultADikeTakesTheFailedPlane() {
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, BLOCK_M);
        double azimuth = Math.toRadians(35);
        f.regional(azimuth, 1e6, 0.5);
        StressCells cells = new StressCells(null);
        StressCells.Cell fault = cells.make(0, 0, 0);
        fault.damage = 1;
        double strike = Math.toRadians(120), dip = Math.toRadians(70);
        fault.plane(strike, dip, -Math.PI / 2);
        double[] taken = choose(f, 0, -2000, 0, 1e6, fault, azimuth, Math.PI / 2);
        assertEquals(1, taken[2]);
        assertEquals(fault.strikeRad(), taken[0]);
        assertEquals(fault.dipRad(), taken[1]);
        // the fault is held shut by more than the magma's pressure: the dike opens its own crack along σ_H
        StressField squeezed = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, BLOCK_M);
        squeezed.regional(strike + Math.PI / 2, 20e6, 0.5);
        double[] own = choose(squeezed, 0, -2000, 0, 1e6, fault, azimuth, Math.PI / 2);
        assertEquals(0, own[2]);
        assertTrue(lineAngle(own[0], strike + Math.PI / 2) < 1e-6, "own crack " + Math.toDegrees(own[0]));
        // a tip rising up a 70° plane moves against its dip by the rise over tan 70°
        double[] move = new double[2];
        DikePlane.upDip(strike, dip, 100, BLOCK_M, move);
        assertEquals(100 / Math.tan(dip) / BLOCK_M, Math.hypot(move[0], move[1]), 1e-9);
        double[] n = new double[3];
        Seismicity.normal(strike, dip, n);
        // the upward normal leans towards the dip direction (east, north); the move (x, −z as east, north) points away from it
        assertTrue(move[0] * n[0] + -move[1] * n[1] < 0);
    }

    /** A cone 1500 m high and 4 km in radius on flat ground at 0 m, centred on block 0, 0; 40 m blocks, 16-block cells over ±10 km. */
    static StressField edifice() {
        double block = 40;
        StressField f = new StressField(CrustColumn.uniform(0, BlockKind.ROCK), MU, NU, block);
        int n = 32, x0 = -16;
        double[] h = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double x = ((x0 + i) * 16 + 8) * block, z = ((x0 + j) * 16 + 8) * block;
                h[j * n + i] = Math.max(0, 1500 * (1 - Math.hypot(x, z) / 4000));
            }
        }
        f.surface(x0, x0, n, n, h);
        return f;
    }
}
