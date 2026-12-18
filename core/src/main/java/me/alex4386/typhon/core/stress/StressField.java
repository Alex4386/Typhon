package me.alex4386.typhon.core.stress;

import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.plumbing.Deformation;

import java.util.ArrayList;
import java.util.List;

/**
 * The stress in the crust around a volcano, as a sum of closed-form terms (design, "Fracture comes
 * from stress"). Pure: it reads nothing from the world; its owner gives it the crust, the surface,
 * the bodies and the pore pressure, and changes them when they change.
 *
 * <p>The tensor is on east, north and up axes, in Pa, <b>tension positive</b> ({@link StressTensor}).
 * Points are given as block x and z and an elevation in metres over the datum. The terms:
 *
 * <ul>
 *   <li><b>Lithostatic.</b> The weight of the crust column from the reference surface down, on all
 *   three axes alike (Heim's rule, as Pinel &amp; Jaupart 2003 use it). Flagged: the uniaxial-strain
 *   value ν/(1 − ν) σ_v would put the whole crust past Byerlee friction a few km down.</li>
 *   <li><b>Topography.</b> The reference surface is the area-weighted mean surface of the given cells;
 *   each cell that stands above it presses on the half-space with ρ g (h − h_ref) over its area, one
 *   that lies below it pulls. Each is a Boussinesq point load (Johnson 1985, ch. 3), split 4 × 4 within
 *   two of its own sides of the point (Pinel &amp; Jaupart 2000 for the effect on dikes). The cells are
 *   the 16-block cells ({@link Deformation}'s) of a square patch around the site, and around it
 *   {@link #RING_CELLS rings} of coarser cells that double the half-width each ({@link #rings}).</li>
 *   <li><b>Reservoirs.</b> A centre of dilatation in the half-space (Mindlin &amp; Cheng 1950) of
 *   strength a³ ΔP / 4μ, which is Lamé's field of a pressurised sphere near it and Mogi's at the
 *   surface. Inside the sphere, the magma's pressure.</li>
 *   <li><b>Dikes and sills.</b> Okada's (1992) rectangular tensile dislocation ({@link Okada92}). A sill
 *   is the square of its area (flagged; Sneddon's 1946 penny-shaped crack is the alternative).</li>
 *   <li><b>Regional.</b> The horizontal stress along {@code stress azimuth} is more compressive by
 *   {@code stress.regionalDifferential} than the others (a boundary condition, flagged).</li>
 * </ul>
 *
 * <p>The edifice above the reference surface is not part of the half-space: there the stress is the
 * weight of the rock above the point, on all axes, and the bodies are seen from the reference surface
 * (flagged). Pore pressure is not in the tensor: it is in {@link Sample#porePa}, and {@link Failure}
 * takes it off the normal stress.
 */
public final class StressField {
    static final double GRAVITY = CrustColumn.GRAVITY;
    static final int CELL_BLOCKS = 1 << Deformation.CELL_SHIFT;
    /** Loads nearer than this many of their sides, horizontally and in depth, are split into SPLIT × SPLIT. */
    static final int NEAR_CELLS = 2, SPLIT = 4;

    /**
     * Share of the topographic load's stress at a body that relief outside the patch may leave out. A
     * uniform load q outside a circle of radius R gives at depth d under its centre σ_zz = q d³/(R² + d²)^(3/2)
     * (Boussinesq's circular load, Johnson 1985 §3.4: under a disc it is q [1 − d³/(R² + d²)^(3/2)]), so the
     * share left out is (1 + (R/d)²)^(−3/2), and R = d √(share^(−2/3) − 1): 2.52 d at 5 %. Flagged in the
     * design's table (2.12): a choice, below the spread of the crust's density and of Heim's rule.
     */
    public static final double NEGLECTED_LOAD_SHARE = 0.05;
    /** R / d of {@link #NEGLECTED_LOAD_SHARE}. */
    public static final double PATCH_PER_DEPTH = Math.sqrt(Math.pow(NEGLECTED_LOAD_SHARE, -2.0 / 3) - 1);
    /**
     * A ring k (from 1) runs from half-width H·2^(k−1) to H·2^k around the inner patch of half-width H
     * (16-block cells), in cells of a quarter of its inner half-width, 16 × 16 of them less the 8 × 8 inside:
     * 192 a ring. A point load for a cell of side L at distance R is off by the second moment of the
     * cell, about (L/R)² of its own term: at most 6 %, at the ring's inner edge.
     */
    public static final int RING_CELLS = 16, RING_INNER = 8;

