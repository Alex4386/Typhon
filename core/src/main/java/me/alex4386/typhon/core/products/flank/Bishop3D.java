package me.alex4386.typhon.core.products.flank;

/**
 * The factor of safety F of one spherical trial surface by Bishop's simplified method extended to 3D columns, as
 * Scoops3D does it (Reid, Christian, Brien &amp; Henderson 2015, USGS TM 14-A1, ch. 2, read; after Hungr 1987 and
 * Reid et al. 2000). Products plan P22a. Pure: it reads a {@link FlankColumns} and a {@link TrialSurface} and writes
 * the result into the surface; no world, no settings, no randomness. One instance reuses its scratch arrays, so a
 * solve allocates nothing once the arrays have grown to the largest mass; not thread-safe.
 *
 * <p>The trial mass:
 * <ul>
 * <li>active columns: full columns, and partial ones with two or three corners inside the sphere (a corner is inside
 * when the ground there lies above the lower half of the sphere). One corner, or two on a diagonal, leaves the column
 * out;</li>
 * <li>volume by the prismoid rule, V = Δx (S₀ + 4S₁ + S₂)/6, over the two parallel sides of the column (eq. 2.4–2.5);
 * a three-corner column adds the pyramid outside that prismoid. Where the slip surface crosses a side of the column
 * is found on the sphere, the ground taken as linear along the side;</li>
 * <li>each column's base is a plane through the slip surface below the centroid of its inside part, with the true dip
 * ε and the apparent dip α in the slip direction from the sphere's gradient there (eq. 2.1–2.3). α and ε are positive
 * where the base dips in the slip direction;</li>
 * <li>the slip direction is the overall fall direction of the full columns' ground (sec. 2.1), plus
 * {@link TrialSurface#sideDirections} either side if asked; the lowest F of them is kept.</li>
 * </ul>
 *
 * <p>The moments about the axis (horizontal, through the centre, normal to the slip direction): a column's weight W
 * has the arm R sin α, R the distance of its base from the axis (eq. 2.14); the quake force k_eq W has the arm e, the
 * height of the axis above the column's middle (eq. 2.16).
 * <ul>
 * <li>Ordinary (Fellenius), eq. 2.28: F = Σ R [c A + (W cos²α/cos ε (1 − k_eq tan α) − u A) tan φ]
 * / Σ W (R sin α + k_eq e), A = A_h / cos ε the base area;</li>
 * <li>Bishop's simplified, eq. 2.33: F = Σ R [c A_h + (W − u A_h) tan φ] / m_α / Σ W (R sin α + k_eq e),
 * m_α = cos ε + sin α tan φ / F, by iteration from the Ordinary F, raised by β3D = −sin α_m tan φ_m / cos ε_m where
 * a base dips against the rotation, m the column of the most negative ε (eq. 2.34–2.35). The iteration stops at
 * |ΔF| &lt; 10⁻⁴; it gives up after 10 iterations unless it is converging monotonically, and after 25 in any case,
 * and the surface then reads {@link TrialSurface#NOT_CONVERGED};</li>
 * <li>special cases (sec. 2.5): a column's negative frictional resistance counts as zero; no driving moment, or an F
 * over 100, reads {@link TrialSurface#F_MAX}.</li>
 * </ul>
 * The pore pressure at a base is u = γ_w (z_pz − z) below the piezometric surface plus the column's extra pore
 * pressure (eq. 2.38).
 *
 * <p>One sphere is one mass here: a sphere that cuts the ground in several separate masses gives them all as one. The
 * search (P22b) splits them.
 */
public final class Bishop3D {
    /** Bishop iteration tolerance on F (Scoops3D's default diter). */
    public static final double TOLERANCE = 1e-4;
    /** Iterations allowed to a solution that does not converge monotonically, and to any solution (Scoops3D sec. 2.3.2). */
    public static final int NON_MONOTONIC_ITERATIONS = 10, MAX_ITERATIONS = 25;
    /** Bisection steps for the point where the slip surface crosses a column side: 2⁻²⁴ of the side. */
    private static final int CROSSING_STEPS = 24;

    // per active column: base position relative to the centre, horizontal base area, weight, strength, pore
    // pressure, height of the column's middle, ground slope (full columns only)
    private double[] px = new double[0], py = px, pz = px, ah = px, w = px, coh = px, tphi = px, u = px, zmid = px;
    // per active column, per slip direction: distance to the axis, sin α, Bishop's resisting force
    private double[] rax = px, sina = px, resB = px;
    private int n;
    private double fallX, fallY, allX, allY;

