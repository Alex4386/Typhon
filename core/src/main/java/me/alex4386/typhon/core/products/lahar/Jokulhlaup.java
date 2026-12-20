package me.alex4386.typhon.core.products.lahar;

import java.util.Arrays;

/**
 * Floods from water held under ice (products plan P26e). Pure: no world, no settings, no randomness.
 *
 * <p>Where the water goes: Shreve's (1972, read) hydraulic potential at the bed, Φ = ρ_w g z_b + p_i, the ice's weight
 * p_i = g × (snow and ice per m² of ground) taken as the water's pressure. Here it is used as a head, φ = Φ / (ρ_w g) in
 * metres. Water gathers in the closed lows of φ as it gathers in the closed lows of the ground; a priority-flood over φ
 * ({@link #basin}) gives the lake that holds the vent, the level it spills at, the cell it spills over (the seal) and the
 * way down from there to the edge of the ice (the margin).
 *
 * <p>When it floods: the effective pressure at the seal, N = p_i − p_w = ρ_w g (φ_seal − head of the lake) (Ng &amp;
 * Björnsson 2003, eq. 11, read). The flood starts when N reaches 0, the seal floats (owner decision 5 of P26): the one
 * start that is always physical (Björnsson 2010, read: Gjálp 1996). The starts some tens of metres below flotation at
 * Grímsvötn come from a drainage system under the dam that is not modelled.
 *
 * <p>How it floods: the lumped Nye model of Ng &amp; Björnsson 2003 (eq. 10, read), one channel from the lake to the
 * snout widened by the heat of the water it carries and closed by the ice's creep:
 * {@code dQ/dt = (4/3) Ψ/(ρ_i L) (Ψ/F₁)^{3/8} Q^{5/4} − (4/3) K₀ Q Nⁿ}, with the lake by {@code dV/dt = Q_in − Q}
 * (their eq. 12). Ψ is the topographic part of the hydraulic gradient, here (Φ_seal − Φ_margin) over the way's length. The
 * closure is taken at N ≥ 0 only: above flotation the channel does not close. The flood ends when closure has brought the
 * discharge back to the inflow while the seal is held again (N &gt; 0), or when the lake is empty.
 */
public final class Jokulhlaup {
    private Jokulhlaup() {}

    /** Gravity (m/s²). */
    public static final double G = LaharLayer.G;
    /** Water's density (kg/m³). */
    public static final double WATER = LaharLayer.WATER_DENSITY;
    /** Latent heat of melting ice (J/kg): standard. */
    public static final double LATENT = 3.34e5;
    /**
     * The channel's wall friction and shape (kg m^-8/3): Ng &amp; Björnsson 2003 (read) from a Manning roughness of
     * 0.1 m^-1/3 s (Nye 1976, Clarke 1982); flagged.
     */
    public static final double F1 = 530;
    /** The ice's creep closure constant (Pa^-3 s^-1): Ng &amp; Björnsson 2003's fit to Grímsvötn (read); flagged. */
    public static final double K0 = 5e-24;
    /** Glen's flow law exponent (Ng &amp; Björnsson 2003); flagged. */
    public static final int GLEN_N = 3;
    /**
     * The discharge the channel starts with where the lake's own inflow is less (m³/s): numerical, flagged. Ng &amp;
     * Björnsson take the inflow; a lake that floats with no inflow (its seal lowered under it) needs a start.
     */
    public static final double MIN_Q = 1e-3;
    /** Most a substep changes the discharge or the lake, as a share (numerical). */
    static final double STEP_SHARE = 0.01;

    /**
     * The channel from the seal to the margin.
     *
     * @param psiPaPerM  the topographic part of the hydraulic gradient (Pa/m)
     * @param iceDensity the density of the ice its walls are of (kg/m³)
     */
    public record Channel(double psiPaPerM, double iceDensity, double f1, double k0, int n) {
        public Channel {
            if (!(psiPaPerM >= 0) || !(iceDensity > 0) || !(f1 > 0) || !(k0 >= 0) || n < 1) throw new IllegalArgumentException("bad channel");
        }

        /** Ng &amp; Björnsson's constants. */
        public static Channel of(double psiPaPerM, double iceDensity) {
            return new Channel(psiPaPerM, iceDensity, F1, K0, GLEN_N);
        }

