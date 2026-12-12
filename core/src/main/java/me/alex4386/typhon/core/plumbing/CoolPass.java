package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;

/**
 * One delivery of a sheet's heat to its walls ({@code Plumbing.cool}), worked within the step budget
 * over as many steps as it needs: the cells the sheet crosses are listed, the walls are weighed (each cell by how much colder it is than the
 * sheet), the heat is given, then the sheet is drawn into its cells again. The heat a delivery gives
 * is fixed when the weighing ends, and leaves the sheet cell by cell as it lands, so the energy books
 * hold at every step and a save in the middle loses nothing ({@link Sheet#write} owes the rest to the
 * next delivery).
 *
 * <p>The result is whether the sheet ends with this delivery: it froze, it is thick enough to be
 * cells, or the field can hold none of it.
 */
final class CoolPass implements ResumableJob<Boolean> {
    private static final int WEIGH = 0, GIVE = 1, UNMARK = 2, MARK = 3, DONE = 4;

    private final Plumbing plumbing;
    private final Sheet s;
    private final double hot;
    /** The sheet age the delivery brings the heat up to. Set to 0 when the sheet's clock starts again (an eruption through it). */
    double toAgeS;
    /** Builds the cells it is delivered to, a piece at a time, from the sheet as it was when the delivery began. */
    private Sheet.FootprintBuilder building;
    private Sheet.Footprint cells;
    private double[] weight;
    private int phase, at;
    private double wall, shares, joules, given;
    private float fraction;
    private boolean ends;

    CoolPass(Plumbing plumbing, Sheet s) {
        this.plumbing = plumbing;
        this.s = s;
        this.toAgeS = s.ageS;
        this.hot = s.temperatureC(plumbing.world.cells);
        this.building = s.footprintBuilder(plumbing.world.cells);
    }

    /** Whether heat is being given: what is left of it is owed if the sheet is saved now. */
    boolean giving() {
        return phase == GIVE;
    }

    /** Whether the heat is given and only the sheet's marks are being drawn. */
    boolean marking() {
        return phase == UNMARK || phase == MARK;
    }

    double left() {
        return Math.max(0, joules - given);
    }

    @Override
    public boolean step(StepBudget work) {
        PlumbingWorld world = plumbing.world;
        if (building != null) {
            Sheet.Footprint f = building.step(work);
            if (f == null) return false;
            building = null;
            cells = f;
            weight = new double[f.n];
            if (work.spent() && f.n > 0) return false;
        }
        if (phase == WEIGH) {
            // each visit's weight is taken before any heat is given, so that the weights sum to one
            while (at < cells.n) {
                double w = cells.share[at] * Math.max(0, hot - world.heat.temperatureC(cells.x[at], cells.y[at], cells.z[at]));
                weight[at] = w;
                wall += w;
                shares += cells.share[at];
                at++;
                work.work(1);
                if (work.spent() && at < cells.n) return false;
            }
            if (shares == 0) {
                // nowhere the field can hold it
                ends = true;
                phase = DONE;
                return true;
            }
            BlockKind law = MagmaCells.law(s.composition.silicaWt());
            double colder = wall / shares;
            double q = 4 * s.areaM2 * ConduitState.CONDUCTIVITY * colder * (Math.sqrt(toAgeS) - Math.sqrt(Math.min(toAgeS, s.deliveredToS)))
                    / Math.sqrt(Math.PI * ConduitState.KAPPA);
            joules = Math.max(0, Math.min(q + s.owedJ, s.enthalpyJ - s.volumeM3 * world.heat.enthalpyJPerM3(law, hot - colder)));
            s.owedJ = 0;
            if (!(joules > 0 && wall > 0)) joules = 0;
            phase = GIVE;
            at = 0;
        }
        if (phase == GIVE) {
            while (joules > 0 && at < cells.n) {
                double k = weight[at] / wall;
                if (k > 0) {
                    double j = joules * k;
                    world.heat.addJ(cells.x[at], cells.y[at], cells.z[at], j);
                    s.enthalpyJ -= j;
                    given += j;
                }
                at++;
                work.work(1);
                if (work.spent() && at < cells.n) return false;
            }
            s.enthalpyJ -= joules - given; // the rounding of the pieces: the sheet loses exactly what the delivery gives
            given = joules;
            s.deliveredToS = toAgeS;
            phase = UNMARK;
        }
        if (phase == UNMARK) {
            while (s.marked > 0) {
                int i = --s.marked;
                world.cells.sheet(s.markedX[i], s.markedY[i], s.markedZ[i], -s.markedFraction, false);
                work.work(1);
                if (work.spent() && s.marked > 0) return false;
            }
            phase = MARK;
            at = 0;
            double f = s.volumeM3 > 0 ? s.cellFraction(world.cells) : 0;
            fraction = f > 0 ? (float) f : 0;
            if (fraction > 0) {
                s.markedX = cells.x;
                s.markedY = cells.y;
                s.markedZ = cells.z;
                s.markedFraction = fraction;
            }
        }
        if (phase == MARK) {
            while (fraction > 0 && at < cells.n) {
                world.cells.sheet(cells.x[at], cells.y[at], cells.z[at], fraction, false);
                s.marked = ++at;
                work.work(1);
                if (work.spent() && at < cells.n) return false;
            }
            ends = plumbing.frozen(s) || s.cellFraction(world.cells) >= MagmaCells.MAJORITY;
            phase = DONE;
        }
        return true;
    }

    @Override
    public Boolean result() {
        return ends;
    }

    @Override
    public String name() {
        return "sheet cooling";
    }
}
