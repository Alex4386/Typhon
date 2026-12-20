package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonObject;
import me.alex4386.typhon.core.field.CylinderConduction;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.store.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * A conduit from a feed to a vent: its real length, its radius, how long it has been quiet. It is
 * the {@link MagmaFeed} the conduit integrator sees: the body it draws on, with the conduit's own
 * geometry and openness. The radius starts from the dike that opened it and follows the wall heat
 * balance; a quiet conduit freezes shut from its walls.
 */
public final class ConduitState implements MagmaFeed {
    /** Feed ids: a sheet a user intruded (no body), a guided eruption's solved feed, the deep source; a positive id is a reservoir. */
    public static final int MANUAL = -1, GUIDED = -2, SOURCE = 0;
    /** The style follows what the eruption did over this much physical time, so it names the current phase (s). */
    public static final double STYLE_WINDOW_S = 6 * 3600;
    /** Thermal diffusivity of the wall rock (m²/s) and its conductivity (W/m/K) for the conduit's own heat balance. */
    static final double KAPPA = 1e-6, CONDUCTIVITY = 2.5;

    public final String vent;
    /** The vent's block: a fissure that focuses moves it to the segment left. */
    public int ventX, ventY, ventZ;
    public int feedId;
    /** The dike that opened it, or 0 (a user did). */
    public int dikeId;
    public double lengthM, radiusM, quietS;
    /**
     * The walls' heating history (s, on the conduction clock), as the surface held at the magma's temperature over
     * spans of time and back at the rock's while it rests. {@code hotS} is how long the present (or last) flow has run;
     * {@code earlierHotS} the flow before it, lumped into one span, and {@code restS} the rest between that span's end
     * and the present flow's start, or since the last flow ended. See {@link #heated}, {@link #rested} and {@link #wallFactor}.
     */
    public double hotS, earlierHotS, restS;
    /**
     * How long the conduit has held magma (s, on the flow clock, the one its transit L / u is on): every flow and rest
     * since it opened. It only grows. See {@link #aged} and {@link #heldAgeS}.
     */
    public double heldS;
    public double crustDensityKgPerM3;
    /** Wall-rock temperature along the conduit when it opened (°C). */
    public double wallC;
    /** A user plugged it: it stays in the list until its feed forgets it, and carries nothing. */
    public boolean closed;
    /** A user holds it open: its radius does not shrink and it does not freeze shut. */
    public boolean held;
    /** A manual eruption's steady state on the body it draws on, or null. */
    public ManualHold manual;
    /** The integrator: whether it erupts, for how long, and what style that is. */
    public final MagmaSystem system;
    MagmaFeed feed;
    /** Volume erupted through it since it opened (m³), and the gas it let out not yet given to the gas field (kg per species). */
    public double eruptedM3;
    /** What it erupted since a host last asked ({@link Plumbing#poll}): the output summed over {@link #pollS} seconds, and whether an eruption began or ended. */
    final VentOutput pollOut = new VentOutput();
    double pollS;
    boolean pollStarted, pollEnded;
    /**
     * The record of the eruption under way (products plan P8): what it erupted by product since it began (kg: lava and
     * dome effused at the vent, bombs thrown (the fountain whole: the launcher decided what of it coalesced, as for an
     * eruption of a sprint, so the record and its rebuilding count each kilogram once), column ash and density currents
     * (their solids: their gas leaves as gas),
     * and of all that what external water fragmented), over how long it
     * erupted (s), and its highest column (m over the vent).
     */
    double recLavaKg, recBombKg, recAshKg, recPdcKg, recWetKg, recS, recTopM;
    /** The output of the eruption's highest flux: its sizes and speeds stand for it. Not saved: after a load, the next step's. */
    VentOutput recPeak;
    /** The output that collapsed most: its collapse stands for the eruption's density currents. Not saved: {@link #recCollapsed} is. */
    VentOutput recCollapse;
    /**
     * The solids rate of {@link #recCollapse}'s collapse (kg/s), 0 where nothing collapsed yet. Saved with the record, so that
     * after a load a step replaces {@link #recCollapsed} only where it collapsed more than the one saved.
     */
    double recCollapseKgPerS;
    /**
     * {@link #recCollapse}'s collapse per kg of its solids, as the density currents summarise it (the {@code W_*} values of
     * {@code Pdc}), or null where nothing collapsed yet. Saved, so that an eruption that collapsed before a load still has
     * its density currents built from the record.
     */
    double[] recCollapsed;

    /**
     * Adds a step's output to the record of the eruption under way: rates averaged over {@code dtS}, of which it erupted
     * {@code eruptingS}. True where the output became the one that collapsed most ({@link #recCollapse}).
     */
    boolean record(VentOutput out, double dtS, double eruptingS) {
        if (!(out.massRateKgPerS > 0) || !(dtS > 0)) return false;
        recLavaKg += out.lavaKgPerS * dtS;
        recBombKg += out.bombKgPerS * dtS;
        recAshKg += out.ashSolidsKgPerS() * dtS; // the solids: the gas the ash went up with leaves as gas
        recPdcKg += out.pdcSolidsKgPerS() * dtS; // the solids, as of the ash
        recWetKg += out.wetKgPerS * dtS;
        recS += eruptingS;
        recTopM = Math.max(recTopM, out.plumeHeightM);
        if (recPeak == null || out.massRateKgPerS > recPeak.massRateKgPerS) recPeak = out;
        if (!(out.pdcSolidsKgPerS() > recCollapseKgPerS)) return false;
        recCollapse = out;
        recCollapseKgPerS = out.pdcSolidsKgPerS();
        return true;
    }