    // the current column's corners (counter-clockwise), their depth below the ground and the inside polygon
    private final double[] kx = new double[4], ky = new double[4], kd = new double[4];
    private final double[] polyX = new double[6], polyY = new double[6];

    // the current direction's result
    private double dirF, dirFo;
    private boolean dirConverged;

    /** Solves the surface: fills its result fields. */
    public void solve(FlankColumns g, TrialSurface s) {
        s.clearResult();
        collect(g, s);
        if (n == 0) return;
        double wt = 0, area = 0, r = s.radius;
        for (int k = 0; k < n; k++) {
            wt += w[k];
            area += ah[k] * r / -pz[k];
        }
        s.weight = wt;
        s.area = area;
        // downhill: against the summed ground slope of the full columns (of all of them when none is full)
        double fall;
        if (fallX != 0 || fallY != 0) fall = Math.atan2(-fallY, -fallX);
        else if (allX != 0 || allY != 0) fall = Math.atan2(-allY, -allX);
        else fall = 0;
        s.fallDirection = fall;
        boolean found = false;
        for (int side = -s.sideDirections; side <= s.sideDirections; side++) {
            double dir = fall + side * s.sideStepRad;
            direction(s, dir);
            boolean better = !found
                    || (dirConverged && !s.converged)
                    || (dirConverged == s.converged && dirF < s.f);
            if (better) {
                s.f = dirF;
                s.fOrdinary = dirFo;
                s.converged = dirConverged;
                s.slipDirection = dir;
                found = true;
            }
        }
    }

