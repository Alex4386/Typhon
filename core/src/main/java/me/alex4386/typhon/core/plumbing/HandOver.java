package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Magma;

/**
 * The end of a sheet ({@code Plumbing.handOver}), worked within the step budget: a delivery of its
 * heat under way is finished, its marks are taken out, and its magma becomes resolved magma of the
 * cells it crosses, at the temperature it has, a cell at a time. The sheet is out of its volcano's
 * lists from the start; the magma not yet handed over stays the sheet's (its volume and enthalpy
 * shrink together as cells take their shares), so the books hold at every step, and a save in the
 * middle keeps the rest ({@code Plumbing.toJson}, "handing").
 */
final class HandOver implements ResumableJob<Void> {
    private static final int COOL = 0, UNMARK = 1, START = 2, INTRUDE = 3, DONE = 4;

    private final Plumbing plumbing;
    final Sheet sheet;
    /** The geometry the sheet was laid out in: a re-scale freezes the sheets before it changes. */
    private ScaleDomain domain;
    private Sheet.FootprintBuilder building;
    private Sheet.Footprint cells;
    private Magma magma;
    private double volume, enthalpy;
    private int phase, at;

    /** @param domain the domain whose geometry the sheet is in; null after a load (the volcano's) */
    HandOver(Plumbing plumbing, Sheet sheet, ScaleDomain domain) {
        this.plumbing = plumbing;
        this.sheet = sheet;
        this.domain = domain;
        // where its cells are is taken now, in the geometry it was laid out in
        if (domain != null && sheet.volumeM3 > 0) building = sheet.footprintBuilder(plumbing.world.cells);
    }

    @Override
    public boolean step(StepBudget work) {
        PlumbingWorld world = plumbing.world;
        if (phase == COOL) {
            // a delivery under way is finished first, so that its marks and heat are whole
            if (sheet.cooling != null && !sheet.cooling.step(work)) return false;
            sheet.cooling = null;
            phase = UNMARK;
        }
        if (phase == UNMARK) {
            while (sheet.marked > 0) {
                int i = --sheet.marked;
                world.cells.sheet(sheet.markedX[i], sheet.markedY[i], sheet.markedZ[i], -sheet.markedFraction, false);
                work.work(1);
                if (work.spent() && sheet.marked > 0) return false;
            }
            phase = START;
        }
        if (phase == START) {
            if (!(sheet.volumeM3 > 0)) {
                phase = DONE;
                return true;
            }
            // its cells are listed a piece at a time before anything is handed over
            if (cells == null) {
                if (building == null) building = sheet.footprintBuilder(world.cells);
                Sheet.Footprint f = building.step(work);
                if (f == null) return false;
                building = null;
                cells = f;
                if (work.spent()) return false;
            }
            if (domain == null) domain = plumbing.domain();
            plumbing.deform(sheet, domain);
            magma = sheet.magma(world.cells);
            volume = sheet.volumeM3;
            enthalpy = sheet.enthalpyJ;
            phase = INTRUDE;
            at = 0;
        }
        if (phase == INTRUDE) {
            double lost = 0, displaced = 0;
            world.bookDisplaced = false; // its volume is in the deformation books already
            try {
                while (at < cells.n) {
                    int x = cells.x[at], y = cells.y[at], z = cells.z[at];
                    double share = cells.share[at++];
                    lost += world.cells.intrude(x, y, z, volume * share, magma, world.topY(domain, x, z));
                    displaced += world.cells.lastDisplacedJ;
                    sheet.volumeM3 -= volume * share;
                    sheet.enthalpyJ -= enthalpy * share;
                    work.work(4);
                    if (work.spent() && at < cells.n) break;
                }
            } finally {
                world.bookDisplaced = true;
            }
            plumbing.budget.energy(MagmaBudget.DISPLACED, displaced);
            if (lost > 0) plumbing.budget.add(MagmaBudget.BREACHED, lost, magma); // found no room below the surface
            if (at < cells.n) return false;
            sheet.volumeM3 = 0;
            sheet.enthalpyJ = 0;
            phase = DONE;
        }
        return true;
    }

    @Override
    public Void result() {
        return null;
    }

    @Override
    public String name() {
        return "sheet hand-over";
    }
}