        /** Ψ/(ρ_i L) (Ψ/F₁)^{3/8}: how fast the channel widens per Q^{1/4} (s^-1 (m³/s)^-1/4). */
        public double melting() {
            return psiPaPerM / (iceDensity * LATENT) * Math.pow(psiPaPerM / f1, 0.375);
        }

        /** dQ/dt (m³/s²) at discharge {@code q} and effective pressure {@code nPa}, closing only at N &gt; 0. */
        public double dq(double q, double nPa) {
            if (!(q > 0)) return 0;
            double n0 = Math.max(0, nPa);
            return 4.0 / 3 * q * (melting() * Math.sqrt(Math.sqrt(q)) - k0 * Math.pow(n0, n));
        }
    }

    /** The lake's area and volume by the height of its water (m, hydraulic head over any datum). */
    public interface Hypsometry {
        /** Area of the lake's surface at a head (m²). */
        double areaM2(double headM);

        /** Water held up to a head (m³). */
        double volumeM3(double headM);

        /** The head a volume stands at (m); the floor where none. */
        double headM(double volumeM3);
    }

    /**
     * Ng &amp; Björnsson's power law (their eq. 13, after Clarke 1982): A = A₀ ((h − d)/h₀)^γ over the lake's floor, d the
     * depth of water the floating ice shelf stands in (ρ_i d_s / ρ_w; 0 for an open lake).
     */
    public record PowerLaw(double floorM, double h0M, double a0M2, double gamma, double shelfM) implements Hypsometry {
        @Override
        public double areaM2(double headM) {
            double x = (headM - floorM - shelfM) / h0M;
            return x > 0 ? a0M2 * Math.pow(x, gamma) : 0;
        }

        @Override
        public double volumeM3(double headM) {
            double x = (headM - floorM - shelfM) / h0M;
            return x > 0 ? a0M2 * h0M / (gamma + 1) * Math.pow(x, gamma + 1) : 0;
        }

        @Override
        public double headM(double volumeM3) {
            if (!(volumeM3 > 0)) return floorM + shelfM;
            return floorM + shelfM + h0M * Math.pow(volumeM3 * (gamma + 1) / (a0M2 * h0M), 1 / (gamma + 1));
        }
    }

    /** A lake over cells of one area, from the heads of their beds (the closed low of φ): piecewise linear in the head. */
    public static final class Cells implements Hypsometry {
        private final double[] heads, below;
        private final double cellM2;

        /** @param heads the cells' bed heads (m), any order */
        public Cells(double[] heads, double cellM2) {
            if (heads.length == 0 || !(cellM2 > 0)) throw new IllegalArgumentException("an empty lake");
            this.heads = heads.clone();
            Arrays.sort(this.heads);
            this.cellM2 = cellM2;
            // below[i]: the volume up to heads[i]
            below = new double[this.heads.length];
            for (int i = 1; i < this.heads.length; i++) below[i] = below[i - 1] + i * cellM2 * (this.heads[i] - this.heads[i - 1]);
        }

        public int cells() {
            return heads.length;
        }

