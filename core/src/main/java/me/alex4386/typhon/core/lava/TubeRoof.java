package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.lava.LavaField.Cell;
import me.alex4386.typhon.core.physics.Magma;

/**
 * The roof of a lava tube: when a crust over moving lava stands on its own and when it falls in.
 * Pure functions; {@link LavaField} calls them from small hooks.
 *
 * <p>A crust that rides on the melt is carried by it. When the melt under it drops, the crust either
 * drops with it (it floats) or stays where it was, a roof over headspace (Kauahikaua et al. 2003,
 * USGS PP1676 ch. 6: tubes on slopes over a few degrees have headspace, tubes on flat ground stay
 * full). It stays where it stood against the flow's drag ({@link #holdsAgainstDrag}) and passes the
 * beam check ({@link #stands}). A roof over headspace that later fails the beam check falls in: a
 * skylight.
 *
 * <p>The beam check is a closure, flagged: a clamped beam of the crust's tensile strength. Blair et
 * al. 2017 (lunar finite elements, as summarised by Williams 2021) found cold elastic roofs far
 * stronger than that; young roofs over active tubes fail because they are hot and jointed. So the
 * check with a hot, jointed crust strength is the conservative side, not a published relation.
 *
 * <p>Melt moving under a crust that stands gives the crust's underside heat ({@link #streamWPerM2}), which the
 * melt pays. The roof grows by what its top loses less that heat and melts back where the stream gives more, so
 * a steady tube keeps a roof of fixed thickness and its lava cools along it (Keszthelyi 1994, thesis ch. 5: the
 * Wahaula tube's lava lost 0.44-1.2 °C/km under roofs 1-3 m thick).
 *
 * <p>The roof of a drained tube that the deposit ledger keeps carries what is later laid on it by the same beam
 * ({@link #capacityPa}, {@code DepositLedger.roofSparePa}).
 */
public final class TubeRoof {
    private TubeRoof() {}

    /**
     * Cells with headspace counted on each side of a cell for a roof's span (numerical: it bounds the
     * scan). A span of 17 cells is 170 m at 10 m a cell: it would need a roof hundreds of metres thick,
     * so a longer run fails as surely.
     */
    public static final int MAX_SPAN_CELLS = 8;

    /**
     * Bending stress at the clamped ends of a roof beam (Pa): σ = (ρ g c + q) L² / (2 c²), a crust c
     * thick of density ρ, spanning L, carrying a load q (Pa) on top. Infinite for a roof of no thickness.
     */
    public static double beamStressPa(double crustM, double spanM, double loadPa, double densityKgPerM3) {
        if (!(crustM > 0)) return Double.POSITIVE_INFINITY;
        return (densityKgPerM3 * Magma.GRAVITY * crustM + loadPa) * spanM * spanM / (2 * crustM * crustM);
    }

    /** Whether a roof c thick spanning L under the load q stays up: its bending stress is within the tensile strength. */
    public static boolean stands(double crustM, double spanM, double loadPa, double densityKgPerM3, double strengthPa) {
        return strengthPa > 0 && beamStressPa(crustM, spanM, loadPa, densityKgPerM3) <= strengthPa;
    }

    /**
     * The load on top (Pa) under which a roof c thick spanning L reaches its tensile strength T: q = 2 c² T / L² − ρ g c,
     * the beam stress ({@link #beamStressPa}) solved for q. Below 0 where the roof does not carry itself; −∞ for a roof of
     * no thickness or no strength. A roof {@link #stands} exactly while its load is at most this.
     */
    public static double capacityPa(double crustM, double spanM, double densityKgPerM3, double strengthPa) {
        if (!(crustM > 0) || !(strengthPa > 0)) return Double.NEGATIVE_INFINITY;
        return 2 * crustM * crustM * strengthPa / (spanM * spanM) - densityKgPerM3 * Magma.GRAVITY * crustM;
    }

    /**
     * Whether a crust stands against the drag of the melt under it: crust × T ≥ driving stress × cell length.
     * A weaker one is carried along and stirred back in ({@code LavaField.cool}).
     */
    static boolean holdsAgainstDrag(double crustM, double drivePa, double blockM, double strengthPa) {
        return crustM > 0 && crustM * strengthPa >= drivePa * blockM;
    }