    private final CrustColumn crust;
    private final double mu, nu, lambda, alpha, metresPerBlock;
    private int cellX0, cellZ0, width, length;
    private double[] surfaceM = new double[0], loadN = new double[0];
    /** Rings around the inner patch: count, then RING_CELLS² entries a ring (inner ones NaN and 0). */
    private int rings, halfCells;
    private double[] ringSurfaceM = new double[0], ringLoadN = new double[0];
    private double referenceM;
    private double azimuthRad, differentialPa;
    /** (√(1 + μ_r²) + μ_r)² of the sliding friction: the most σ1′/σ3′ the ground holds of the regional term. */
    private double heldRatio = Double.POSITIVE_INFINITY;
    private PorePressure.Source pore = PorePressure.Source.DRY;
    private final List<Source> sources = new ArrayList<>();

    /** What {@link #at} gives: the total stress, the pore pressure, and the direction away from the largest source. */
    public static final class Sample {
        public final StressTensor stress = new StressTensor();
        public double porePa;
        /**
         * Horizontal unit vector (east, north) away from the source whose term is largest here; 0, 0 where
         * none is. It orders tied principal stresses ({@link Failure#resolveTies}), nothing else.
         */
        public double awayE, awayN;
    }

    /**
     * @param crust the crust column of the site; its densities load the half-space
     * @param shearModulusPa {@code rock.shearModulus}
     * @param poisson {@code rock.poissonRatio}
     * @param metresPerBlock the horizontal scale
     */
    public StressField(CrustColumn crust, double shearModulusPa, double poisson, double metresPerBlock) {
        this.crust = crust;
        this.mu = shearModulusPa;
        this.nu = poisson;
        this.lambda = 2 * mu * nu / (1 - 2 * nu);
        this.alpha = 1 / (2 * (1 - nu));
        this.metresPerBlock = metresPerBlock;
        this.referenceM = crust.surfaceM();
    }

    /** Elevation of the reference surface (m): the mean of the given cells, else the crust column's top. */
    public double referenceSurfaceM() {
        return referenceM;
    }

    /**
     * The ground surface over 16-block cells, row by row from cell ({@code cellX0}, {@code cellZ0}),
     * {@code width} cells along x; NaN where it is not known (no load there). Sets the reference surface.
     */
    public void surface(int cellX0, int cellZ0, int width, int length, double[] surfaceM) {
        surface(cellX0, cellZ0, width, length, surfaceM, 0, new double[0]);
    }

    /**
     * As {@link #surface(int, int, int, int, double[])}, with {@code rings} rings of coarser cells around
     * a square patch whose half-width is a multiple of 4 cells: {@code ringSurfaceM} has RING_CELLS²
     * entries a ring, row by row from the ring's corner of least x and z ({@link #ringCell}); the entries
     * inside the ring are not read.
     */
    public void surface(int cellX0, int cellZ0, int width, int length, double[] surfaceM, int rings, double[] ringSurfaceM) {
        if (surfaceM.length != width * length) throw new IllegalArgumentException("one surface elevation per cell");
        if (rings > 0 && (width != length || width % 8 != 0)) throw new IllegalArgumentException("rings need a square patch of 8n cells");
        if (ringSurfaceM.length != rings * RING_CELLS * RING_CELLS) throw new IllegalArgumentException("one surface elevation per ring cell");
        this.cellX0 = cellX0;
        this.cellZ0 = cellZ0;
        this.width = width;
        this.length = length;
        this.surfaceM = surfaceM.clone();
        this.rings = rings;
        this.halfCells = width / 2;
        this.ringSurfaceM = ringSurfaceM.clone();
        double cell = CELL_BLOCKS * metresPerBlock, sum = 0, weight = 0;
        for (double h : surfaceM) {
            if (!Double.isFinite(h)) continue;
            sum += h * cell * cell;
            weight += cell * cell;
        }
        for (int i = 0; i < this.ringSurfaceM.length; i++) {
            if (inner(i)) this.ringSurfaceM[i] = Double.NaN;
            double h = this.ringSurfaceM[i], a = ringAreaM2(i / (RING_CELLS * RING_CELLS) + 1);
            if (!Double.isFinite(h)) continue;
            sum += h * a;
            weight += a;
        }
        referenceM = weight == 0 ? crust.surfaceM() : sum / weight;
        loadN = new double[surfaceM.length];
        for (int i = 0; i < surfaceM.length; i++) loadN[i] = load(surfaceM[i], cell * cell);
        ringLoadN = new double[this.ringSurfaceM.length];
        for (int i = 0; i < ringLoadN.length; i++) ringLoadN[i] = load(this.ringSurfaceM[i], ringAreaM2(i / (RING_CELLS * RING_CELLS) + 1));
    }

