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
 *   <li><b>Topography.</b> The reference surface is the mean surface of the given cells; each 16-block
 *   cell ({@link Deformation}'s) that stands above it presses on the half-space with ρ g (h − h_ref),
 *   one that lies below it pulls. Each is a Boussinesq point load (Johnson 1985, ch. 3), split 4 × 4
 *   within two cells of the point (Pinel &amp; Jaupart 2000 for the effect on dikes).</li>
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
    /** Loads nearer than this many cells, horizontally and in depth, are split into SPLIT × SPLIT. */
    static final int NEAR_CELLS = 2, SPLIT = 4;

    private final CrustColumn crust;
    private final double mu, nu, lambda, alpha, metresPerBlock;
    private int cellX0, cellZ0, width, length;
    private double[] surfaceM = new double[0], loadN = new double[0];
    private double referenceM;
    private double azimuthRad, differentialPa;
    private PorePressure.Source pore = PorePressure.Source.DRY;
    private final List<Source> sources = new ArrayList<>();

    /** What {@link #at} gives: the total stress, the pore pressure, and the tie direction for {@link Failure}. */
    public static final class Sample {
        public final StressTensor stress = new StressTensor();
        public double porePa;
        /**
         * Horizontal unit vector (east, north) a shear plane should dip towards where its two conjugates
         * tie, from the source whose term is largest here; 0, 0 where none is. See {@link Failure}.
         */
        public double tieE, tieN;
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
        if (surfaceM.length != width * length) throw new IllegalArgumentException("one surface elevation per cell");
        this.cellX0 = cellX0;
        this.cellZ0 = cellZ0;
        this.width = width;
        this.length = length;
        this.surfaceM = surfaceM.clone();
        double sum = 0;
        int n = 0;
        for (double h : surfaceM) {
            if (!Double.isFinite(h)) continue;
            sum += h;
            n++;
        }
        referenceM = n == 0 ? crust.surfaceM() : sum / n;
        double area = Math.pow(CELL_BLOCKS * metresPerBlock, 2);
        loadN = new double[surfaceM.length];
        for (int i = 0; i < surfaceM.length; i++) {
            double h = surfaceM[i];
            loadN[i] = Double.isFinite(h) ? crust.densityAt(h) * GRAVITY * (h - referenceM) * area : 0;
        }
    }

    /** The regional term: the horizontal stress along {@code azimuthRad} (from +x towards +z) is more compressive by {@code differentialPa}. */
    public void regional(double azimuthRad, double differentialPa) {
        this.azimuthRad = azimuthRad;
        this.differentialPa = differentialPa;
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
        int i = (int) Math.floor(x / CELL_BLOCKS) - cellX0, j = (int) Math.floor(z / CELL_BLOCKS) - cellZ0;
        if (i < 0 || j < 0 || i >= width || j >= length || !Double.isFinite(elevationM)) return 0;
        int c = j * width + i;
        double area = Math.pow(CELL_BLOCKS * metresPerBlock, 2);
        double load = crust.densityAt(elevationM) * GRAVITY * (elevationM - referenceM) * area, change = load - loadN[c];
        surfaceM[c] = elevationM;
        loadN[c] = load;
        return change;
    }

    public StressTensor at(double x, double elevationM, double z) {
        Sample s = new Sample();
        at(x, elevationM, z, s);
        return s.stress;
    }

    /** The stress, pore pressure and tie direction at block x, z and an elevation in m. */
    public void at(double x, double elevationM, double z, Sample out) {
        at(x, elevationM, z, out, -1);
    }

    /** As {@link #at(double, double, double, Sample)}, without the body added as the {@code skip}-th (from 0; −1 for none). */
    public void at(double x, double elevationM, double z, Sample out, int skip) {
        StressTensor s = out.stress.clear();
        double e = x * metresPerBlock, n = -z * metresPerBlock;
        if (elevationM < referenceM) {
            s.addIsotropic(-lithostaticPa(elevationM));
            topography(e, n, referenceM - elevationM, s);
        } else {
            double local = surfaceAt(x, z);
            s.addIsotropic(-crust.densityAt(local) * GRAVITY * Math.max(0, local - elevationM));
        }
        if (differentialPa != 0) {
            // the azimuth runs from +x towards +z: east and −north
            double he = Math.cos(azimuthRad), hn = -Math.sin(azimuthRad);
            s.ee -= differentialPa * he * he;
            s.nn -= differentialPa * hn * hn;
            s.en -= differentialPa * he * hn;
        }
        double up = Math.min(0, elevationM - referenceM);
        StressTensor term = new StressTensor();
        double largest = 0, tieE = 0, tieN = 0;
        double[] tie = new double[2];
        for (int i = 0; i < sources.size(); i++) {
            if (i == skip) continue;
            Source source = sources.get(i);
            term.clear();
            tie[0] = tie[1] = 0;
            if (!source.add(this, e, n, up, term, tie)) continue;
            s.add(term);
            double size = term.deviatoricNorm();
            if (size > largest) {
                largest = size;
                tieE = tie[0];
                tieN = tie[1];
            }
        }
        out.tieE = tieE;
        out.tieN = tieN;
        out.porePa = pore.pressurePa(x, elevationM, z);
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

    /** Weight of the crust from the reference surface down to an elevation (Pa); the top layer's density above the column's top. */
    double lithostaticPa(double elevationM) {
        if (elevationM >= referenceM) return 0;
        double top = crust.surfaceM();
        return crust.pressurePa(elevationM) - crust.pressurePa(referenceM)
                + crust.densityAt(top) * GRAVITY * Math.max(0, referenceM - Math.max(elevationM, top));
    }

    private double surfaceAt(double x, double z) {
        int i = (int) Math.floor(x / CELL_BLOCKS) - cellX0, j = (int) Math.floor(z / CELL_BLOCKS) - cellZ0;
        if (i < 0 || j < 0 || i >= width || j >= length) return referenceM;
        double h = surfaceM[j * width + i];
        return Double.isFinite(h) ? h : referenceM;
    }

    private void topography(double e, double n, double depth, StressTensor out) {
        if (loadN.length == 0) return;
        double side = CELL_BLOCKS * metresPerBlock, sub = side / SPLIT;
        // a point load stands for a spread one: nearer than half its spacing the spread matters (numerical floor)
        double zeta = Math.max(depth, sub / 2), near = NEAR_CELLS * side;
        for (int j = 0; j < length; j++) {
            for (int i = 0; i < width; i++) {
                double f = loadN[j * width + i];
                if (f == 0) continue;
                double ce = ((cellX0 + i) * CELL_BLOCKS + CELL_BLOCKS / 2.0) * metresPerBlock;
                double cn = -((cellZ0 + j) * CELL_BLOCKS + CELL_BLOCKS / 2.0) * metresPerBlock;
                double de = e - ce, dn = n - cn;
                if (de * de + dn * dn < near * near && depth < near) {
                    for (int b = 0; b < SPLIT; b++)
                        for (int a = 0; a < SPLIT; a++)
                            HalfSpace.pointLoad(de - (a + 0.5 - SPLIT / 2.0) * sub, dn - (b + 0.5 - SPLIT / 2.0) * sub, zeta,
                                    f / (SPLIT * SPLIT), nu, out);
                } else {
                    HalfSpace.pointLoad(de, dn, zeta, f, nu, out);
                }
            }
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
        /** Adds its stress at (e, n) m and {@code up} ≤ 0 m from the reference surface; the tie direction into {@code tie}. False: no term. */
        abstract boolean add(StressField f, double e, double n, double up, StressTensor out, double[] tie);

        /** The unit of (de, dn) times the sign of the volume change, or 0, 0. */
        static void tie(double de, double dn, double sign, double[] tie) {
            double h = Math.hypot(de, dn);
            if (h == 0 || sign == 0) return;
            tie[0] = Math.signum(sign) * de / h;
            tie[1] = Math.signum(sign) * dn / h;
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
        boolean add(StressField f, double pe, double pn, double up, StressTensor out, double[] tie) {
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
            tie(de, dn, overpressurePa, tie);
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
        boolean add(StressField f, double pe, double pn, double up, StressTensor out, double[] tie) {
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
            // tie: away from the nearest point of the sheet's map view
            double nx = Math.max(l1, Math.min(l2, x)), ny = Math.max(Math.min(w1 * cd, top * cd), Math.min(Math.max(w1 * cd, top * cd), y));
            double ox = x - nx, oy = y - ny;
            tie(ox * se - oy * sn, ox * sn + oy * se, openingM, tie);
            return true;
        }
    }
}