        /** Cells whose bed lies below a head. */
        private int under(double headM) {
            int lo = 0, hi = heads.length;
            while (lo < hi) {
                int mid = lo + hi >>> 1;
                if (heads[mid] < headM) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        @Override
        public double areaM2(double headM) {
            return under(headM) * cellM2;
        }

        @Override
        public double volumeM3(double headM) {
            int k = under(headM);
            if (k == 0) return 0;
            return below[k - 1] + k * cellM2 * (headM - heads[k - 1]);
        }

        @Override
        public double headM(double volumeM3) {
            if (!(volumeM3 > 0)) return heads[0];
            int lo = 0, hi = heads.length - 1;
            if (volumeM3 >= below[hi]) return heads[hi] + (volumeM3 - below[hi]) / (heads.length * cellM2);
            while (hi - lo > 1) {
                int mid = lo + hi >>> 1;
                if (below[mid] <= volumeM3) lo = mid;
                else hi = mid;
            }
            return heads[lo] + (volumeM3 - below[lo]) / ((lo + 1) * cellM2);
        }
    }

    /**
     * A lake behind a seal and its channel: the water it holds and the flood. Its water is changed only by {@link #step};
     * the books ({@link #drainedM3}, {@link #inM3}) close with it to rounding.
     */
    public static final class Lake {
        public final Hypsometry hypsometry;
        /** The head the seal floats at (m): the lake's spill level on φ. */
        public final double sealHeadM;
        public final Channel channel;
        /** Water held (m³) and the discharge through the channel (m³/s; 0 while sealed). */
        public double volumeM3, qM3PerS;
        public boolean flooding;
        /** Floods started, floods ended by the seal, by an empty lake; water drained and come in (m³); this flood's peak and its water. */
        public long floods, sealed, emptied;
        public double drainedM3, inM3, peakM3PerS, floodM3;

        public Lake(Hypsometry hypsometry, double sealHeadM, Channel channel, double volumeM3) {
            this.hypsometry = hypsometry;
            this.sealHeadM = sealHeadM;
            this.channel = channel;
            this.volumeM3 = Math.max(0, volumeM3);
        }

        /** The water the lake holds when its seal floats (m³). */
        public double capacityM3() {
            return hypsometry.volumeM3(sealHeadM);
        }

        /** The head of the lake now (m). */
        public double headM() {
            return hypsometry.headM(volumeM3);
        }

        /** Effective pressure at the seal (Pa), ρ_w g (φ_seal − head): negative while the lake stands above flotation. */
        public double effectivePa() {
            return effectivePa(volumeM3);
        }

        private double effectivePa(double v) {
            return WATER * G * (sealHeadM - hypsometry.headM(v));
        }

        /** Starts a flood now at discharge {@code q} whatever the seal (tests: a flood from a known level). */
        public void start(double q) {
            flooding = true;
            qM3PerS = Math.max(q, MIN_Q);
            floods++;
            peakM3PerS = qM3PerS;
            floodM3 = 0;
        }

        /**
         * Over {@code dtS}, water coming in at {@code inflowM3PerS} (a lake losing water has it negative): a sealed lake
         * fills and floods once its seal floats, at the inflow (at least {@link #MIN_Q}); a flood drains it by the Nye
         * model. Fixed substeps of at most {@link #STEP_SHARE} change, Runge–Kutta 4: two runs agree bit for bit.
         *
         * @return the water drained through the channel (m³)
         */
        public double step(double dtS, double inflowM3PerS) {
            if (!(dtS > 0)) return 0;
            double in = inflowM3PerS == inflowM3PerS ? inflowM3PerS : 0;
            if (!flooding) {
                double before = volumeM3;
                volumeM3 = Math.max(0, volumeM3 + in * dtS);
                inM3 += volumeM3 - before;
                if (volumeM3 > 0 && effectivePa() <= 0) start(Math.max(in, MIN_Q));
                return 0;
            }
            double drained = 0, t = 0, floor = Math.max(in, MIN_Q);
            while (t < dtS && flooding) {
                double q = qM3PerS, v = volumeM3;
                double rq = channel.dq(q, effectivePa(v)), rv = in - q;
                double h = dtS - t;
                if (rq != 0) h = Math.min(h, STEP_SHARE * q / Math.abs(rq));
                if (rv < 0) h = Math.min(h, Math.max(STEP_SHARE * v, 1e-9) / -rv);
                h = Math.max(h, Math.min(dtS - t, 1e-3));
                // Runge-Kutta 4 on (Q, V)
                double q2 = q + 0.5 * h * rq, v2 = Math.max(0, v + 0.5 * h * rv);
                double rq2 = channel.dq(q2, effectivePa(v2)), rv2 = in - q2;
                double q3 = q + 0.5 * h * rq2, v3 = Math.max(0, v + 0.5 * h * rv2);
                double rq3 = channel.dq(q3, effectivePa(v3)), rv3 = in - q3;
                double q4 = q + h * rq3, v4 = Math.max(0, v + h * rv3);
                double rq4 = channel.dq(q4, effectivePa(v4)), rv4 = in - q4;
                double qn = Math.max(0, q + h / 6 * (rq + 2 * rq2 + 2 * rq3 + rq4));
                // what left the lake: the mean discharge over the substep, by the same weights
                double out = h / 6 * (q + 2 * q2 + 2 * q3 + q4), add = in * h;
                double vn = v + add - out;
                if (vn <= 0) {
                    // the lake is empty: what it held and what came in went
                    out = v + Math.max(0, add);
                    inM3 += Math.max(0, add);
                    drained += out;
                    volumeM3 = 0;
                    qM3PerS = 0;
                    flooding = false;
                    emptied++;
                    t += h;
                    // the rest of the step the empty lake fills
                    double rest = dtS - t;
                    if (rest > 0 && in > 0) {
                        volumeM3 = in * rest;
                        inM3 += volumeM3;
                    }
                    break;
                }
                inM3 += add;
                drained += out;
                volumeM3 = vn;
                qM3PerS = qn;
                peakM3PerS = Math.max(peakM3PerS, qn);
                t += h;
                // the seal holds again: closure has brought the discharge back to the inflow below flotation
                double nNow = effectivePa();
                if (nNow > 0 && qn <= floor && channel.dq(qn, nNow) <= 0) {
                    qM3PerS = 0;
                    flooding = false;
                    sealed++;
                    // the rest of the step the lake fills
                    double rest = dtS - t;
                    if (rest > 0) {
                        double b = volumeM3;
                        volumeM3 = Math.max(0, volumeM3 + in * rest);
                        inM3 += volumeM3 - b;
                    }
                }
            }
            drainedM3 += drained;
            floodM3 += drained;
            return drained;
        }
    }

    // ---- where the water lies: Shreve's potential ----

    /** Shreve's head at the bed (m): the bed's height and the weight of the snow and ice over it as a depth of water. */
    public static double head(double bedM, double iceKgPerM2) {
        return bedM + Math.max(0, iceKgPerM2) / WATER;
    }

    /**
     * The lake that holds a cell on a grid of heads, and the way out of it.
     *
     * @param filledM   the heads with every closed low filled to its spill level (m)
     * @param lake      the cells of the vent's closed low, below its spill level (the vent's own cell alone where it lies in none)
     * @param holds     whether the vent lies in a closed low
     * @param seal      the cell the lake spills over
     * @param margin    where the way down from the seal first reaches bed with no ice over it, or the grid's edge
     * @param atEdge    whether the way left the grid before it reached the margin (flag: the grid ends there)
     * @param sealHeadM the head the lake floats its seal at (m)
     * @param sealIceKgPerM2 the snow and ice over the seal (kg/m²)
     * @param pathM     the way's length from the seal to the margin (m)
     * @param psiPaPerM the topographic part of the hydraulic gradient on the way, ρ_w g (φ_seal − φ_margin) / length (Pa/m)
     * @param hypsometry the lake's area and volume by head
     */
    public record Basin(int nx, int nz, double cellM, double[] filledM, int[] lake, boolean holds, int seal, int margin, boolean atEdge,
                        double sealHeadM, double sealIceKgPerM2, double pathM, double psiPaPerM, Cells hypsometry) {
        /** The water the lake holds when its seal floats (m³). */
        public double capacityM3() {
            return hypsometry.volumeM3(sealHeadM);
        }
    }

    private static final int[] DI = {1, 1, 0, -1, -1, -1, 0, 1}, DK = {0, 1, 1, 1, 0, -1, -1, -1};

    /**
     * The closed lows of Shreve's head over a grid and the one that holds a vent (Shreve 1972: subglacial lakes stand in
     * the closed lows of the potential). Priority-flood from the grid's edge, eight neighbours, ties by cell index; each
     * cell remembers the cell it was reached from, so the way from any cell down to the edge over the filled heads is
     * known. Cell (i, k) is index {@code i + k * nx}.
     *
     * @param bedM       the bed's height per cell (m)
     * @param iceKgPerM2 snow and ice over the bed per cell (kg/m²)
     * @param outlet     cells the water leaves the grid by as at its edge (null: none), as where the ground is not known
     */
    public static Basin basin(int nx, int nz, double cellM, double[] bedM, double[] iceKgPerM2, boolean[] outlet, int vent) {
        int n = nx * nz;
        if (nx < 1 || nz < 1 || bedM.length != n || iceKgPerM2.length != n || (outlet != null && outlet.length != n) || vent < 0 || vent >= n
                || !(cellM > 0))
            throw new IllegalArgumentException("grid and arrays disagree");
        double[] phi = new double[n], filled = new double[n];
        for (int c = 0; c < n; c++) phi[c] = head(bedM[c], iceKgPerM2[c]);
        int[] from = new int[n];
        Arrays.fill(from, -2);
        Heap heap = new Heap(Math.max(16, 2 * (nx + nz)));
        for (int k = 0; k < nz; k++)
            for (int i = 0; i < nx; i++) {
                int c = i + k * nx;
                if (i != 0 && k != 0 && i != nx - 1 && k != nz - 1 && !(outlet != null && outlet[c])) continue;
                from[c] = -1; // an edge: the water leaves the grid here
                filled[c] = phi[c];
                heap.push(filled[c], c);
            }
        while (!heap.isEmpty()) {
            int c = heap.popIndex();
            double fc = filled[c];
            int i = c % nx, k = c / nx;
            for (int d = 0; d < 8; d++) {
                int ni = i + DI[d], nk = k + DK[d];
                if (ni < 0 || nk < 0 || ni >= nx || nk >= nz) continue;
                int m = ni + nk * nx;
                if (from[m] != -2) continue;
                from[m] = c;
                filled[m] = Math.max(phi[m], fc);
                heap.push(filled[m], m);
            }
        }
        // the vent's closed low: the cells joined to it below its spill level
        double spill = filled[vent];
        boolean holds = spill > phi[vent];
        int[] lake;
        if (holds) {
            boolean[] in = new boolean[n];
            int[] stack = new int[n];
            int top = 0, count = 0;
            stack[top++] = vent;
            in[vent] = true;
            while (top > 0) {
                int c = stack[--top];
                count++;
                int i = c % nx, k = c / nx;
                for (int d = 0; d < 8; d++) {
                    int ni = i + DI[d], nk = k + DK[d];
                    if (ni < 0 || nk < 0 || ni >= nx || nk >= nz) continue;
                    int m = ni + nk * nx;
                    if (in[m] || !(phi[m] < spill)) continue;
                    in[m] = true;
                    stack[top++] = m;
                }
            }
            lake = new int[count];
            for (int c = 0, j = 0; c < n; c++) if (in[c]) lake[j++] = c;
        } else {
            lake = new int[]{vent};
        }
        // the seal: down the way from the vent, the first cell not under the spill level
        int seal = vent;
        while (holds && phi[seal] < spill && from[seal] >= 0) seal = from[seal];
        // the margin: down the way from the seal, the first cell with no snow or ice over its bed, or the edge
        int margin = seal;
        double path = 0;
        while (iceKgPerM2[margin] > 0 && from[margin] >= 0) {
            int next = from[margin];
            path += (next % nx != margin % nx && next / nx != margin / nx ? Math.sqrt(2) : 1) * cellM;
            margin = next;
        }
        boolean atEdge = iceKgPerM2[margin] > 0 || outlet != null && outlet[margin];
        double sealHead = holds ? spill : phi[vent];
        double psi = path > 0 ? Math.max(0, WATER * G * (sealHead - phi[margin]) / path) : 0;
        double[] heads = new double[lake.length];
        for (int j = 0; j < lake.length; j++) heads[j] = phi[lake[j]];
        return new Basin(nx, nz, cellM, filled, lake, holds, seal, margin, atEdge, sealHead, iceKgPerM2[seal], path, psi,
                new Cells(heads, cellM * cellM));
    }

    /** A binary min-heap of cells by head, ties by index: the priority-flood's queue (performance, not physics). */
    private static final class Heap {
        private double[] p;
        private int[] c;
        private int size;

        Heap(int capacity) {
            p = new double[capacity];
            c = new int[capacity];
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(double priority, int cell) {
            if (size == p.length) {
                p = Arrays.copyOf(p, size * 2);
                c = Arrays.copyOf(c, size * 2);
            }
            int i = size++;
            while (i > 0) {
                int up = (i - 1) >> 1;
                if (!less(priority, cell, p[up], c[up])) break;
                p[i] = p[up];
                c[i] = c[up];
                i = up;
            }
            p[i] = priority;
            c[i] = cell;
        }

        int popIndex() {
            int out = c[0];
            double lp = p[--size];
            int lc = c[size];
            int i = 0;
            while (true) {
                int ch = 2 * i + 1;
                if (ch >= size) break;
                if (ch + 1 < size && less(p[ch + 1], c[ch + 1], p[ch], c[ch])) ch++;
                if (!less(p[ch], c[ch], lp, lc)) break;
                p[i] = p[ch];
                c[i] = c[ch];
                i = ch;
            }
            p[i] = lp;
            c[i] = lc;
            return out;
        }

        private static boolean less(double a, int ca, double b, int cb) {
            return a < b || a == b && ca < cb;
        }
    }
}
