package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.deposit.DepositLedger;

import java.util.Arrays;

/**
 * One bomb's flight as it is drawn (products plan P4, the display tier). Pure: the server and the mod
 * both call it, with the same {@link Launcher#fly}, so the two draw the same path.
 *
 * <p>Display time: the flight is shown over more ticks than the world clock gives it when
 * {@code display.bombTimeScale} asks for it (decision D4); the physics stays on the world clock. A
 * display tick stands for {@link #secondsPerTick} physical seconds.
 *
 * <p>Glow: the clast's surface cools by conduction into its inside and loss to the air at the heat
 * transfer coefficient h. For a semi-infinite solid at T0 with surface loss into air at Ta (Carslaw
 * &amp; Jaeger 1959, §2.7): T_s = Ta + (T0 − Ta) exp(β²) erfc(β), β = h √(κ t) / k. The crust is thin
 * against the clast while √(κ t) ≪ d (flag: the sphere's curvature is left out). The surface glows
 * visibly above the Draper point, 525 °C (Draper 1847).
 */
public final class BombFlight {
    private BombFlight() {}

    /** Real seconds in one tick on the screen. */
    public static final double SCREEN_SECONDS_PER_TICK = 0.05;
    /** Temperature from which a hot body glows visibly in the dark: the Draper point (Draper 1847), 798 K. */
    public static final double DRAPER_C = 525;

    /**
     * Physical seconds one display tick stands for: the world clock's {@code worldSecondsPerTick}, or
     * slower where the time scale asks for it ({@code timeScale} screen seconds per physical second;
     * 0: the world clock). The display never runs faster than the world clock.
     */
    public static double secondsPerTick(double worldSecondsPerTick, double timeScale) {
        if (!(timeScale > 0)) return worldSecondsPerTick;
        return Math.min(worldSecondsPerTick, SCREEN_SECONDS_PER_TICK / timeScale);
    }

    /**
     * The flight as offsets from the launch point (m) at every display tick, x y z interleaved; the
     * last point is the landing. {@code out} gets where and when it came down.
     *
     * @return the path; {@code null} where the clast never lands within {@link Launcher#MAX_FLIGHT_S}
     */
    public static float[] path(double diameterM, double densityKgPerM3, double drag, double speedMPerS, double polarRad, double azimuthRad,
                               Launcher.Air air, double reducedDragM, Launcher.Ground ground, double secondsPerTick, Launcher.Flight out) {
        Recorder r = new Recorder();
        if (!Launcher.fly(diameterM, densityKgPerM3, drag, speedMPerS, polarRad, azimuthRad, air, reducedDragM, ground, out, r)) return null;
        int ticks = Math.max(1, (int) Math.ceil(out.timeS / secondsPerTick));
        float[] path = new float[3 * (ticks + 1)];
        int j = 0;
        for (int k = 0; k <= ticks; k++) {
            double t = Math.min(k * secondsPerTick, out.timeS);
            while (j + 1 < r.n && r.t[j + 1] < t) j++;
            int a = j, b = Math.min(j + 1, r.n - 1);
            double w = r.t[b] > r.t[a] ? Math.clamp((t - r.t[a]) / (r.t[b] - r.t[a]), 0, 1) : 0;
            path[3 * k] = (float) (r.x[a] + w * (r.x[b] - r.x[a]));
            path[3 * k + 1] = (float) (r.y[a] + w * (r.y[b] - r.y[a]));
            path[3 * k + 2] = (float) (r.z[a] + w * (r.z[b] - r.z[a]));
        }
        return path;
    }

    /** Display ticks of a path from {@link #path}. */
    public static int ticks(float[] path) {
        return path.length / 3 - 1;
    }

    /** The steps of one flight. */
    private static final class Recorder implements Launcher.Track {
        double[] t = new double[64], x = new double[64], y = new double[64], z = new double[64];
        int n;

        @Override
        public void at(double timeS, double xM, double yM, double zM) {
            if (n == t.length) {
                t = Arrays.copyOf(t, n * 2);
                x = Arrays.copyOf(x, n * 2);
                y = Arrays.copyOf(y, n * 2);
                z = Arrays.copyOf(z, n * 2);
            }
            t[n] = timeS;
            x[n] = xM;
            y[n] = yM;
            z[n++] = zM;
        }
    }

    /**
     * Physical seconds after launch at which the surface of a clast that left at {@code startC} cools to
     * {@code surfaceC} in air at {@code airC} (Carslaw &amp; Jaeger 1959, §2.7): 0 if it is not that
     * hot to begin with, infinite where the air is that hot.
     *
     * @param heatTransfer h (W/m²/K); {@code conductivity} k = κ ρ c (W/m/K); {@code diffusivity} κ (m²/s)
     */
    public static double coolingSeconds(double startC, double surfaceC, double airC, double heatTransfer, double conductivity,
                                        double diffusivity) {
        if (!(startC > surfaceC)) return 0;
        if (!(surfaceC > airC)) return Double.POSITIVE_INFINITY;
        if (!(heatTransfer > 0) || !(conductivity > 0) || !(diffusivity > 0)) return Double.POSITIVE_INFINITY;
        double theta = (surfaceC - airC) / (startC - airC);
        // exp(β²) erfc(β) falls from 1 at β = 0 to 0: bisection on β
        double lo = 0, hi = 1;
        while (surface(hi) > theta && hi < 1e6) hi *= 2;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (surface(mid) > theta) lo = mid;
            else hi = mid;
        }
        double beta = 0.5 * (lo + hi);
        double root = beta * conductivity / heatTransfer; // √(κ t)
        return root * root / diffusivity;
    }

    /** exp(β²) erfc(β), the scaled surface temperature; the asymptotic series where erfc underflows. */
    static double surface(double beta) {
        if (beta < 3) return Math.exp(beta * beta) * (1 - DepositLedger.erf(beta));
        double b2 = beta * beta;
        // Abramowitz & Stegun 7.1.23: erfc(x) e^{x²} √π x ≈ 1 − 1/(2x²) + 3/(4x⁴) − 15/(8x⁶)
        return (1 - 1 / (2 * b2) + 3 / (4 * b2 * b2) - 15 / (8 * b2 * b2 * b2)) / (beta * Math.sqrt(Math.PI));
    }
}