    private double load(double h, double areaM2) {
        return Double.isFinite(h) ? crust.densityAt(h) * GRAVITY * (h - referenceM) * areaM2 : 0;
    }

    private static boolean inner(int index) {
        int a = index % RING_CELLS, b = (index / RING_CELLS) % RING_CELLS, lo = (RING_CELLS - RING_INNER) / 2, hi = lo + RING_INNER;
        return a >= lo && a < hi && b >= lo && b < hi;
    }

    /** Side of a ring's cells, in 16-block cells, around an inner patch of {@code halfCells}. */
    public static int ringSide(int halfCells, int ring) {
        return (halfCells << (ring - 1)) / 4;
    }

    private double ringAreaM2(int ring) {
        double side = ringSide(halfCells, ring) * CELL_BLOCKS * metresPerBlock;
        return side * side;
    }

    /**
     * The 16-block cell that stands for ring cell {@code index} (0..RING_CELLS² − 1) of a ring around the
     * square patch from cell ({@code cellX0}, {@code cellZ0}) of half-width {@code halfCells}: the one at
     * its middle, whose ground is its ground (one sample a cell, flagged). {x, z}, or null inside the ring.
     */
    public static int[] ringCell(int cellX0, int cellZ0, int halfCells, int ring, int index) {
        if (inner(index)) return null;
        int side = ringSide(halfCells, ring), half = halfCells << ring;
        int x0 = cellX0 + halfCells - half, z0 = cellZ0 + halfCells - half;
        return new int[] {x0 + (index % RING_CELLS) * side + side / 2, z0 + (index / RING_CELLS) * side + side / 2};
    }

    /** Rings that make the half-width of a patch of {@code halfCells} at least {@code halfWidthM} (m). */
    public static int ringsFor(double halfWidthM, int halfCells, double metresPerBlock) {
        double inner = halfCells * CELL_BLOCKS * metresPerBlock;
        if (!(halfWidthM > inner) || halfCells <= 0) return 0;
        return (int) Math.ceil(Math.log(halfWidthM / inner) / Math.log(2) - 1e-12);
    }

    /** The ring entry holding 16-block cell (i, j), or −1 outside the rings and inside the inner patch. */
    private int ringIndex(int i, int j) {
        if (rings == 0) return -1;
        int ci = cellX0 + halfCells, cj = cellZ0 + halfCells, di = i - ci, dj = j - cj;
        int reach = Math.max(di < 0 ? -di - 1 : di, dj < 0 ? -dj - 1 : dj);
        if (reach < halfCells) return -1;
        int ring = 32 - Integer.numberOfLeadingZeros(reach / halfCells);
        if (ring > rings) return -1;
        int side = ringSide(halfCells, ring), half = halfCells << ring;
        int a = Math.floorDiv(di + half, side), b = Math.floorDiv(dj + half, side);
        return (ring - 1) * RING_CELLS * RING_CELLS + b * RING_CELLS + a;
    }

    /** Half-width of the loaded patch (m) around its middle. */
    public double patchHalfWidthM() {
        return ((long) halfCells << rings) * CELL_BLOCKS * metresPerBlock;
    }

    /** Point loads the topography term sums at every point. */
    public int loadCells() {
        return width * length + rings * (RING_CELLS * RING_CELLS - RING_INNER * RING_INNER);
    }

