package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.physics.Magma;

/**
 * The flight of one ballistic clast (products plan P3). Pure: no state, no world.
 *
 * <p>Flight: the equations of Eject! (Mastin 2001, USGS OFR 01-45, eqs. 1a–1b): gravity and quadratic air
 * drag on a sphere, a = −(3 C_d ρ_a / (4 ρ d)) |u| u − g, with u the clast's speed relative to the wind.
 * Air density and wind are read at the clast's height over the vent from the air table of the vent
 * ({@link Air}; {@code Column.Air} is one). Near the vent the clast flies inside the expanding gas and
 * feels less drag: Eject!'s reduced drag C_d (r / r_d)² within r_d of the vent (its eq. 9); r_d is the
 * caller's, from the gas (Eject! leaves it to the user). Integrated by fourth-order Runge–Kutta, as
 * Eject! does, with a step a small part of the drag's stopping time, until the clast falls through the
 * ground. Mach dependence of C_d, spin (Magnus force) and lift are left out (flag: the mass tier's
 * shortcut; Mastin 2001 leaves out Magnus and lift too).
 *
 * <p>Launch: {@link #gasDragLaunch} accelerates a clast from the fragmentation level to the vent by the
 * drag of the faster gas (Wilson 1972), so big clasts leave slower.
 */
public final class Launcher {
    private Launcher() {}

    public static final double G = Magma.GRAVITY;
    /** Flights longer than this are given up as never landing: fine clasts the wind carries (s). */
    public static final double MAX_FLIGHT_S = 3600;

    /** The air over the vent: temperature, pressure, density and wind (x, z) at a height above the vent, into out[0..4]. */
    @FunctionalInterface
    public interface Air {
        void at(double heightM, double[] out);
    }

    /** The ground's height above the launch point at a horizontal offset (m). */
    @FunctionalInterface
    public interface Ground {
        double heightM(double xM, double zM);

        Ground FLAT = (x, z) -> 0;
    }

    /** Told the clast's position after each step of {@link #fly}, and at the landing (m from the vent, s). */
    @FunctionalInterface
    public interface Track {
        void at(double timeS, double xM, double yM, double zM);
    }

    /** Where and how a clast came down. */
    public static final class Flight {
        public double xM, zM, yM, speedMPerS, timeS;
        public boolean landed;

        public double distanceM() {
            return Math.hypot(xM, zM);
        }
    }

    /**
     * Flies a clast from the vent until it lands.
     *
     * @param diameterM,densityKgPerM3,drag the clast: a sphere of that size and density, drag coefficient C_d
     * @param speedMPerS launch speed; {@code polarRad} from the vertical; {@code azimuthRad} towards (cos, sin) in (x, z)
     * @param reducedDragM r_d: drag is C_d (r/r_d)² within it (0: none)
     * @return whether it landed within {@link #MAX_FLIGHT_S}
     */
    public static boolean fly(double diameterM, double densityKgPerM3, double drag, double speedMPerS, double polarRad, double azimuthRad,
                              Air air, double reducedDragM, Ground ground, Flight out) {
        return fly(diameterM, densityKgPerM3, drag, speedMPerS, polarRad, azimuthRad, air, reducedDragM, ground, out, null);
    }

