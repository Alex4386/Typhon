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
 * pressure (eq. 2.38). Where the columns carry a depth profile, c, tan φ and the extra pore pressure are those of the
 * level the base lies in, by its depth below the column's ground (P22c).
 *
 * <p>{@link #solve} takes everything the sphere cuts as one mass. {@link #split} parts it into the separate masses it
 * cuts (columns joined across a side; Scoops3D fig. 3.3), largest horizontal area first, and {@link #solveMass} solves
 * one of them, as Scoops3D's search does (sec. 3.2.1, P22b).
 *
 * <p>Only columns within the sphere's reach of the grid's highest ground ({@link FlankColumns#maxGround}) are looked at,
 * so a sphere whose centre is high above the ground costs what its cap covers, not what its radius spans.
 */
public final class Bishop3D {
    /** Bishop iteration tolerance on F (Scoops3D's default diter). */
    public static final double TOLERANCE = 1e-4;
    /** Iterations allowed to a solution that does not converge monotonically, and to any solution (Scoops3D sec. 2.3.2). */
    public static final int NON_MONOTONIC_ITERATIONS = 10, MAX_ITERATIONS = 25;
    /** Bisection steps for the point where the slip surface crosses a column side: 2⁻²⁴ of the side. */
    private static final int CROSSING_STEPS = 24;

    // per active column: base position relative to the centre, horizontal base area, weight, strength, pore
    // pressure, height of the column's middle, volume, ground slope
    private double[] px = new double[0], py = px, pz = px, ah = px, w = px, coh = px, tphi = px, u = px, zmid = px, vol = px, gx = px, gy = px;
    // per active column, per slip direction: distance to the axis, sin α, Bishop's resisting force
    private double[] rax = px, sina = px, resB = px;
    // per active column: its cell, whether it is full, its mass; the columns in mass order
    private int[] cellOf = new int[0], massOf = cellOf, order = cellOf;
    private boolean[] full = new boolean[0];
    private int n;
    /** Whether a column of the last sphere was left out for a corner the grid does not know (a NaN height) inside it. */
    private boolean truncated;

    // the masses of the last split, in order of their first column; and the order of their areas
    private int[] massStart = new int[0], massLen = massStart, rank = massStart;
    private double[] massArea = new double[0];
    private boolean[] massEdge = new boolean[0];
    private int masses;
    // the grid's cells: which column holds a cell in the current split (valid where stamp is the current generation)
    private int[] stamp = new int[0], slot = stamp;
    private int generation;

    // the current column's corners (counter-clockwise), their depth below the ground and the inside polygon
    private final double[] kx = new double[4], ky = new double[4], kd = new double[4];
    private final double[] polyX = new double[6], polyY = new double[6];
    // the current column's crossings, by side (k to k+1): which are worked out, and their distance from the inside corner
    private final double[] crossAt = new double[4];
    private int crossed;
    // corner depths over the current sphere's box
    private double[] cornerDepth = new double[0];
    private boolean[] tileOut = new boolean[0];

    // the current direction's result
    private double dirF, dirFo;
    private boolean dirConverged;

    /** Solves the surface, everything the sphere cuts as one mass: fills its result fields. */
    public void solve(FlankColumns g, TrialSurface s) {
        s.clearResult();
        collect(g, s);
        if (n == 0) return;
        for (int k = 0; k < n; k++) order[k] = k;
        solveRange(s, 0, n);
    }

    /**
     * Builds the sphere's active columns and parts them into the separate masses it cuts: columns that share a side are
     * one mass. The masses are ranked by horizontal area, largest first, ties by their first column; {@code m} below is
     * that rank. The sphere's result fields are not touched.
     *
     * @return how many masses (0 where the sphere cuts no ground)
     */
    public int split(FlankColumns g, TrialSurface s) {
        collect(g, s);
        masses = 0;
        if (n == 0) return 0;
        if (stamp.length < g.nx * g.ny) {
            stamp = new int[g.nx * g.ny];
            slot = new int[g.nx * g.ny];
            generation = 0;
        }
        if (++generation == Integer.MAX_VALUE) {
            java.util.Arrays.fill(stamp, 0);
            generation = 1;
        }
        int gen = generation, nx = g.nx, ny = g.ny;
        for (int k = 0; k < n; k++) {
            stamp[cellOf[k]] = gen;
            slot[cellOf[k]] = k;
            massOf[k] = -1;
        }
        int put = 0;
        for (int k = 0; k < n; k++) {
            if (massOf[k] >= 0) continue;
            int m = masses++;
            ensureMasses(masses);
            massStart[m] = put;
            massOf[k] = m;
            order[put++] = k;
            double area = 0;
            boolean edge = false;
            for (int q = massStart[m]; q < put; q++) {
                int c = order[q], cell = cellOf[c], i = cell % nx, j = cell / nx;
                area += ah[c];
                if (i == 0 || j == 0 || i == nx - 1 || j == ny - 1) edge = true;
                for (int d = 0; d < 4; d++) {
                    int ni = i + (d == 0 ? 1 : d == 1 ? -1 : 0), nj = j + (d == 2 ? 1 : d == 3 ? -1 : 0);
                    if (ni < 0 || nj < 0 || ni >= nx || nj >= ny) continue;
                    int nc = ni + nj * nx;
                    if (stamp[nc] != gen) continue;
                    int o = slot[nc];
                    if (massOf[o] >= 0) continue;
                    massOf[o] = m;
                    order[put++] = o;
                }
            }
            massLen[m] = put - massStart[m];
            massArea[m] = area;
            massEdge[m] = edge;
        }
        // rank by area, largest first; stable, so ties keep the order of their first column (insertion sort: few masses)
        for (int m = 0; m < masses; m++) {
            int k = m;
            while (k > 0 && massArea[rank[k - 1]] < massArea[m]) {
                rank[k] = rank[k - 1];
                k--;
            }
            rank[k] = m;
        }
        return masses;
    }

    /** Horizontal area (m²) of the {@code m}-th largest mass of the last {@link #split}. */
    public double massArea(int m) {
        return massArea[rank[m]];
    }

    /** Active columns of the {@code m}-th largest mass of the last {@link #split}. */
    public int massColumns(int m) {
        return massLen[rank[m]];
    }

    /**
     * Whether the {@code m}-th largest mass of the last {@link #split} reaches the grid's edge, or the sphere left out a
     * column the grid does not know: the mass may go on beyond what the grid holds, so Scoops3D discards it (sec. 5.3.3).
     */
    public boolean massCut(int m) {
        return massEdge[rank[m]] || truncated;
    }

    /** The grid cell ({@code i + j·nx}) of the {@code k}-th column of the {@code m}-th largest mass of the last {@link #split}. */
    public int massCell(int m, int k) {
        return cellOf[order[massStart[rank[m]] + k]];
    }

    /**
     * The volume-weighted centre of the {@code m}-th largest mass of the last {@link #split}, horizontal (m), into
     * {@code out[0..1]}.
     */
    public void massCentre(TrialSurface s, int m, double[] out) {
        int from = massStart[rank[m]], to = from + massLen[rank[m]];
        double sx = 0, sy = 0, sv = 0;
        for (int q = from; q < to; q++) {
            int c = order[q];
            sx += px[c] * vol[c];
            sy += py[c] * vol[c];
            sv += vol[c];
        }
        out[0] = s.cx + (sv > 0 ? sx / sv : 0);
        out[1] = s.cy + (sv > 0 ? sy / sv : 0);
    }

    /** Solves the {@code m}-th largest mass of the last {@link #split} of this sphere: fills the sphere's result fields. */
    public void solveMass(TrialSurface s, int m) {
        s.clearResult();
        int from = massStart[rank[m]];
        solveRange(s, from, from + massLen[rank[m]]);
    }

    /** Solves the columns {@code order[from..to)} as one mass. */
    private void solveRange(TrialSurface s, int from, int to) {
        double wt = 0, area = 0, volume = 0, r = s.radius, fallX = 0, fallY = 0, allX = 0, allY = 0;
        int partial = 0;
        for (int q = from; q < to; q++) {
            int k = order[q];
            wt += w[k];
            area += ah[k] * r / -pz[k];
            volume += vol[k];
            allX += gx[k];
            allY += gy[k];
            if (full[k]) {
                fallX += gx[k];
                fallY += gy[k];
            } else {
                partial++;
            }
        }
        s.weight = wt;
        s.area = area;
        s.volume = volume;
        s.columns = to - from;
        s.partialColumns = partial;
        // downhill: against the summed ground slope of the full columns (of all of them when none is full)
        double fall;
        if (fallX != 0 || fallY != 0) fall = Math.atan2(-fallY, -fallX);
        else if (allX != 0 || allY != 0) fall = Math.atan2(-allY, -allX);
        else fall = 0;
        s.fallDirection = fall;
        boolean found = false;
        for (int side = -s.sideDirections; side <= s.sideDirections; side++) {
            double dir = fall + side * s.sideStepRad;
            direction(s, dir, from, to);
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

    /** Builds the active columns of the surface. */
    private void collect(FlankColumns g, TrialSurface s) {
        n = 0;
        truncated = false;
        double cx = s.cx, cy = s.cy, cz = s.cz, r = s.radius, r2 = r * r, cell = g.cell;
        if (!(r > 0)) return;
        // the lower half reaches ground no higher than the grid's highest only within this distance of the centre
        double reach = r, above = cz - g.maxGround;
        if (above > 0) {
            if (above >= r) return;
            reach = Math.sqrt(r2 - above * above);
        }
        int i0 = Math.max(0, (int) Math.floor((cx - reach - g.x0) / cell)), i1 = Math.min(g.nx - 1, (int) Math.floor((cx + reach - g.x0) / cell));
        int j0 = Math.max(0, (int) Math.floor((cy - reach - g.y0) / cell)), j1 = Math.min(g.ny - 1, (int) Math.floor((cy + reach - g.y0) / cell));
        if (i1 < i0 || j1 < j0) return;
        ensure((i1 - i0 + 1) * (j1 - j0 + 1));
        // each corner's depth once: a corner is shared by four columns
        int cw = i1 - i0 + 2, ch = j1 - j0 + 2;
        if (cornerDepth.length < cw * ch) cornerDepth = new double[Math.max(cw * ch, cornerDepth.length * 3 / 2)];
        // a tile whose highest corner lies below the sphere's lowest point over it holds no corner inside: its corners
        // are outside without working them out, and its columns are passed over
        int t = FlankColumns.TILE, ti0 = i0 / t, ti1 = i1 / t, tj0 = j0 / t, tj1 = j1 / t, tw = ti1 - ti0 + 1;
        if (tileOut.length < tw * (tj1 - tj0 + 1)) tileOut = new boolean[Math.max(tw * (tj1 - tj0 + 1), tileOut.length * 3 / 2)];
        for (int tj = tj0; tj <= tj1; tj++) {
            for (int ti = ti0; ti <= ti1; ti++) {
                double ax = g.x0 + ti * t * cell, bx = g.x0 + Math.min(g.nx, (ti + 1) * t) * cell;
                double ay = g.y0 + tj * t * cell, by = g.y0 + Math.min(g.ny, (tj + 1) * t) * cell;
                double dx = Math.max(0, Math.max(ax - cx, cx - bx)), dy = Math.max(0, Math.max(ay - cy, cy - by)), h2 = r2 - dx * dx - dy * dy;
                tileOut[ti - ti0 + (tj - tj0) * tw] = !(h2 > 0) || g.tileMax[ti + tj * g.tilesX] <= cz - Math.sqrt(h2);
            }
        }
        for (int cj = 0; cj < ch; cj++) {
            int j = j0 + cj;
            for (int ci = 0; ci < cw; ci++) {
                int i = i0 + ci;
                // a corner is in up to four tiles; it is outside if any of them is wholly outside
                int tl = (Math.min(i, i1) / t) - ti0, tr = (Math.max(i - 1, i0) / t) - ti0;
                int tb = (Math.min(j, j1) / t) - tj0, tt = (Math.max(j - 1, j0) / t) - tj0;
                if (tileOut[tl + tb * tw] || tileOut[tr + tb * tw] || tileOut[tl + tt * tw] || tileOut[tr + tt * tw]) {
                    cornerDepth[ci + cj * cw] = -1;
                    continue;
                }
                double gz = g.cornerHeight(i, j);
                cornerDepth[ci + cj * cw] = Double.isNaN(gz) ? Double.NaN : depth(g.x0 + i * cell, g.y0 + j * cell, gz, cx, cy, cz, r2);
            }
        }
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                if (tileOut[i / t - ti0 + (j / t - tj0) * tw]) continue;
                int inMask = 0, inCount = 0;
                boolean bad = false;
                crossed = 0;
                for (int k = 0; k < 4; k++) {
                    int ci = i + ((k == 1 || k == 2) ? 1 : 0), cj = j + (k >= 2 ? 1 : 0);
                    double d = cornerDepth[ci - i0 + (cj - j0) * cw];
                    if (Double.isNaN(d)) bad = true;
                    kx[k] = g.x0 + ci * cell;
                    ky[k] = g.y0 + cj * cell;
                    kd[k] = d;
                    if (d > 0) {
                        inMask |= 1 << k;
                        inCount++;
                    }
                }
                if (bad) {
                    if (inCount > 0) truncated = true;
                    continue;
                }
                if (inCount < 2 || inMask == 0b0101 || inMask == 0b1010) continue;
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
                } else {
                    // two corners a, b = a+1 inside; the sides through them are a–(a−1) and b–(b+1)
                    int a = (inMask == 0b1001) ? 3 : Integer.numberOfTrailingZeros(inMask), b = (a + 1) & 3;
                    double l0 = crossing(g, a, (a + 3) & 3, cx, cy, cz, r2), l2 = crossing(g, b, (b + 1) & 3, cx, cy, cz, r2);
                    double s0 = 0.5 * kd[a] * l0, s2 = 0.5 * kd[b] * l2, s1 = 0.25 * (kd[a] + kd[b]) * 0.5 * (l0 + l2);
                    vol = cell / 6 * (s0 + 4 * s1 + s2);
                }
                double area, bx, by;
                if (inCount == 4) {
                    area = cell * cell;
                    bx = kx[0] + cell / 2;
                    by = ky[0] + cell / 2;
                } else {
                    // the inside part's outline: inside corners and the crossings between them, in order, about the centre
                    int m = 0;
                    for (int k = 0; k < 4; k++) {
                        int k1 = (k + 1) & 3;
                        boolean in = kd[k] > 0, in1 = kd[k1] > 0;
                        if (in) {
                            polyX[m] = kx[k] - cx;
                            polyY[m++] = ky[k] - cy;
                        }
                        if (in != in1) {
                            int from = in ? k : k1, to = in ? k1 : k;
                            double f = crossing(g, from, to, cx, cy, cz, r2) / cell;
                            polyX[m] = kx[from] + (kx[to] - kx[from]) * f - cx;
                            polyY[m++] = ky[from] + (ky[to] - ky[from]) * f - cy;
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
                    area = Math.abs(a2) / 2;
                    if (!(area > 0)) continue;
                    bx = cx + sx / (3 * a2);
                    by = cy + sy / (3 * a2);
                }
                if (!(vol > 0)) continue;
                double dx = bx - cx, dy = by - cy, h2 = r2 - dx * dx - dy * dy;
                double dz = -Math.sqrt(Math.max(h2, 1e-18 * r2));
                int c = i + j * g.nx;
                double gamma = g.unitWeight[c], zBase = cz + dz;
                px[n] = dx;
                py[n] = dy;
                pz[n] = dz;
                ah[n] = area;
                w[n] = gamma * vol;
                double pz0 = g.piezometric[c], extra;
                if (g.levels > 0) {
                    int at = c * g.levels + g.level(g.ground[c] - zBase);
                    coh[n] = g.levelCohesion[at];
                    tphi[n] = g.levelTanPhi[at];
                    extra = g.levelExtraPore[at];
                } else {
                    coh[n] = g.cohesion[c];
                    tphi[n] = g.tanPhi[c];
                    extra = g.extraPore[c];
                }
                u[n] = (pz0 > zBase ? FlankColumns.WATER_UNIT_WEIGHT * (pz0 - zBase) : 0) + extra;
                zmid[n] = zBase + 0.5 * vol / area;
                gx[n] = (g.cornerHeight(i + 1, j) + g.cornerHeight(i + 1, j + 1) - g.cornerHeight(i, j) - g.cornerHeight(i, j + 1)) / (2 * cell);
                gy[n] = (g.cornerHeight(i, j + 1) + g.cornerHeight(i + 1, j + 1) - g.cornerHeight(i, j) - g.cornerHeight(i + 1, j)) / (2 * cell);
                full[n] = inCount == 4;
                this.vol[n] = vol;
                cellOf[n] = c;
                n++;
            }
        }
    }

    /** Depth of the slip surface below the ground at a point (m); negative where the point is outside the sphere's reach. */
    private static double depth(double x, double y, double ground, double cx, double cy, double cz, double r2) {
        double dx = x - cx, dy = y - cy, h2 = r2 - dx * dx - dy * dy;
        if (!(h2 > 0)) return -1;
        return ground - (cz - Math.sqrt(h2));
    }

    /** Distance (m) from corner {@code from} (inside) along the side to corner {@code to} (outside) where the slip surface meets the ground. */
    private double crossing(FlankColumns g, int from, int to, double cx, double cy, double cz, double r2) {
        int side = to == ((from + 1) & 3) ? from : to;
        if ((crossed & (1 << side)) != 0) return crossAt[side];
        double at = crossingOnce(g, from, to, cx, cy, cz, r2);
        crossed |= 1 << side;
        crossAt[side] = at;
        return at;
    }

    private double crossingOnce(FlankColumns g, int from, int to, double cx, double cy, double cz, double r2) {
        double gFrom = cornerGround(g, from), gTo = cornerGround(g, to);
        if (cz >= gFrom && cz >= gTo) {
            // the ground below the centre all along the side: the lower half meets it where
            // r² − |p − c|² = (cz − G)², a quadratic in t with one root in (0, 1]
            double d0x = kx[from] - cx, d0y = ky[from] - cy, ex = kx[to] - kx[from], ey = ky[to] - ky[from], q0 = cz - gFrom, q1 = gTo - gFrom;
            double a = ex * ex + ey * ey + q1 * q1, b = 2 * (q0 * q1 - d0x * ex - d0y * ey), c0 = r2 - d0x * d0x - d0y * d0y - q0 * q0;
            double t = (b + Math.sqrt(Math.max(0, b * b + 4 * a * c0))) / (2 * a);
            return Math.clamp(t, 0, 1) * g.cell;
        }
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

    /** F of the columns {@code order[from..to)} in one slip direction (radians): sets dirF, dirFo and dirConverged. */
    private void direction(TrialSurface s, double dir, int from, int to) {
        double ux = Math.cos(dir), uy = Math.sin(dir), r = s.radius, k = s.kEq, cz = s.cz;
        double drive = 0, resistO = 0;
        double worstCosE = 2, betaSin = 0, betaTan = 0;
        for (int q = from; q < to; q++) {
            int c = order[q];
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
            for (int q = from; q < to; q++) {
                int c = order[q];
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
        vol = new double[c];
        gx = new double[c];
        gy = new double[c];
        cellOf = new int[c];
        massOf = new int[c];
        order = new int[c];
        full = new boolean[c];
    }

    private void ensureMasses(int cap) {
        if (massStart.length >= cap) return;
        int c = Math.max(Math.max(cap, 16), massStart.length * 2);
        massStart = java.util.Arrays.copyOf(massStart, c);
        massLen = java.util.Arrays.copyOf(massLen, c);
        rank = java.util.Arrays.copyOf(rank, c);
        massArea = java.util.Arrays.copyOf(massArea, c);
        massEdge = java.util.Arrays.copyOf(massEdge, c);
    }
}