    /**
     * The regional term: the horizontal stress along {@code azimuthRad} (from +x towards +z) is more
     * compressive by {@code differentialPa}, as far as the ground holds it. Near the surface the
     * effective load is small and the ground cannot carry a differential stress larger than friction on
     * its planes allows: it slid long ago until the shear on them fell to sliding friction (the
     * "frictional equilibrium" the borehole stresses show: Townend 2003, eq. 3.7 after Jaeger &amp; Cook). So at each point the
     * term is at most (q − 1) σ3′, q = (√(1 + μ_r²) + μ_r)², σ3′ the effective lithostatic stress there.
     *
     * @param slidingFriction {@code stress.residualFriction}: what the ground's own slips leave on a plane
     */
    public void regional(double azimuthRad, double differentialPa, double slidingFriction) {
        this.azimuthRad = azimuthRad;
        this.differentialPa = differentialPa;
        double r = Math.sqrt(1 + slidingFriction * slidingFriction) + slidingFriction;
        this.heldRatio = r * r;
    }

    public void pore(PorePressure.Source pore) {
        this.pore = pore == null ? PorePressure.Source.DRY : pore;
    }

    /** The pore pressure at block x, z and an elevation (Pa). */
    public double porePa(double x, double elevationM, double z) {
        return pore.pressurePa(x, elevationM, z);
    }

    public void clearSources() {
        sources.clear();
    }

    /**
     * A pressurised body as a sphere.
     *
     * @param x block coordinates of its centre; {@code elevationM} in m over the datum
     * @param overpressurePa its pressure above the lithostatic; negative while it is drawn down
     */
    public void reservoir(double x, double elevationM, double z, double radiusM, double overpressurePa) {
        sources.add(new Sphere(x * metresPerBlock, -z * metresPerBlock, elevationM, radiusM, overpressurePa));
    }

    /**
     * A vertical dike: a rectangle centred on block (x, z) along {@code strikeRad} (from +x towards +z),
     * from {@code bottomM} to {@code topM} (elevations), open by {@code openingM}.
     */
    public void dike(double x, double z, double strikeRad, double lengthM, double bottomM, double topM, double openingM) {
        sheet(x, z, strikeRad, Math.PI / 2, lengthM, bottomM, topM - bottomM, openingM);
    }

    /** A horizontal sill of radius {@code radiusM} at {@code elevationM}: the square of the same area (flagged). */
    public void sill(double x, double elevationM, double z, double radiusM, double thicknessM) {
        double side = radiusM * Math.sqrt(Math.PI);
        sources.add(new Rectangle(x * metresPerBlock, -z * metresPerBlock, 0, 0, -side / 2, side / 2, -side / 2, side / 2,
                elevationM, thicknessM));
    }

    /**
     * A rectangular sheet: its lower edge, {@code lengthM} long and centred on block (x, z) at
     * {@code bottomM}, along {@code strikeRad}; it rises {@code widthM} along its dip, towards the left
     * of the strike seen from above (Okada's +y).
     */
    public void sheet(double x, double z, double strikeRad, double dipRad, double lengthM, double bottomM, double widthM, double openingM) {
        sources.add(new Rectangle(x * metresPerBlock, -z * metresPerBlock, strikeRad, dipRad, -lengthM / 2, lengthM / 2, 0, widthM,
                bottomM, openingM));
    }

    /**
     * A rectangular sheet in Okada's frame: reference point at block (x, z) and {@code referenceM}
     * (elevation), x along {@code strikeRad}, from {@code l1} to {@code l2} along strike and from
     * {@code w1} to {@code w2} up dip (towards the left of the strike), open by {@code openingM}.
     */
    public void rectangle(double x, double z, double strikeRad, double dipRad, double l1, double l2, double w1, double w2, double referenceM,
                          double openingM) {
        sources.add(new Rectangle(x * metresPerBlock, -z * metresPerBlock, strikeRad, dipRad, l1, l2, w1, w2, referenceM, openingM));
    }