    void clearRecord() {
        recLavaKg = recBombKg = recAshKg = recPdcKg = recWetKg = recS = recTopM = recCollapseKgPerS = 0;
        recPeak = null;
        recCollapse = null;
        recCollapsed = null;
    }

    /** The last step's output, for dumps. */
    public VentOutput lastOutput = new VentOutput();
    /** The air over the vent as last tabulated (not saved: made again from the world's atmosphere). */
    me.alex4386.typhon.core.physics.Column.Air air;

    /** The air over the vent as last tabulated, or null before the first step. */
    public me.alex4386.typhon.core.physics.Column.Air air() {
        return air;
    }
    /**
     * How long the column has fed its umbrella without a break (s): the umbrella's radius grows with it
     * (not saved: an umbrella that was spreading when the world closed starts again).
     */
    public double umbrellaAgeS;
    /**
     * Water the vent drew from the closed crater lake over it and has not yet taken out of the lake's blocks (kg, under one
     * block's mass; products P15b). Not saved: what is lost on a reload is under a block.
     */
    double lakeOwedKg;
    /** The meltwater vault under the snow and ice over the vent (products P26d); null where the vent never erupted under ice. */
    SubglacialVault vault;
    /**
     * A guided eruption's targets: the style asked for (null: none), the mass rate asked for (NaN: the
     * solver's choice), and the duration it is sized for, counted like {@code system.eruptionElapsedS}
     * (NaN: no target; infinite: until stopped).
     */
    public EruptionClassifier.Style guidedStyle;
    public double guidedIntensityKgPerS = Double.NaN, guidedTargetS = Double.NaN;
    /**
     * A repeating guided eruption: the overpressure the plug that forms in the quiet conduit breaks at
     * (Pa), and the held recharge brings the feed back to it. NaN: no plug, a single eruption.
     */
    public double guidedPlugPa = Double.NaN;
    /**
     * The plug of degassed, jammed magma in its top (products plan P17a), or null: formed by the flow, moved by the magma
     * under it, gone where the flow fragments below it.
     */
    public DomePlug plug;
    /**
     * Magma the last Vulcanian explosion threw out of the conduit that the flow has not yet brought back (kg; products plan
     * P17b): until it has, nothing reaches the vent and no plug forms.
     */
    public double refillKg;
    /**
     * The gas the conduit's top puts into the dome over it (products plan P17c): the pressure under its plug, or the air's
     * where it has none, diffusing into the lava standing over the vent. Kept when the plug goes.
     */
    public final CarapaceGas carapace = new CarapaceGas();
    /** How long a Vulcanian explosion of this step lasted (s), for its products; 0 in a step without one. Not saved. */
    double blastS;
    /** The largest acceleration of the plug's slips in this step (m/s², products P17c); 0 in a step without one. Not saved. */
    double shakeMPerS2;
    /** The surroundings a requested style was last solved for. */
    VentEnvironment solvedFor;
    /** The surroundings over which the configuration last solved for a requested style keeps it; null for none known. Not saved. */
    me.alex4386.typhon.core.physics.StyleSolver.Holds holds;
    /** A style solved again on a worker for the surroundings {@code resolvingFor}; taken on the volcano's thread when done. Not saved. */
    java.util.concurrent.CompletableFuture<Plumbing.Resolved> resolving;
    VentEnvironment resolvingFor;
    /** The eruption columns of this conduit's steps on the volcano's thread, solved on a worker (a column takes milliseconds). Not saved. */
    final me.alex4386.typhon.core.physics.Column.Deferred columns =
            new me.alex4386.typhon.core.physics.Column.Deferred(me.alex4386.typhon.core.job.WorkerPool.shared());
    /**
     * A fissure: its segments along the strike, widest flow first to freeze last. A dike lays them out
     * where it opened the surface; a user or guided mode along a fissure vent's line. Empty for a pipe
     * (a crater vent, a breakout). While there are segments,
     * {@link #radiusM} is the pipe that carries the same flow under the same pressure gradient.
     */
    final ArrayList<Segment> segments = new ArrayList<>();
    /** Direction of the fissure's strike: along (cos, sin) in (x, z). */
    public double strikeRad;
    /** Whether it is drawn into the cells of its column, and with what share of a cell. Not saved. */
    boolean marked;
    double markedFraction;

    ConduitState(String vent, int ventX, int ventY, int ventZ, int feedId, MagmaFeed feed, ConduitConfig config) {
        this.vent = vent;
        this.ventX = ventX;
        this.ventY = ventY;
        this.ventZ = ventZ;
        this.feedId = feedId;
        this.feed = feed;
        this.system = new MagmaSystem(config);
        this.system.classifier.windowS = STYLE_WINDOW_S;
    }

    /**
     * Time a quiet conduit takes to freeze through (s): (a² / κ)(1 + L / (c ΔT)), a the distance heat
     * has to cross: the radius of a pipe, half the width of a fissure's widest segment.
     */
    public double freezeS() {
        Magma m = feed == null ? null : feed.magma();
        double undercooling = m == null ? 500 : Math.max(50, m.temperatureC() - wallC);
        double a = radiusM;
        if (!segments.isEmpty()) {
            a = 0;
            for (Segment s : segments) a = Math.max(a, s.widthM / 2);
        }
        return a * a / KAPPA * (1 + PhaseModel.LATENT_HEAT_J_PER_KG / (MagmaBudget.MAGMA_SPECIFIC_HEAT * undercooling));
    }

    /** 1 while magma flows, falling to 0 as the quiet conduit freezes: 1 − √(quiet / freeze). */
    public double openness() {
        if (closed || !(radiusM > 0)) return 0;
        if (held || manual != null) return 1;
        return Math.max(0, 1 - Math.sqrt(quietS / freezeS()));
    }

