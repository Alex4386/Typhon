package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.settings.Durations;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * What a campaign's plan would do, worked out without changing the volcano. Each guided phase is
 * solved as a start would solve it ({@link Plumbing#planGuided} on the plumbing's thread, the solve
 * on a worker): its flux over its duration is its volume, and its steady output over that time gives
 * the VEI (Newhall &amp; Self 1982, through {@link EruptionClassifier#vei}). A manual phase erupts the
 * flux it holds. The reposes are run together on the coarse model ({@link CoarseSprint}, counting
 * the bodies' excess and taking nothing, as the forecast does), within the step budget: what the
 * supply brings into the bodies meanwhile, and the eruptions that model finds.
 *
 * <p>Every phase is solved on the volcano as it is now, not as the phases before it leave it, and
 * the coarse model runs dynamics (in guided and manual mode the dikes are held). A goal that is a
 * shape of the ground is previewed as a volume only, until deposits are modelled from eruption
 * records.
 */
public final class CampaignPreview implements ResumableJob<CampaignPreview.Result> {
    /**
     * @param lines one per phase, then the reposes' coarse run and the goal
     * @param volumeM3 dense-rock volume the plan erupts; NaN where a phase has no end but the goal
     * @param veiMax the highest VEI of a phase, -1 for none
     * @param reached whether the plan reaches a goal that is not a shape of the ground; null where the preview cannot tell
     */
    public record Result(List<String> lines, double volumeM3, double eruptionS, int veiMax, Boolean reached) {}

    private final Plumbing p;
    private final Campaign.Host host;
    private final String vent;
    private final Campaign.Goal goal;
    private final List<Campaign.Phase> phases;
    private final double reposeS;
    private final ArrayList<String> lines = new ArrayList<>();
    private int index;
    private CompletableFuture<Plumbing.GuidedSolve> solving;
    private CoarseSprint model;
    private double volumeM3, eruptionS;
    private int veiMax = -1;
    private Result result;

    public CampaignPreview(Plumbing p, Campaign.Host host, String vent, Campaign.Goal goal, List<Campaign.Phase> phases) {
        this.p = p;
        this.host = host;
        this.vent = vent;
        this.goal = goal;
        this.phases = List.copyOf(phases);
        double repose = 0;
        for (Campaign.Phase ph : phases) if (ph.kind() == Campaign.PhaseKind.REPOSE) repose += ph.durationS();
        this.reposeS = repose;
    }

    @Override
    public boolean step(StepBudget budget) {
        if (result != null) return true;
        while (index < phases.size()) {
            Campaign.Phase ph = phases.get(index);
            switch (ph.kind()) {
                case REPOSE -> index++;
                case MANUAL -> {
                    double flux = ph.fluxM3PerS();
                    erupted(ph, flux == flux ? flux : Double.NaN, ph.durationS(), null);
                    index++;
                }
                case GUIDED -> {
                    if (solving == null) {
                        Plumbing.GuidedPlan plan = host.planGuided(vent, ph.style(), ph.intensityKgPerS(), ph.durationS());
                        if (plan.refused != null) {
                            refused(ph, plan.refused.solution());
                            index++;
                            budget.work(1);
                            continue;
                        }
                        solving = CompletableFuture.supplyAsync(() -> Plumbing.solveGuided(plan), me.alex4386.typhon.core.job.WorkerPool.shared());
                        budget.work(1);
                        return false;
                    }
                    if (!solving.isDone()) return false;
                    CompletableFuture<Plumbing.GuidedSolve> done = solving;
                    solving = null;
                    StyleSolver.Result r = done.isCompletedExceptionally() ? null : done.join().result();
                    if (r instanceof StyleSolver.StyleSolution s) {
                        double d = ph.durationS() == ph.durationS() ? ph.durationS() : StyleSolver.typicalDurationS(ph.style());
                        erupted(ph, s.fluxM3PerS(), d, s);
                    } else {
                        refused(ph, r);
                    }
                    index++;
                }
            }
            if (budget.spent()) return false;
        }
        if (reposeS > 0) {
            if (model == null) {
                p.ready();
                model = new CoarseSprint(p, p.domain(), reposeS / Plumbing.YEAR_S, true, false);
            }
            if (!model.finished && !model.run(budget)) return false;
            double natural = 0;
            for (Plumbing.AgedEruption e : model.eruptions) natural += e.volumeM3();
            lines.add(String.format(Locale.ROOT, "Reposes, %s in all (coarse model): the supply brings %.3g m3 into the bodies%s.",
                    Durations.text(reposeS), model.deliveredM3, model.eruptions.isEmpty() ? ""
                            : String.format(Locale.ROOT, "; in dynamics mode %d eruptions of %.3g m3 in all would come by themselves", model.eruptions.size(), natural)));
        }
        result = new Result(List.copyOf(goalLines()), volumeM3, eruptionS, veiMax, verdict());
        return true;
    }

    private void erupted(Campaign.Phase ph, double fluxM3PerS, double durationS, StyleSolver.StyleSolution solution) {
        String what = ph.text();
        if (!(fluxM3PerS > 0)) {
            lines.add(what + ": its flux is set when it starts (the conduit's own); no volume");
            volumeM3 = Double.NaN;
            return;
        }
        if (Double.isInfinite(durationS) || durationS != durationS) {
            lines.add(String.format(Locale.ROOT, "%s: %.3g m3/s until the goal", what, fluxM3PerS));
            volumeM3 = Double.NaN;
            eruptionS = Double.NaN;
            return;
        }
        double v = fluxM3PerS * durationS;
        volumeM3 += v;
        eruptionS += durationS;
        String vei = "";
        if (solution != null) {
            EruptionClassifier tally = new EruptionClassifier();
            tally.observe(solution.predicted(), durationS);
            int n = tally.vei();
            veiMax = Math.max(veiMax, n);
            vei = ", VEI " + n;
        }
        lines.add(String.format(Locale.ROOT, "%s: %.3g m3/s for %s, %.3g m3%s", what, fluxM3PerS, Durations.text(durationS), v, vei));
    }

    private void refused(Campaign.Phase ph, StyleSolver.Result r) {
        lines.add(ph.text() + ": cannot erupt here" + (r instanceof StyleSolver.Infeasible no ? " (" + no.reason() + ")" : ""));
    }

    private List<String> goalLines() {
        ArrayList<String> out = new ArrayList<>(lines);
        out.add(String.format(Locale.ROOT, "In all: %s erupted over %s of eruption.",
                volumeM3 == volumeM3 ? String.format(Locale.ROOT, "%.3g m3", volumeM3) : "an open volume", Durations.text(eruptionS)));
        if (goal.kind() == Campaign.GoalKind.NONE) return out;
        if (goal.geometric()) {
            out.add("Goal " + goal.text() + ": previewed as the volume only, until deposits are modelled from eruption records.");
            return out;
        }
        Boolean r = verdict();
        out.add("Goal " + goal.text() + ": " + (r == null ? "the plan has no end but the goal" : r ? "reached by the plan" : "not reached by the plan") + ".");
        return out;
    }

    private Boolean verdict() {
        return switch (goal.kind()) {
            case VOLUME -> volumeM3 == volumeM3 ? volumeM3 >= goal.value() : null;
            case DURATION -> eruptionS == eruptionS ? eruptionS >= goal.value() : null;
            case VEI -> veiMax >= goal.value() ? Boolean.TRUE : volumeM3 == volumeM3 ? Boolean.FALSE : null;
            default -> null;
        };
    }

    @Override
    public Result result() {
        return result;
    }

    @Override
    public boolean ready() {
        return solving == null || solving.isDone();
    }

    @Override
    public void cancel() {
        if (solving != null) solving.cancel(false);
    }

    @Override
    public String name() {
        return "campaign preview";
    }
}