    /**
     * The ground of the 16-block cell holding block (x, z) is now at {@code elevationM} (lava frozen on
     * it, ground removed): its load follows. The reference surface stays where it is.
     *
     * @return the change of the cell's load (N); 0 outside the surface patch or where nothing changed
     */
    public double surfaceCell(double x, double z, double elevationM) {
        if (!Double.isFinite(elevationM)) return 0;
        int ci = (int) Math.floor(x / CELL_BLOCKS), cj = (int) Math.floor(z / CELL_BLOCKS), i = ci - cellX0, j = cj - cellZ0;
        if (i < 0 || j < 0 || i >= width || j >= length) {
            // a ring cell follows the 16-block cell that stands for it
            int r = ringIndex(ci, cj);
            if (r < 0) return 0;
            int ring = r / (RING_CELLS * RING_CELLS) + 1;
            int[] at = ringCell(cellX0, cellZ0, halfCells, ring, r % (RING_CELLS * RING_CELLS));
            if (at == null || at[0] != ci || at[1] != cj) return 0;
            double load = load(elevationM, ringAreaM2(ring)), change = load - ringLoadN[r];
            ringSurfaceM[r] = elevationM;
            ringLoadN[r] = load;
            return change;
        }
        int c = j * width + i;
        double cell = CELL_BLOCKS * metresPerBlock;
        double load = load(elevationM, cell * cell), change = load - loadN[c];
        surfaceM[c] = elevationM;
        loadN[c] = load;
        return change;
    }

    public StressTensor at(double x, double elevationM, double z) {
        Sample s = new Sample();
        at(x, elevationM, z, s);
        return s.stress;
    }

    /** The stress, pore pressure and direction away from the largest source at block x, z and an elevation in m. */
    public void at(double x, double elevationM, double z, Sample out) {
        at(x, elevationM, z, out, -1);
    }

    /** As {@link #at(double, double, double, Sample)}, without the body added as the {@code skip}-th (from 0; −1 for none). */
    public void at(double x, double elevationM, double z, Sample out, int skip) {
        StressTensor s = out.stress.clear();
        double e = x * metresPerBlock, n = -z * metresPerBlock;
        double load = lithostaticPa(x, elevationM, z);
        s.addIsotropic(-load);
        if (elevationM < referenceM) topography(e, n, referenceM - elevationM, s);
        out.porePa = pore.pressurePa(x, elevationM, z);
        if (differentialPa != 0) {
            // what the ground holds of it: frictional equilibrium on planes at sliding friction (see regional),
            // on the whole rock column over the point (below the reference surface the ground above it is not in load)
            double over = overburdenPa(x, elevationM, z, load);
            double held = Math.min(differentialPa, Math.max(0, (heldRatio - 1) * (over - out.porePa)));
            // the azimuth runs from +x towards +z: east and −north
            double he = Math.cos(azimuthRad), hn = -Math.sin(azimuthRad);
            s.ee -= held * he * he;
            s.nn -= held * hn * hn;
            s.en -= held * he * hn;
        }
        double up = Math.min(0, elevationM - referenceM);
        StressTensor term = new StressTensor();
        double largest = 0, awayE = 0, awayN = 0;
        double[] away = new double[2];
        for (int i = 0; i < sources.size(); i++) {
            if (i == skip) continue;
            Source source = sources.get(i);
            term.clear();
            away[0] = away[1] = 0;
            if (!source.add(this, e, n, up, term, away)) continue;
            s.add(term);
            double size = term.deviatoricNorm();
            if (size > largest) {
                largest = size;
                awayE = away[0];
                awayN = away[1];
            }
        }
        out.awayE = awayE;
        out.awayN = awayN;
    }

    /**
     * The isotropic part of {@link #at} at a point (Pa, compression positive): the weight of the crust
     * from the reference surface down, or within the edifice the weight of the rock above the point. A
     * fluid at this pressure plus its overpressure is what {@link Failure} and a dike's path compare.
     */
    public double lithostaticPa(double x, double elevationM, double z) {
        if (elevationM < referenceM) return lithostaticPa(elevationM);
        double local = surfaceAt(x, z);
        return crust.densityAt(local) * GRAVITY * Math.max(0, local - elevationM);
    }

    /**
     * The weight of the rock over a point, from the local surface down (Pa). Below the reference
     * surface {@code load} ({@link #lithostaticPa(double, double, double)}) counts only the crust from
     * the reference surface down, as the topography term carries the rest; this adds the column of the
     * cell between the reference and its own surface (less where the cell stands below the reference),
     * so it is continuous across the reference surface.
     */
    private double overburdenPa(double x, double elevationM, double z, double load) {
        if (elevationM >= referenceM) return load;
        double local = surfaceAt(x, z);
        return Math.max(0, load + crust.densityAt(local) * GRAVITY * (local - referenceM));
    }

