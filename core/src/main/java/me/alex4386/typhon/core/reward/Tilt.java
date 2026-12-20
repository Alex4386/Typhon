package me.alex4386.typhon.core.reward;

import me.alex4386.typhon.core.StateHash;

/**
 * The punishing layer's choice tilt (products P27e). Gameplay, not physics. It lives here with the other
 * gameplay options; {@code punishing.enabled} gates it, not a {@code reward.*} toggle.
 *
 * <p>Some physics yields several candidates at the same re-test: dome sectors with F_s ≤ 1 in one sweep
 * (P17), flank surfaces with F ≤ 1 in one quantum (P23). The caller gives their natural weights p, the
 * chances physics gives each. {@link #natural} draws one by p from a {@link StateHash} number of the key.
 *
 * <p>{@link #pick} is exact rejection sampling with w = 1 + k·T, T = 1 for a candidate an eligible player
 * stands within the reach of. Try t draws x_t by p (its own hash number) and keeps it if
 * u_t·(1 + k) &lt; w(x_t). A candidate comes out with probability p·w / E[w], E[w] = 1 + k·P, P the natural
 * chance of a candidate that leans. So:
 *
 * <ul>
 * <li>at most (1 + k)/(1 + k·P) times its natural chance, for any candidate;
 * <li>a candidate with p = 0 is never chosen at any k (support is kept);
 * <li>one candidate, k = 0, or every or no candidate leaning: the natural draw, bit-identical.
 * </ul>
 *
 * <p>What the chosen candidate does (volume, speed, temperature, runout) is the caller's physics and is
 * never tilted. No allocation.
 */
public final class Tilt {
    private Tilt() {}

    /** Tries before the natural draw is taken (gameplay, flagged). Each keeps a draw with chance ≥ 1/(1 + k), so with k ≤ 3 the fall-back is under 1e-8. */
    public static final int MAX_TRIES = 64;
    /** Hash streams: the draw of try t, and its keep number. */
    static final int STREAM_DRAW = 0x27E0, STREAM_KEEP = 0x27E1;

    /**
     * The natural draw: candidate i with chance p_i / Σp ({@code weights} null: 1/n each). Physics with no
     * tilt takes this one. 0 where the weights are all 0 or not numbers.
     */
    public static int natural(long key, double[] weights, int n) {
        return draw(key, 0, weights, n);
    }

    /**
     * The tilted choice among {@code n} candidates.
     *
     * @param key     what the choice is (the sweep or quantum and the vent), so the same state chooses alike
     * @param weights natural weights p (≥ 0), or null for equal ones
     * @param leans   whether an eligible player stands within each candidate's reach (T)
     * @param k       the layer's odds ({@code punishing.*.playerOdds}); 0 while {@code punishing.enabled} is off
     */
    public static int pick(long key, double[] weights, boolean[] leans, int n, double k) {
        int first = draw(key, 0, weights, n);
        if (n <= 1 || !(k > 0) || !mixed(weights, leans, n)) return first;
        for (int t = 0; t < MAX_TRIES; t++) {
            int x = t == 0 ? first : draw(key, t, weights, n);
            if (StateHash.unit(key, t, 0, 0, STREAM_KEEP) * (1 + k) < 1 + (leans[x] ? k : 0)) return x;
        }
        return first;
    }

    /** Whether some candidate that can be drawn leans and some does not: otherwise every w is the same and the draw stands. */
    private static boolean mixed(double[] weights, boolean[] leans, int n) {
        boolean yes = false, no = false;
        for (int i = 0; i < n; i++) {
            if (weights != null && !(weights[i] > 0)) continue;
            if (leans[i]) yes = true;
            else no = true;
        }
        return yes && no;
    }

    /** Try t's draw by p. */
    private static int draw(long key, int t, double[] weights, int n) {
        if (n <= 1) return 0;
        double u = StateHash.unit(key, t, 0, 0, STREAM_DRAW);
        if (weights == null) return Math.min(n - 1, (int) (u * n));
        double sum = 0;
        for (int i = 0; i < n; i++) if (weights[i] > 0) sum += weights[i];
        if (!(sum > 0) || Double.isInfinite(sum)) return 0;
        double at = u * sum, run = 0;
        int last = 0;
        for (int i = 0; i < n; i++) {
            if (!(weights[i] > 0)) continue;
            run += weights[i];
            last = i;
            if (at < run) return i;
        }
        return last;
    }
}
