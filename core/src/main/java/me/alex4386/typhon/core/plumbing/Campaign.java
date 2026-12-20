package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * A campaign: a goal and a planned sequence of phases at one vent. Each phase is an eruption a user
 * would start (a guided style, or a manual flux) or a repose between them; physics runs each one.
 * The campaign starts the next phase when the last one ended, and ends the running eruption when
 * the goal is reached: a guided one wanes by physics (its held recharge is taken away, see
 * {@link Plumbing#wane}), a manual one is stopped, as its user would stop it.
 *
 * <p>The goal is read from the world: the summit from the deposits that move the ground near the
 * vent, the lava's reach from its field, the volume and the VEI from what the volcano erupted. The
 * expensive reads are made on events (an eruption ended, the ground moved near the vent, a roof
 * collapsed); the step reads only numbers the plumbing keeps.
 *
 * <p>A guided phase is solved on a worker ({@link Plumbing#solveGuided}) and opened on the
 * plumbing's thread. Saved with the plumbing; a solve under way is made again after a load.
 */
public final class Campaign {
    /** What a campaign aims at. */
    public enum GoalKind {
        /** No goal: the plan runs to its end. */
        NONE,
        /** The summit near the vent at a block height (value: Y). */
        HEIGHT,
        /** The summit at or above the world's sea level. */
        ISLAND,
        /** The vent's lava reaching this far from the vent (value: m). */
        SHIELD,
        /** A roof collapse of at least this volume (value: m³; 0 for any). */
        CALDERA,
        /** Dense-rock volume the volcano erupted since the campaign started (value: m³). */
        VOLUME,
        /** An eruption of the campaign of at least this VEI (value: 0 to 8). */
        VEI,
        /**
         * Time the campaign's eruptions ran, on the eruption clock (value: s); a guided eruption's while its vent showed the style
         * asked, as the time asked counts it (owner decision 11), not the waning after it.
         */
        DURATION,
        /** The vent's lava reaching a column (x, z). */
        REACH
    }

    /** A goal; {@code value} and the column are what its kind needs. */
    public record Goal(GoalKind kind, double value, int x, int z) {
        public static final Goal NONE = new Goal(GoalKind.NONE, 0, 0, 0);

        /** Whether the goal is a shape of the ground (the preview can say only volumes for it until the deposits are modelled from records). */
        public boolean geometric() {
            return switch (kind) {
                case HEIGHT, ISLAND, SHIELD, CALDERA, REACH -> true;
                default -> false;
            };
        }

        public String text() {
            return switch (kind) {
                case NONE -> "none";
                case HEIGHT -> "summit at Y " + (int) value;
                case ISLAND -> "summit above sea level";
                case SHIELD -> String.format(Locale.ROOT, "lava %.0f m from the vent", value);
                case CALDERA -> value > 0 ? String.format(Locale.ROOT, "caldera collapse of %.3g m3", value) : "a caldera collapse";
                case VOLUME -> String.format(Locale.ROOT, "%.3g m3 erupted", value);
                case VEI -> "an eruption of VEI " + (int) value;
                case DURATION -> Durations.text(value) + " of eruption";
                case REACH -> "lava at " + x + " " + z;
            };
        }

        /**
         * A goal as a user writes it: {@code none}, {@code height:<y>}, {@code island}, {@code radius:<m>},
         * {@code caldera[:<m3>]}, {@code volume:<m3>}, {@code vei:<n>}, {@code duration:<duration>},
         * {@code reach:<x>,<z>}.
         */
        public static Goal parse(String text, double secondsPerTick) {
            String t = text.trim().toLowerCase(Locale.ROOT);
            int colon = t.indexOf(':');
            String name = colon < 0 ? t : t.substring(0, colon), arg = colon < 0 ? null : t.substring(colon + 1);
            try {
                switch (name) {
                    case "none" -> {
                        return NONE;
                    }
                    case "island" -> {
                        return new Goal(GoalKind.ISLAND, 0, 0, 0);
                    }
                    case "caldera" -> {
                        return new Goal(GoalKind.CALDERA, arg == null ? 0 : positive(arg), 0, 0);
                    }
                    case "height" -> {
                        return new Goal(GoalKind.HEIGHT, Integer.parseInt(need(arg)), 0, 0);
                    }
                    case "radius" -> {
                        return new Goal(GoalKind.SHIELD, positive(need(arg)), 0, 0);
                    }
                    case "volume" -> {
                        return new Goal(GoalKind.VOLUME, positive(need(arg)), 0, 0);
                    }
                    case "vei" -> {
                        int vei = Integer.parseInt(need(arg));
                        if (vei < 0 || vei > 8) throw new IllegalArgumentException("a VEI is 0 to 8");
                        return new Goal(GoalKind.VEI, vei, 0, 0);
                    }
                    case "duration" -> {
                        double s = Durations.parse(need(arg), secondsPerTick);
                        if (!(s > 0)) throw new IllegalArgumentException(arg + " is not a duration");
                        return new Goal(GoalKind.DURATION, s, 0, 0);
                    }
                    case "reach" -> {
                        String[] xz = need(arg).split(",");
                        if (xz.length != 2) throw new IllegalArgumentException("reach:<x>,<z>");
                        return new Goal(GoalKind.REACH, 0, Integer.parseInt(xz[0].trim()), Integer.parseInt(xz[1].trim()));
                    }
                    default -> throw new IllegalArgumentException("no goal " + name
                            + ": none, height:<y>, island, radius:<m>, caldera[:<m3>], volume:<m3>, vei:<n>, duration:<duration>, reach:<x>,<z>");
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("not a number in " + text);
            }
        }
    }

    public enum PhaseKind { GUIDED, MANUAL, REPOSE }

    /**
     * A phase of the plan.
     *
     * @param intensityKgPerS a guided phase's mass flux, NaN for the solver's choice
     * @param fluxM3PerS a manual phase's dense-rock flux, NaN for the vent's {@code lava.supply}
     * @param durationS NaN: the style's typical duration (guided) or until the goal (manual); infinite: until the goal
     */
    public record Phase(PhaseKind kind, EruptionClassifier.Style style, double intensityKgPerS, double fluxM3PerS, double durationS) {
        public String text() {
            String d = durationS == durationS ? "/" + (Double.isInfinite(durationS) ? "indefinite" : Durations.text(durationS).replace(" ", "")) : "";
            return switch (kind) {
                case GUIDED -> style.name().toLowerCase(Locale.ROOT) + (intensityKgPerS == intensityKgPerS ? String.format(Locale.ROOT, ":%.3g", intensityKgPerS) : "") + d;
                case MANUAL -> "manual" + (fluxM3PerS == fluxM3PerS ? String.format(Locale.ROOT, ":%.3g", fluxM3PerS) : "") + d;
                case REPOSE -> "repose" + d;
            };
        }

        /** {@code <style>[:<kg/s>][/<duration>|/indefinite]}, {@code manual[:<m3/s>][/<duration>]}, {@code repose/<duration>}. */
        public static Phase parse(String text, double secondsPerTick) {
            String t = text.trim().toLowerCase(Locale.ROOT);
            int slash = t.indexOf('/');
            String head = slash < 0 ? t : t.substring(0, slash), tail = slash < 0 ? null : t.substring(slash + 1);
            double duration = Double.NaN;
            if (tail != null) {
                duration = tail.equals("indefinite") ? Double.POSITIVE_INFINITY : Durations.parse(tail, secondsPerTick);
                if (!(duration > 0)) throw new IllegalArgumentException(tail + " is not a duration or indefinite");
            }
            int colon = head.indexOf(':');
            String name = colon < 0 ? head : head.substring(0, colon), arg = colon < 0 ? null : head.substring(colon + 1);
            try {
                if (name.equals("repose")) {
                    if (!(duration > 0) || Double.isInfinite(duration)) throw new IllegalArgumentException("a repose needs a duration: repose/<duration>");
                    return new Phase(PhaseKind.REPOSE, null, Double.NaN, Double.NaN, duration);
                }
                if (name.equals("manual")) return new Phase(PhaseKind.MANUAL, null, Double.NaN, arg == null ? Double.NaN : positive(arg), duration);
                EruptionClassifier.Style style;
                try {
                    style = EruptionClassifier.Style.valueOf(name.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("no phase " + name + ": a style, manual or repose");
                }
                return new Phase(PhaseKind.GUIDED, style, arg == null ? Double.NaN : positive(arg), Double.NaN, duration);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("not a number in " + text);
            }
        }
    }

    public enum Status { RUNNING, DONE, FAILED, CANCELLED }

    /** What a campaign needs of the world its volcano is in; the volcano gives it. */
    public interface Host {
        /** What a guided start at the vent solves for; on the plumbing's thread. */
        Plumbing.GuidedPlan planGuided(String vent, EruptionClassifier.Style style, double intensityKgPerS, double durationS);

        /** Opens a solved guided start; null when the volcano changed under the plan. */
        Plumbing.GuidedStart applyGuided(String vent, Plumbing.GuidedPlan plan, Plumbing.GuidedSolve solved);

        /** Opens a manual eruption at the vent with that flux (NaN: the vent's own); null where none opens. */
        ConduitState openManual(String vent, double fluxM3PerS);

        /** Why nothing opens, for the reply. */
        String whyNotOpen(String vent);

        /** Block x and z of the vent, or null where it is gone. */
        int[] ventXZ(String vent);

        /** The highest ground within {@code radius} blocks of the vent as the world knows it (block Y), NaN where nothing is known. */
        double summitY(String vent, int radius);

        /** How far the vent's lava has run from its origin (m). */
        double lavaLengthM(String vent);

        /** Whether the vent's lava (molten, or set as rock) is in the column. */
        boolean lavaAt(String vent, int x, int z);

        /** The world's sea level (block Y). */
        int seaLevel();
    }

    /** Tries a guided start is planned again where the volcano changed while it was solved. */
    static final int SOLVE_TRIES = 3;

    public final String vent;
    Goal goal;
    List<Phase> phases;
    int index;
    /** Whether the current phase's eruption opened (or its repose began). */
    boolean opened;
    /** The plumbing's age when the current phase opened (s). */
    double phaseStartS;
    double startS;
    /** The volcano's erupted volume when the campaign started (m³). */
    double eruptedAtStartM3;
    /** Eruption time of the phases that ended (s), highest VEI of the campaign's eruptions, summed caldera collapse (m³; −1 before the first). */
    double eruptedS;
    int vei = -1;
    double collapseM3 = -1;
    /** The highest ground seen near the vent (block Y; NaN before it is read) and the farthest lava (m). */
    double summitY = Double.NaN, lavaM;
    /** The highest top the ledger reported near the vent before the summit was first read: the read may not have it. */
    private double movedTop = Double.NaN;
    boolean reached;
    Status status = Status.RUNNING;
    String note = "";
    // not saved
    /** The current eruption ended; the ground moved near the vent: the next step reads the goal. */
    boolean ended, check = true;
    private CompletableFuture<Plumbing.GuidedSolve> solving;
    private Plumbing.GuidedPlan plan;
    private int tries;

    public Campaign(String vent, Goal goal, List<Phase> phases) {
        if (phases.isEmpty()) throw new IllegalArgumentException("a campaign has at least one phase");
        this.vent = vent;
        this.goal = goal;
        this.phases = List.copyOf(phases);
    }

    public Goal goal() {
        return goal;
    }

    public List<Phase> phases() {
        return phases;
    }

    public int index() {
        return index;
    }

    public Status status() {
        return status;
    }

    public String note() {
        return note;
    }

    public boolean solving() {
        return solving != null;
    }

    /** Whether a guided start's solve is done on its worker (it opens in the next step). */
    public boolean solveDone() {
        return solving != null && solving.isDone();
    }

    /** Whether the current phase's eruption or repose has begun. */
    public boolean opened() {
        return opened;
    }

    // ---- what the plumbing and the world tell it ----

    /** An eruption at a vent ended: on the plumbing's thread. */
    void eruptionEnded(ConduitState c) {
        if (!c.vent.equals(vent)) return;
        vei = Math.max(vei, c.system.classifier.vei());
        if (!c.repeats()) ended = true;
        check = true;
    }

    /** A caldera block over one of the volcano's bodies dropped in an event ({@link PlumbingEvent.CalderaSlip}): the volumes add up. */
    void collapsed(double volumeM3) {
        collapseM3 = Math.max(0, collapseM3) + Math.max(0, volumeM3);
        check = true;
    }

    /** The top of a column moved (a deposit landed or was taken away): the summit near the vent, and the lava's reach. */
    public void topMoved(int x, int z, int topY, int[] ventXZ) {
        if (status != Status.RUNNING || ventXZ == null) return;
        int dx = x - ventXZ[0], dz = z - ventXZ[1];
        if (dx * dx + dz * dz <= Plumbing.MAIN_VENT_BLOCKS * Plumbing.MAIN_VENT_BLOCKS) {
            // before the first read it is kept for the read: the surface model holds one column in four, and may not have it
            if (summitY == summitY) {
                if (topY > summitY) summitY = topY;
            } else if (!(movedTop >= topY)) {
                movedTop = topY;
            }
            check = true;
        } else if (goal.kind == GoalKind.SHIELD || goal.kind == GoalKind.REACH) {
            check = true;
        }
    }

    // ---- the step ----

    /**
     * Reads the goal where something happened, ends the phase that is over and opens the next one.
     * On the plumbing's thread, between its steps.
     */
    void step(Plumbing p, Host host) {
        if (status != Status.RUNNING || host == null) return;
        if (solving != null) {
            if (!solving.isDone()) return;
            if (!applySolve(p, host)) return;
        }
        if (reached(p, host)) {
            finish(p, Status.DONE, "goal reached: " + goal.text());
            return;
        }
        Phase phase = phases.get(index);
        ConduitState c = p.conduit(vent);
        if (!opened) {
            open(p, host, phase, c);
            return;
        }
        boolean over = switch (phase.kind) {
            case REPOSE -> p.ageS - phaseStartS >= phase.durationS;
            case MANUAL -> {
                if (c == null || c.manual == null) yield true;
                if (phase.durationS == phase.durationS && c.system.eruptionElapsedS >= phase.durationS) {
                    p.close(vent);
                    yield true;
                }
                yield false;
            }
            case GUIDED -> c == null || c.guidedStyle == null || ended;
        };
        if (!over) return;
        if (phase.kind != PhaseKind.REPOSE && c != null) {
            eruptedS += counted(c);
            vei = Math.max(vei, c.system.classifier.vei());
        }
        check = true;
        if (reached(p, host)) {
            finish(p, Status.DONE, "goal reached: " + goal.text());
            return;
        }
        if (index + 1 >= phases.size()) {
            finish(p, Status.DONE, goal.kind == GoalKind.NONE ? "the plan ran to its end" : "the plan ran to its end; goal not reached: " + goal.text());
            return;
        }
        index++;
        opened = false;
        ended = false;
        open(p, host, phases.get(index), p.conduit(vent));
    }

    /** Begins a phase: a repose, a manual eruption, or a guided start whose solve goes to a worker. */
    private void open(Plumbing p, Host host, Phase phase, ConduitState c) {
        ended = false;
        if (host.ventXZ(vent) == null) {
            finish(p, Status.FAILED, "vent " + vent + " is gone");
            return;
        }
        boolean erupting = c != null && c.system.erupting;
        switch (phase.kind) {
            case REPOSE -> {
                if (erupting) return; // waits for the eruption at the vent to end
                begin(p);
            }
            case MANUAL -> {
                if (p.mode() != ControlMode.MANUAL) {
                    finish(p, Status.FAILED, "a manual phase needs manual mode; the volcano is in " + p.mode().id() + " mode");
                    return;
                }
                if (c != null && c.manual != null) {
                    begin(p); // adopts the manual eruption that runs there
                    return;
                }
                if (erupting) return;
                ConduitState opened = host.openManual(vent, phase.fluxM3PerS);
                if (opened == null) {
                    finish(p, Status.FAILED, "no manual eruption opened at " + vent + ": " + host.whyNotOpen(vent));
                    return;
                }
                begin(p);
            }
            case GUIDED -> {
                if (p.mode() != ControlMode.GUIDED) {
                    finish(p, Status.FAILED, "a guided phase needs guided mode; the volcano is in " + p.mode().id() + " mode");
                    return;
                }
                if (erupting && c.guidedStyle == phase.style && index == 0) {
                    begin(p); // the first phase adopts the guided eruption of its style that runs there
                    return;
                }
                if (erupting) return;
                tries = SOLVE_TRIES;
                solve(p, host, phase);
            }
        }
    }

    private void solve(Plumbing p, Host host, Phase phase) {
        Plumbing.GuidedPlan made = host.planGuided(vent, phase.style, phase.intensityKgPerS, phase.durationS);
        if (made.refused != null) {
            finish(p, Status.FAILED, refusal(phase, made.refused.solution()));
            return;
        }
        plan = made;
        solving = CompletableFuture.supplyAsync(() -> Plumbing.solveGuided(made), me.alex4386.typhon.core.job.WorkerPool.shared());
    }

    /** Opens what the worker solved; false while the step has nothing more to do. */
    private boolean applySolve(Plumbing p, Host host) {
        CompletableFuture<Plumbing.GuidedSolve> done = solving;
        solving = null;
        Phase phase = phases.get(index);
        if (done.isCompletedExceptionally()) {
            finish(p, Status.FAILED, "the solve of " + phase.text() + " failed");
            return false;
        }
        if (p.mode() != ControlMode.GUIDED) {
            finish(p, Status.FAILED, "the volcano left guided mode while " + phase.text() + " was solved");
            return false;
        }
        Plumbing.GuidedStart start = host.applyGuided(vent, plan, done.join());
        plan = null;
        if (start == null) {
            if (--tries <= 0) {
                finish(p, Status.FAILED, "the volcano kept changing while " + phase.text() + " was solved");
                return false;
            }
            solve(p, host, phase);
            return false;
        }
        if (start.conduit() == null) {
            finish(p, Status.FAILED, refusal(phase, start.solution()));
            return false;
        }
        begin(p);
        return true;
    }

    private static String refusal(Phase phase, StyleSolver.Result result) {
        return result instanceof StyleSolver.Infeasible no ? phase.style.name().toLowerCase(Locale.ROOT) + " cannot erupt here: " + no.reason()
                : "no start for " + phase.text();
    }

    private void begin(Plumbing p) {
        opened = true;
        phaseStartS = p.ageS;
        note = "";
    }

    /** Whether the goal is reached, from what the plumbing keeps and, where something happened, from the world. */
    boolean reached(Plumbing p, Host host) {
        boolean read = check;
        check = false;
        ConduitState c = opened && phases.get(index).kind != PhaseKind.REPOSE ? p.conduit(vent) : null;
        return switch (goal.kind) {
            case NONE -> false;
            case VOLUME -> eruptedM3(p) >= goal.value;
            case DURATION -> eruptionS(c) >= goal.value;
            case VEI -> Math.max(vei, c != null && c.system.erupting ? c.system.classifier.vei() : -1) >= goal.value;
            case CALDERA -> collapseM3 >= goal.value;
            case HEIGHT -> summit(host, read) >= goal.value;
            case ISLAND -> summit(host, read) >= host.seaLevel();
            case SHIELD -> {
                if (read) lavaM = Math.max(lavaM, host.lavaLengthM(vent));
                yield lavaM >= goal.value;
            }
            case REACH -> {
                if (read && !reached) reached = host.lavaAt(vent, goal.x, goal.z);
                yield reached;
            }
        };
    }

    private double summit(Host host, boolean read) {
        if (read && summitY != summitY) {
            summitY = host.summitY(vent, Plumbing.MAIN_VENT_BLOCKS);
            if (movedTop == movedTop && !(summitY >= movedTop)) summitY = movedTop;
            movedTop = Double.NaN;
        }
        return summitY == summitY ? summitY : Double.NEGATIVE_INFINITY;
    }

    /** Dense-rock volume the volcano erupted since the campaign started (m³). */
    public double eruptedM3(Plumbing p) {
        return p.budget().get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME) - eruptedAtStartM3;
    }

    /** Eruption time of the campaign so far (s), with the running eruption's, as {@link GoalKind#DURATION} counts it. */
    public double eruptionS(ConduitState running) {
        return eruptedS + (running != null && running.system.erupting ? counted(running) : 0);
    }

    /**
     * The time of an eruption a duration goal counts (s): a guided eruption with a time asked, up to that time (the plumbing's
     * clock of the style shown, {@link ConduitState#guidedTargetS}); what it wanes on after it, and any other eruption, all.
     */
    private static double counted(ConduitState c) {
        double elapsed = c.system.eruptionElapsedS;
        return c.guidedStyle != null && Double.isFinite(c.guidedTargetS) ? Math.min(elapsed, c.guidedTargetS) : elapsed;
    }

    /** The highest ground seen near the vent (block Y; NaN before it is read). */
    public double summitY() {
        return summitY;
    }

    public int vei() {
        return vei;
    }

    public double lavaM() {
        return lavaM;
    }

    /** Ends the campaign; a goal reached also ends the eruption it was running. */
    void finish(Plumbing p, Status how, String why) {
        status = how;
        note = why;
        if (solving != null) solving.cancel(false);
        solving = null;
        plan = null;
        if (how != Status.DONE || !opened) return;
        Phase phase = phases.get(index);
        ConduitState c = p.conduit(vent);
        if (c == null || !c.system.erupting) return;
        if (phase.kind == PhaseKind.GUIDED && c.guidedStyle != null) {
            p.wane(vent);
            note += "; the eruption wanes by itself";
        } else if (phase.kind == PhaseKind.MANUAL && c.manual != null) {
            p.close(vent);
            note += "; the manual eruption is stopped";
        }
    }

    /** Stops planning; a running eruption is left as it is. */
    public void cancel(Plumbing p) {
        finish(p, Status.CANCELLED, "cancelled");
    }

    /**
     * A new goal, and (unless null) a new plan from now. A running eruption the new plan's first
     * phase matches carries on as that phase; any other is waned or stopped, and the plan begins
     * once it is over.
     */
    public void retarget(Plumbing p, Goal to, List<Phase> plan) {
        goal = to;
        lavaM = 0;
        reached = false;
        check = true;
        if (plan == null || plan.isEmpty()) return;
        if (solving != null) solving.cancel(false);
        solving = null;
        this.plan = null;
        Phase was = phases.get(index);
        ConduitState c = p.conduit(vent);
        if (opened && c != null && c.system.erupting) {
            Phase first = plan.get(0);
            boolean same = first.kind == was.kind && (first.kind != PhaseKind.GUIDED || first.style == was.style);
            if (!same) {
                eruptedS += counted(c); // what it runs on while it wanes is not the new plan's
                if (was.kind == PhaseKind.GUIDED && c.guidedStyle != null) p.wane(vent);
                else if (was.kind == PhaseKind.MANUAL && c.manual != null) p.close(vent);
            }
            phases = List.copyOf(plan);
            index = 0;
            opened = same;
            if (same) phaseStartS = p.ageS;
        } else {
            phases = List.copyOf(plan);
            index = 0;
            opened = false;
        }
        ended = false;
        status = Status.RUNNING;
        note = "";
    }

    // ---- saved with the plumbing ----

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("vent", vent);
        JsonObject g = new JsonObject();
        g.addProperty("kind", goal.kind.name());
        g.addProperty("value", goal.value);
        g.addProperty("x", goal.x);
        g.addProperty("z", goal.z);
        o.add("goal", g);
        JsonArray list = new JsonArray();
        for (Phase ph : phases) {
            JsonObject e = new JsonObject();
            e.addProperty("kind", ph.kind.name());
            e.addProperty("style", ph.style == null ? "none" : ph.style.name());
            e.add("intensityKgPerS", number(ph.intensityKgPerS));
            e.add("fluxM3PerS", number(ph.fluxM3PerS));
            e.add("durationS", number(ph.durationS));
            list.add(e);
        }
        o.add("phases", list);
        o.addProperty("index", index);
        // a guided start being solved is not saved: after a load it is planned and solved again
        o.addProperty("opened", opened);
        o.addProperty("phaseStartS", phaseStartS);
        o.addProperty("startS", startS);
        o.addProperty("eruptedAtStartM3", eruptedAtStartM3);
        o.addProperty("eruptedS", eruptedS);
        o.addProperty("vei", vei);
        o.addProperty("collapseM3", collapseM3);
        o.add("summitY", number(summitY));
        o.addProperty("lavaM", lavaM);
        o.addProperty("reached", reached);
        o.addProperty("status", status.name());
        o.addProperty("note", note);
        return o;
    }

    static Campaign load(JsonObject o) throws IOException {
        Json.keys(o, "campaign", "vent", "goal", "phases", "index", "opened", "phaseStartS", "startS", "eruptedAtStartM3", "eruptedS", "vei",
                "collapseM3", "summitY", "lavaM", "reached", "status", "note");
        JsonObject g = Json.object(o, "goal");
        Json.keys(g, "goal", "kind", "value", "x", "z");
        Goal goal;
        try {
            goal = new Goal(GoalKind.valueOf(Json.string(g, "kind")), Json.number(g, "value"), Json.int32(g, "x"), Json.int32(g, "z"));
        } catch (IllegalArgumentException e) {
            throw new IOException("campaign: no goal " + g.get("kind"));
        }
        ArrayList<Phase> phases = new ArrayList<>();
        for (JsonElement el : Json.array(o, "phases")) {
            if (!el.isJsonObject()) throw new IOException("campaign: a phase is not an object");
            JsonObject e = el.getAsJsonObject();
            Json.keys(e, "phase", "kind", "style", "intensityKgPerS", "fluxM3PerS", "durationS");
            try {
                String style = Json.string(e, "style");
                phases.add(new Phase(PhaseKind.valueOf(Json.string(e, "kind")), style.equals("none") ? null : EruptionClassifier.Style.valueOf(style),
                        number(e, "intensityKgPerS"), number(e, "fluxM3PerS"), number(e, "durationS")));
            } catch (IllegalArgumentException x) {
                throw new IOException("campaign: " + x.getMessage());
            }
        }
        if (phases.isEmpty()) throw new IOException("campaign: no phases");
        Campaign c = new Campaign(Json.string(o, "vent"), goal, phases);
        c.index = Json.int32(o, "index");
        if (c.index < 0 || c.index >= phases.size()) throw new IOException("campaign: phase " + c.index + " of " + phases.size());
        c.opened = Json.bool(o, "opened");
        c.phaseStartS = Json.number(o, "phaseStartS");
        c.startS = Json.number(o, "startS");
        c.eruptedAtStartM3 = Json.number(o, "eruptedAtStartM3");
        c.eruptedS = Json.number(o, "eruptedS");
        c.vei = Json.int32(o, "vei");
        c.collapseM3 = Json.number(o, "collapseM3");
        c.summitY = number(o, "summitY");
        c.lavaM = Json.number(o, "lavaM");
        c.reached = Json.bool(o, "reached");
        try {
            c.status = Status.valueOf(Json.string(o, "status"));
        } catch (IllegalArgumentException e) {
            throw new IOException("campaign: no status " + o.get("status"));
        }
        c.note = Json.string(o, "note");
        return c;
    }

    /** NaN and infinities as text: the files hold finite numbers only. */
    private static JsonElement number(double v) {
        if (v != v) return new com.google.gson.JsonPrimitive("nan");
        if (Double.isInfinite(v)) return new com.google.gson.JsonPrimitive(v > 0 ? "inf" : "-inf");
        return new com.google.gson.JsonPrimitive(v);
    }

    private static double number(JsonObject o, String key) throws IOException {
        JsonElement e = o.get(key);
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            return switch (e.getAsString()) {
                case "nan" -> Double.NaN;
                case "inf" -> Double.POSITIVE_INFINITY;
                case "-inf" -> Double.NEGATIVE_INFINITY;
                default -> throw new IOException("\"" + key + "\" is not a number");
            };
        }
        return Json.number(o, key);
    }

    private static String need(String arg) {
        if (arg == null || arg.isEmpty()) throw new IllegalArgumentException("a value is missing");
        return arg;
    }

    private static double positive(String text) {
        double v = Double.parseDouble(text);
        if (!(v > 0) || Double.isInfinite(v)) throw new IllegalArgumentException(text + " is not above 0");
        return v;
    }
}