    /** Weight of the crust from the reference surface down to an elevation (Pa); the top layer's density above the column's top. */
    double lithostaticPa(double elevationM) {
        if (elevationM >= referenceM) return 0;
        double top = crust.surfaceM();
        return crust.pressurePa(elevationM) - crust.pressurePa(referenceM)
                + crust.densityAt(top) * GRAVITY * Math.max(0, referenceM - Math.max(elevationM, top));
    }

    private double surfaceAt(double x, double z) {
        int ci = (int) Math.floor(x / CELL_BLOCKS), cj = (int) Math.floor(z / CELL_BLOCKS), i = ci - cellX0, j = cj - cellZ0;
        double h;
        if (i < 0 || j < 0 || i >= width || j >= length) {
            int r = ringIndex(ci, cj);
            h = r < 0 ? referenceM : ringSurfaceM[r];
        } else {
            h = surfaceM[j * width + i];
        }
        return Double.isFinite(h) ? h : referenceM;
    }

    private void topography(double e, double n, double depth, StressTensor out) {
        if (loadN.length == 0) return;
        double side = CELL_BLOCKS * metresPerBlock;
        for (int j = 0; j < length; j++) {
            for (int i = 0; i < width; i++) {
                double f = loadN[j * width + i];
                if (f == 0) continue;
                double ce = ((cellX0 + i) * CELL_BLOCKS + CELL_BLOCKS / 2.0) * metresPerBlock;
                double cn = -((cellZ0 + j) * CELL_BLOCKS + CELL_BLOCKS / 2.0) * metresPerBlock;
                pointLoad(e - ce, n - cn, depth, side, f, out);
            }
        }
        for (int r = 0; r < ringLoadN.length; r++) {
            double f = ringLoadN[r];
            if (f == 0) continue;
            int ring = r / (RING_CELLS * RING_CELLS) + 1, cells = ringSide(halfCells, ring);
            int[] at = ringCell(cellX0, cellZ0, halfCells, ring, r % (RING_CELLS * RING_CELLS));
            // the middle of the ring cell: its standing 16-block cell's corner (cells is even)
            double ce = (at[0] - cells / 2 + cells / 2.0) * CELL_BLOCKS * metresPerBlock;
            double cn = -(at[1] - cells / 2 + cells / 2.0) * CELL_BLOCKS * metresPerBlock;
            pointLoad(e - ce, n - cn, depth, cells * side, f, out);
        }
    }

    /** A cell's load f (N) of side {@code side} (m) at horizontal offset (de, dn) and depth: one point, or 4 × 4 when near. */
    private void pointLoad(double de, double dn, double depth, double side, double f, StressTensor out) {
        double sub = side / SPLIT, near = NEAR_CELLS * side;
        // a point load stands for a spread one: nearer than half its spacing the spread matters (numerical floor)
        double zeta = Math.max(depth, sub / 2);
        if (de * de + dn * dn < near * near && depth < near) {
            for (int b = 0; b < SPLIT; b++)
                for (int a = 0; a < SPLIT; a++)
                    HalfSpace.pointLoad(de - (a + 0.5 - SPLIT / 2.0) * sub, dn - (b + 0.5 - SPLIT / 2.0) * sub, zeta, f / (SPLIT * SPLIT), nu, out);
        } else {
            HalfSpace.pointLoad(de, dn, Math.max(depth, CELL_BLOCKS * metresPerBlock / SPLIT / 2), f, nu, out);
        }
    }

    /** Hooke's law on a displacement gradient (grad[3i + j] = ∂u_i/∂x_j), into {@code out} on the same axes. */
    void hooke(double[] g, StressTensor out) {
        double trace = g[0] + g[4] + g[8];
        out.ee = lambda * trace + 2 * mu * g[0];
        out.nn = lambda * trace + 2 * mu * g[4];
        out.uu = lambda * trace + 2 * mu * g[8];
        out.en = mu * (g[1] + g[3]);
        out.eu = mu * (g[2] + g[6]);
        out.nu = mu * (g[5] + g[7]);
    }

