package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;

/**
 * The gas pressure a conduit puts into the lava dome over it (products plan P17c), as Voight &amp; Elsworth (2000) model
 * it: the conduit's top is a hemispherical cavity of radius a at the pressure P_i under its plug, and the gas diffuses
 * into the dome by κ ∇²p = ∂p/∂t (Carslaw &amp; Jaeger 1959).
 *
 * <p>The dome is a hemispherical shell from a to its outer radius b, where the pressure is the air's (p = 0 over it).
 * With u = r p the shell is a slab of length L = b − a, u(a) = a P_i, u(b) = 0, at rest at first. Its exact solution is
 * taken by images while √(κt) is small against L, by its Fourier series once it is not; steady, p = P_i (a/r)(b − r)/(b − a).
 * Near the cavity and early, that is Voight &amp; Elsworth's (a/r) erfc((r − a)/(2√(κt))).
 *
 * <p>P_i changes as the plug sticks, slips and fails; the pressure in the dome is the sum of the changes, each diffusing
 * from when it came (Duhamel). The history keeps at most {@link #MAX_STEPS} changes: once full, the two oldest merge
 * into one at the later time, which lets the older diffuse less than it did (flag, numerical).
 *
 * <p>Saved with its conduit. Times are the plumbing's clock.
 */
public final class CarapaceGas {
    /** Numerical, not physics: the changes of P_i the history keeps. */
    public static final int MAX_STEPS = 16;
    /**
     * Numerical, not physics: a change of P_i smaller than this share of the pressure now (or of 1 kPa where that is
     * less) joins the last step instead of making a new one.
     */
    public static final double STEP_SHARE = 0.01;
    static final double MIN_STEP_PA = 1e3;
    /** Numerical, not physics: κt/L² below which the image series is taken, else the Fourier series. */
    static final double IMAGES_BELOW = 0.25;
    /** Numerical: images each way (k = 0..3) and Fourier terms taken; each is below 1e-9 of the first at its switch. */
    static final int IMAGES = 4, FOURIER_TERMS = 12;

    private final double[] atS = new double[MAX_STEPS], deltaPa = new double[MAX_STEPS];
    private int count;
    /** P_i now: the sum of the changes (Pa, over the air's). */
    private double pressurePa;

    /** P_i now (Pa). */
    public double pressurePa() {
        return pressurePa;
    }

    /** Changes kept. */
    public int steps() {
        return count;
    }

    /** Copies the history into the arrays (at least {@link #MAX_STEPS} long); returns how many. */
    public int copy(double[] times, double[] deltas) {
        System.arraycopy(atS, 0, times, 0, count);
        System.arraycopy(deltaPa, 0, deltas, 0, count);
        return count;
    }

    /** The cavity's pressure is {@code pressurePa} at {@code nowS}: a change from what it was is kept as a new step. */
    public void record(double nowS, double pressurePa) {
        if (!Double.isFinite(pressurePa) || !Double.isFinite(nowS)) return;
        double change = pressurePa - this.pressurePa;
        if (change == 0) return;
        double tolerance = Math.max(MIN_STEP_PA, STEP_SHARE * Math.abs(this.pressurePa));
        if (count > 0 && Math.abs(change) < tolerance) return;
        if (count == MAX_STEPS) {
            deltaPa[1] += deltaPa[0];
            System.arraycopy(atS, 1, atS, 0, count - 1);
            System.arraycopy(deltaPa, 1, deltaPa, 0, count - 1);
            count--;
        }
        atS[count] = nowS;
        deltaPa[count] = change;
        count++;
        this.pressurePa = pressurePa;
    }

    /**
     * Gas pressure at distance {@code r} from the cavity's centre (Pa), at {@code nowS}, of a history ({@link #copy}) in a
     * dome of outer radius {@code b} over a cavity of radius {@code a}, diffusivity {@code kappa} (m²/s).
     */
    public static double pressurePa(double[] times, double[] deltas, int n, double r, double a, double b, double kappa, double nowS) {
        double p = 0;
        for (int i = 0; i < n; i++) p += deltas[i] * shell(r, a, b, kappa * Math.max(0, nowS - times[i]));
        return p;
    }

    /** The pressure at {@code r} (Pa) of this history now. */
    public double pressurePa(double r, double a, double b, double kappa, double nowS) {
        return pressurePa(atS, deltaPa, count, r, a, b, kappa, nowS);
    }

    /**
     * The shell's response to a unit step of the cavity's pressure, κt after it: p/P_i at r. 1 inside the cavity, 0 at
     * and beyond b; with κt infinite the steady (a/r)(b − r)/(b − a).
     */
    public static double shell(double r, double a, double b, double kappaT) {
        if (r <= a) return 1;
        if (!(b > a) || r >= b) return 0;
        double length = b - a, x = r - a, u;
        if (!(kappaT > 0)) return 0;
        if (Double.isInfinite(kappaT)) {
            u = (length - x) / length;
        } else if (kappaT / (length * length) < IMAGES_BELOW) {
            double s = 2 * Math.sqrt(kappaT);
            u = 0;
            for (int k = 0; k < IMAGES; k++) u += erfc((2 * k * length + x) / s) - erfc((2 * (k + 1) * length - x) / s);
        } else {
            u = (length - x) / length;
            double decay = kappaT * Math.PI * Math.PI / (length * length);
            for (int n = 1; n <= FOURIER_TERMS; n++) u -= 2 / (n * Math.PI) * Math.sin(n * Math.PI * x / length) * Math.exp(-decay * n * n);
        }
        return Math.max(0, u) * a / r;
    }

    /** Complementary error function, to about 1e-7 relative (Numerical Recipes' erfcc, Chebyshev fit). */
    public static double erfc(double x) {
        double z = Math.abs(x), t = 1 / (1 + 0.5 * z);
        double ans = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806
                + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? ans : 2 - ans;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        JsonArray at = new JsonArray(), delta = new JsonArray();
        for (int i = 0; i < count; i++) {
            at.add(atS[i]);
            delta.add(deltaPa[i]);
        }
        o.add("atS", at);
        o.add("deltaPa", delta);
        o.addProperty("pressurePa", pressurePa);
        return o;
    }

    void read(JsonObject o) throws IOException {
        Json.keys(o, "carapace gas", "atS", "deltaPa", "pressurePa");
        JsonArray at = Json.array(o, "atS"), delta = Json.array(o, "deltaPa");
        if (at.size() != delta.size() || at.size() > MAX_STEPS) throw new IOException("a carapace's gas history out of range");
        count = at.size();
        double sum = 0;
        for (int i = 0; i < count; i++) {
            atS[i] = at.get(i).getAsDouble();
            deltaPa[i] = delta.get(i).getAsDouble();
            sum += deltaPa[i];
        }
        pressurePa = Json.number(o, "pressurePa");
        if (!Double.isFinite(pressurePa) || Math.abs(sum - pressurePa) > 1e-6 * Math.max(1, Math.abs(pressurePa)))
            throw new IOException("a carapace's gas pressure out of range");
    }
}
