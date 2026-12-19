package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Column;
import org.junit.jupiter.api.Test;

/** One clast's flight against Eject!'s own checks (Mastin 2001, USGS OFR 01-45) and the gas-drag launch. */
class LauncherTest {
    /** Still air of one density. */
    static Launcher.Air still(double density) {
        return (h, out) -> {
            out[0] = 288;
            out[1] = 101_325;
            out[2] = density;
            out[3] = 0;
            out[4] = 0;
        };
    }

    static Launcher.Air wind(double density, double windX) {
        return (h, out) -> {
            out[0] = 288;
            out[1] = 101_325;
            out[2] = density;
            out[3] = windX;
            out[4] = 0;
        };
    }

    private static Launcher.Flight fly(double d, double rho, double cd, double v, double polarDeg, Launcher.Air air, double rd) {
        Launcher.Flight f = new Launcher.Flight();
        assertTrue(Launcher.fly(d, rho, cd, v, Math.toRadians(polarDeg), 0, air, rd, Launcher.Ground.FLAT, f));
        return f;
    }

    @Test
    void withoutDragTheRangeIsTheVacuumParabola() {
        // Mastin 2001, eq. 11: x = v² sin 2θ / g, the check Eject! makes with C_d = 0 (its fig. 5)
        for (double v : new double[] {50, 100, 200, 400}) {
            Launcher.Flight f = fly(0.4, 2500, 0, v, 45, still(1.2), 0);
            double x = v * v / Launcher.G;
            assertEquals(x, f.distanceM(), 1e-4 * x, "range at " + v + " m/s");
            assertEquals(Math.sqrt(2) * v / Launcher.G, f.timeS, 1e-4 * f.timeS);
        }
    }

    @Test
    void withConstantDragTheRangeIsUnderTheSplitDragSolutionThatUnderestimatesDrag() {
        // Mastin 2001, eqs. 13–14: drag split into v_x² and v_z² underestimates it by (sin⁴θ + cos⁴θ)^½, so that range is
        // an upper bound; Eject!'s fig. 5 (40 cm block, 2500 kg/m³, 45°, C_d = 1) shows the two close together
        double d = 0.4, rho = 2500, cd = 1, rhoA = 1.2, theta = Math.toRadians(45), g = Launcher.G;
        double beta = 3 * rhoA * cd / (4 * rho * d);
        for (double v : new double[] {50, 100, 200, 300, 400}) {
            double s = Math.sin(theta), c = Math.cos(theta);
            double tf = (Math.atan(v * s * Math.sqrt(beta / g)) + acosh(Math.sqrt(1 + beta * v * v * s * s / g))) / Math.sqrt(g * beta);
            double split = Math.log(beta * v * c * tf + 1) / beta;
            double x = fly(d, rho, cd, v, 45, still(rhoA), 0).distanceM();
            assertTrue(x <= split, v + " m/s: " + x + " m against at most " + split);
            assertTrue(x >= 0.75 * split, v + " m/s: " + x + " m against " + split);
        }
    }

    private static double acosh(double x) {
        return Math.log(x + Math.sqrt(x * x - 1));
    }

    @Test
    void aFallingClastReachesItsTerminalVelocity() {
        double d = 0.05, rho = 1500, cd = 1, rhoA = 1.2;
        Launcher.Flight f = new Launcher.Flight();
        assertTrue(Launcher.fly(d, rho, cd, 1e-3, 0, 0, still(rhoA), 0, (x, z) -> -2000, f));
        double terminal = Math.sqrt(4 * rho * Launcher.G * d / (3 * cd * rhoA));
        assertEquals(terminal, f.speedMPerS, 0.01 * terminal);
    }

    @Test
    void bigClastsGoFartherAtTheSameSpeedAndTheWindCarriesThemDownwind() {
        double small = fly(0.02, 1500, 1, 80, 30, still(1.2), 0).distanceM();
        double big = fly(0.5, 1500, 1, 80, 30, still(1.2), 0).distanceM();
        assertTrue(big > 1.5 * small, big + " m against " + small + " m");
        Launcher.Flight up = new Launcher.Flight();
        Launcher.fly(0.02, 1500, 1, 80, 0, 0, wind(1.2, 10), 0, Launcher.Ground.FLAT, up);
        assertTrue(up.xM > 10, "a vertical shot lands downwind: " + up.xM);
    }

    @Test
    void lessDragNearTheVentThrowsFarther() {
        double plain = fly(0.1, 2500, 1, 100, 30, still(1.2), 0).distanceM();
        double reduced = fly(0.1, 2500, 1, 100, 30, still(1.2), 200).distanceM();
        assertTrue(reduced > plain, reduced + " m against " + plain + " m");
    }

    @Test
    void thinnerAirAloftLetsAClastFlyFarther() {
        Column.Air sea = Column.Air.standard(0), high = Column.Air.standard(4000);
        double low = fly(0.05, 1500, 1, 150, 30, sea::at, 0).distanceM();
        double up = fly(0.05, 1500, 1, 150, 30, high::at, 0).distanceM();
        assertTrue(up > 1.1 * low, up + " m at 4 km against " + low + " m at sea level");
    }

    @Test
    void theGasDragsSmallClastsToItsSpeedAndLeavesBigOnesBehind() {
        double rt = 461.5 * 1400;
        double fine = Launcher.gasDragLaunch(0.001, 1500, 1, 500, 5, 200, 5e6, 1e5, rt);
        double coarse = Launcher.gasDragLaunch(0.5, 1500, 1, 500, 5, 200, 5e6, 1e5, rt);
        assertTrue(fine > 0.8 * 200, "fine " + fine);
        assertTrue(coarse < fine, coarse + " against " + fine);
        assertEquals(120, Launcher.gasDragLaunch(0.1, 1500, 1, 0, 5, 120, 1e5, 1e5, rt), 1e-12, "no conduit: the gas's speed");
    }

    @Test
    void aClotTheSlowGasCannotLiftWaitsForTheFasterGasNearTheVent() {
        // a dusty gas of 0.3 wt% gas: a 10 cm clot's slip is about 1.4 m/s at the fragmentation level, 6 m/s at the vent
        double dusty = 461.5 * 1400 * 0.003;
        double lifted = Launcher.gasDragLaunch(0.1, 1500, 1, 100, 0.5, 60, 2e6, 1e5, dusty);
        assertTrue(lifted > 30 && lifted < 60, "lifted near the vent: " + lifted);
        assertEquals(0, Launcher.gasDragLaunch(0.1, 1500, 1, 100, 0.5, 3, 2e6, 1e5, dusty), "too slow even at the vent: stays");
        // the gas alone, slower than a 50 cm clot's slip at the bottom: dragged up once the gas is fast enough
        double rt = 461.5 * 1400;
        assertTrue(Launcher.gasDragLaunch(0.5, 1500, 1, 500, 5, 200, 5e6, 1e5, rt) > 0, "waits, then flies");
    }
}