    private abstract static class Source {
        /** Adds its stress at (e, n) m and {@code up} ≤ 0 m from the reference surface; the direction away from it into {@code away}. False: no term. */
        abstract boolean add(StressField f, double e, double n, double up, StressTensor out, double[] away);

        /** The unit of (de, dn), or 0, 0. */
        static void away(double de, double dn, double[] away) {
            double h = Math.hypot(de, dn);
            if (h == 0) return;
            away[0] = de / h;
            away[1] = dn / h;
        }
    }

    private static final class Sphere extends Source {
        final double e, n, elevationM, radiusM, overpressurePa;

        Sphere(double e, double n, double elevationM, double radiusM, double overpressurePa) {
            this.e = e;
            this.n = n;
            this.elevationM = elevationM;
            this.radiusM = radiusM;
            this.overpressurePa = overpressurePa;
        }

        @Override
        boolean add(StressField f, double pe, double pn, double up, StressTensor out, double[] away) {
            double c = f.referenceM - elevationM;
            if (!(c > 0) || overpressurePa == 0) return false;
            double de = pe - e, dn = pn - n, dz = up + c;
            if (de * de + dn * dn + dz * dz < radiusM * radiusM) {
                out.addIsotropic(-overpressurePa);
                return true;
            }
            double[] u = new double[3], g = new double[9];
            HalfSpace.dilatation(de, dn, up, c, radiusM * radiusM * radiusM * overpressurePa / (4 * f.mu), f.nu, u, g);
            f.hooke(g, out);
            away(de, dn, away);
            return true;
        }
    }

    private static final class Rectangle extends Source {
        final double e, n, strikeRad, dipRad, l1, l2, w1, w2, bottomM, openingM, se, sn;

        Rectangle(double e, double n, double strikeRad, double dipRad, double l1, double l2, double w1, double w2, double bottomM,
                  double openingM) {
            this.e = e;
            this.n = n;
            this.strikeRad = strikeRad;
            this.dipRad = dipRad;
            this.l1 = l1;
            this.l2 = l2;
            this.w1 = w1;
            this.w2 = w2;
            this.bottomM = bottomM;
            this.openingM = openingM;
            this.se = Math.cos(strikeRad);
            this.sn = -Math.sin(strikeRad);
        }

        @Override
        boolean add(StressField f, double pe, double pn, double up, StressTensor out, double[] away) {
            double c = f.referenceM - bottomM, sd = Math.sin(dipRad), cd = Math.cos(dipRad);
            if (!(c > 0) || openingM == 0) return false;
            // the part above the reference surface is not in the half-space: the sheet ends at it
            double top = w2;
            if (sd > 0 && c - w2 * sd < 0) top = c / sd;
            if (!(top > w1)) return false;
            double de = pe - e, dn = pn - n;
            // local axes: x along strike, y = up × strike
            double x = de * se + dn * sn, y = -de * sn + dn * se;
            double[] u = new double[3], g = new double[9];
            Okada92.tensile(x, y, up, c, dipRad, l1, l2, w1, top, openingM, f.alpha, u, g);
            StressTensor local = new StressTensor();
            f.hooke(g, local);
            // rotate to east, north, up: columns of Q are the local axes
            double[][] q = {{se, -sn, 0}, {sn, se, 0}, {0, 0, 1}};
            double[][] r = new double[3][3];
            for (int i = 0; i < 3; i++)
                for (int j = 0; j < 3; j++) {
                    double sum = 0;
                    for (int a = 0; a < 3; a++)
                        for (int b = 0; b < 3; b++) sum += q[i][a] * local.get(a, b) * q[j][b];
                    r[i][j] = sum;
                }
            out.ee = r[0][0];
            out.nn = r[1][1];
            out.uu = r[2][2];
            out.en = r[0][1];
            out.eu = r[0][2];
            out.nu = r[1][2];
            // away from the nearest point of the sheet's map view
            double nx = Math.max(l1, Math.min(l2, x)), ny = Math.max(Math.min(w1 * cd, top * cd), Math.min(Math.max(w1 * cd, top * cd), y));
            double ox = x - nx, oy = y - ny;
            away(ox * se - oy * sn, ox * sn + oy * se, away);
            return true;
        }
    }
}