    /** Builds the active columns of the surface; sums the volume into it. */
    private void collect(FlankColumns g, TrialSurface s) {
        n = 0;
        fallX = fallY = allX = allY = 0;
        double cx = s.cx, cy = s.cy, cz = s.cz, r = s.radius, r2 = r * r, cell = g.cell;
        if (!(r > 0)) return;
        int i0 = Math.max(0, (int) Math.floor((cx - r - g.x0) / cell)), i1 = Math.min(g.nx - 1, (int) Math.floor((cx + r - g.x0) / cell));
        int j0 = Math.max(0, (int) Math.floor((cy - r - g.y0) / cell)), j1 = Math.min(g.ny - 1, (int) Math.floor((cy + r - g.y0) / cell));
        if (i1 < i0 || j1 < j0) return;
        ensure((i1 - i0 + 1) * (j1 - j0 + 1));
        double volume = 0;
        int partial = 0;
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                int inMask = 0, inCount = 0;
                boolean bad = false;
                for (int k = 0; k < 4; k++) {
                    int ci = i + ((k == 1 || k == 2) ? 1 : 0), cj = j + (k >= 2 ? 1 : 0);
                    double x = g.x0 + ci * cell, y = g.y0 + cj * cell, gz = g.cornerHeight(ci, cj);
                    if (Double.isNaN(gz)) bad = true;
                    kx[k] = x;
                    ky[k] = y;
                    kd[k] = depth(x, y, gz, cx, cy, cz, r2);
                    if (kd[k] > 0) {
                        inMask |= 1 << k;
                        inCount++;
                    }
                }
                if (bad || inCount < 2 || inMask == 0b0101 || inMask == 0b1010) continue;
                double vol;
                if (inCount == 4) {
                    vol = cell * cell * (kd[0] + kd[1] + kd[2] + kd[3]) / 4;
                } else if (inCount == 3) {
                    int o = Integer.numberOfTrailingZeros(~inMask & 0xF), prev = (o + 3) & 3, next = (o + 1) & 3, opp = (o + 2) & 3;
                    double l0 = crossing(g, prev, o, cx, cy, cz, r2), lq = crossing(g, next, o, cx, cy, cz, r2);
                    double s0 = 0.5 * kd[prev] * l0, s2 = 0.5 * (kd[next] + kd[opp]) * cell;
                    double s1 = 0.25 * (kd[prev] + kd[next] + kd[opp]) * 0.5 * (l0 + cell);
                    vol = cell / 6 * (s0 + 4 * s1 + s2);
                    // the pyramid outside that prismoid: base triangle P (on prev–o), Q (on next–o), next; apex depth at next
                    double fp = l0 / cell, fq = lq / cell;
                    double pxp = kx[prev] + (kx[o] - kx[prev]) * fp, pyp = ky[prev] + (ky[o] - ky[prev]) * fp;
                    double qx = kx[next] + (kx[o] - kx[next]) * fq, qy = ky[next] + (ky[o] - ky[next]) * fq;
                    double tri = 0.5 * Math.abs((qx - pxp) * (ky[next] - pyp) - (kx[next] - pxp) * (qy - pyp));
                    vol += tri * kd[next] / 3;
                    partial++;
                } else {
                    // two corners a, b = a+1 inside; the sides through them are a–(a−1) and b–(b+1)
                    int a = (inMask == 0b1001) ? 3 : Integer.numberOfTrailingZeros(inMask), b = (a + 1) & 3;
                    double l0 = crossing(g, a, (a + 3) & 3, cx, cy, cz, r2), l2 = crossing(g, b, (b + 1) & 3, cx, cy, cz, r2);
                    double s0 = 0.5 * kd[a] * l0, s2 = 0.5 * kd[b] * l2, s1 = 0.25 * (kd[a] + kd[b]) * 0.5 * (l0 + l2);
                    vol = cell / 6 * (s0 + 4 * s1 + s2);
                    partial++;
                }
                // the inside part's outline: inside corners and the crossings between them, in order
                int m = 0;
                for (int k = 0; k < 4; k++) {
                    int k1 = (k + 1) & 3;
                    boolean in = kd[k] > 0, in1 = kd[k1] > 0;
                    if (in) {
                        polyX[m] = kx[k];
                        polyY[m++] = ky[k];
                    }
                    if (in != in1) {
                        int from = in ? k : k1, to = in ? k1 : k;
                        double f = crossing(g, from, to, cx, cy, cz, r2) / cell;
                        polyX[m] = kx[from] + (kx[to] - kx[from]) * f;
                        polyY[m++] = ky[from] + (ky[to] - ky[from]) * f;
                    }
                }
                double a2 = 0, sx = 0, sy = 0;
                for (int k = 0; k < m; k++) {
                    int k1 = k + 1 == m ? 0 : k + 1;
                    double cr = polyX[k] * polyY[k1] - polyX[k1] * polyY[k];
                    a2 += cr;
                    sx += (polyX[k] + polyX[k1]) * cr;
                    sy += (polyY[k] + polyY[k1]) * cr;
                }
                double area = Math.abs(a2) / 2;
                if (!(area > 0) || !(vol > 0)) continue;
                double bx = sx / (3 * a2), by = sy / (3 * a2);
                double dx = bx - cx, dy = by - cy, h2 = r2 - dx * dx - dy * dy;
                double dz = -Math.sqrt(Math.max(h2, 1e-18 * r2));
                int c = i + j * g.nx;
                double gamma = g.unitWeight[c], zBase = cz + dz;
                px[n] = dx;
                py[n] = dy;
                pz[n] = dz;
                ah[n] = area;
                w[n] = gamma * vol;
                coh[n] = g.cohesion[c];
                tphi[n] = g.tanPhi[c];
                double pz0 = g.piezometric[c];
                u[n] = (pz0 > zBase ? FlankColumns.WATER_UNIT_WEIGHT * (pz0 - zBase) : 0) + g.extraPore[c];
                zmid[n] = zBase + 0.5 * vol / area;
                double gx = (g.cornerHeight(i + 1, j) + g.cornerHeight(i + 1, j + 1) - g.cornerHeight(i, j) - g.cornerHeight(i, j + 1)) / (2 * cell);
                double gy = (g.cornerHeight(i, j + 1) + g.cornerHeight(i + 1, j + 1) - g.cornerHeight(i, j) - g.cornerHeight(i + 1, j)) / (2 * cell);
                allX += gx;
                allY += gy;
                if (inCount == 4) {
                    fallX += gx;
                    fallY += gy;
                }
                volume += vol;
                n++;
            }
        }
        s.volume = volume;
        s.columns = n;
        s.partialColumns = partial;
    }

    /** Depth of the slip surface below the ground at a point (m); negative where the point is outside the sphere's reach. */
    private static double depth(double x, double y, double ground, double cx, double cy, double cz, double r2) {
        double dx = x - cx, dy = y - cy, h2 = r2 - dx * dx - dy * dy;
        if (!(h2 > 0)) return -1;
        return ground - (cz - Math.sqrt(h2));
    }

    /** Distance (m) from corner {@code from} (inside) along the side to corner {@code to} (outside) where the slip surface meets the ground. */
    private double crossing(FlankColumns g, int from, int to, double cx, double cy, double cz, double r2) {
        double gFrom = cornerGround(g, from), gTo = cornerGround(g, to);
        double lo = 0, hi = 1;
        for (int it = 0; it < CROSSING_STEPS; it++) {
            double t = (lo + hi) / 2;
            double d = depth(kx[from] + (kx[to] - kx[from]) * t, ky[from] + (ky[to] - ky[from]) * t, gFrom + (gTo - gFrom) * t, cx, cy, cz, r2);
            if (d > 0) lo = t;
            else hi = t;
        }
        return (lo + hi) / 2 * g.cell;
    }

    private double cornerGround(FlankColumns g, int k) {
        return g.cornerHeight((int) Math.round((kx[k] - g.x0) / g.cell), (int) Math.round((ky[k] - g.y0) / g.cell));
    }

    /** F in one slip direction (radians): sets dirF, dirFo and dirConverged. */
    private void direction(TrialSurface s, double dir) {
        double ux = Math.cos(dir), uy = Math.sin(dir), r = s.radius, k = s.kEq, cz = s.cz;
        double drive = 0, resistO = 0;
        double worstCosE = 2, betaSin = 0, betaTan = 0;
        for (int c = 0; c < n; c++) {
            double arm = -(px[c] * ux + py[c] * uy), depth = -pz[c];
            double rr = Math.sqrt(arm * arm + depth * depth), sinA = arm / rr, cosA = depth / rr, tanA = arm / depth;
            double cosE = depth / r, area = ah[c] / cosE;
            rax[c] = rr;
            sina[c] = sinA;
            drive += w[c] * (arm + k * (cz - zmid[c]));
            double frO = (w[c] * cosA * cosA / cosE * (1 - k * tanA) - u[c] * area) * tphi[c];
            resistO += rr * (coh[c] * ah[c] / cosE + Math.max(0, frO));
            resB[c] = coh[c] * ah[c] + Math.max(0, w[c] - u[c] * ah[c]) * tphi[c];
            if (arm < 0 && cosE < worstCosE) {
                worstCosE = cosE;
                betaSin = sinA;
                betaTan = tphi[c];
            }
        }
        if (!(drive > 0)) {
            dirF = dirFo = TrialSurface.F_MAX;
            dirConverged = true;
            return;
        }
        double fo = Math.min(resistO / drive, TrialSurface.F_MAX);
        dirFo = fo;
        double f = fo + (worstCosE <= 1 ? -betaSin * betaTan / worstCosE : 0);
        f = Math.max(f, 1e-3);
        double prevDiff = 0;
        boolean monotonic = true, ok = false;
        for (int it = 1; it <= MAX_ITERATIONS; it++) {
            double num = 0;
            boolean valid = true;
            for (int c = 0; c < n; c++) {
                if (resB[c] == 0) continue;
                double m = -pz[c] / r + sina[c] * tphi[c] / f;
                if (!(m > 0)) {
                    valid = false;
                    break;
                }
                num += rax[c] * resB[c] / m;
            }
            if (!valid) break;
            double fn = num / drive, diff = fn - f;
            if (!Double.isFinite(fn)) break;
            if (Math.abs(diff) < TOLERANCE) {
                f = fn;
                ok = true;
                break;
            }
            if (it > 1 && (Math.signum(diff) != Math.signum(prevDiff) || Math.abs(diff) >= Math.abs(prevDiff))) monotonic = false;
            if (it >= NON_MONOTONIC_ITERATIONS && !monotonic) break;
            prevDiff = diff;
            f = fn;
            if (f > 10 * TrialSurface.F_MAX) {
                // far past the clip: no need to settle it
                ok = true;
                break;
            }
        }
        dirConverged = ok;
        dirF = ok ? Math.min(f, TrialSurface.F_MAX) : TrialSurface.NOT_CONVERGED;
    }

    private void ensure(int cap) {
        if (px.length >= cap) return;
        int c = Math.max(cap, px.length * 3 / 2);
        px = new double[c];
        py = new double[c];
        pz = new double[c];
        ah = new double[c];
        w = new double[c];
        coh = new double[c];
        tphi = new double[c];
        u = new double[c];
        zmid = new double[c];
        rax = new double[c];
        sina = new double[c];
        resB = new double[c];
    }
}