    /** The flux a conduit of this radius needs to stay open against its wall loss (m³/s): where the wall balance below is zero. */
    public double sustainingFluxM3PerS() {
        Magma m = feed == null ? null : feed.magma();
        if (m == null || !(radiusM > 0)) return 0;
        double conducted = wallLossWPerM2();
        double superheat = Math.max(1, m.temperatureC() - PhaseModel.solidusC(m.silicaWt(), m.waterWt()));
        // q_adv = Nu k ΔT / 2r with Nu = 1.615 Gz^(1/3), Gz = u (2r)² / (κ L): solved for u
        double nusselt = conducted * 2 * radiusM / (CONDUCTIVITY * superheat);
        double graetz = Math.pow(Math.max(3.66, nusselt) / 1.615, 3);
        return graetz * KAPPA * lengthM / (4 * radiusM * radiusM) * Math.PI * radiusM * radiusM;
    }

    /**
     * Advances the walls' clock over the flowing part of a step: {@code flowS} of flow. On a flow that starts in the
     * step, the step's {@code quietS} came before it and adds to the rest; on one that stops, {@link #rested} follows.
     */
    void heated(double flowS, double quietS, boolean stopped) {
        if (!stopped && flowS > 0 && hotS == 0) restS += quietS;
        hotS += flowS;
    }

    /**
     * Advances the walls' clock over {@code quietS} without flow. A flow that just stopped is lumped with the earlier one
     * into one span that keeps their total time and their time-weighted mean age, so that the walls' long-time memory
     * holds (a chosen closure).
     */
    void rested(double quietS) {
        if (hotS > 0) {
            double total = earlierHotS + hotS;
            restS = earlierHotS * restS / total;
            earlierHotS = total;
            hotS = 0;
        }
        restS += quietS;
    }

    /**
     * Duhamel's superposition of the wall's heat loss on its history (Carslaw &amp; Jaeger 1959, linear conduction): the
     * loss of walls hot for the present flow's time, less what the earlier span's heat still holds back, f(t) − f(t + rest)
     * + f(t + rest + earlier). It falls to a fresh wall's f(t) as the rest grows long against the earlier flow, and to
     * f(earlier + t) with no rest between.
     */
    double wallFactor(java.util.function.DoubleUnaryOperator f) {
        double t = Math.max(1, hotS);
        if (!(earlierHotS > 0)) return f.applyAsDouble(t);
        return Math.max(0, f.applyAsDouble(t) - f.applyAsDouble(t + restS) + f.applyAsDouble(t + restS + earlierHotS));
    }

    /** Advances how long the conduit has held magma by a step of the flow clock ({@code dtS}, the step its transit is on). */
    void aged(double dtS) {
        if (dtS > 0) heldS += dtS;
    }

    /**
     * How long the conduit has held magma (s, on the flow clock): every flow and every rest since it opened. The magma
     * that fills a new fissure is as hot as it came, and a slot's magma cools only over the time it has met the walls.
     * Not the walls' clock: their history runs on the conduction clock, which {@code speed.heatConduction} and
     * {@code speed.plumbing} scale, and a lumped history drops time.
     */
    double heldAgeS() {
        return heldS;
    }

    /**
     * The age its integrator freezes it on ({@link MagmaFeed#ageS}): {@link #heldAgeS}, but infinite for a pipe that repeats
     * behind a plug, which keeps the steady freezing speed (flag, thresholds table): planned on it, its first eruption would
     * otherwise trickle on its recharge until its magma has cooled, and the plug would not be met again within the interval
     * it was sized for.
     */
    @Override
    public double ageS() {
        return repeats() && segments.isEmpty() ? Double.POSITIVE_INFINITY : heldS;
    }

    /** Heat conducted into the wall per area (W/m²) after the walls' heating history ({@link #wallFactor}). */
    double wallLossWPerM2() {
        return wallFactor(this::wallLossWPerM2);
    }

    /** Heat conducted into the wall per area (W/m²) from walls hot for {@code sinceS}: (k ΔT / r) f(κ t / r²) (Carslaw & Jaeger). */
    double wallLossWPerM2(double sinceS) {
        Magma m = feed == null ? null : feed.magma();
        double hot = m == null ? 1000 : m.temperatureC();
        return CONDUCTIVITY * Math.max(0, hot - wallC) / radiusM * CylinderConduction.flux(Math.max(1e-6, KAPPA * sinceS / (radiusM * radiusM)));
    }

    /**
     * The wall heat balance over {@code dtS} of flow at a mean speed (Bruce & Huppert 1989):
     * dr/dt = (q_adv − q_cond) / (ρ (L + c ΔT)). Advection by the thermal-entry solution,
     * Nu = max(3.66, 1.615 Gz^(1/3)), Gz = (2r)² / (κ τ) on the time the magma at the top has met the walls,
     * τ = min(L / u, the conduit's age) ({@link #heldAgeS}): a pipe fills with magma as hot as it came, as a fissure does
     * ({@link #flow}). Flow that out-supplies the wall loss melts the wall back; weaker flow lets the conduit narrow.
     */
    void balance(double dtS, double speedMPerS) {
        Magma m = feed.magma();
        if (m == null || !(radiusM > 0) || !(dtS > 0)) return;
        double superheat = Math.max(0, m.temperatureC() - PhaseModel.solidusC(m.silicaWt(), m.waterWt()));
        double contact = speedMPerS > 0 ? Math.max(1, Math.min(Math.max(1, lengthM) / speedMPerS, heldAgeS())) : 0;
        double graetz = contact > 0 ? 4 * radiusM * radiusM / (KAPPA * contact) : 0;
        double nusselt = speedMPerS > 0 ? Math.max(3.66, 1.615 * Math.cbrt(graetz)) : 0;
        double advected = nusselt * CONDUCTIVITY * superheat / (2 * radiusM);
        double conducted = wallLossWPerM2();
        double rate = (advected - conducted) / (m.density() * (PhaseModel.LATENT_HEAT_J_PER_KG + MagmaBudget.MAGMA_SPECIFIC_HEAT * Math.max(1, m.temperatureC() - wallC)));
        if (held && rate < 0) return;
        radiusM = Math.max(0, radiusM + rate * dtS);
    }