    /** {@link #fly}, telling {@code track} (null: nobody) where the clast is after each step: the display tier draws the same flight. */
    public static boolean fly(double diameterM, double densityKgPerM3, double drag, double speedMPerS, double polarRad, double azimuthRad,
                              Air air, double reducedDragM, Ground ground, Flight out, Track track) {
        double k = 3 * drag / (4 * densityKgPerM3 * diameterM); // drag acceleration per (ρ_a u²)
        double sinP = Math.sin(polarRad);
        double[] s = {0, 0, 0, speedMPerS * sinP * Math.cos(azimuthRad), speedMPerS * Math.cos(polarRad), speedMPerS * sinP * Math.sin(azimuthRad)};
        double[] k1 = new double[6], k2 = new double[6], k3 = new double[6], k4 = new double[6], tmp = new double[6], prev = new double[6];
        double[] a = new double[5];
        double t = 0;
        out.landed = false;
        if (track != null) track.at(0, 0, 0, 0);
        while (t < MAX_FLIGHT_S) {
            // the step: a tenth of the time drag takes to change the relative speed, and a fiftieth of the time to the top
            air.at(s[1], a);
            double ux = s[3] - a[3], uy = s[4], uz = s[5] - a[4];
            double rel = Math.sqrt(ux * ux + uy * uy + uz * uz);
            double stop = rel > 0 && a[2] > 0 ? 1 / (k * a[2] * rel) : Double.POSITIVE_INFINITY;
            double dt = Math.clamp(Math.min(0.1 * stop, 0.02 * (Math.abs(s[4]) + 1) / G), 1e-4, 0.5);
            System.arraycopy(s, 0, prev, 0, 6);
            derive(s, k, air, reducedDragM, a, k1);
            for (int i = 0; i < 6; i++) tmp[i] = s[i] + 0.5 * dt * k1[i];
            derive(tmp, k, air, reducedDragM, a, k2);
            for (int i = 0; i < 6; i++) tmp[i] = s[i] + 0.5 * dt * k2[i];
            derive(tmp, k, air, reducedDragM, a, k3);
            for (int i = 0; i < 6; i++) tmp[i] = s[i] + dt * k3[i];
            derive(tmp, k, air, reducedDragM, a, k4);
            for (int i = 0; i < 6; i++) s[i] += dt / 6 * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]);
            t += dt;
            if (s[4] < 0) {
                double below = s[1] - ground.heightM(s[0], s[2]);
                if (below <= 0) {
                    // down: where the step crossed the ground, linearly between its two ends
                    double above = prev[1] - ground.heightM(prev[0], prev[2]);
                    double f = above > 0 ? above / (above - below) : 0;
                    out.xM = prev[0] + f * (s[0] - prev[0]);
                    out.yM = prev[1] + f * (s[1] - prev[1]);
                    out.zM = prev[2] + f * (s[2] - prev[2]);
                    double vx = prev[3] + f * (s[3] - prev[3]), vy = prev[4] + f * (s[4] - prev[4]), vz = prev[5] + f * (s[5] - prev[5]);
                    out.speedMPerS = Math.sqrt(vx * vx + vy * vy + vz * vz);
                    out.timeS = t - dt + f * dt;
                    out.landed = true;
                    if (track != null) track.at(out.timeS, out.xM, out.yM, out.zM);
                    return true;
                }
            }
            if (track != null) track.at(t, s[0], s[1], s[2]);
        }
        out.xM = s[0];
        out.yM = s[1];
        out.zM = s[2];
        out.speedMPerS = Math.sqrt(s[3] * s[3] + s[4] * s[4] + s[5] * s[5]);
        out.timeS = t;
        return false;
    }

    private static void derive(double[] s, double k, Air air, double reducedDragM, double[] a, double[] d) {
        air.at(s[1], a);
        double ux = s[3] - a[3], uy = s[4], uz = s[5] - a[4];
        double rel = Math.sqrt(ux * ux + uy * uy + uz * uz);
        double c = k * a[2] * rel;
        if (reducedDragM > 0) {
            double r2 = s[0] * s[0] + s[1] * s[1] + s[2] * s[2], rd2 = reducedDragM * reducedDragM;
            if (r2 < rd2) c *= r2 / rd2; // Eject!'s eq. 9
        }
        d[0] = s[3];
        d[1] = s[4];
        d[2] = s[5];
        d[3] = -c * ux;
        d[4] = -c * uy - G;
        d[5] = -c * uz;
    }

    /**
     * The speed a clast leaves the vent at after the gas dragged it up from the fragmentation level
     * (Wilson 1972): u du/dz = 3 C_d ρ_g (U − u)|U − u| / (4 ρ d) − g, over {@code lengthM}, the gas
     * accelerating from {@code gasStartMPerS} to {@code gasVentMPerS} and its pressure falling from
     * {@code startPa} to {@code ventPa}, both linearly with height (flag: the lumped conduit has no
     * profile). The gas is ideal, R T = {@code rt}. The clast starts with the gas.
     *
     * @return the clast's speed at the vent; 0 if it stalls in the conduit
     */
    public static double gasDragLaunch(double diameterM, double densityKgPerM3, double drag, double lengthM, double gasStartMPerS,
                                       double gasVentMPerS, double startPa, double ventPa, double rt) {
        if (!(lengthM > 0)) return Math.max(0, gasVentMPerS);
        double k = 3 * drag / (4 * densityKgPerM3 * diameterM);
        int n = 400;
        double dz = lengthM / n, u = Math.max(1e-3, gasStartMPerS);
        // u² is integrated: d(u²/2)/dz = drag − g, by the midpoint rule
        for (int i = 0; i < n; i++) {
            double f = (i + 0.5) / n;
            double gas = gasStartMPerS + f * (gasVentMPerS - gasStartMPerS);
            double rho = (startPa + f * (ventPa - startPa)) / rt;
            if (k * rho * dz > 0.5) {
                // coupled over less than a step: the clast moves with the gas, slower by its terminal slip √(g / kρ)
                u = Math.max(0, gas - Math.sqrt(G / (k * rho)));
                if (u <= 0) return 0;
                continue;
            }
            // u²/2 at the middle of the step: u_mid² = u² + a dz
            double mid = Math.sqrt(Math.max(0, u * u + accel(k, rho, gas, u) * dz));
            double e = u * u / 2 + accel(k, rho, gas, mid) * dz;
            if (e <= 0) return 0;
            u = Math.sqrt(2 * e);
        }
        return u;
    }

    private static double accel(double k, double rhoGas, double gas, double u) {
        double rel = gas - u;
        return k * rhoGas * rel * Math.abs(rel) - G;
    }
}