    /**
     * The span of the roof over a cell (m). A roof spans the narrower way: along each cardinal axis the
     * run of neighbouring cells whose roof stands over headspace is counted (up to {@link
     * #MAX_SPAN_CELLS} on each side), and the shorter run is the span, in cell lengths. A cell with no
     * such neighbour across either axis holds a tube narrower than itself: {@code tubeWidthM} (flagged;
     * low-slope Hawaiian tubes are 3-5 m wide, Kauahikaua et al. 2003), never more than the cell.
     */
    static double spanM(Cell cell, double blockM, double tubeWidthM) {
        int across = Math.min(run(cell, 0) + run(cell, 1), run(cell, 2) + run(cell, 3)) + 1;
        return across == 1 ? Math.min(tubeWidthM, blockM) : across * blockM;
    }

    /**
     * Whether melt moves under a crust that stands: a roof over headspace, or a crust that holds against the drag
     * of a full tube. Its underside then takes heat from the stream ({@link #streamWPerM2}); a crust that does not
     * stand is stirred back instead.
     */
    static boolean streamsUnder(Cell cell, double blockM, double strengthPa) {
        return cell.shear > 0 && cell.crust > 0 && (cell.roof > 0 || holdsAgainstDrag(cell.crust, cell.drive, blockM, strengthPa));
    }

    /**
     * Heat the moving melt gives the crust's underside (W/m²) by forced convection: q = Nu k ΔT / D, ΔT the core over
     * the solidus (the crust's underside), D the hydraulic diameter of a wide duct, twice the melt's depth. Under a
     * roof with headspace the heat crosses the gap by radiation, whose conductance (4 ε σ T³, hundreds of W/m²/K)
     * is far above this one's (about 1 W/m²/K): the melt's side sets the rate. Keszthelyi 1994 (thesis ch. 5) takes
     * the tube's inside as at lava temperature for that reason. 0 for a core at or below the solidus.
     */
    static double streamWPerM2(double coreC, double solidusC, double meltM, double nusselt, double conductivity) {
        if (!(meltM > 0) || !(coreC > solidusC)) return 0;
        return nusselt * conductivity * (coreC - solidusC) / (2 * meltM);
    }

    /**
     * Whether a cell's tube cuts its floor: melt of a vent ran down its bed in the cell's last update, with a free surface
     * under a roof that stood over headspace since the update began. Kauahikaua et al. 2003 (USGS PP1676 ch. 6): tubes on
     * slopes over a few degrees have headspace and cut down; tubes on flat ground stay full, overpressured and inflating,
     * and do not. A stream cuts no deeper than the bed it runs out onto (its base level), so a flat bed is not cut, and a
     * full tube's crust that lets melt go only until the cell is fed again in the same sweep has no free surface.
     */
    static boolean cuts(Cell cell) {
        return cell.freeSurface && cell.roof > 0 && cell.vent && cell.shear > 0 && cell.fall > 0;
    }

    /**
     * How far a tube lowers its cell's floor over {@code step} seconds (m, over the whole cell) where it {@link #cuts}: the
     * tube's floor drops at {@code rate}, over the tube's width ({@link #spanM}) of the cell's. Never below the lowest bed
     * its melt went to ({@link Cell#fall}), nor deeper than through its floor block (the veneer and one block), after which
     * the cell moves down onto the block under it. The rate is Kauahikaua et al. 1998's 10 cm/day as Kauahikaua et al.
     * 2003 cite it, a calibration, flagged until Kerr 2001's thermal erosion replaces it. Melting the rock costs the melt
     * its latent heat, as Keszthelyi 1994 (thesis eq. 5.11) books thermal erosion: the eroded rock joins it at the solidus.
     */
    static double cutM(Cell cell, double rate, double step, double blockM, double tubeWidthM) {
        if (!(rate > 0) || !cuts(cell)) return 0;
        double share = Math.min(1, spanM(cell, blockM, tubeWidthM) / blockM);
        return Math.max(0, Math.min(Math.min(rate * share * step, cell.fall), cell.veneer + blockM));
    }

    /** Cells with a roof over headspace beyond {@code cell} in the direction k, up to {@link #MAX_SPAN_CELLS}. */
    private static int run(Cell cell, int k) {
        int n = 0;
        for (Cell c = cell.neighbours[k]; c != null && c.roof > 0 && n < MAX_SPAN_CELLS; c = c.neighbours[k]) n++;
        return n;
    }
}