    // ---- fissure segments ----

    /**
     * Nusselt number of laminar flow between parallel plates at a fixed wall temperature, on the
     * hydraulic diameter: fully developed, and the factors of the developing flow's local and mean
     * values on Gz^(1/3) (Lévêque; Shah &amp; London 1978).
     */
    static final double SLOT_NUSSELT = 7.54, SLOT_LEVEQUE_LOCAL = 1.233, SLOT_LEVEQUE_MEAN = 1.849;
    /** Passes of the flow split: each segment's viscosity follows the flow it gets, which follows the viscosity. */
    private static final int SPLIT_PASSES = 4;
    /** Passes of sizing a fissure for a flow: its widths follow the split, which follows the widths. */
    private static final int SIZE_PASSES = 8;

    /** The segments of a fissure, along its strike; empty for a pipe. */
    public List<Segment> segments() {
        return Collections.unmodifiableList(segments);
    }

    /** Active length of the fissure along its strike (m): the sum of its segments; 0 for a pipe. */
    public double fissureLengthM() {
        double l = 0;
        for (Segment s : segments) l += s.lengthM;
        return l;
    }

    /**
     * The fountain over the segment at {@code index} (m), as last erupted: its own slot's ({@link VentOutput#slotFountainHeightM});
     * the conduit's mixed height where the output was solved for other segments (one froze since), 0 with no output.
     */
    public double fountainHeightM(int index) {
        VentOutput o = lastOutput;
        if (o == null) return 0;
        return o.slotJetSpeedMPerS != null && o.slotJetSpeedMPerS.length == segments.size() ? o.slotFountainHeightM(index) : o.fountainHeightM;
    }

