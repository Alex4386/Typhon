package me.alex4386.typhon.core.products.flank;

import java.util.Arrays;

/**
 * The ground of a flank as square columns, the input of {@link Bishop3D} (products plan P22a). Cell (i, j) spans
 * {@code x0 + i·cell .. x0 + (i+1)·cell} and {@code y0 + j·cell .. y0 + (j+1)·cell}; arrays are indexed {@code i + j·nx}.
 * Heights are the ground at the cell centres, as in a DEM; z is up.
 *
 * <p>Each column carries the strength and weight of the ground at its base and the water in it:
 * <ul>
 * <li>{@link #cohesion} c (Pa) and {@link #tanPhi} tan φ, a linear Coulomb–Terzaghi strength (Scoops3D eq. 2.7);</li>
 * <li>{@link #unitWeight} γ (N/m³), one total unit weight for the whole column (Scoops3D splits partly saturated and
 * saturated weights at the water table; not done here, flagged);</li>
 * <li>{@link #piezometric}: the elevation of the piezometric surface (m), NaN for none. The water is hydrostatic below
 * it, u = γ_w (z_pz − z) (Scoops3D eq. 2.38);</li>
 * <li>{@link #extraPore}: a pore pressure (Pa) added at the base on top of that, for the pressures the water table does
 * not give (boiling ground, thermal pressurisation).</li>
 * </ul>
 * A NaN height leaves the cell out of every trial mass. Call {@link #cornersFromGround} after the heights change.
 */
public final class FlankColumns {
    /** Unit weight of water (N/m³). */
    public static final double WATER_UNIT_WEIGHT = 1000 * 9.80665;

    public final int nx, ny;
    /** Column width (m). */
    public final double cell;
    /** The grid's lower corner (m). */
    public final double x0, y0;
    public final double[] ground, cohesion, tanPhi, unitWeight, piezometric, extraPore;
    /** Ground at the cell corners, {@code (nx+1)·(ny+1)}, index {@code i + j·(nx+1)}: the mean of the cells around it. */
    final double[] corner;

    public FlankColumns(int nx, int ny, double cell, double x0, double y0) {
        if (nx < 1 || ny < 1 || !(cell > 0)) throw new IllegalArgumentException("bad grid " + nx + "×" + ny + " of " + cell);
        this.nx = nx;
        this.ny = ny;
        this.cell = cell;
        this.x0 = x0;
        this.y0 = y0;
        int n = nx * ny;
        ground = new double[n];
        cohesion = new double[n];
        tanPhi = new double[n];
        unitWeight = new double[n];
        piezometric = new double[n];
        extraPore = new double[n];
        Arrays.fill(piezometric, Double.NaN);
        corner = new double[(nx + 1) * (ny + 1)];
    }

    /** One strength, weight and no water for every column. */
    public void fill(double cohesionPa, double phiRad, double unitWeightNPerM3) {
        Arrays.fill(cohesion, cohesionPa);
        Arrays.fill(tanPhi, Math.tan(phiRad));
        Arrays.fill(unitWeight, unitWeightNPerM3);
        Arrays.fill(piezometric, Double.NaN);
        Arrays.fill(extraPore, 0);
    }

    /**
     * Corner heights as the mean of the (up to four) cells around each corner, as Scoops3D does (sec. 2.1); a corner
     * next to a NaN cell is NaN, so that cell's neighbours stay out of the trial masses there too.
     */
    public void cornersFromGround() {
        for (int j = 0; j <= ny; j++) {
            for (int i = 0; i <= nx; i++) {
                double sum = 0;
                int n = 0;
                for (int dj = -1; dj <= 0; dj++) {
                    int cj = j + dj;
                    if (cj < 0 || cj >= ny) continue;
                    for (int di = -1; di <= 0; di++) {
                        int ci = i + di;
                        if (ci < 0 || ci >= nx) continue;
                        sum += ground[ci + cj * nx];
                        n++;
                    }
                }
                corner[i + j * (nx + 1)] = sum / n;
            }
        }
    }

    public double cornerHeight(int i, int j) {
        return corner[i + j * (nx + 1)];
    }
}