    /** The segments as the conduit's slots, in their order: length, width and the fluidity of their own cooling; null for a pipe. */
    @Override
    public me.alex4386.typhon.core.physics.Fissure fissure() {
        int n = segments.size();
        if (n == 0) return null;
        double[] l = new double[n], w = new double[n], f = new double[n];
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            l[i] = s.lengthM;
            w[i] = s.widthM;
            f[i] = s.fluidity;
        }
        return new me.alex4386.typhon.core.physics.Fissure(l, w, f);
    }

    /**
     * Sets the pipe the integrator sees from the segments: the one of the same hydraulic conductance
     * for the feed's magma, π r⁴ / 8 = Σ l w³ (η / η_i) / 12 (Poiseuille in a pipe and in a slot), so
     * the flow under a pressure gradient is the fissure's.
     */
    void fitRadius() {
        if (segments.isEmpty()) return;
        radiusM = Math.pow(2 * conductance() / (3 * Math.PI), 0.25);
    }

    /**
     * Sets the pipe the conduit carries as, {@code r}: a fissure's segments widen or narrow alike, by
     * the cube root of the conductance asked for over theirs (π r⁴ / 8 = Σ l w³ (η / η_i) / 12), so
     * the flow under a pressure gradient is that pipe's and the split between them stays as it was.
     */
    void size(double r) {
        double sum = conductance();
        if (!segments.isEmpty() && sum > 0 && r > 0) {
            double k = Math.cbrt(1.5 * Math.PI * r * r * r * r / sum);
            for (Segment s : segments) s.widthM *= k;
        }
        radiusM = r;
    }

    /**
     * The pipe of the same conductance as a whole elliptical fissure of that opening and stretch, as it
     * opens: Σ l w³ → b w³ 3π/16, so r = (b w³ / 8)^(1/4). For the coarse model, which does not follow the segments.
     */
    public static double fissureRadiusM(double widestM, double stretchM) {
        return Math.pow(Math.max(0, stretchM) * widestM * widestM * widestM / 8, 0.25);
    }

    private static double weight(Segment s) {
        return s.lengthM * s.widthM * s.widthM * s.widthM * s.fluidity;
    }

    /** Σ l w³ (η / η_i) of the segments: what each carries is its term over this. */
    private double conductance() {
        double sum = 0;
        for (Segment s : segments) sum += weight(s);
        return sum;
    }

    /** Share of the flow a segment carries under the common pressure gradient: l w³ / η_i over all (Wylie et al. 1999). */
    public double share(Segment s) {
        double sum = conductance();
        return sum > 0 ? weight(s) / sum : 0;
    }

    /**
     * The wall heat balance of each segment over {@code dtS} of flow at {@code fluxM3PerS} through the
     * whole fissure (Bruce &amp; Huppert 1989), taken where a segment closes first: at its top, where
     * its magma has given the most heat to the walls.
     * <ul>
     * <li>The flow splits as l w³ / η_i under the common pressure gradient; a segment's speed is its
     * flow over its cross-section.</li>
     * <li>The magma's superheat over the solidus falls along the conduit as e^(−NTU), NTU = h A / (ρ c Q_i)
     * with h from the mean Nusselt number of a slot, max(7.54, 1.849 Gz^(1/3)) on the hydraulic
     * diameter 2w (heat-exchanger form; Shah &amp; London 1978). Written on the time the magma at the top
     * has met the walls, τ: NTU = Nu k τ / (ρ c w²), Gz = (2w)² / (κ τ). τ is its transit L / u once the
     * conduit has held magma that long ({@link #ageS}), else that age: the magma that filled the fissure
     * came in hot, and the cooling builds up to the steady one over the transit (a hot start relaxes to
     * the steady state so in Taylor-West &amp; Llewellin 2025). Its viscosity is that of the magma at
     * the log-mean superheat, with the crystals of that temperature; the split is solved again with
     * it, a few passes (Wylie et al. 1999).</li>
     * <li>At the top, advection gives the wall the local Nusselt number, max(7.54, 1.233 Gz^(1/3)),
     * times the superheat left; conduction takes k ΔT / √(π κ t) into the plane wall (Carslaw &amp;
     * Jaeger 1959).</li>
     * <li>dw/dt = 2 (q_adv − q_cond) / (ρ (L + c ΔT)), on both walls.</li>
     * </ul>
     * Narrow segments lose their superheat before the top and freeze first, and the widest takes the
     * flow they lose. Frozen segments are gone.
     *
     * @return whether the fissure is down to one segment from more
     */
    boolean flow(double dtS, double fluxM3PerS) {
        Magma m = feed.magma();
        if (m == null || segments.isEmpty() || !(dtS > 0)) return false;
        int before = segments.size(), n = segments.size();
        double rho = m.density();
        double[] top = split(m, fluxM3PerS, heldAgeS());
        double[] rate = new double[n];
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            rate[i] = 2 * (top[i] - planeWallLossWPerM2(s)) / (rho * (PhaseModel.LATENT_HEAT_J_PER_KG + MagmaBudget.MAGMA_SPECIFIC_HEAT
                    * Math.max(1, m.temperatureC() - s.wallC)));
        }
        for (int i = n - 1; i >= 0; i--) {
            if (held && rate[i] < 0) continue;
            Segment s = segments.get(i);
            s.widthM = Math.max(0, s.widthM + rate[i] * dtS);
            if (!(s.widthM > 0)) segments.remove(i);
        }
        if (segments.isEmpty()) radiusM = 0;
        else fitRadius();
        return before > 1 && segments.size() == 1;
    }

    /**
     * The split of {@code fluxM3PerS} between the segments (see {@link #flow}): sets each segment's
     * fluidity, and returns the heat its flow gives the wall at its top (W/m²). {@code ageS} is how long
     * the conduit has held magma; infinite for the steady split.
     */
    private double[] split(Magma m, double fluxM3PerS, double ageS) {
        int n = segments.size();
        double solidus = PhaseModel.solidusC(m.silicaWt(), m.waterWt()), superheat = Math.max(0, m.temperatureC() - solidus);
        double rho = m.density(), length = Math.max(1, lengthM);
        double eta = m.viscosity(m.waterWt());
        double[] top = new double[n];
        for (int pass = 0; pass < SPLIT_PASSES; pass++) {
            double sum = conductance();
            double[] fluidity = new double[n];
            for (int i = 0; i < n; i++) {
                Segment s = segments.get(i);
                double w = s.widthM, hydraulic = 2 * w;
                double q = sum > 0 && fluxM3PerS > 0 ? fluxM3PerS * weight(s) / sum : 0;
                double u = q / (s.lengthM * w);
                if (!(u > 0) || !(superheat > 0)) {
                    top[i] = 0;
                    fluidity[i] = s.fluidity;
                    continue;
                }
                // the magma at the top has met the walls for its transit, or for as long as the conduit has held magma
                double contact = Math.max(1, Math.min(length / u, ageS));
                double graetz = hydraulic * hydraulic / (KAPPA * contact);
                double mean = Math.max(SLOT_NUSSELT, SLOT_LEVEQUE_MEAN * Math.cbrt(graetz));
                double local = Math.max(SLOT_NUSSELT, SLOT_LEVEQUE_LOCAL * Math.cbrt(graetz));
                double ntu = mean * CONDUCTIVITY * contact / (rho * MagmaBudget.MAGMA_SPECIFIC_HEAT * w * w);
                top[i] = local * CONDUCTIVITY * superheat * Math.exp(-ntu) / hydraulic;
                double meanC = solidus + superheat * (ntu > 1e-9 ? -Math.expm1(-ntu) / ntu : 1);
                Magma cooled = new Magma(m.silicaWt(), meanC, m.waterWt(), m.co2Wt(), m.sulfurWt(),
                        Math.max(m.crystalFraction(), 1 - PhaseModel.meltFraction(meanC, m.silicaWt(), m.waterWt())), m.metals());
                fluidity[i] = Math.min(1, eta / cooled.viscosity(m.waterWt()));
            }
            for (int i = 0; i < n; i++) segments.get(i).fluidity = fluidity[i];
        }
        return top;
    }

    /**
     * Sets the pipe the conduit carries as for a flow it is sized for: as {@link #size(double)}, with
     * each segment's magma cooled as that flow cools it ({@link #flow}'s split at the conduit's age, solved
     * again with the widths, a few passes). The segments then carry that flow under the pipe's pressure
     * gradient. A fissure that opens now is sized as hot as its magma came, as the style solver lays it.
     */
    void size(double r, double fluxM3PerS) {
        Magma m = feed == null ? null : feed.magma();
        if (m == null || segments.isEmpty() || !(fluxM3PerS > 0)) {
            size(r);
            return;
        }
        for (int pass = 0; pass < SIZE_PASSES; pass++) {
            split(m, fluxM3PerS, heldAgeS());
            size(r);
        }
    }

    /** Heat conducted into a segment's plane wall per area (W/m²) after the walls' heating history ({@link #wallFactor}). */
    double planeWallLossWPerM2(Segment s) {
        return wallFactor(t -> planeWallLossWPerM2(s, t));
    }

    /** Heat conducted into a segment's plane wall per area (W/m²) from walls hot for {@code sinceS}: k ΔT / √(π κ t). */
    double planeWallLossWPerM2(Segment s, double sinceS) {
        Magma m = feed == null ? null : feed.magma();
        double hot = m == null ? 1000 : m.temperatureC();
        return CONDUCTIVITY * Math.max(0, hot - s.wallC) / Math.sqrt(Math.PI * KAPPA * Math.max(1e-6, sinceS));
    }

    /** A column magma comes out at, and the share of the conduit's output it gets. */
    public record Source(int x, int z, double share) {}

    /**
     * Where the output comes out: the block columns of each segment along the strike, each segment's
     * share of the flow split evenly between its columns. Empty for a pipe (the host's vent says).
     */
    public List<Source> sources(double metresPerBlock) {
        return sources(metresPerBlock, null);
    }

    /**
     * As {@link #sources(double)}, each segment with its own share of a product instead of its share of the flow: one a
     * segment, in their order (a slot's share of what the conduit throws, {@code VentOutput#slotThrownShare}). The flow's
     * shares where it is null or not one a segment (the segments changed since it was solved).
     */
    public List<Source> sources(double metresPerBlock, double[] segmentShares) {
        List<Source> out = new ArrayList<>();
        boolean own = segmentShares != null && segmentShares.length == segments.size();
        double sum = 0;
        if (own) for (double s : segmentShares) sum += Math.max(0, s);
        else sum = conductance();
        if (!(sum > 0)) return out;
        double cos = Math.cos(strikeRad), sin = Math.sin(strikeRad);
        // a column two segments touch gets both shares
        java.util.LinkedHashMap<Long, Double> shares = new java.util.LinkedHashMap<>();
        for (int i = 0; i < segments.size(); i++) {
            Segment s = segments.get(i);
            LinkedHashSet<Long> columns = new LinkedHashSet<>();
            double half = s.lengthM / 2 / metresPerBlock;
            // two samples a block along the segment, at the middles of equal steps
            int steps = Math.max(1, (int) Math.ceil(4 * half));
            for (int k = 0; k < steps; k++) {
                double a = -half + 2 * half * (k + 0.5) / steps;
                columns.add((long) (int) Math.floor(s.x + a * cos) << 32 | (int) Math.floor(s.z + a * sin) & 0xffffffffL);
            }
            double each = (own ? Math.max(0, segmentShares[i]) : weight(s)) / sum / columns.size();
            if (!(each > 0)) continue;
            for (long c : columns) shares.merge(c, each, Double::sum);
        }
        for (var e : shares.entrySet()) out.add(new Source((int) (e.getKey() >> 32), (int) (long) e.getKey(), e.getValue()));
        return out;
    }

    /**
     * The mean of a column value over each segment's block columns, sampled as {@link #sources} samples them, in the
     * segments' order; null for a pipe.
     */
    double[] perSegment(double metresPerBlock, PlumbingWorld.StandingLava at) {
        int n = segments.size();
        if (n == 0) return null;
        double cos = Math.cos(strikeRad), sin = Math.sin(strikeRad);
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            double half = s.lengthM / 2 / metresPerBlock, sum = 0;
            int steps = Math.max(1, (int) Math.ceil(4 * half));
            for (int k = 0; k < steps; k++) {
                double a = -half + 2 * half * (k + 0.5) / steps;
                sum += at.depthM((int) Math.floor(s.x + a * cos), (int) Math.floor(s.z + a * sin));
            }
            out[i] = sum / steps;
        }
        return out;
    }

    /**
     * The sum of a column value over each segment's block columns, as {@link #sources} finds them, in the segments' order; a
     * column two segments touch is split between them. Null for a pipe.
     */
    double[] perSegmentSum(double metresPerBlock, PlumbingWorld.StandingLava at) {
        int n = segments.size();
        if (n == 0) return null;
        double cos = Math.cos(strikeRad), sin = Math.sin(strikeRad);
        List<LinkedHashSet<Long>> columns = new ArrayList<>(n);
        java.util.HashMap<Long, Integer> touching = new java.util.HashMap<>();
        for (Segment s : segments) {
            LinkedHashSet<Long> own = new LinkedHashSet<>();
            double half = s.lengthM / 2 / metresPerBlock;
            int steps = Math.max(1, (int) Math.ceil(4 * half));
            for (int k = 0; k < steps; k++) {
                double a = -half + 2 * half * (k + 0.5) / steps;
                own.add((long) (int) Math.floor(s.x + a * cos) << 32 | (int) Math.floor(s.z + a * sin) & 0xffffffffL);
            }
            for (long c : own) touching.merge(c, 1, Integer::sum);
            columns.add(own);
        }
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            double sum = 0;
            for (long c : columns.get(i)) {
                double v = at.depthM((int) (c >> 32), (int) c);
                if (v != 0) sum += v / touching.get(c);
            }
            out[i] = sum;
        }
        return out;
    }

    /** Heat the flowing conduit gives its walls over {@code eruptingS} of flow (J): per segment for a fissure, the whole pipe else. */
    double wallHeatJ(Segment s, double eruptingS) {
        if (s != null) return planeWallLossWPerM2(s) * 2 * s.lengthM * lengthM * eruptingS;
        return wallLossWPerM2() * 2 * Math.PI * radiusM * lengthM * eruptingS;
    }

    @Override
    public Magma magma() {
        return feed == null ? null : feed.magma();
    }

    @Override
    public double overpressurePa() {
        return holdsPressure() ? manual.pressurePa : feed.overpressurePa();
    }

    @Override
    public void overpressurePa(double pa) {
        if (!holdsPressure()) feed.overpressurePa(pa); // a manual eruption's pressure hold keeps it
    }

    @Override
    public double capacityM3PerPa() {
        return feed.capacityM3PerPa();
    }

    @Override
    public double inflowM3PerS() {
        // a supply hold on a reservoir: the supply comes in through the conduit's step (the source takes it as its own supply)
        return feed.inflowM3PerS() + (manual != null ? manual.inflowM3PerS : 0);
    }

    @Override
    public double conduitLengthM() {
        return lengthM;
    }

    @Override
    public double conduitRadiusM() {
        return radiusM;
    }

    @Override
    public double meanCrustDensityKgPerM3() {
        return crustDensityKgPerM3;
    }

    @Override
    public boolean open() {
        return feed != null && openness() > 0;
    }

    @Override
    public void withdraw(double m3, VentOutput out) {
        eruptedM3 += m3;
        if (holdsPressure()) manual.pendingM3 += m3; // replaced from below and booked by the plumbing
        else feed.withdraw(m3, out);
    }

    @Override
    public double ruptureLimitPa() {
        return feed.ruptureLimitPa();
    }

    /** What the conduit draws on: a reservoir, the deep source, or a guided eruption's solved feed. */
    public MagmaFeed feed() {
        return feed;
    }

    @Override
    public boolean heldOpen() {
        return held || manual != null;
    }

    /**
     * The overpressure at the inlet that moves its dome plug (its static limit, {@link DomePlug#inletOverpressurePa}), or
     * the guided plug's ({@link #guidedPlugPa}, until P17b gives guided repeats to the dome plug), whichever is more;
     * else the feed's.
     */
    @Override
    public double plugPa() {
        double own = plug != null ? plug.inletOverpressurePa(lengthM, crustDensityKgPerM3) : Double.NaN;
        if (own == own && guidedPlugPa == guidedPlugPa) return Math.max(own, guidedPlugPa);
        if (own == own) return own;
        return guidedPlugPa == guidedPlugPa ? guidedPlugPa : feed.plugPa();
    }

    /** Whether it is a repeating guided conduit: it stays when quiet and opens again when its feed breaks the plug. */
    public boolean repeats() {
        return guidedPlugPa == guidedPlugPa;
    }

    @Override
    public double imposedFluxM3PerS() {
        return holdsPressure() ? manual.effectiveFluxM3PerS : Double.NaN;
    }

    /** Whether a manual eruption holds its body's pressure (under a supply hold the body's own pressure drives the conduit). */
    boolean holdsPressure() {
        return manual != null && !manual.supply;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("vent", vent);
        o.addProperty("x", ventX);
        o.addProperty("y", ventY);
        o.addProperty("z", ventZ);
        o.addProperty("feed", feedId);
        o.addProperty("dike", dikeId);
        o.addProperty("lengthM", lengthM);
        o.addProperty("radiusM", radiusM);
        o.addProperty("quietS", quietS);
        o.addProperty("hotS", hotS);
        o.addProperty("earlierHotS", earlierHotS);
        o.addProperty("restS", restS);
        o.addProperty("heldS", heldS);
        o.addProperty("crustDensityKgPerM3", crustDensityKgPerM3);
        o.addProperty("wallC", wallC);
        o.addProperty("closed", closed);
        o.addProperty("held", held);
        o.addProperty("erupting", system.erupting);
        o.addProperty("eruptionElapsedS", system.eruptionElapsedS);
        o.addProperty("eruptionM3", system.eruptedM3);
        o.addProperty("crustAgeS", system.crustAgeS);
        o.addProperty("eruptedM3", eruptedM3);
        JsonObject f = new JsonObject();
        if (manual != null) {
            f.addProperty("fluxM3PerS", manual.fluxM3PerS);
            f.addProperty("overpressurePa", manual.pressurePa);
            f.addProperty("requested", manual.requested == null ? "" : manual.requested.name());
            f.addProperty("keepStyle", manual.keepStyle);
            f.addProperty("supply", manual.supply);
            f.addProperty("fluxNowM3PerS", manual.effectiveFluxM3PerS);
        }
        o.add("manual", f); // empty unless a manual eruption holds it
        JsonObject g = new JsonObject();
        if (guidedStyle != null) {
            g.addProperty("style", guidedStyle.name());
            g.addProperty("intensityKgPerS", guidedIntensityKgPerS == guidedIntensityKgPerS ? guidedIntensityKgPerS : -1);
            g.addProperty("targetS", guidedTargetS == guidedTargetS ? (Double.isInfinite(guidedTargetS) ? -2 : guidedTargetS) : -1);
            g.addProperty("plugPa", repeats() ? guidedPlugPa : -1);
            g.add("feed", feed instanceof GuidedFeed solved ? solved.toJson() : new JsonObject()); // empty on a reservoir
        }
        o.add("guided", g); // empty unless a guided start set it
        o.addProperty("strikeRad", strikeRad);
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        for (Segment s : segments) list.add(s.toJson());
        o.add("segments", list);
        com.google.gson.JsonArray rec = new com.google.gson.JsonArray();
        for (double v : new double[] {recLavaKg, recBombKg, recAshKg, recPdcKg, recWetKg, recS, recTopM, recCollapseKgPerS}) rec.add(v);
        o.add("record", rec);
        com.google.gson.JsonArray collapsed = new com.google.gson.JsonArray();
        if (recCollapsed != null) for (double v : recCollapsed) collapsed.add(v);
        o.add("collapsed", collapsed); // empty where nothing collapsed
        o.add("plug", plug != null ? plug.toJson() : new JsonObject()); // empty where it has none
        o.addProperty("refillKg", refillKg);
        o.add("carapace", carapace.toJson());
        o.add("vault", vault != null ? vault.toJson() : new JsonObject()); // empty where it has none
        return o;
    }

    static final String[] KEYS = {"vent", "x", "y", "z", "feed", "dike", "lengthM", "radiusM", "quietS", "hotS", "earlierHotS", "restS", "heldS", "crustDensityKgPerM3", "wallC", "closed",
            "held", "erupting", "eruptionElapsedS", "eruptionM3", "crustAgeS", "eruptedM3", "manual", "guided", "strikeRad", "segments", "record",
            "collapsed", "plug", "refillKg", "carapace", "vault"};

    void read(JsonObject o) throws IOException {
        dikeId = Json.int32(o, "dike");
        lengthM = Json.number(o, "lengthM");
        radiusM = Json.number(o, "radiusM");
        quietS = Json.number(o, "quietS");
        hotS = Json.number(o, "hotS");
        earlierHotS = Json.number(o, "earlierHotS");
        restS = Json.number(o, "restS");
        heldS = Json.number(o, "heldS");
        crustDensityKgPerM3 = Json.number(o, "crustDensityKgPerM3");
        wallC = Json.number(o, "wallC");
        closed = Json.bool(o, "closed");
        held = Json.bool(o, "held");
        system.erupting = Json.bool(o, "erupting");
        system.eruptionElapsedS = Json.number(o, "eruptionElapsedS");
        system.eruptedM3 = Json.number(o, "eruptionM3");
        system.crustAgeS = Json.number(o, "crustAgeS");
        eruptedM3 = Json.number(o, "eruptedM3");
        strikeRad = Json.number(o, "strikeRad");
        com.google.gson.JsonArray rec = Json.array(o, "record");
        if (rec.size() != 8) throw new IOException("an eruption record of " + rec.size() + " values");
        recLavaKg = rec.get(0).getAsDouble();
        recBombKg = rec.get(1).getAsDouble();
        recAshKg = rec.get(2).getAsDouble();
        recPdcKg = rec.get(3).getAsDouble();
        recWetKg = rec.get(4).getAsDouble();
        recS = rec.get(5).getAsDouble();
        recTopM = rec.get(6).getAsDouble();
        recCollapseKgPerS = rec.get(7).getAsDouble();
        com.google.gson.JsonArray collapsed = Json.array(o, "collapsed");
        recCollapsed = null;
        if (collapsed.size() > 0) {
            recCollapsed = new double[collapsed.size()];
            for (int i = 0; i < recCollapsed.length; i++) recCollapsed[i] = collapsed.get(i).getAsDouble();
        }
        JsonObject plugged = Json.object(o, "plug");
        plug = plugged.size() > 0 ? DomePlug.fromJson(plugged) : null;
        refillKg = Json.number(o, "refillKg");
        JsonObject vaulted = Json.object(o, "vault");
        vault = vaulted.size() == 0 ? null : SubglacialVault.fromJson(vaulted);
        if (!(refillKg >= 0)) throw new IOException("a conduit's refill out of range");
        carapace.read(Json.object(o, "carapace"));
        segments.clear();
        for (com.google.gson.JsonElement e : Json.array(o, "segments")) {
            if (!e.isJsonObject()) throw new IOException("a segment is not an object");
            Segment s = Segment.fromJson(e.getAsJsonObject());
            if (!(s.widthM > 0 && s.lengthM > 0)) throw new IOException("a segment without width or length");
            segments.add(s);
        }
        JsonObject m = Json.object(o, "manual");
        if (m.size() > 0) {
            Json.keys(m, "manual", "fluxM3PerS", "overpressurePa", "requested", "keepStyle", "supply", "fluxNowM3PerS");
            manual = new ManualHold();
            manual.fluxM3PerS = Json.number(m, "fluxM3PerS");
            manual.pressurePa = Json.number(m, "overpressurePa");
            String requested = Json.string(m, "requested");
            try {
                manual.requested = requested.isEmpty() ? null : EruptionClassifier.Style.valueOf(requested);
            } catch (IllegalArgumentException x) {
                throw new IOException("a style this version does not know: " + requested);
            }
            manual.keepStyle = Json.bool(m, "keepStyle");
            manual.supply = Json.bool(m, "supply");
            manual.effectiveFluxM3PerS = Json.number(m, "fluxNowM3PerS");
        }
        JsonObject g = Json.object(o, "guided");
        if (g.size() == 0) return;
        Json.keys(g, "guided", "style", "intensityKgPerS", "targetS", "plugPa", "feed");
        try {
            guidedStyle = EruptionClassifier.Style.valueOf(Json.string(g, "style"));
        } catch (IllegalArgumentException x) {
            throw new IOException("a style this version does not know: " + Json.string(g, "style"));
        }
        double intensity = Json.number(g, "intensityKgPerS"), target = Json.number(g, "targetS");
        guidedIntensityKgPerS = intensity < 0 ? Double.NaN : intensity;
        guidedTargetS = target == -2 ? Double.POSITIVE_INFINITY : target < 0 ? Double.NaN : target;
        double plug = Json.number(g, "plugPa");
        guidedPlugPa = plug < 0 ? Double.NaN : plug;
    }
}
