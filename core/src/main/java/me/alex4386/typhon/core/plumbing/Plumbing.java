package me.alex4386.typhon.core.plumbing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.physics.StyleSolver;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.products.ExplosionCrater;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.stress.DikePlane;
import me.alex4386.typhon.core.stress.PorePressure;
import me.alex4386.typhon.core.physics.RateStateFriction;
import me.alex4386.typhon.core.stress.Seismicity;
import me.alex4386.typhon.core.stress.StressField;
import me.alex4386.typhon.core.water.WaterBudget;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The magma plumbing of one volcano: its site and deep source, the dikes and sills on their way,
 * its conduits, and the books of where its magma went. Reservoirs belong to the world
 * ({@link PlumbingWorld}); a volcano steps the ones nearest to its site. Stepped by the
 * {@code plumbing} engine on the world's clock; nothing here draws a random number, and nothing
 * decides an eruption: a conduit exists where a dike reached the surface or a user opened one.
 */
public final class Plumbing {
    public enum Intrusion { DIKE, SILL }

    /** What a conduit a user opens draws on. */
    public enum FeedChoice { MANUAL, RESERVOIR }

    /**
     * The record of an eruption (products plan P8): when it ended in the volcano's age (s), the dense volume
     * it erupted (m³), its style from its product shares, its vent's name and block, its silica (wt%) and crystals (volume fraction), what it
     * erupted by product (kg: lava and dome, bombs, the solids of the column ash and of the density currents), of that what external water
     * fragmented (kg), the water over its vent (m), its highest column (m over the vent), how long it erupted
     * (s), and whether it ran inside a sprint (its products are built from this record, {@link AgedProducts})
     * or live (its products were placed as it ran).
     */
    public record AgedEruption(double atS, double volumeM3, EruptionClassifier.Style style, String vent, int x, int y, int z, double silicaWt,
                               double crystalFraction, double lavaKg, double bombKg, double ashKg, double pdcKg, double wetKg, double waterDepthM, double columnTopM,
                               double durationS, boolean sprint) {
        /** All it erupted (kg). */
        public double massKg() {
            return lavaKg + bombKg + ashKg + pdcKg;
        }
    }

    /**
     * A record as a flat array (saves write hundreds of them): style, vent, x, y, z, then the numbers in the record's
     * order from atS, and whether it ran in a sprint.
     */
    static JsonArray agedJson(AgedEruption e) {
        JsonArray a = new JsonArray();
        a.add(e.style == null ? "" : e.style.name());
        a.add(e.vent);
        a.add(e.x);
        a.add(e.y);
        a.add(e.z);
        for (double v : new double[] {e.atS, e.volumeM3, e.silicaWt, e.crystalFraction, e.lavaKg, e.bombKg, e.ashKg, e.pdcKg, e.wetKg, e.waterDepthM, e.columnTopM,
                e.durationS}) a.add(v);
        a.add(e.sprint);
        return a;
    }

    static AgedEruption agedOf(JsonElement el) throws IOException {
        if (!el.isJsonArray() || el.getAsJsonArray().size() != 18) throw new IOException("an aged eruption that is not a record of 18 values");
        JsonArray a = el.getAsJsonArray();
        try {
            String style = a.get(0).getAsString();
            EruptionClassifier.Style st = style.isEmpty() ? null : EruptionClassifier.Style.valueOf(style);
            double[] v = new double[12];
            for (int i = 0; i < 12; i++) v[i] = a.get(5 + i).getAsDouble();
            return new AgedEruption(v[0], v[1], st, a.get(1).getAsString(), a.get(2).getAsInt(), a.get(3).getAsInt(), a.get(4).getAsInt(), v[2], v[3],
                    v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11], a.get(17).getAsBoolean());
        } catch (IllegalArgumentException | UnsupportedOperationException | IllegalStateException x) {
            throw new IOException("an aged eruption this version cannot read: " + x.getMessage());
        }
    }

    /** What a vent did since it was last asked about: the mean output over {@code seconds} of the world's clock. */
    public record Poll(EruptionDriver.Tick tick, double seconds) {}

    /** A sprint under way: exact (the live model at a pace), or coarse (the reduced model, {@link CoarseSprint}). */
    public record SprintStatus(double targetYears, double doneYears, boolean through, boolean exact, double pace) {}

    /**
     * What the coarse sprint is held to against the exact model (its acceptance test, {@code CoarseSprintAcceptanceTest}):
     * reservoir volume and depth within this factor, mean temperature within this (K), eruption count
     * within one or this share. The reply of a coarse sprint states them.
     */
    public static final double COARSE_VOLUME_FACTOR = 2, COARSE_TEMPERATURE_K = 100, COARSE_ERUPTION_SHARE = 0.3;

    public static final double YEAR_S = ConduitConfig.YEAR_S;
    /** Radius of the conduit a user opens (m): a boundary condition the style solver or the user replaces. */
    public static final double USER_CONDUIT_RADIUS_M = 10;
    /** A dike whose blade passes this near the main vent (blocks) erupts from it; farther away it opens a flank vent. */
    public static final int MAIN_VENT_BLOCKS = 24;
    /** Diameter of the bubbles that leave a convecting reservoir (m). */
    static final double RESERVOIR_BUBBLE_M = 1e-3;
    /** Density contrast of settling crystals (kg/m³), Richardson–Zaki exponent of hindered settling. */
    static final double CRYSTAL_CONTRAST = 300, HINDERED_EXPONENT = 4.65;
    /**
     * Effective viscosity (Pa s) of a body's wall rock at its overpressure {@code overpressurePa} and the
     * temperature {@code wallC} (°C) of its roof: the power-law creep of wet Westerly granite (Hansen &amp;
     * Carter 1983, as Jellinek &amp; DePaolo 2003, eq. 19, use it for chamber walls), at the flow stress
     * σ = 3/2 ΔP the overpressure puts on the wall (their eq. 21). Flagged: the granite law for every wall
     * rock, also outside the 546–740 °C it was measured at; the roof's temperature for the whole wall.
     */
    static double wallViscosityPaS(double overpressurePa, double wallC) {
        return Seismicity.creepViscosityPaS(1.5 * overpressurePa, wallC);
    }
    /**
     * A dike whose plane dips less than this stops rising and settles (where a sill may open): the
     * sheet then runs further than it rises, and the sill is the closer of the two forms this model has
     * (flagged: a representation limit, not a physical threshold).
     */
    static final double DIKE_LEAST_DIP_RAD = Math.PI / 4;
    /** A sprint aims at this many steps per repose of the source, and at most this much volcano time per step (s). */
    static final double SPRINT_STEPS_PER_REPOSE = 50, SPRINT_MAX_STEP_S = 1e7;
    /** A sprint halves its pace while the heat field is further behind than this (s of the world's clock). */
    static final double SPRINT_HEAT_LAG_S = 60;
    static final int MAX_EVENTS = 256;
    private static final int MAX_AGED = 512;

    public final long uid;
    final PlumbingWorld world;
    final SettingsLayer settings;
    private final Supplier<ScaleDomain> domainOf;
    final ConduitConfig config;
    public ControlMode mode = ControlMode.MANUAL;
    /** False while the volcano is paused: nothing of it is stepped. */
    public boolean enabled = true;
    /** Name and place of the main vent. */
    public String mainVent = "main";
    public int ventX, ventY, ventZ;
    /** Told of a flank vent the moment its dike breaks out, before the event is drained. */
    public Consumer<PlumbingEvent.FlankBreakout> onFlank = e -> {};
    /** Told of a fissure that froze down to one segment, before the event is drained. */
    public Consumer<PlumbingEvent.FissureFocused> onFocused = e -> {};
    /** Told of a conduit physics opened that is gone (frozen shut, or its body or dike is gone): the vent name. */
    public Consumer<String> onDead = vent -> {};
    /**
     * The line a vent opens along, by its name: its record's fissure, or null for a crater. A conduit a
     * user or guided mode opens there is laid out as segments along it ({@link #fissure(ConduitState, Line, double, double, ScaleDomain)}).
     */
    public java.util.function.Function<String, Line> ventLine = vent -> null;

    /**
     * The line of a fissure vent: its length (blocks) and strike, along (cos, sin) in (x, z), as a
     * dike's. A vent record's angle a is along (sin a, cos a): the strike is π/2 − a.
     */
    public record Line(double lengthBlocks, double strikeRad) {
        /** The line of a vent record, or null for a crater or a fissure of one block. */
        public static Line of(String shape, int lengthBlocks, double angleRad) {
            return "fissure".equals(shape) && lengthBlocks > 1 ? new Line(lengthBlocks, Math.PI / 2 - angleRad) : null;
        }
    }

    final Site site;
    final MagmaBudget budget = new MagmaBudget();
    MeltSource source;
    private final ArrayList<Dike> dikes = new ArrayList<>();
    /** Magma that left a body into a cave or tunnel and has not frozen yet. */
    private final ArrayList<CavityFlow> flows = new ArrayList<>();
    private final ArrayList<Sill> sills = new ArrayList<>();
    private final ArrayList<ConduitState> conduits = new ArrayList<>();
    private final ArrayDeque<PlumbingEvent> events = new ArrayDeque<>();
    private final ArrayList<AgedEruption> aged = new ArrayList<>();
    /** Each wet vent's phreatomagmatic work owed and its crater (products P14b), by vent, in the order they were first wetted. */
    private final java.util.LinkedHashMap<String, WetBlasts> wetBlasts = new java.util.LinkedHashMap<>();
    /** Eruptions of sprints whose products the edifice has not taken yet ({@link AgedListener}), oldest first. */
    private final ArrayDeque<AgedProducts> agedBuild = new ArrayDeque<>();
    private final HashSet<String> endedUnpolled = new HashSet<>();
    /** The magma of the pulses a user intrudes, and the flux the next manual {@code open} holds (m³/s; 0: see {@link ManualHold}). */
    public Magma manualMagma;
    public double manualFluxM3PerS;
    /** Hold: no new dike leaves this volcano's bodies. */
    public boolean holdDikes;
    /** The campaign at one of the vents, or null; saved with the plumbing. */
    private Campaign campaign;
    /** What the campaign reads of the world and opens through; null where the plumbing has no world (the campaign waits). */
    public Campaign.Host campaignHost;
    private int nextSheet = 1, flankCount;
    /** Times a dike was due and the cap on molten dikes (or the hold) kept the pressure in the body instead. */
    public long dikeCapHits;
    /** Sills dikes opened since this volcano was loaded, and the elevation of the last one (m; NaN before the first): for inspection. */
    public long sillsOpened;
    public double lastSillM = Double.NaN;
    /** Volcano time lived (s): the world's clock times {@code speed.plumbing}, plus sprints. */
    public double ageS;
    private double deliveredMeanM3PerS;
    /** Failures as an exponential average over a day of volcano time, and that over a year (1/day); all failures so far. */
    private double quakesPerDay, meanQuakesPerDay;
    private long failures;
    /** The failure count each vent saw at its last poll. */
    private final java.util.HashMap<String, Long> polledFailures = new java.util.HashMap<>();
    private boolean everHeld, sourceBlocked;
    /** Whether this step's supply of the deep source is a manual eruption's supply hold (booked as manual). */
    private boolean manualSourceSupply;
    // sprint
    private boolean sprinting, sprintThrough, sprintExact;
    /** The reduced model while a coarse sprint runs; made on the step after the sprint is asked for (again after a load). */
    CoarseSprint coarse;
    /** Elastic excess a coarse sprint left (m³), and its magma: it joins the reservoir its write-back made, once the cells are labelled. */
    double coarseExcessM3, coarseExcessTopM;
    Magma coarseExcessMagma;
    private double sprintTargetS, sprintDoneS, sprintPace = 1, sprintThrottle = 1;
    private int sprintChecked;
    // this step
    private double mu, nu, toughness, lockUp;
    private double stepOutgassedKgPerS, stepTremorW;
    private int stepFailures;
    /** Where the rock around this volcano breaks; made again when what it was made from changes. */
    private Seismicity seismicity;
    /** The ring faults the cascade broke over this volcano's bodies, by reservoir id ({@link Caldera}). */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap<Caldera> calderas = new it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap<>();
    private Object[] seismicityMadeOf;
    private boolean silent;
    private Unrest unrest = Unrest.QUIET;
    private EruptionDriver.Tick lastTick = new EruptionDriver.Tick(new VentOutput(), unrest, false, false, EruptionDriver.Alert.DORMANT, false);
    /** Crust kinds seen in the site's column, by section y. */
    private final Int2ObjectOpenHashMap<byte[]> column = new Int2ObjectOpenHashMap<>();
    boolean columnRequested;

    public Plumbing(PlumbingWorld world, long uid, SettingsLayer settings, Supplier<ScaleDomain> domain, ConduitConfig config,
                    int ventX, int ventY, int ventZ, Magma supply) {
        this.world = world;
        this.uid = uid;
        this.settings = settings;
        this.domainOf = domain;
        this.config = config;
        this.ventX = ventX;
        this.ventY = ventY;
        this.ventZ = ventZ;
        this.site = new Site(uid, ventX, ventZ, supply);
        this.manualMagma = supply;
        site.crust = CrustColumn.uniform(domain.get().scale.elevationM(ventY + 1), BlockKind.ROCK);
        // one enthalpy law for the books and the heat field, so that the energy closes between them
        if (world.cells != null) budget.law = world.cells::enthalpyJPerM3;
        world.add(this);
    }

    /** The supply of a site nobody chose one for: a basalt at its liquidus. */
    public static Magma defaultSupply() {
        return new Magma(50, PhaseModel.liquidusC(50, 0.5), 0.5, 0.1, 0.1, 0);
    }

    // ---- reading ----

    public ControlMode mode() {
        return mode;
    }

    /**
     * Sets who supplies magma and who opens conduits. Field state is never reset; going to dynamics
     * closes manual eruptions and conduits on a guided eruption's solved feed, which physics does not run.
     *
     * @return the vents whose conduit was closed
     */
    public List<String> mode(ControlMode to) {
        ArrayList<String> closed = new ArrayList<>();
        if (mode != to) {
            // a manual eruption runs only in manual mode; in dynamics mode physics runs every eruption
            for (ConduitState c : new ArrayList<>(conduits)) {
                if (!(c.manual != null && to != ControlMode.MANUAL || to == ControlMode.DYNAMICS && c.feed instanceof GuidedFeed)) continue;
                closed.add(c.vent);
                close(c.vent);
            }
        }
        mode = to;
        return closed;
    }

    public Site site() {
        return site;
    }

    /** The deep source; it holds nothing where the site has no supply. */
    public MeltSource source() {
        ensureSource();
        return source;
    }

    public List<Dike> dikes() {
        return Collections.unmodifiableList(dikes);
    }

    public List<CavityFlow> flows() {
        return Collections.unmodifiableList(flows);
    }

    public List<Sill> sills() {
        return Collections.unmodifiableList(sills);
    }

    public List<ConduitState> conduits() {
        return Collections.unmodifiableList(conduits);
    }

    /** The reservoirs this volcano steps: those nearest to its site. */
    public List<Reservoir> reservoirs() {
        ArrayList<Reservoir> own = new ArrayList<>();
        for (Reservoir r : world.finder.reservoirs) if (r.ownerUid == uid && r.cells() > 0) own.add(r);
        return own;
    }

    public ConduitState conduit(String vent) {
        for (ConduitState c : conduits) if (c.vent.equals(vent)) return c;
        return null;
    }

    public MagmaBudget budget() {
        return budget;
    }

    public List<AgedEruption> agedEruptions() {
        return Collections.unmodifiableList(aged);
    }

    /** Volume dikes delivered to sills and reservoirs per second of volcano time: a running mean over about ten reposes. */
    public double supplyRateM3PerS() {
        return deliveredMeanM3PerS;
    }

    /** Supply the site has now (m³/s): none in manual mode. */
    public double siteSupplyM3PerS() {
        return mode.supplied() ? settings.get(Settings.PLUMBING_SUPPLY) : 0;
    }

    /** Whether no new dike may leave this volcano's bodies: a user's hold, or a mode in which bodies do not erupt by themselves. */
    public boolean dikesHeld() {
        return holdDikes || !mode.selfErupting();
    }

    /** Whether the deep source stands at its rupture limit with its dikes held, so that the supply cannot enter it. */
    public boolean sourceBlocked() {
        return sourceBlocked;
    }

    /** Overpressure at which the source sends a dike (Pa): twice the tensile strength of the rock over it. */
    public double sourceLimitPa() {
        ensureSource();
        return source.ruptureLimitPa;
    }

    /** Time the supply takes to bring the source to rupture (s): V_s β_s ΔP_c / Q. Infinite without supply. */
    public double reposeEstimateS() {
        double q = siteSupplyM3PerS();
        ensureSource();
        return q > 0 ? source.capacityM3PerPa() * source.ruptureLimitPa / q : Double.POSITIVE_INFINITY;
    }

    public Unrest unrest() {
        return unrest;
    }

    /** The main vent as of the last step. */
    public EruptionDriver.Tick lastTick() {
        return lastTick;
    }

    /** The body the main vent's conduit draws on, else the shallowest reservoir, else the source: what dumps call the volcano's magma. */
    public MagmaFeed primaryFeed() {
        ConduitState c = conduit(mainVent);
        if (c != null && c.feed != null) return c;
        Reservoir top = null;
        for (Reservoir r : world.finder.reservoirs) if (r.ownerUid == uid && r.cells() > 0 && (top == null || r.topM > top.topM)) top = r;
        if (top != null) return top;
        ensureSource();
        return source;
    }

    /** Resolved magma, sheets and elastic storage this volcano holds (m³). Walks the cells of its domain: for tests and dumps. */
    public double heldM3() {
        ensureSource();
        double sum = source.storedM3 + world.cells.volumeM3(domainOf.get());
        for (Dike d : dikes) sum += d.volumeM3;
        for (Sill s : sills) sum += s.volumeM3;
        for (CavityFlow f : flows) sum += f.volumeM3;
        for (HandOver h : handing) sum += h.sheet.volumeM3;
        for (Reservoir r : world.finder.reservoirs) if (r.ownerUid == uid) sum += r.excessM3;
        return sum + coarseExcessM3;
    }

    public void drainEvents(Consumer<PlumbingEvent> to) {
        for (PlumbingEvent e; (e = events.poll()) != null; ) to.accept(e);
    }

    /**
     * Queues an event for the host. When the queue is full the oldest of a swarm (a quake, a
     * phreatomagmatic explosion) goes, so a swarm never pushes out a collapse, a breakout or the end of
     * a sprint; only where no swarm event is queued does the oldest event go.
     */
    void event(PlumbingEvent e) {
        if (silent && e instanceof PlumbingEvent.Quake) return;
        if (events.size() >= MAX_EVENTS) {
            boolean dropped = false;
            for (java.util.Iterator<PlumbingEvent> it = events.iterator(); it.hasNext(); ) {
                if (swarm(it.next())) {
                    it.remove();
                    dropped = true;
                    break;
                }
            }
            if (!dropped) {
                if (swarm(e)) return; // a swarm does not push out what matters more
                events.poll();
            }
        }
        events.add(e);
    }

    /** Events that come by the dozen: quakes and phreatomagmatic explosions. */
    private static boolean swarm(PlumbingEvent e) {
        return e instanceof PlumbingEvent.Quake || e instanceof PlumbingEvent.PhreatomagmaticExplosion;
    }

    /**
     * What a vent did since this was last called for it: the output averaged over the seconds that
     * passed, and whether an eruption began or ended in them. A vent with no conduit is quiet.
     */
    public Poll poll(String vent) {
        ConduitState c = conduit(vent);
        VentOutput out = new VentOutput();
        double seconds = 0;
        boolean started = false, ended = endedUnpolled.remove(vent);
        if (c != null) {
            seconds = c.pollS;
            if (seconds > 0) out.add(c.pollOut, 1 / seconds);
            started = c.pollStarted;
            ended |= c.pollEnded;
            c.pollOut.scaleRates(0);
            c.pollS = 0;
            c.pollStarted = c.pollEnded = false;
        }
        // a failure of the rock happened in the stretch
        Long seen = polledFailures.put(vent, failures);
        boolean quake = seen != null && failures > seen;
        return new Poll(new EruptionDriver.Tick(out, unrest, started, ended, alert(), quake), seconds);
    }

    /** EXTINCT once a volcano that held magma has none molten and no supply. */
    public EruptionDriver.Alert alert() {
        if (everHeld && siteSupplyM3PerS() <= 0 && dikes.isEmpty() && sills.isEmpty() && conduits.isEmpty() && reservoirs().isEmpty()
                && !(source != null && source.storedM3 > 0)) return EruptionDriver.Alert.EXTINCT;
        return EruptionDriver.alert(unrest);
    }

    // ---- what a user does ----

    /**
     * Opens a conduit at a vent by hand on the shallowest reservoir under the vent's column, else (for
     * {@link FeedChoice#MANUAL} only) on the deep source. With {@link FeedChoice#MANUAL} the eruption
     * is a held steady state ({@link ManualHold}): the body is held at the overpressure that gives
     * {@link #manualFluxM3PerS}, as much comes in from below as erupts, and it runs until it is
     * closed. With {@link FeedChoice#RESERVOIR} physics runs and ends the eruption.
     *
     * @return the conduit, or null where {@link #whyNotOpen} says why nothing opens
     */
    public ConduitState open(String vent, int x, int y, int z, FeedChoice choice) {
        ScaleDomain domain = domainOf.get();
        readSettings();
        sourceMetals();
        ensureSource();
        if (whyNotOpen(vent, x, y, z, choice) != null) return null;
        double surfaceM = domain.scale.elevationM(y + 1);
        Reservoir under = reservoirUnder(x, z, surfaceM);
        close(vent);
        Body body = under != null ? under : source;
        ConduitState c = new ConduitState(vent, x, y, z, body.bodyId(), (MagmaFeed) body, config);
        c.radiusM = USER_CONDUIT_RADIUS_M;
        c.lengthM = Math.max(1, surfaceM - body.topM());
        c.crustDensityKgPerM3 = site.crust.meanDensity(surfaceM - c.lengthM, surfaceM);
        c.wallC = world.heat.backgroundC(x, (int) Math.floor(domain.scale.yAtElevation(surfaceM - c.lengthM / 2)), z);
        Line line = ventLine.apply(vent);
        if (line != null) fissure(c, line, surfaceM - c.lengthM / 2, choice == FeedChoice.MANUAL ? manualFluxM3PerS : Double.NaN, domain);
        if (choice == FeedChoice.MANUAL) {
            c.manual = new ManualHold();
            c.manual.fluxM3PerS = manualFluxM3PerS;
            c.manual.supply = holdsSupply();
            c.solvedFor = environment(c, domain);
            solveManual(c, c.solvedFor);
        }
        conduits.add(c);
        world.mark(c, domain, true);
        everHeld = true;
        return c;
    }

    /**
     * Why {@link #open} would open nothing at a vent, or null: no reservoir of this volcano under it
     * (for {@link FeedChoice#RESERVOIR}), the body under it held by the manual eruption at another
     * vent, or, for a manual start, a reservoir a pressure hold already holds.
     */
    public String whyNotOpen(String vent, int x, int y, int z, FeedChoice choice) {
        ensureSource();
        Reservoir under = reservoirUnder(x, z, domainOf.get().scale.elevationM(y + 1));
        if (under == null && choice == FeedChoice.RESERVOIR) return "no reservoir of this volcano lies under vent " + vent;
        int body = under != null ? under.id : ConduitState.SOURCE;
        String name = under != null ? "reservoir #" + under.id : "the deep source";
        ConduitState holder = manualOn(body);
        if (holder != null && !holder.vent.equals(vent)) return name + " is held by the manual eruption at vent " + holder.vent + " until that is stopped";
        if (choice == FeedChoice.MANUAL && holder == null && under != null && under.holdPressurePa == under.holdPressurePa)
            return String.format(java.util.Locale.ROOT, "%s is held at %.1f MPa (\"hold pressure %d off\" lets it go)", name, under.holdPressurePa / 1e6, under.id);
        return null;
    }

    /** Plugs the conduit of a vent: an eruption through it ends, whoever started it. A manual eruption lets its body go in that step. */
    public void close(String vent) {
        ConduitState c = conduit(vent);
        if (c == null) return;
        if (c.guidedStyle != null && c.feed instanceof Reservoir r) r.heldSupplyM3PerS = 0; // its duration target goes with it
        c.closed = true;
        if (c.system.erupting) ended(c);
        c.system.erupting = false;
        drop(c);
        if (c.manual != null && manualOn(c.feedId) == null) holdBody(c.feedId, Double.NaN);
    }

    /** The manual eruption that holds a body (0: the deep source, else a reservoir's id), or null. */
    public ConduitState manualOn(int bodyId) {
        for (ConduitState c : conduits) if (c.manual != null && c.feedId == bodyId) return c;
        return null;
    }

    /**
     * Holds a body at an overpressure, or lets it go (NaN) at the pressure it was held at, booking what
     * that takes as held: the reservoir's hold, or the deep source's.
     */
    private void holdBody(int bodyId, double pa) {
        if (bodyId != ConduitState.SOURCE) {
            Reservoir r = world.finder.byId(bodyId);
            if (r != null) holdReservoir(r, pa);
            return;
        }
        ensureSource();
        if (pa == pa) {
            source.holdPressurePa = pa;
            return;
        }
        if (!source.held()) return;
        double held = source.holdPressurePa, stored = source.storedM3;
        source.holdPressurePa = Double.NaN;
        source.overpressurePa(held);
        double moved = source.storedM3 - stored;
        if (moved != 0) budget.add(moved > 0 ? MagmaBudget.HELD_IN : MagmaBudget.HELD_OUT, Math.abs(moved), site.supply);
    }

    /** Solves a manual eruption's pressure on its body's magma, and holds the body there. */
    private void solveManual(ConduitState c, VentEnvironment env) {
        if (!c.manual.holding) c.manual.reachesVent = reachesVent(c);
        c.manual.solve(new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure()), c.feed.magma(), env, c.heldAgeS());
        if (!c.manual.supply) holdBody(c.feedId, c.manual.pressurePa);
    }

    /** Whether {@code guided.water} says a guided start keeps the water of the magma it is given. */
    private boolean keepsWater() {
        return settings.get(Settings.GUIDED_WATER) == Settings.GUIDED_WATER.choiceIndex("magma");
    }

    /** Whether {@code manual.hold} says a manual eruption holds the supply, not the pressure. */
    private boolean holdsSupply() {
        return settings.get(Settings.MANUAL_HOLD) == Settings.MANUAL_HOLD.choiceIndex("supply");
    }

    /**
     * Follows {@code manual.hold} (a live setting) at a step's start. To a supply hold: the body is let go at the
     * pressure it was held at (booked as held), and goes on from there. To a pressure hold: it is solved and held again.
     */
    private void holdMode(ConduitState c) {
        boolean supply = holdsSupply();
        if (supply == c.manual.supply) return;
        c.manual.supply = supply;
        if (supply) holdBody(c.feedId, Double.NaN);
        else c.manual.solvedFor = null;
    }

    /**
     * A supply hold's influx at a step's start. Into the deep source it is the source's supply ({@link #manualSourceSupply});
     * into a reservoir it is the conduit's inflow ({@link ManualHold#inflowM3PerS}), which the conduit's step relaxes the
     * pressure with and {@link #influx} books. A body at its rupture limit takes none, as the deep source takes no supply
     * there: the back-pressure stops it.
     */
    private void supplyManual(ConduitState c) {
        double s = c.manual.supplyM3PerS();
        c.manual.inflowM3PerS = 0;
        if (!(s > 0)) return;
        if (c.feedId == ConduitState.SOURCE) {
            if (!sourceBlocked) {
                source.supplyM3PerS += s;
                manualSourceSupply = true;
            }
        } else if (c.feed instanceof Reservoir r && r.overpressurePa() < r.ruptureLimitPa) {
            c.manual.inflowM3PerS = s;
        }
    }

    /**
     * A manual eruption's step before its conduit is stepped: solved again where the body's magma or
     * the vent's surroundings changed (and, with keepStyle, solved again for the style asked for). The
     * solve of the pressure goes on until {@code stop} says to stop; one cut there goes on at the next
     * call, and the conduit waits for it.
     *
     * @return true once the body is held at the pressure solved
     */
    private boolean holdManual(ConduitState c, VentEnvironment env, java.util.function.BooleanSupplier stop) {
        ManualHold m = c.manual;
        if (!m.solving() && !beginHold(c, env)) return true;
        if (!m.step(stop)) return false;
        if (!m.supply) holdBody(c.feedId, m.pressurePa);
        return true;
    }

    /** The part of {@link #holdManual} before the solve of the pressure: false where none is needed. */
    private boolean beginHold(ConduitState c, VentEnvironment env) {
        ManualHold m = c.manual;
        Resolved solved = resolved(c, env);
        if (solved != null && solved.result() instanceof StyleSolver.StyleSolution s && m.requested != null && m.keepStyle) {
            // the style solved again on a worker for these surroundings: the pressure is solved again below, for its flux and radius
            m.fluxM3PerS = s.fluxM3PerS();
            c.size(s.radiusM(), s.fluxM3PerS());
            c.holds = solved.holds();
            m.solvedFor = null;
        }
        boolean moved = !env.equals(c.solvedFor);
        if (!moved && c.feed.magma().equals(m.solvedFor)) return false;
        c.solvedFor = env;
        // within the range the last solved configuration keeps its style over, the surroundings did not move it
        if (moved && m.requested != null && m.keepStyle && c.resolving == null && (c.holds == null || !c.holds.covers(env))) {
            VentOutput now = Conduit.solve(new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure()), c.feed.magma(), m.pressurePa, env);
            if (EruptionClassifier.style(now) != m.requested) {
                boolean wet = env.wet();
                EruptionClassifier.Style style = m.requested;
                StyleSolver.Conditions conditions = new StyleSolver.Conditions(c.lengthM, c.crustDensityKgPerM3, config.copy(), ManualHold.MAX_OVERPRESSURE_PA, true,
                        c.fissure());
                Magma magma = c.feed.magma();
                double length = c.lengthM, crust = c.crustDensityKgPerM3;
                EruptionClassifier.Cause cause = wet ? EruptionClassifier.Cause.PHREATOMAGMATIC : EruptionClassifier.Cause.MAGMATIC;
                // the solver runs on a worker: until it is done the conduit goes on as it is
                resolveLater(c, env, () -> {
                    StyleSolver.Result r = StyleSolver.solve(style, cause, Double.NaN, env, conditions, magma);
                    return new Resolved(r, null, r instanceof StyleSolver.StyleSolution s
                            ? StyleSolver.holds(style, cause, new ConduitInput(length, s.radiusM(), crust, conditions.config(), conditions.fissure()), s.magma(),
                                    s.overpressurePa(), env) : null);
                });
            }
        }
        if (!m.holding) m.reachesVent = reachesVent(c);
        m.begin(new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure()), c.feed.magma(), env, c.heldAgeS());
        return true;
    }

    /** Whether a conduit's magma flows to its vent now, by its last output: not in the wet-fill state, not standing. */
    private static boolean reachesVent(ConduitState c) {
        VentOutput o = c.lastOutput;
        return o != null && o.drainM3PerS > 0 && !o.wetFill;
    }

    /**
     * A style solved again on a worker, the decline of what it chose where that was asked for (else null),
     * and the surroundings over which what it chose keeps the style (null for no solution).
     */
    record Resolved(StyleSolver.Result result, Decline decline, StyleSolver.Holds holds) {}

    /**
     * Starts solving a conduit's style again on a worker, for the surroundings {@code env}. One at a time:
     * while one runs, none is started (surroundings that drift every step would queue a solve a step).
     */
    private static void resolveLater(ConduitState c, VentEnvironment env, java.util.function.Supplier<Resolved> solve) {
        if (c.resolving != null) return;
        c.resolvingFor = env;
        c.resolving = java.util.concurrent.CompletableFuture.supplyAsync(solve, me.alex4386.typhon.core.job.WorkerPool.shared());
    }

    /**
     * A style solved again on a worker that is done, if what it chose still keeps the style in the
     * surroundings the conduit is in now ({@link StyleSolver.Holds}: the aquifer inflow drifts a little
     * every step while the solve runs); null otherwise (one the surroundings moved out of is dropped, and
     * the conduit is checked again for the surroundings it is in now). A result with no solution is valid
     * only for exactly the surroundings it was solved for.
     */
    private static Resolved resolved(ConduitState c, VentEnvironment env) {
        if (c.resolving == null || !c.resolving.isDone()) return null;
        java.util.concurrent.CompletableFuture<Resolved> done = c.resolving;
        c.resolving = null;
        Resolved r = done.isCompletedExceptionally() ? null : done.join();
        if (r == null || !(r.holds() != null ? r.holds().covers(env) : env.equals(c.resolvingFor))) {
            c.solvedFor = null;
            return null;
        }
        return r;
    }

    /**
     * A manual eruption's step after its conduit was stepped ({@code dtS} long, {@code eruptingS} of it flowing). Under a
     * pressure hold what erupted was the body's own magma, and the same volume of the site's supply came in from below in
     * its place (booked as manualIn). Under a supply hold on a reservoir the supply came in (booked as manualIn): while the
     * conduit flowed its volume is in the pressure the conduit's step relaxed, and it mixes in as what replaces magma that
     * left; the rest is recharge.
     */
    private void influx(ConduitState c, double dtS, double eruptingS) {
        double in = c.manual.inflowM3PerS;
        if (in > 0 && c.feed instanceof Reservoir r) {
            double flowing = in * Math.min(eruptingS, dtS), rest = in * dtS - flowing;
            world.finder.replace(r, flowing, site.supply);
            world.finder.recharge(r, rest, site.supply);
            budget.add(MagmaBudget.MANUAL_IN, in * dtS, site.supply);
        }
        double v = c.manual.pendingM3;
        c.manual.pendingM3 = 0;
        if (!(v > 0)) return;
        budget.add(MagmaBudget.ERUPTED, v, c.feed.magma());
        budget.add(MagmaBudget.MANUAL_IN, v, site.supply);
        if (c.feed instanceof Reservoir r) world.finder.replace(r, v, site.supply);
    }

    private void drop(ConduitState c) {
        world.mark(c, domainOf.get(), false);
        breccia(c);
        conduits.remove(c);
        if (c.pollEnded) {
            if (endedUnpolled.size() > 64) endedUnpolled.clear();
            endedUnpolled.add(c.vent);
        }
        for (Dike d : dikes) if (d.state == Dike.State.ERUPTING && d.id == c.dikeId) d.state = Dike.State.STALLED_MOLTEN;
    }

    /**
     * Works backwards from a style to the flux and conduit radius under which the conduit calculation
     * gives it on the body a manual eruption draws on, with the body's own magma, and holds that.
     * Nothing is forced: what erupts is what the conduit then does.
     *
     * @param intensityKgPerS the mass flux asked for, or NaN for any
     */
    public StyleSolver.Result requestStyle(String vent, EruptionClassifier.Style target, EruptionClassifier.Cause cause, double intensityKgPerS) {
        ConduitState c = conduit(vent);
        if (c == null || c.manual == null) return new StyleSolver.Infeasible("no manual eruption runs at vent " + vent, "a manual start there");
        readSettings();
        VentEnvironment env = environment(c, domainOf.get());
        StyleSolver.Result result = StyleSolver.solve(target, cause, intensityKgPerS, env,
                new StyleSolver.Conditions(c.lengthM, c.crustDensityKgPerM3, config, ManualHold.MAX_OVERPRESSURE_PA, true, c.fissure()), c.feed.magma());
        if (result instanceof StyleSolver.StyleSolution s) {
            c.manual.fluxM3PerS = s.fluxM3PerS();
            c.manual.requested = target;
            c.size(s.radiusM(), s.fluxM3PerS());
            c.solvedFor = env;
            c.holds = null;
            solveManual(c, env);
        }
        return result;
    }

    /** Solves a manual eruption again after its flux changed. */
    public void resolveManual(ConduitState c) {
        if (c.manual == null) return;
        readSettings();
        solveManual(c, c.solvedFor != null ? c.solvedFor : VentEnvironment.DRY);
    }

    /**
     * What a style needs of the reservoir under a vent: overpressure and conduit radius with the
     * reservoir's own magma, which is not rewritten.
     *
     * @param reservoirId the reservoir solved for, 0 when there is none under the vent
     */
    public record ReservoirStyle(int reservoirId, StyleSolver.Result result, boolean applied) {}

    /**
     * Solves a style on the reservoir under a vent, at once. With {@code apply} the solution is imposed
     * through holds: the reservoir is held at the solved overpressure and the vent's conduit (opened
     * on it if none is) is held open at the solved radius. A command plans ({@link #planStyle}), solves
     * on a worker ({@link #solveStyle}) and applies ({@link #applyStyle}) instead.
     */
    public ReservoirStyle styleOnReservoir(String vent, int x, int y, int z, EruptionClassifier.Style style, double intensityKgPerS, boolean apply) {
        StylePlan plan = planStyle(vent, x, y, z, style, intensityKgPerS, apply);
        if (plan.refused != null) return plan.refused;
        ReservoirStyle r = applyStyle(plan, solveStyle(plan));
        return r != null ? r : new ReservoirStyle(plan.underId, new StyleSolver.Infeasible("the reservoir changed while it was solved", "a try again"), false);
    }

    /** What {@link #styleOnReservoir} solves for, taken on the volcano's thread; the solve may then run on a worker. */
    public static final class StylePlan {
        final String vent;
        final int x, y, z;
        final EruptionClassifier.Style style;
        final double intensityKgPerS;
        final boolean apply;
        /** The manual eruption at the vent holds the reservoir: its own style is solved (as {@link #requestStyle}). */
        final boolean manual;
        final int underId;
        final Magma magma;
        final VentEnvironment env;
        final StyleSolver.Conditions conditions;
        final EruptionClassifier.Cause cause;
        /** The answer without a solve (no reservoir, or one held by another vent's manual eruption), else null. */
        public final ReservoirStyle refused;

        private StylePlan(String vent, int x, int y, int z, EruptionClassifier.Style style, double intensityKgPerS, boolean apply, boolean manual,
                          int underId, Magma magma, VentEnvironment env, StyleSolver.Conditions conditions, EruptionClassifier.Cause cause,
                          ReservoirStyle refused) {
            this.vent = vent;
            this.x = x;
            this.y = y;
            this.z = z;
            this.style = style;
            this.intensityKgPerS = intensityKgPerS;
            this.apply = apply;
            this.manual = manual;
            this.underId = underId;
            this.magma = magma;
            this.env = env;
            this.conditions = conditions;
            this.cause = cause;
            this.refused = refused;
        }

        static StylePlan refused(ReservoirStyle r) {
            return new StylePlan(null, 0, 0, 0, null, Double.NaN, false, false, r.reservoirId(), null, null, null, null, r);
        }
    }

    /** Takes what a style on the reservoir under a vent is solved for (see {@link #styleOnReservoir}). */
    public StylePlan planStyle(String vent, int x, int y, int z, EruptionClassifier.Style style, double intensityKgPerS, boolean apply) {
        ScaleDomain domain = domainOf.get();
        readSettings();
        double surfaceM = domain.scale.elevationM(y + 1);
        Reservoir under = reservoirUnder(x, z, surfaceM);
        if (under == null) return StylePlan.refused(new ReservoirStyle(0, new StyleSolver.Infeasible("no reservoir lies under vent " + vent,
                "a reservoir: let the volcano grow one (sprint), or intrude sills"), false));
        ConduitState c = conduit(vent), manual = manualOn(under.id);
        if (apply && manual != null && manual == c) {
            // the manual eruption's own conduit and magma, as requestStyle solves them
            return new StylePlan(vent, x, y, z, style, intensityKgPerS, true, true, under.id, c.feed.magma(), environment(c, domain),
                    new StyleSolver.Conditions(c.lengthM, c.crustDensityKgPerM3, config.copy(), ManualHold.MAX_OVERPRESSURE_PA, true, c.fissure()), null, null);
        }
        double length = Math.max(1, surfaceM - under.topM), crust = site.crust.meanDensity(surfaceM - length, surfaceM);
        ConduitState probe = new ConduitState(vent, x, y, z, under.id, under, config);
        probe.radiusM = USER_CONDUIT_RADIUS_M;
        probe.lengthM = length;
        return new StylePlan(vent, x, y, z, style, intensityKgPerS, apply, false, under.id, under.magma, environment(probe, domain),
                new StyleSolver.Conditions(length, crust, config.copy(), Math.max(1e5, under.ruptureLimitPa), true, shapeOf(vent, c, domain)), null, null);
    }

    /** The solve of a plan: pure, on any thread. */
    public static StyleSolver.Result solveStyle(StylePlan plan) {
        return StyleSolver.solve(plan.style, plan.cause, plan.intensityKgPerS, plan.env, plan.conditions, plan.magma);
    }

    /**
     * Applies a solved plan on the volcano's thread; null when the reservoir or the manual eruption
     * changed under it (plan again).
     */
    public ReservoirStyle applyStyle(StylePlan plan, StyleSolver.Result result) {
        Reservoir under = world.finder.byId(plan.underId);
        // the body is the one solved on (its magma moves on a little meanwhile, as it would between two commands)
        if (under == null || under.ownerUid != uid) return null;
        ConduitState c = conduit(plan.vent), manual = manualOn(under.id);
        if (plan.manual) {
            if (c == null || manual != c || c.manual == null) return null;
            if (result instanceof StyleSolver.StyleSolution s) {
                c.manual.fluxM3PerS = s.fluxM3PerS();
                c.manual.requested = plan.style;
                c.size(s.radiusM(), s.fluxM3PerS());
                c.solvedFor = plan.env;
                c.holds = null;
                solveManual(c, plan.env);
            }
            return new ReservoirStyle(under.id, result, true);
        }
        if (!plan.apply || !(result instanceof StyleSolver.StyleSolution solution)) return new ReservoirStyle(under.id, result, false);
        if (manual != null && manual == c) return null; // a manual eruption there now: its own style is solved
        if (manual != null) return new ReservoirStyle(under.id, new StyleSolver.Infeasible("reservoir #" + under.id
                + " is held by the manual eruption at vent " + manual.vent, "that eruption stopped"), false);
        if (c == null || c.feedId != under.id) c = open(plan.vent, plan.x, plan.y, plan.z, FeedChoice.RESERVOIR);
        if (c == null) return new ReservoirStyle(under.id, result, false);
        c.size(solution.radiusM(), solution.fluxM3PerS());
        c.held = true;
        holdPressure(under.id, solution.overpressurePa());
        return new ReservoirStyle(under.id, result, true);
    }

    /**
     * What a guided start did.
     *
     * @param conduit the conduit opened, or null when the style is not feasible there (nothing opened)
     * @param solution what the style solver chose, or why it could not
     * @param reservoirId the reservoir the conduit draws on, or 0 for a solved feed
     * @param durationS how long the vent is expected to show the style asked for (s); the decline wanes on after it until
     *                  physics ends the eruption. For a repeating style, each eruption's whole length; infinite while held steady
     * @param repeats a transient style asked for indefinitely: it erupts again every {@code intervalS}
     * @param rechargeM3PerS the held recharge the target needs (m³/s)
     * @param note what the reply has to add (a target that could not be met as asked, ...)
     */
    public record GuidedStart(ConduitState conduit, StyleSolver.Result solution, int reservoirId, double durationS, boolean repeats,
                              double intervalS, double rechargeM3PerS, String note) {}

    /**
     * Starts a guided eruption at a vent: the style solver finds the configuration under which the
     * conduit physics gives the style, and the eruption is sized so that physics ends it after about
     * {@code durationS}. On a reservoir under the vent it solves for overpressure and radius with the
     * reservoir's own magma (its pressure is set to the solution once, booked as held) and adds the
     * held recharge the duration needs; elsewhere it opens on a solved feed of the size that
     * declines for that long. An indefinite target holds a steady state, or, for a style that is
     * transient by nature, repeats it.
     *
     * @param magma the magma a solved feed starts from (the vent's {@code magma.*} nodes)
     * @param intensityKgPerS mass rate asked for, or NaN for the solver's choice
     * @param durationS NaN for the style's typical duration, infinite for indefinite
     */
    public GuidedStart startGuided(String vent, int x, int y, int z, EruptionClassifier.Style style, EruptionClassifier.Cause cause,
                                   double intensityKgPerS, double durationS, Magma magma) {
        return startGuided(vent, x, y, z, style, cause, intensityKgPerS, durationS, magma, false);
    }

    /**
     * As {@link #startGuided(String, int, int, int, EruptionClassifier.Style, EruptionClassifier.Cause, double, double, Magma)};
     * {@code keepMagma} erupts {@code magma} as it is, as a reservoir's own: the solver finds the overpressure and the radius only.
     */
    public GuidedStart startGuided(String vent, int x, int y, int z, EruptionClassifier.Style style, EruptionClassifier.Cause cause,
                                   double intensityKgPerS, double durationS, Magma magma, boolean keepMagma) {
        GuidedPlan plan = planGuided(vent, x, y, z, style, cause, intensityKgPerS, durationS, magma, keepMagma);
        if (plan.refused != null) return plan.refused;
        return applyGuided(plan, solveGuided(plan));
    }

    /**
     * What a guided start solves for, taken on the plumbing's thread: the vent, the reservoir under
     * it, the environment and conditions, and copies of the magma and the conduit settings. The solve
     * ({@link #solveGuided}) reads nothing else, so it may run on a worker.
     */
    public static final class GuidedPlan {
        final String vent;
        final int x, y, z;
        final EruptionClassifier.Style style;
        final double intensityKgPerS, target, length, crust, surfaceM;
        final boolean indefinite, repeats;
        /** The reservoir under the vent when the plan was made, or 0; and its magma then. */
        final int underId;
        final Magma underMagma;
        final VentEnvironment env;
        final StyleSolver.Conditions conditions;
        final Magma solveMagma;
        final EruptionClassifier.Cause cause;
        /** Set when there is nothing to solve: the start is refused as it stands. */
        public final GuidedStart refused;

        private GuidedPlan(GuidedStart refused) {
            this.refused = refused;
            vent = null;
            x = y = z = underId = 0;
            style = null;
            cause = null;
            intensityKgPerS = target = length = crust = surfaceM = 0;
            indefinite = repeats = false;
            underMagma = solveMagma = null;
            env = null;
            conditions = null;
        }

        private GuidedPlan(String vent, int x, int y, int z, EruptionClassifier.Style style, EruptionClassifier.Cause cause, double intensityKgPerS,
                           double target, double length, double crust, double surfaceM, Reservoir under, VentEnvironment env,
                           StyleSolver.Conditions conditions, Magma solveMagma) {
            this.refused = null;
            this.vent = vent;
            this.x = x;
            this.y = y;
            this.z = z;
            this.style = style;
            this.cause = cause;
            this.intensityKgPerS = intensityKgPerS;
            this.target = target;
            this.indefinite = Double.isInfinite(target);
            this.repeats = indefinite && StyleSolver.transientStyle(style);
            this.length = length;
            this.crust = crust;
            this.surfaceM = surfaceM;
            this.underId = under != null ? under.id : 0;
            this.underMagma = under != null ? under.magma : null;
            this.env = env;
            this.conditions = conditions;
            this.solveMagma = solveMagma;
        }
    }

    /**
     * What the solve of a {@link GuidedPlan} found: the solver's answer, the decline of a solution (its
     * samples of the conduit), and the surroundings over which the solution keeps its style (null for none).
     *
     * @param drainEndPa where a young fissure's pressure falls to when the decline has nothing to fall over (its start
     *                   is already below the steady freezing speed): the lowest pressure at which it still drains. NaN
     *                   where the decline has a span
     */
    public record GuidedSolve(StyleSolver.Result result, Decline decline, StyleSolver.Holds holds, double drainEndPa) {}

    /** Takes what a guided start solves for (see {@link #startGuided}); on the plumbing's thread. */
    public GuidedPlan planGuided(String vent, int x, int y, int z, EruptionClassifier.Style style, EruptionClassifier.Cause cause,
                                 double intensityKgPerS, double durationS, Magma magma) {
        return planGuided(vent, x, y, z, style, cause, intensityKgPerS, durationS, magma, false);
    }

    /** As {@link #planGuided(String, int, int, int, EruptionClassifier.Style, EruptionClassifier.Cause, double, double, Magma)}; {@code keepMagma} as {@link #startGuided}. */
    public GuidedPlan planGuided(String vent, int x, int y, int z, EruptionClassifier.Style style, EruptionClassifier.Cause cause,
                                 double intensityKgPerS, double durationS, Magma magma, boolean keepMagma) {
        ScaleDomain domain = domainOf.get();
        readSettings();
        ensureSource();
        double surfaceM = domain.scale.elevationM(y + 1);
        Reservoir under = reservoirUnder(x, z, surfaceM);
        ConduitState holder = under != null ? manualOn(under.id) : null;
        if (holder != null && !holder.vent.equals(vent))
            return new GuidedPlan(new GuidedStart(null, new StyleSolver.Infeasible("reservoir #" + under.id + " is held by the manual eruption at vent "
                    + holder.vent, "that eruption stopped"), 0, 0, false, 0, 0, null));
        double target = durationS == durationS ? durationS : StyleSolver.typicalDurationS(style);
        double length = under != null ? Math.max(1, surfaceM - under.topM) : Math.max(1, surfaceM - source.elevationM);
        double crust = site.crust.meanDensity(surfaceM - length, surfaceM);
        ConduitState probe = new ConduitState(vent, x, y, z, ConduitState.GUIDED, null, config);
        probe.radiusM = USER_CONDUIT_RADIUS_M;
        probe.lengthM = length;
        VentEnvironment env = environment(probe, domain);
        // the solve may run on a worker: it gets its own copy of the conduit settings, which the step reads again. A new
        // conduit, pipe or fissure, is as old as the eruption when it ends: the solver holds it to the freezing speed of that
        // age, as the runtime does (ConduitState.ageS). The magma's water is chosen with the rest, or kept as given
        // (guided.water magma: the vent's magma.water, or the site's source.water)
        me.alex4386.typhon.core.physics.Fissure shape = shapeOf(vent, null, domain);
        boolean fixedMagma = under != null || keepMagma;
        StyleSolver.Conditions conditions = new StyleSolver.Conditions(length, crust, config.copy(),
                under != null ? Math.max(1e5, under.ruptureLimitPa) : 3e8, fixedMagma, fixedMagma || keepsWater(), shape, target);
        return new GuidedPlan(vent, x, y, z, style, cause, intensityKgPerS, target, length, crust, surfaceM, under, env, conditions,
                under != null ? under.magma : magma);
    }

    /** Solves a {@link GuidedPlan}: pure computation over the plan, safe on any thread. */
    public static GuidedSolve solveGuided(GuidedPlan plan) {
        StyleSolver.Result result = StyleSolver.solve(plan.style, plan.cause, plan.intensityKgPerS, plan.env, plan.conditions, plan.solveMagma);
        if (!(result instanceof StyleSolver.StyleSolution solution)) return new GuidedSolve(result, null, null, Double.NaN);
        ConduitInput in = new ConduitInput(plan.length, solution.radiusM(), plan.crust, plan.conditions.config(), plan.conditions.fissure());
        // the decline ends as the runtime ends it when the eruption asked for ends, at the age the conduit then has; the time
        // asked counts while the vent shows the style (owner decision 11: a Hawaiian's is its fountain's); an indefinite or
        // repeating one is sized by its whole decline
        Decline decline = new Decline(in, solution.magma(), plan.env, solution.overpressurePa(), plan.conditions.ageS(),
                plan.indefinite ? null : plan.style);
        double drainEnd = decline.endPa() >= decline.startPa() && in.slotted()
                ? Decline.drainEndPa(in, solution.magma(), plan.env, solution.overpressurePa()) : Double.NaN;
        return new GuidedSolve(result, decline, StyleSolver.holds(plan.style, plan.cause, in, solution.magma(), solution.overpressurePa(), plan.env),
                drainEnd);
    }

    /**
     * Applies a solved {@link GuidedPlan} on the plumbing's thread: opens the conduit and sizes the
     * eruption. Null when the volcano changed under the plan since it was made (another body under
     * the vent, its magma changed, a manual eruption holds it): plan and solve again.
     */
    public GuidedStart applyGuided(GuidedPlan plan, GuidedSolve solved) {
        if (plan.refused != null) return plan.refused;
        Reservoir under = reservoirUnder(plan.x, plan.z, plan.surfaceM);
        if ((under != null ? under.id : 0) != plan.underId || under != null && !under.magma.equals(plan.underMagma)) return null;
        ConduitState holder = under != null ? manualOn(under.id) : null;
        if (holder != null && !holder.vent.equals(plan.vent)) return null;
        ScaleDomain domain = domainOf.get();
        String vent = plan.vent;
        int x = plan.x, y = plan.y, z = plan.z;
        EruptionClassifier.Style style = plan.style;
        double intensityKgPerS = plan.intensityKgPerS, target = plan.target, length = plan.length, crust = plan.crust, surfaceM = plan.surfaceM;
        boolean indefinite = plan.indefinite, repeats = plan.repeats;
        VentEnvironment env = plan.env;
        StyleSolver.Result result = solved.result();
        if (!(result instanceof StyleSolver.StyleSolution solution)) return new GuidedStart(null, result, 0, 0, false, 0, 0, null);
        close(vent);
        Decline decline = solved.decline();
        double sizeFor = repeats ? StyleSolver.typicalDurationS(style) : indefinite ? StyleSolver.typicalDurationS(style) : target;
        String note = null;
        ConduitState c;
        double recharge, interval = 0, expected;
        if (under != null) {
            // the reservoir's pressure is set to the solution once; the difference is imposed, and booked as such
            double before = under.excessM3;
            under.settleAt(solution.overpressurePa());
            double moved = under.excessM3 - before;
            if (moved != 0) budget.add(moved > 0 ? MagmaBudget.HELD_IN : MagmaBudget.HELD_OUT, Math.abs(moved), under.magma);
            double capacity = under.capacityM3PerPa();
            if (indefinite && !repeats) {
                recharge = decline.startFlowM3PerS();
                expected = Double.POSITIVE_INFINITY;
            } else if (repeats) {
                recharge = repeatRecharge(decline, capacity, StyleSolver.repeatIntervalS(style));
                interval = StyleSolver.repeatIntervalS(style);
                expected = decline.durationS(capacity, recharge);
            } else {
                recharge = decline.rechargeForStyle(capacity, target, 0);
                expected = decline.styleDurationS(capacity, recharge, 0);
                if (recharge == 0 && expected > 1.5 * target)
                    note = "the reservoir holds more than that: physics will run it for about " + Durations.text(expected)
                            + " unless you stop it (a real body is not drained faster)";
            }
            under.heldSupplyM3PerS = recharge;
            c = new ConduitState(vent, x, y, z, under.id, under, config);
            c.lengthM = length;
            c.radiusM = solution.radiusM();
        } else {
            GuidedFeed feed = new GuidedFeed(solution.magma(), budget);
            feed.overpressurePa = solution.overpressurePa();
            feed.radiusM = feed.plannedRadiusM = solution.radiusM();
            feed.lengthM = length;
            feed.crustDensityKgPerM3 = crust;
            feed.requested = style;
            if (indefinite && !repeats) {
                recharge = decline.startFlowM3PerS();
                feed.capacityM3PerPa = decline.capacityFor(sizeFor, 0);
                expected = Double.POSITIVE_INFINITY;
            } else if (repeats) {
                interval = StyleSolver.repeatIntervalS(style);
                feed.capacityM3PerPa = decline.capacityFor(sizeFor, 0);
                recharge = 0;
                // the recharge refills the feed between eruptions and slows each decline: size both together. The decline's
                // length C T(C ΔP / I) grows with the capacity C from 0 without bound as the recharge nears the decline's end
                // flow, so one capacity gives the length asked for: found by bisection
                double span = decline.startPa() - decline.endPa(), most = span > 0 ? decline.endFlowM3PerS() * Math.max(1, interval) / span : 0;
                if (most > 0) {
                    double lo = 0, hi = most;
                    for (int i = 0; i < 100; i++) {
                        double mid = 0.5 * (lo + hi);
                        if (decline.durationS(mid, repeatRecharge(decline, mid, interval)) < sizeFor) lo = mid;
                        else hi = mid;
                    }
                    feed.capacityM3PerPa = lo;
                    recharge = repeatRecharge(decline, lo, interval);
                }
                expected = decline.durationS(feed.capacityM3PerPa, recharge);
            } else if (solved.drainEndPa() < solution.overpressurePa()) {
                // a young fissure that starts below the steady freezing speed: its pressure has no freezing end to fall to
                // until its slots' magma has cooled (ConduitInput.freezingSpeedMPerS(age)). The feed holds the volume asked
                // for, the rate times the time, over the fall to where the slots stop draining: the flow then falls about
                // e-fold over the time asked, and the slots freeze once their magma has cooled (flag: a closure)
                recharge = 0;
                feed.capacityM3PerPa = solution.fluxM3PerS() * target / (solution.overpressurePa() - solved.drainEndPa());
                ConduitInput in = new ConduitInput(length, solution.radiusM(), crust, config, plan.conditions.fissure());
                expected = Math.max(target, in.freezingAgeS());
                if (expected > 1.5 * target)
                    note = "a fissure this slow freezes only once its magma has cooled: physics lets it wane for about " + Durations.text(expected)
                            + " unless you stop it";
            } else {
                recharge = 0;
                feed.capacityM3PerPa = decline.capacityForStyle(target, 0, 0);
                expected = target;
            }
            if (!(feed.capacityM3PerPa > 0)) feed.capacityM3PerPa = 1e-6; // a decline with no length: it ends at once
            feed.rechargeM3PerS = recharge;
            c = new ConduitState(vent, x, y, z, ConduitState.GUIDED, feed, config);
            c.lengthM = length;
            c.radiusM = solution.radiusM();
        }
        c.crustDensityKgPerM3 = crust;
        c.wallC = world.heat.backgroundC(x, (int) Math.floor(domain.scale.yAtElevation(surfaceM - length / 2)), z);
        Line line = ventLine.apply(vent);
        if (line != null) fissure(c, line, surfaceM - length / 2, solution.fluxM3PerS(), domain);
        c.guidedStyle = style;
        c.guidedIntensityKgPerS = intensityKgPerS;
        c.guidedTargetS = indefinite ? Double.POSITIVE_INFINITY : target;
        if (repeats) c.guidedPlugPa = solution.overpressurePa();
        c.solvedFor = env;
        c.holds = solved.holds();
        conduits.add(c);
        world.mark(c, domain, true);
        everHeld = true;
        return new GuidedStart(c, result, under != null ? under.id : 0, expected, repeats, interval, recharge, note);
    }

    /** The recharge that brings a feed of that capacity from the end of one eruption back to the plug in about {@code intervalS}. */
    private static double repeatRecharge(Decline decline, double capacityM3PerPa, double intervalS) {
        return Math.max(0, capacityM3PerPa * (decline.startPa() - decline.endPa()) / Math.max(1, intervalS));
    }

    /**
     * What an {@code extend} did.
     *
     * @param style the style asked for, or null when nothing was extended
     * @param remainingS how long from now the vent is expected to show the style asked for (s); the decline wanes on after
     *                   it until physics ends the eruption. Infinite while held steady or repeating
     * @param note what the reply has to add, or null
     */
    public record Extension(boolean ok, EruptionClassifier.Style style, double remainingS, double rechargeM3PerS, String note) {}

    /**
     * Changes the target of a running guided eruption, counted from now: the feed is sized again from
     * its present pressure. A shorter time than the eruption would take lets the pressure fall faster
     * on a solved feed; a real reservoir is not drained faster, its held recharge is only taken away.
     *
     * @param durationS seconds from now, or infinite for indefinite
     */
    public Extension extend(String vent, double durationS) {
        ConduitState c = conduit(vent);
        if (c == null || c.guidedStyle == null) return new Extension(false, null, 0, 0, "no guided eruption runs at vent " + vent);
        readSettings();
        ScaleDomain domain = domainOf.get();
        VentEnvironment env = environment(c, domain);
        Magma m = c.feed.magma();
        ConduitInput in = new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure());
        double now = c.feed.overpressurePa();
        double age = c.heldAgeS() + durationS; // the conduit's age when the time asked for is up (infinite for an indefinite one)
        // from now, its vent's crust as old as it is: a crusting vent still runs down to where the crust ends it
        double crustAge = c.system.crustAgeS;
        Decline decline = new Decline(in, m, env, Math.max(now, Decline.lowestPressure(in, m, env, now, age)), age,
                Double.isInfinite(durationS) ? null : c.guidedStyle);
        if (c.feed instanceof GuidedFeed gf) {
            gf.plannedRadiusM = c.radiusM; // sized again below at the radius of now
            gf.replan = null;
            gf.resize = null;
        }
        boolean indefinite = Double.isInfinite(durationS), transientStyle = StyleSolver.transientStyle(c.guidedStyle);
        String note = null;
        double recharge, remaining;
        if (indefinite && transientStyle) {
            double interval = StyleSolver.repeatIntervalS(c.guidedStyle);
            c.guidedPlugPa = c.guidedPlugPa == c.guidedPlugPa ? c.guidedPlugPa : now;
            recharge = repeatRecharge(decline, c.feed.capacityM3PerPa(), interval);
            remaining = Double.POSITIVE_INFINITY;
            note = c.guidedStyle + " has no steady state: it repeats about every " + Durations.text(interval) + " until stopped";
        } else if (indefinite) {
            c.guidedPlugPa = Double.NaN;
            recharge = decline.startFlowM3PerS();
            remaining = Double.POSITIVE_INFINITY;
        } else {
            c.guidedPlugPa = Double.NaN;
            if (c.feed instanceof GuidedFeed solved) {
                solved.capacityM3PerPa = Math.max(1e-6, decline.capacityForStyle(durationS, 0, crustAge));
                recharge = 0;
                remaining = durationS;
            } else {
                double capacity = c.feed.capacityM3PerPa();
                recharge = decline.rechargeForStyle(capacity, durationS, crustAge);
                remaining = decline.styleDurationS(capacity, recharge, crustAge);
                if (recharge == 0 && remaining > 1.5 * durationS)
                    note = "the reservoir's pressure needs about " + Durations.text(remaining) + " to fall; it is not drained faster";
            }
        }
        if (c.feed instanceof GuidedFeed solved) solved.rechargeM3PerS = recharge;
        else if (c.feed instanceof Reservoir r) r.heldSupplyM3PerS = recharge;
        c.guidedTargetS = indefinite ? Double.POSITIVE_INFINITY : c.system.eruptionElapsedS + durationS;
        return new Extension(true, c.guidedStyle, remaining, recharge, note);
    }

    /**
     * Lets a running guided eruption end by physics: its held recharge is taken away, it does not
     * repeat, and its target is now. The feed's pressure then falls along its own decline until the
     * conduit carries no more; nothing is cut off. False where no guided eruption runs at the vent.
     */
    public boolean wane(String vent) {
        ConduitState c = conduit(vent);
        if (c == null || c.guidedStyle == null) return false;
        c.guidedPlugPa = Double.NaN;
        c.guidedTargetS = c.system.eruptionElapsedS;
        if (c.feed instanceof GuidedFeed solved) solved.rechargeM3PerS = 0;
        else if (c.feed instanceof Reservoir r) r.heldSupplyM3PerS = 0;
        return true;
    }

    // ---- campaigns ----

    /** The campaign, or null. */
    public Campaign campaign() {
        return campaign;
    }

    /**
     * Starts a campaign at a vent, in place of any other; its books start now. The first phase opens
     * in the next step.
     */
    public void campaign(Campaign c) {
        if (campaign != null && campaign.status() == Campaign.Status.RUNNING) campaign.cancel(this);
        campaign = c;
        if (c == null) return;
        c.startS = ageS;
        c.eruptedAtStartM3 = budget.get(MagmaBudget.ERUPTED, MagmaBudget.VOLUME);
    }

    /**
     * Relative change of a guided conduit's radius at which its feed is sized again for what is left of
     * its target (numerical: the flux goes about as r⁴, so a plan is then about 4 % off; each new plan
     * starts from the radius of the moment).
     */
    static final double RADIUS_DRIFT = 0.01;

    /**
     * The plan of a guided eruption follows its conduit: the wall heat balance narrows or widens it, and
     * the decline was planned at a fixed radius. Once the radius has moved by {@link #RADIUS_DRIFT} the
     * feed's capacity is sized again, from its pressure now, for the time left. The decline is worked out
     * a flow at a time within the plumbing's budget, and its capacity a walk of it at a time ({@link Decline.CapacitySearch}),
     * for the time left when the search began (flag: it ends within a few steps).
     */
    private void followRadius(ConduitState c, GuidedFeed feed, VentEnvironment env, java.util.function.BooleanSupplier stop) {
        // past the time asked there is nothing left to size: the vent wanes by physics
        if (!c.system.erupting || c.repeats() || !Double.isFinite(c.guidedTargetS) || !(c.radiusM > 0)
                || !(c.guidedTargetS > c.system.eruptionElapsedS)) {
            feed.replan = null;
            feed.resize = null;
            return;
        }
        if (feed.resize != null) {
            resize(feed, stop);
            return;
        }
        if (!(feed.plannedRadiusM > 0)) feed.plannedRadiusM = c.radiusM;
        if (feed.replan == null) {
            if (Math.abs(c.radiusM - feed.plannedRadiusM) <= RADIUS_DRIFT * feed.plannedRadiusM) return;
            ConduitInput in = new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure());
            double now = feed.overpressurePa;
            // ended as the runtime ends it, at the age the conduit has when the time asked for is up
            feed.replan = new Decline.Build(in, feed.magma, env, now, c.ageS() + Math.max(0, c.guidedTargetS - c.system.eruptionElapsedS),
                    c.guidedStyle);
            feed.replanRadiusM = c.radiusM;
        }
        if (!feed.replan.step(stop)) return;
        Decline decline = feed.replan.decline();
        feed.replan = null;
        feed.plannedRadiusM = feed.replanRadiusM;
        double left = c.guidedTargetS - c.system.eruptionElapsedS;
        if (!(left > 0)) return;
        feed.resize = decline.styleCapacitySearch(left, feed.rechargeM3PerS, c.system.crustAgeS);
        if (!stop.getAsBoolean()) resize(feed, stop);
    }

    /** Steps the feed's capacity search within the budget, and sizes the feed once it is done. */
    private static void resize(GuidedFeed feed, java.util.function.BooleanSupplier stop) {
        if (!feed.resize.step(stop)) return;
        double capacity = feed.resize.capacity();
        feed.resize = null;
        if (capacity > 0) feed.capacityM3PerPa = Math.max(1e-6, capacity);
    }

    /** A guided eruption on a solved feed whose surroundings changed: solved again for its style, with what is left of its target. */
    private void resolve(ConduitState c, GuidedFeed feed, VentEnvironment env, ScaleDomain domain) {
        Resolved done = resolved(c, env);
        if (done == null) {
            if (env.equals(c.solvedFor)) return;
            c.solvedFor = env;
            // within the range the last solved configuration keeps its style over, the surroundings did not move it
            if (c.holds != null && c.holds.covers(env)) return;
            // while a re-solve runs, the conduit is not checked again on this thread (its column costs milliseconds)
            if (c.resolving != null) return;
            if (!feed.keepStyle || feed.requested == null || !c.system.erupting) return;
            VentOutput now = Conduit.solve(new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure()), feed.magma, feed.overpressurePa, env);
            if (EruptionClassifier.style(now) == feed.requested) return;
            // the solver runs on a worker: until it is done the eruption goes on as it is
            EruptionClassifier.Style style = feed.requested;
            double intensity = c.guidedIntensityKgPerS;
            ConduitConfig copy = config.copy();
            StyleSolver.Conditions conditions = new StyleSolver.Conditions(c.lengthM, c.crustDensityKgPerM3, copy, 3e8, false, keepsWater(),
                    c.fissure(), c.ageS() + (c.guidedTargetS - c.system.eruptionElapsedS));
            Magma magma = feed.magma;
            double length = c.lengthM, crust = c.crustDensityKgPerM3;
            EruptionClassifier.Style sized = Double.isInfinite(c.guidedTargetS) ? null : style;
            resolveLater(c, env, () -> {
                StyleSolver.Result r = StyleSolver.solve(style, null, intensity, env, conditions, magma);
                if (!(r instanceof StyleSolver.StyleSolution s)) return new Resolved(r, null, null);
                ConduitInput in = new ConduitInput(length, s.radiusM(), crust, copy, conditions.fissure());
                return new Resolved(r, new Decline(in, s.magma(), env, s.overpressurePa(), conditions.ageS(), sized),
                        StyleSolver.holds(style, null, in, s.magma(), s.overpressurePa(), env));
            });
            return;
        }
        if (!feed.keepStyle || feed.requested == null || !c.system.erupting) return;
        if (!(done.result() instanceof StyleSolver.StyleSolution s)) return;
        feed.magma = s.magma();
        feed.overpressurePa = s.overpressurePa();
        feed.radiusM = feed.plannedRadiusM = s.radiusM();
        c.size(s.radiusM(), s.fluxM3PerS());
        feed.replan = null;
        feed.resize = null;
        c.holds = done.holds();
        c.solvedFor = env;
        double left = c.guidedTargetS - c.system.eruptionElapsedS;
        Decline decline = done.decline();
        if (Double.isInfinite(left)) {
            if (!c.repeats()) feed.rechargeM3PerS = decline.startFlowM3PerS();
            else c.guidedPlugPa = feed.overpressurePa;
        } else if (left > 0) {
            // searched within the budget by followRadius, which steps next (flag: for the time left now)
            feed.resize = decline.styleCapacitySearch(left, feed.rechargeM3PerS, 0);
        }
    }

    /**
     * The shallowest reservoir of this volcano under a column whose top lies below the surface there,
     * or null. Another volcano's body is not this one's to hold or draw on.
     */
    private Reservoir reservoirUnder(int x, int z, double surfaceM) {
        Reservoir under = null;
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid || r.cells() == 0 || !world.under(r, x, z) || !(r.topM < surfaceM)) continue;
            if (under == null || r.topM > under.topM) under = r;
        }
        return under;
    }

    /**
     * Places a pulse of {@link #manualMagma} by hand, in either mode: a sill at a depth under the
     * main vent, or a dike whose top is there. It goes on through the same sheets as any other.
     */
    public void intrude(Intrusion kind, double volumeM3, double depthM) {
        if (!(volumeM3 > 0)) return;
        ScaleDomain domain = domainOf.get();
        readSettings();
        ensureSource();
        Magma magma = manualMagma;
        double surfaceM = surfaceM(ventX + 0.5, ventZ + 0.5, domain), level = Math.max(source.elevationM + 1, surfaceM - Math.max(1, depthM));
        budget.add(MagmaBudget.MANUAL_IN, volumeM3, magma);
        everHeld = true;
        if (kind == Intrusion.SILL) {
            Sill s = new Sill(nextSheet++, magma);
            s.x = ventX + 0.5;
            s.z = ventZ + 0.5;
            s.elevationM = level;
            s.depthM = surfaceM - level;
            s.add(volumeM3, magma, world.cells);
            s.radiusM = Math.max(domain.grid.dxM() / 2, Math.min(closedRadius(volumeM3), s.depthM));
            s.areaM2 = Math.PI * s.radiusM * s.radiusM;
            sills.add(s);
            deform(s, domain);
        } else {
            // a blade as tall as it is broad, opened by the tensile strength of the rock there
            double p = site.crust.intactTensileStrengthPa(level);
            double b = Math.max(1, Math.min(Math.cbrt(volumeM3 * mu / ((1 - nu) * p)), level - source.elevationM));
            Dike d = new Dike(nextSheet++, magma);
            d.feed = ConduitState.MANUAL;
            d.baseX = d.tipX = ventX + 0.5;
            d.baseZ = d.tipZ = ventZ + 0.5;
            d.tipM = level;
            d.baseM = level - b;
            d.breadthM = b;
            d.strikeRad = d.tipStrikeRad = site.stressAzimuthRad;
            d.dipRad = Math.PI / 2;
            steer(d, d.tipX, level, d.tipZ, p, domain);
            d.add(volumeM3, magma, world.cells);
            d.areaM2 = b * b;
            d.openingM = d.thicknessM();
            dikes.add(d);
            deform(d, domain);
        }
    }

    /**
     * Turns all magma of the volcano to rock at its solidus: sheets are handed to the cells, the
     * source is emptied, conduits close, and every cell of its domain that is hotter than its
     * magma's solidus is cooled to it. What that takes out is booked as held.
     */
    public void freeze() {
        if (writingBack()) {
            // the column a coarse sprint is writing back is the volcano's magma too: it freezes once the write-back is done
            freezeQueued = true;
            if (sprinting) endSprint(false);
            return;
        }
        ScaleDomain domain = domainOf.get();
        for (ConduitState c : new ArrayList<>(conduits)) close(c.vent);
        for (Dike d : dikes) handOver(d, domain, true);
        for (Sill s : sills) handOver(s, domain, true);
        for (CavityFlow f : flows) handOver(f, domain, true);
        dikes.clear();
        sills.clear();
        flows.clear();
        if (source != null && source.storedM3 != 0) {
            budget.add(source.storedM3 > 0 ? MagmaBudget.HELD_OUT : MagmaBudget.HELD_IN, Math.abs(source.storedM3), site.supply);
            source.storedM3 = 0;
        }
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid || r.excessM3 == 0) continue;
            budget.add(r.excessM3 > 0 ? MagmaBudget.HELD_OUT : MagmaBudget.HELD_IN, Math.abs(r.excessM3), r.magma);
            r.excessM3 = 0;
            r.changed();
        }
        // the cells are cooled to their solidus within the step budget, once the sheets are handed over; the live model waits
        freezing = world.new FreezeSweep(() -> domain);
        if (sprinting) endSprint(false);
    }

    /** The cooling of the volcano's cells to their solidus a freeze asked for, under way; null when none. */
    private PlumbingWorld.FreezeSweep freezing;
    /** Sheets that ended and are being handed to the cells, oldest first. */
    private final ArrayList<HandOver> handing = new ArrayList<>();

    /** Sheets that ended and whose magma is still being handed to the cells (what is left of it is theirs). */
    public List<Sheet> handingOver() {
        ArrayList<Sheet> list = new ArrayList<>(handing.size());
        for (HandOver h : handing) list.add(h.sheet);
        return list;
    }

    /** Whether a freeze is under way (its cells are being cooled within the step budget). */
    public boolean freezing() {
        return freezing != null;
    }

    /** Hands over ended sheets, oldest first, within the budget. @return whether none is left */
    private boolean stepHanding(StepBudget work) {
        while (!handing.isEmpty()) {
            if (!handing.get(0).step(work)) return false;
            handing.remove(0);
            if (work.spent()) return handing.isEmpty();
        }
        return true;
    }

    /** Goes on with a freeze: the sheets first, then the cells. @return whether it is done */
    private boolean stepFreeze(StepBudget work) {
        if (freezing == null) return true;
        if (!stepHanding(work)) return false;
        boolean done = freezing.step(work);
        double joules = freezing.takenJ();
        if (joules > 0) budget.add(MagmaBudget.HELD_OUT, 0, 0, joules, 0, 0, 0);
        if (done) freezing = null;
        return done;
    }

    // ---- holds ----

    /** Hold: the vent's conduit cannot close. False if the vent has no conduit. */
    public boolean holdConduit(String vent, boolean on) {
        ConduitState c = conduit(vent);
        if (c == null) return false;
        c.held = on;
        return true;
    }

    /**
     * Hold: the reservoir's overpressure is kept at a value (NaN lets it go). False if this volcano
     * steps no such reservoir, or a manual eruption holds it (stopping that eruption lets it go).
     */
    public boolean holdPressure(int reservoir, double pa) {
        Reservoir r = world.finder.byId(reservoir);
        if (r == null || r.ownerUid != uid || manualOn(reservoir) != null) return false;
        holdReservoir(r, pa);
        return true;
    }

    private void holdReservoir(Reservoir r, double pa) {
        if (pa != pa && r.holdPressurePa == r.holdPressurePa) {
            // let go at the pressure it was held at: what that takes is the last thing the hold adds
            double held = r.holdPressurePa, excess = r.excessM3;
            r.holdPressurePa = Double.NaN;
            r.changed();
            r.settleAt(held);
            budget.add(r.excessM3 > excess ? MagmaBudget.HELD_IN : MagmaBudget.HELD_OUT, Math.abs(r.excessM3 - excess), r.magma);
        } else {
            r.holdPressurePa = pa;
        }
        r.changed();
    }

    /** Hold: the reservoir's temperature, crystals and composition stay as they are. */
    public boolean holdState(int reservoir, boolean on) {
        Reservoir r = world.finder.byId(reservoir);
        if (r == null || r.ownerUid != uid) return false;
        r.holdState = on;
        r.heldC = on ? r.magma.temperatureC() : Double.NaN;
        return true;
    }

    /** Every hold in force, as the command that set it reads. */
    public List<String> holds() {
        ArrayList<String> list = new ArrayList<>();
        if (holdDikes) list.add("dikes");
        for (ConduitState c : conduits) {
            if (c.held) list.add("conduit " + c.vent);
            if (c.manual != null) {
                String body = c.feedId == ConduitState.SOURCE ? "the deep source" : "reservoir #" + c.feedId;
                list.add(c.manual.supply
                        ? String.format(java.util.Locale.ROOT, "manual %s on %s, %.3g m3/s in from below, until stop", c.vent, body, c.manual.supplyM3PerS())
                        : String.format(java.util.Locale.ROOT, "manual %s on %s at %.3g MPa, %.3g m3/s in and out, until stop", c.vent, body,
                                c.manual.pressurePa / 1e6, c.manual.fluxNowM3PerS()));
            }
            if (c.guidedStyle == null) continue;
            String target = Double.isInfinite(c.guidedTargetS) ? (c.repeats() ? "repeating" : "indefinite")
                    : c.guidedTargetS == c.guidedTargetS ? "for " + Durations.text(c.guidedTargetS) : "no duration";
            double recharge = c.feed instanceof GuidedFeed g ? g.rechargeM3PerS : c.feed instanceof Reservoir r ? r.heldSupplyM3PerS : 0;
            list.add("duration " + c.vent + " " + c.guidedStyle.name().toLowerCase(java.util.Locale.ROOT) + " " + target
                    + (recharge > 0 ? String.format(java.util.Locale.ROOT, ", recharge %.3g m3/s", recharge) : ""));
        }
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid) continue;
            if (r.holdPressurePa == r.holdPressurePa && manualOn(r.id) == null) list.add("pressure " + r.id + " " + r.holdPressurePa / 1e6);
            if (r.holdState) list.add("state " + r.id);
        }
        return list;
    }

    /** Lets every hold go; a manual eruption keeps its own until it is stopped. */
    public void clearHolds() {
        holdDikes = false;
        for (ConduitState c : conduits) {
            c.held = false;
            if (c.guidedStyle == null) continue;
            // a duration target is a hold: without it the eruption runs down as physics has it
            c.guidedTargetS = Double.NaN;
            c.guidedPlugPa = Double.NaN;
            if (c.feed instanceof GuidedFeed g) g.rechargeM3PerS = 0;
            else if (c.feed instanceof Reservoir r) r.heldSupplyM3PerS = 0;
        }
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid) continue;
            if (r.holdPressurePa == r.holdPressurePa && manualOn(r.id) == null) holdReservoir(r, Double.NaN);
            if (r.holdState) holdState(r.id, false);
        }
    }

    // ---- sprint ----

    /**
     * Runs the volcano's slow system ahead by a number of years. {@code exact}: this model, in place
     * and at the pace the heat field keeps up with; else the reduced model ({@link CoarseSprint}),
     * written back at its end. It stops when a dike reaches the surface unless {@code through}; then
     * eruptions run inside the sprint, place nothing, and are recorded ({@link #agedEruptions}).
     */
    public void sprint(double years, boolean through, boolean exact) {
        if (!(years > 0)) return;
        if (sprinting) cancelSprint();
        if (writingBack()) {
            // a write-back under way finishes within the step budget first; the new sprint starts after it
            queuedSprint = new double[]{years, through ? 1 : 0, exact ? 1 : 0};
            return;
        }
        sprinting = true;
        sprintThrough = through;
        sprintExact = exact;
        sprintTargetS = years * YEAR_S;
        sprintDoneS = 0;
        sprintThrottle = 1;
        coarse = null;
    }

    /** The sprint under way, or null. */
    public SprintStatus sprintStatus() {
        if (!sprinting) return null;
        double done = sprintDoneS + (coarse != null ? coarse.doneS : 0);
        return new SprintStatus(sprintTargetS / YEAR_S, done / YEAR_S, sprintThrough, sprintExact, sprintExact ? sprintPace : Double.NaN);
    }

    public void cancelSprint() {
        if (sprinting) endSprint(false);
    }

    private void endSprint(boolean atEruption) {
        sprinting = false;
        if (coarse != null) {
            if (coarse.finished) {
                // a coarse sprint that is writing its column back goes on writing within the step budget; the sprint ends when it is done
                coarse.atEruption = atEruption;
                return;
            }
            // a coarse sprint stopped before its write-back leaves the world as it was
            coarse.restore();
            coarse = null;
        }
        setPace(1);
        event(new PlumbingEvent.SprintEnded(sprintDoneS / YEAR_S, atEruption));
    }

    /** Whether a coarse sprint is writing its column back (its sprint may have ended): the live model waits for it. */
    public boolean writingBack() {
        return coarse != null && coarse.finished;
    }

    /** A freeze, and a sprint, asked for while a write-back was under way: they run when it is done. */
    private boolean freezeQueued;
    private double[] queuedSprint;

    /**
     * Before the world is saved. Nothing is written back here: a coarse sprint writing its column back
     * is saved as it stands, the column and the cursor that writes the rest ({@link #toJson}), and goes
     * on after a load. A coarse sprint still running keeps nothing (its column is not saved;
     * {@link #toJson} gives the bodies back the excess it took) and starts again after a load.
     */
    void beforeSave() {}

    /** A coarse sprint whose write-back is done ends: the volcano takes what it made; a freeze or sprint asked for meanwhile runs. */
    private void completeCoarse() {
        boolean atEruption = coarse.atEruption;
        finishCoarse();
        coarse = null;
        sprinting = false;
        event(new PlumbingEvent.SprintEnded(sprintDoneS / YEAR_S, atEruption));
        if (freezeQueued) {
            freezeQueued = false;
            freeze();
        }
        if (queuedSprint != null) {
            double[] q = queuedSprint;
            queuedSprint = null;
            sprint(q[0], q[1] != 0, q[2] != 0);
        }
    }

    /**
     * Goes on with the work a volcano taken out of the world left ({@code PlumbingWorld.remove}): a
     * coarse write-back, a freeze, sheets being handed over. Within the budget; its cells are the
     * world's either way.
     *
     * @return whether it is done
     */
    boolean stepLeftovers(StepBudget work) {
        if (writingBack()) {
            if (!coarse.prepared() && !coarse.prepare(work)) return false;
            if (!coarse.writeBack(work)) return false;
            completeCoarse();
            if (writingBack()) return false;
        }
        return stepFreeze(work) && stepHanding(work);
    }

    /** Whether work is left that must finish even if the volcano leaves the world: a write-back, hand-overs, a freeze. */
    boolean leftovers() {
        return writingBack() || freezing != null || !handing.isEmpty();
    }
    private void setPace(double pace) {
        sprintPace = pace;
        ScaleDomain domain = domainOf.get();
        if (domain.sprint() != pace) world.heat.changeSpeed(domain, () -> domain.sprint(pace));
    }

    /** Stress walks left over (each a body's change) above which a sprint slows down: a few steps' worth. */
    static final int SPRINT_WALKS_BEHIND = 16;

    /** The pace of this step: 1, or what a sprint runs at now (a power of two, so that it changes rarely). */
    private double pace(double stepS) {
        if (!sprinting) return 1;
        if (++sprintChecked >= 20) {
            sprintChecked = 0;
            // the heat field behind, or stress walks left over from earlier steps: the pace is too fast for the budget
            boolean behind = world.heat.stats().lagS() > SPRINT_HEAT_LAG_S || seismicity != null && seismicity.pendingWalks() > SPRINT_WALKS_BEHIND;
            // a dike whose tip could not rise through its time within the budget
            for (int i = 0; i < dikes.size() && !behind; i++) behind = dikes.get(i).pendingS > 0;
            if (behind) sprintThrottle = Math.min(1 << 20, sprintThrottle * 2);
            else if (sprintThrottle > 1) sprintThrottle /= 2;
        }
        double aim = Math.min(SPRINT_MAX_STEP_S, reposeEstimateS() / SPRINT_STEPS_PER_REPOSE);
        double pace = Math.max(1, aim / stepS / sprintThrottle);
        pace = Math.scalb(1.0, Math.getExponent(pace));
        if (pace != sprintPace) setPace(pace);
        return pace;
    }

    /**
     * Takes what a coarse sprint's write-back made into the volcano: the source's store, the books
     * (with the heat booked as the plumbing's and the column's losses as the field's), the eruptions
     * it recorded, the time it lived, and the dikes' traces as failed cells of the stress field.
     */
    private void finishCoarse() {
        CoarseSprint c = coarse;
        ScaleDomain domain = c.domain;
        sprintDoneS += c.doneS;
        source.storedM3 = c.sourceStoredM3;
        budget.add(c.budget);
        // the field took what the write-back put in; the books say what the plumbing gave the column, what the source's base
        // conducted in, what the column lost past its bounds, and where a cell took another law
        me.alex4386.typhon.core.heat.HeatBudget hb = world.heat.budget;
        double written = c.writtenJ - c.writeTakenJ;
        hb.sourceJ += c.deliveredJ - c.writtenJ;
        hb.takenJ += c.takenJ - c.writeTakenJ;
        hb.sourceConductedJ += c.bottomInJ;
        hb.deepJ += c.lostJ;
        // the write-back differs from the column's own change by its projection: each cell takes its ring's temperature by its own
        // material, not the ring's law, and over the state the field reached while the sprint ran. Measured, not closed: the field's
        // books close only if the column kept its energy (deliveredJ - takenJ + bottomInJ - lostJ + materialJ is its change)
        hb.materialJ += c.materialJ + written - (c.columnJ() - c.startJ);
        coarseExcessM3 += c.bodyExcessM3;
        if (c.bodyExcessM3 != 0) {
            coarseExcessMagma = c.body.magma;
            coarseExcessTopM = c.body.topM;
        }
        for (AgedEruption e : c.eruptions) {
            if (aged.size() >= MAX_AGED) aged.remove(0);
            aged.add(e);
        }
        agedBuild.addAll(c.products);
        ageS += c.doneS;
        if (c.doneS > 0) deliveredMeanM3PerS = c.deliveredM3 / c.doneS;
        sillsOpened += c.sills;
        if (c.lastSillM == c.lastSillM) lastSillM = c.lastSillM;
        if (c.pulses > 0 || budget.get(MagmaBudget.SUPPLIED, MagmaBudget.VOLUME) > 0) everHeld = true;
        // the dikes broke the rock they rose through: their traces are failed cells, in their plane
        if (c.traceBaseM == c.traceBaseM) {
            // marked a layer at a time within the step budget (markTrace), before the live model goes on
            int y0 = (int) Math.floor(domain.scale.yAtElevation(c.traceBaseM)), y1 = (int) Math.floor(domain.scale.yAtElevation(c.traceTipM - 1e-6));
            traceY = Math.max(world.bottomY(), y0);
            traceY1 = y1;
        }
    }

    /** The layers of a coarse sprint's dike trace still to be marked as failed cells: [traceY, traceY1]; none when traceY > traceY1. */
    private int traceY = 0, traceY1 = -1;

    /** Marks the dike trace a layer at a time while the budget lasts; true when none is left. */
    private boolean markTrace(ScaleDomain domain, StepBudget work) {
        if (traceY > traceY1) return true;
        Seismicity s = seismicity(domain);
        do {
            s.opened(site.x, traceY++, site.z, site.stressAzimuthRad, Math.PI / 2);
            work.work(40); // a stress evaluation
        } while (traceY <= traceY1 && !work.spent());
        return traceY > traceY1;
    }

    /** Elastic excess with no body to go to (m³): it joins {@link #coarseExcessM3}, placed as {@link #placeCoarseExcess} places it. */
    void orphanCoarseExcess(double volumeM3, Magma magma, double topM) {
        if (volumeM3 == 0) return;
        if (coarseExcessM3 == 0 || coarseExcessMagma == null) {
            coarseExcessMagma = magma;
            coarseExcessTopM = topM;
        }
        coarseExcessM3 += volumeM3;
    }

    /**
     * The excess a coarse sprint left joins the reservoir of this volcano its write-back made, once the
     * cells are labelled; where the cells are labelled and no body formed, it is magma at the site's
     * column at the body's roof, as a frozen body's excess is.
     */
    private void placeCoarseExcess(ScaleDomain domain) {
        Reservoir best = null;
        for (Reservoir r : world.finder.reservoirs) if (r.ownerUid == uid && r.cells() > 0 && (best == null || r.volumeM3 > best.volumeM3)) best = r;
        if (best != null) {
            best.excessM3 += coarseExcessM3;
            best.changed();
            coarseExcessM3 = 0;
            return;
        }
        if (!world.cells.due.isEmpty()) return; // not labelled yet
        if (coarseExcessM3 > 0) {
            int y = Math.max(world.bottomY(), (int) Math.floor(domain.scale.yAtElevation(coarseExcessTopM)));
            double left = world.cells.intrude(site.x, y, site.z, coarseExcessM3, coarseExcessMagma, world.topY(domain, site.x, site.z));
            budget.energy(MagmaBudget.DISPLACED, world.cells.lastDisplacedJ);
            if (left > 0) budget.add(MagmaBudget.BREACHED, left, coarseExcessMagma);
        } else {
            budget.add(MagmaBudget.BREACHED, coarseExcessM3, coarseExcessMagma);
        }
        coarseExcessM3 = 0;
    }

    // ---- forecast and stress ----

    /** Whether a sprint is under way, or the column of one is still being written back: the forecast waits for it (its column holds the bodies' excess). */
    public boolean sprinting() {
        return sprinting || writingBack();
    }

    /**
     * The rock of the cell holding block x, y, z: load over strength, the plane, slip and damage
     * ({@link Seismicity#load}). Null in the air, in magma, or without a domain.
     */
    public Seismicity.Load stressAt(int x, int y, int z) {
        ScaleDomain domain = domainOf.get();
        if (domain == null) return null;
        ready();
        if (!firstSeismicity(domain, null)) return null; // not read yet: the step reads it
        return seismicity(domain).load(x, y, z);
    }

    /** The tracked cells closest to failure, nearest first ({@link Seismicity#closest}). */
    List<int[]> closestCells(int n) {
        ScaleDomain domain = domainOf.get();
        if (domain == null) return List.of();
        ready();
        if (!firstSeismicity(domain, null)) return List.of(); // not read yet: the step reads it
        return seismicity(domain).closest(n);
    }

    /** The settings read and the source made, as a step would have them: for readers called before the first step. */
    void ready() {
        readSettings();
        ensureSource();
    }

    /**
     * Where a dike that leaves the site's axis at {@code baseM} would go, by the path rule of
     * {@code stepDike} on the stress field as it stands: at each cell layer its tip enters it opens normal
     * to σ3 of the field (or takes a failed plane its magma can open) and rises up the dip of that plane.
     * The magma's overpressure is held at {@code overpressurePa} all the way (flagged: the live dike's
     * tip pressure falls as it rises, which only matters for taking a failed plane). Nothing is changed.
     *
     * @return block x and z where it stops, the elevation it reached (m), and 1 when it turned to a sill
     *     there (its plane flatter than {@link #DIKE_LEAST_DIP_RAD}), else 0
     */
    double[] path(double baseM, double overpressurePa) {
        PathWalk walk = new PathWalk(baseM, overpressurePa);
        walk.step(StepBudget.unlimited());
        return walk.result();
    }

    /** {@link #path} a cell layer at a time within a step budget: the forecast walks it over the steps that follow its model. */
    final class PathWalk {
        private final double overpressurePa;
        private final StressField.Sample sample = new StressField.Sample();
        private final double[] move = new double[2];
        private double x = site.x + 0.5, z = site.z + 0.5, tip, strike = site.stressAzimuthRad, dip = Math.PI / 2;
        private int guard;
        private double[] result;

        PathWalk(double baseM, double overpressurePa) {
            this.tip = baseM;
            this.overpressurePa = overpressurePa;
        }

        /** Where it stopped ({@link #path}); null until {@link #step} is done. */
        double[] result() {
            return result;
        }

        /** True when the walk is done. */
        boolean step(StepBudget work) {
            if (result != null) return true;
            ScaleDomain domain = domainOf.get();
            ready();
            Seismicity s = seismicity(domain);
            for (; guard < 1 << 16; guard++) {
                if (work.spent()) return false;
                work.work(StepBudget.SAMPLE / 4); // a stress sample with its sources: some microseconds
                double surface = surfaceM(x, z, domain);
                if (!(tip < surface)) {
                    result = new double[] {x, z, surface, 0};
                    return true;
                }
                int y = (int) Math.floor(domain.scale.yAtElevation(tip));
                double dh = Math.min(domain.scale.elevationM(y + 1) - tip, surface - tip);
                if (!(dh > 1e-6)) dh = Math.min(domain.grid.dyM(y), surface - tip);
                double ahead = tip + dh;
                s.stressWithout(Long.MIN_VALUE, x, ahead, z, sample);
                double magmaPa = s.field.lithostaticPa(x, ahead, z) + overpressurePa;
                double[] plane = DikePlane.choose(sample.stress, magmaPa, s.failedAt((int) Math.floor(x), (int) Math.floor(domain.scale.yAtElevation(ahead)),
                        (int) Math.floor(z)), strike, dip);
                if (plane[1] < DIKE_LEAST_DIP_RAD) {
                    result = new double[] {x, z, tip, 1};
                    return true;
                }
                strike = plane[0];
                dip = plane[1];
                DikePlane.upDip(strike, dip, dh, domain.scale.horizontalMetresPerBlock(), move);
                x += move[0];
                z += move[1];
                tip = ahead;
            }
            result = new double[] {x, z, tip, 0};
            return true;
        }
    }

    private Forecast forecast, modelResult;
    private Object[] forecastKey, modelKey, jobKey;
    /** The reduced model a forecast runs, over steps ({@link #step}); null while none is wanted. */
    private Forecast.Job forecastJob;

    /** What a forecast is made from: the mode, the supply, the holds, a sprint, the conduits and whether they erupt, the dikes, the bodies. */
    private Object[] forecastKey() {
        StringBuilder vents = new StringBuilder();
        for (ConduitState c : conduits) vents.append(c.vent).append(c.system.erupting ? '+' : '-');
        int bodies = 0;
        for (Reservoir r : world.finder.reservoirs) if (r.ownerUid == uid && r.cells() > 0) bodies++;
        return new Object[] {mode, siteSupplyM3PerS(), holdDikes, sprinting(), vents.toString(), dikes.size(), bodies, enabled};
    }

    /** Whether a forecast made from {@code key} still holds: its inputs are the same, and the volcano has not lived past its window. */
    private boolean holds(Forecast f, Object[] made, Object[] key) {
        return f != null && java.util.Arrays.equals(key, made) && f.why() != Forecast.Why.COMPUTING
                && !(f.next() != null && ageS > f.madeAtS() + f.next().inS().high());
    }

    /**
     * The forecast of the volcano as a whole, kept until what it was made from changes. A forecast of
     * the next eruption is made again once the volcano lives past its window. For the inspect tool.
     */
    public Forecast forecast() {
        Object[] key = forecastKey();
        if (holds(forecast, forecastKey, key)) return forecast;
        Forecast now = Forecast.immediate(this, null);
        forecast = now != null ? now : modelForecast(key);
        forecastKey = key;
        return forecast;
    }

    /**
     * The next eruption by the reduced model, or why none comes: the last result while it holds, else
     * {@link Forecast.Why#COMPUTING} while the model runs over the steps that follow.
     */
    public Forecast modelForecast() {
        return modelForecast(forecastKey());
    }

    private Forecast modelForecast(Object[] key) {
        if (holds(modelResult, modelKey, key)) return modelResult;
        if (forecastJob == null || !java.util.Arrays.equals(jobKey, key)) {
            forecastJob = new Forecast.Job(this);
            jobKey = key;
        }
        return forecastJob.computing(this, modelResult);
    }

    /** The forecast's model, its path and its zones run with what the step left of its budget. */
    private void forecastStep(StepBudget work) {
        zonesStep(work);
        if (forecastJob == null || work.spent()) return;
        if (!forecastJob.step(this, work)) return;
        modelResult = forecastJob.result(this);
        modelKey = jobKey;
        forecastJob = null;
    }

    private List<Forecast.Zone> zones = List.of();
    private double zonesAgeS = Double.NaN;
    private Forecast.Zones zonesJob;

    /**
     * The stressed zones as last worked out (none before the first): asking for them has them worked
     * out again over the steps that follow, within their budget, unless they are of this age already.
     */
    List<Forecast.Zone> stressedZones() {
        if (zonesJob == null && zonesAgeS != ageS) zonesJob = new Forecast.Zones();
        return zones;
    }

    private void zonesStep(StepBudget work) {
        if (zonesJob == null || work.spent()) return;
        if (!zonesJob.step(this, work)) return;
        zones = zonesJob.result();
        zonesAgeS = ageS;
        zonesJob = null;
    }

    // ---- stepping ----

    /** The tectonic setting the site's source melts in: {@code deep.province}, else what was inferred, else the fallback. */
    public TectonicSetting province() {
        return TectonicClassifier.resolve(settings.get(Settings.DEEP_PROVINCE), site.inferred);
    }

    private TectonicSetting metalsSetting;
    private double metalsSilica = Double.NaN, metalsWater = Double.NaN;
    private boolean metalsFertile;

    /**
     * Gives the supply the metals its setting's mantle melt carries at the supply's silica
     * ({@link MantleMelting#supply}), fertile where {@code reward.ores} is on, with the Cl and F the site
     * sets ({@link Site#chlorineWt}). Recomputed only when the setting, the option, the silica or the water
     * changed; what is already in the plumbing keeps what it has.
     */
    public void sourceMetals() {
        TectonicSetting setting = province();
        double silica = site.supply.silicaWt(), water = site.supply.waterWt();
        boolean fertile = settings.enabled(Settings.REWARD_ORES);
        if (setting == metalsSetting && silica == metalsSilica && water == metalsWater && fertile == metalsFertile) return;
        metalsSetting = setting;
        metalsSilica = silica;
        metalsWater = water;
        metalsFertile = fertile;
        supplyMetals(MantleMelting.supply(setting, silica, water, fertile));
    }

    /** Sets the Cl and F of the supply (wt%); NaN: what the mantle melt carries. */
    public void sourceHalogens(double chlorineWt, double fluorineWt) {
        site.chlorineWt = chlorineWt;
        site.fluorineWt = fluorineWt;
        metalsSetting = null; // recompute: a halogen given back to the mantle melt needs its value again
        sourceMetals();
    }

    private void supplyMetals(Magma.Metals mantle) {
        Magma.Metals was = site.supply.metals();
        Magma.Metals now = mantle.withHalogens(Double.isNaN(site.chlorineWt) ? mantle.clWt() : site.chlorineWt,
                Double.isNaN(site.fluorineWt) ? mantle.fWt() : site.fluorineWt);
        site.supply = site.supply.withMetals(now);
        // the vent's own magma follows the supply's metals
        if (manualMagma != null && manualMagma.metals().equals(was)) manualMagma = manualMagma.withMetals(now);
    }

    private void readSettings() {
        mu = settings.get(Settings.ROCK_SHEAR_MODULUS);
        nu = settings.get(Settings.ROCK_POISSON_RATIO);
        toughness = settings.get(Settings.PLUMBING_FRACTURE_TOUGHNESS);
        lockUp = settings.get(Settings.PLUMBING_LOCK_UP);
        config.read(settings);
    }

    public SettingsLayer settings() {
        return settings;
    }

    /** Whether a sheet's magma still flows: its crystals are below lock-up. */
    public boolean flows(Sheet s) {
        return s.crystalFraction(world.cells) < lockUp();
    }

    public double lockUp() {
        return settings.get(Settings.PLUMBING_LOCK_UP);
    }

    // ---- what block expression asks: breaches, and blocks taken out of what it drew ----

    /** Index of what {@link #feedState} tells of a body that could feed a breach. */
    public static final int FEED_PRESSURE = 0, FEED_ELEVATION = 1, FEED_DENSITY = 2, FEED_VISCOSITY = 3, FEED_VOLUME = 4;

    private Sheet sheet(int feedKind, int feedId) {
        if (feedKind == CavityFlow.DIKE) {
            for (Dike d : dikes) if (d.id == feedId) return d;
        } else if (feedKind == CavityFlow.SILL) {
            return sill(feedId);
        }
        return null;
    }

    /**
     * The state of a body as a breach sees it: its absolute pressure (Pa) at a reference elevation (m),
     * the density (kg/m³) and viscosity (Pa·s) of its magma, and the volume it can give (m³).
     *
     * @return false if the body is gone, is not this volcano's, or its magma is locked up and does not flow
     */
    public boolean feedState(int feedKind, int feedId, double[] out) {
        readSettings();
        if (feedKind == CavityFlow.RESERVOIR) {
            Reservoir r = world.finder.byId(feedId);
            if (r == null || r.cells() == 0 || !(r.volumeM3 > 0)) return false;
            Magma m = r.magma;
            if (m.crystalFraction() >= lockUp) return false;
            out[FEED_PRESSURE] = r.lithostaticPa + r.overpressurePa();
            out[FEED_ELEVATION] = r.centreM;
            out[FEED_DENSITY] = m.density();
            out[FEED_VISCOSITY] = m.viscosity(m.waterWt());
            out[FEED_VOLUME] = Math.max(0, r.volumeM3 + r.excessM3);
            return true;
        }
        Sheet s = sheet(feedKind, feedId);
        if (s == null || !(s.volumeM3 > 0)) return false;
        Magma m = s.magma(world.cells);
        if (m.crystalFraction() >= lockUp) return false;
        double level = s instanceof Sill sill ? sill.elevationM : (((Dike) s).baseM + ((Dike) s).tipM) / 2;
        out[FEED_PRESSURE] = site.crust.pressurePa(level) + (s instanceof Sill sill ? Math.max(0, sill.overpressurePa(mu, nu)) : 0);
        out[FEED_ELEVATION] = level;
        out[FEED_DENSITY] = m.density();
        out[FEED_VISCOSITY] = m.viscosity(m.waterWt());
        out[FEED_VOLUME] = s.volumeM3;
        return true;
    }

    /** The cavity flow a body feeds, made on first use. */
    public CavityFlow flow(int feedKind, int feedId, double blockAreaM2) {
        for (CavityFlow f : flows) if (f.feedKind == feedKind && f.feedId == feedId) return f;
        Magma m = feedKind == CavityFlow.RESERVOIR ? world.finder.byId(feedId).magma : sheet(feedKind, feedId).composition;
        CavityFlow f = new CavityFlow(nextSheet++, m, feedKind, feedId);
        f.blockAreaM2 = blockAreaM2;
        flows.add(f);
        return f;
    }

    /**
     * A breach filled one block: its volume leaves the feeding body (which loses pressure by it) and
     * joins the flow, at the body's composition and temperature. Volume is conserved between the two.
     *
     * @return the volume moved (m³): less than asked where the body holds less
     */
    public double extrude(CavityFlow flow, long block, double m3) {
        double v;
        Magma magma;
        if (flow.feedKind == CavityFlow.RESERVOIR) {
            Reservoir r = world.finder.byId(flow.feedId);
            if (r == null) return 0;
            v = Math.min(m3, Math.max(0, r.volumeM3 + r.excessM3));
            magma = r.magma;
            if (v > 0) r.take(v);
        } else {
            Sheet s = sheet(flow.feedKind, flow.feedId);
            if (s == null) return 0;
            v = Math.min(m3, s.volumeM3);
            magma = s.magma(world.cells);
            if (v > 0) {
                s.enthalpyJ -= s.enthalpyJ * v / s.volumeM3;
                s.volumeM3 -= v;
            }
        }
        if (v > 0) flow.fill(block, v, magma, world.cells);
        return v;
    }

    /**
     * A display block of a thin sheet was taken out of the world (mined, bucketed): the sheet loses
     * one block's real volume, at most what it holds, and its heat with it.
     *
     * @return the volume removed (m³)
     */
    public double debit(Sheet s, double m3) {
        double v = Math.min(m3, s.volumeM3);
        if (!(v > 0)) return 0;
        Magma magma = s.magma(world.cells);
        s.enthalpyJ -= s.enthalpyJ * v / s.volumeM3;
        s.volumeM3 -= v;
        if (s instanceof CavityFlow f) f.areaM2 = Math.max(0, f.areaM2 - f.blockAreaM2);
        budget.add(MagmaBudget.REMOVED, v, magma);
        return v;
    }

    /** Magma a player took out of resolved cells: booked as removed, with the rock that closed in after it (J, {@link MagmaCells#lastRefilledJ}). */
    public void removed(double m3, Magma magma, double refilledJ) {
        budget.add(MagmaBudget.REMOVED, m3, magma);
        budget.energy(MagmaBudget.REFILLED, refilledJ);
    }

    /**
     * A breach reached the open sky: the cavity is a path to the surface, and a conduit on the
     * reservoir opens where it came out, as for a dike that arrived off the summit. Whether it
     * erupts, and for how long, is the conduit's physics: the pressure left after the magma's head
     * to that exit.
     */
    public ConduitState breakout(int x, int y, int z, int reservoirId) {
        Reservoir r = world.finder.byId(reservoirId);
        ScaleDomain domain = domainOf.get();
        if (r == null || domain == null || !mode.selfErupting()) return null; // guided and manual: nothing opens by itself
        for (ConduitState c : conduits) if (c.feedId == reservoirId && Math.abs(c.ventX - x) <= MAIN_VENT_BLOCKS && Math.abs(c.ventZ - z) <= MAIN_VENT_BLOCKS) return c;
        double surfaceM = domain.scale.elevationM(y + 1);
        String vent = "flank-" + ++flankCount;
        PlumbingEvent.FlankBreakout e = new PlumbingEvent.FlankBreakout(x, y, z, 0, 1, vent);
        onFlank.accept(e);
        event(e);
        ConduitState c = new ConduitState(vent, x, y, z, r.id, r, config);
        // the slot a block leaves: a pipe of the same cross-section
        c.radiusM = Math.sqrt(domain.grid.areaTopM2() / domain.grid.blocksPerCell() / Math.PI);
        c.lengthM = Math.max(1, surfaceM - r.topM);
        c.crustDensityKgPerM3 = site.crust.meanDensity(surfaceM - c.lengthM, surfaceM);
        c.wallC = world.heat.backgroundC(x, (int) Math.floor(domain.scale.yAtElevation(surfaceM - c.lengthM / 2)), z);
        conduits.add(c);
        world.mark(c, domain, true);
        everHeld = true;
        return c;
    }

    /** β of a body: the melt and the cavity it sits in, 3 / (4 μ) for a sphere. */
    double compressibility() {
        return settings.get(Settings.PLUMBING_MELT_COMPRESSIBILITY) + 3 / (4 * settings.get(Settings.ROCK_SHEAR_MODULUS));
    }

    private void ensureSource() {
        ScaleDomain domain = domainOf.get();
        double bottomM = domain.scale.elevationM(world.bottomY());
        if (source == null) source = new MeltSource(site, 1, 1e-10, bottomM, budget);
        source.elevationM = bottomM;
        source.volumeM3 = settings.get(Settings.PLUMBING_SOURCE_VOLUME);
        source.compressibilityPerPa = compressibility();
        source.lithostaticPa = site.crust.pressurePa(bottomM);
        source.ruptureLimitPa = 2 * site.crust.intactTensileStrengthPa(bottomM + 1);
        source.crustDensityKgPerM3 = site.crust.meanDensity(bottomM, site.crust.surfaceM());
    }

    /** Whether a column lies over the deep source while it is supplied: the heat field holds its bottom at the magma's temperature there. */
    boolean overSource(int x, int z) {
        if (!supplied()) return false;
        double r = footprintBlocks();
        double dx = x - site.x, dz = z - site.z;
        return dx * dx + dz * dz <= r * r;
    }

    /** The disc of {@link #overSource}, while the source is supplied. */
    void footprint(me.alex4386.typhon.core.heat.HeatField.Footprints out) {
        if (supplied()) out.disc(site.x, site.z, footprintBlocks());
    }

    private boolean supplied() {
        return enabled && mode.supplied() && source != null && settings.get(Settings.PLUMBING_SUPPLY) > 0;
    }

    private double footprintBlocks() {
        return source.footprintRadiusM() / domainOf.get().scale.horizontalMetresPerBlock();
    }

    public ScaleDomain domain() {
        return domainOf.get();
    }

    /** Elevation of the ground at a column (m): what was observed, else the top of the site's crust. */
    private double surfaceM(double x, double z, ScaleDomain domain) {
        double seen = world.surfaceM(domain, (int) Math.floor(x), (int) Math.floor(z));
        return seen == seen ? seen : site.crust.surfaceM();
    }

    /**
     * A step of the conduits under way: a sprint's step can take thousands of the conduits' sub-steps,
     * so they are solved within the budget, and the rest of the volcano's step waits for them. The
     * step's lengths and where the conduits are; null between steps.
     */
    private static final class ConduitStep {
        final double slow, fast, conduction;
        double onSource;
        /** The conduit whose step is cut, and its environment; null when none is. */
        ConduitState at;
        VentEnvironment env;
        /** How far that conduit's step got: its surroundings read ({@link #READ}), its sub-steps begun, or done. */
        int part;
        static final int READ = 0, BEGUN = 1, AFTER = 2;
        /** Its sub-steps' outcome once they are done, and the next part of what follows them ({@link Plumbing#after}). */
        MagmaSystem.Step done;
        int after;

        ConduitStep(double slow, double fast, double conduction) {
            this.slow = slow;
            this.fast = fast;
            this.conduction = conduction;
        }
    }

    private ConduitStep conduitStep;
    /** Conduits whose part of {@link #conduitStep} is done. */
    private final java.util.Set<ConduitState> conduitsDone = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** One step of the world's clock ({@code dtWorldS} seconds of it); the failure cascade works within {@code work}. */
    void step(double dtWorldS, StepBudget work) {
        if (!enabled || !(dtWorldS > 0)) return;
        ScaleDomain domain = domainOf.get();
        readSettings();
        ensureSource();
        // between steps, never inside one: the campaign opens and ends conduits as a user would. A coarse sprint runs no planned
        // eruption: the campaign waits for it, and a repose it ran through is over when it ends
        if (conduitStep == null && campaign != null && !(sprinting && !sprintExact) && !writingBack()) campaign.step(this, campaignHost);
        // a step whose conduits were cut goes on (PlumbingWorld takes it on before a new step)
        if (conduitStep == null && (conduitStep = beginStep(dtWorldS, domain, work)) == null) return;
        finishStep(domain, work);
    }

    /** Takes the rest of a step whose conduits were cut, within the budget; true once none is under way. */
    boolean finishStep(StepBudget work) {
        if (conduitStep == null) return true;
        readSettings();
        ensureSource();
        return finishStep(domainOf.get(), work);
    }

    /** Whether a step whose conduits were cut is under way. */
    boolean midStep() {
        return conduitStep != null;
    }

    /** The part of a step before the conduits: null while the live model waits. */
    private ConduitStep beginStep(double dtWorldS, ScaleDomain domain, StepBudget work) {
        handOverAged(domain, work);
        if (coarseExcessM3 != 0) placeCoarseExcess(domain);
        if (writingBack()) {
            // a coarse sprint writes its column back within the budget, whether its sprint goes on or was ended; the live model waits
            if (!coarse.prepared() && !coarse.prepare(work)) return null;
            if (coarse.writeBack(work)) completeCoarse();
            return null;
        }
        // a freeze under way cools the cells first; the live model waits for it as for a write-back
        if (!stepFreeze(work)) return null;
        // the first stress field after a load reads its ground within the budget; the live model waits for it
        if (!firstSeismicity(domain, work)) return null;
        // sheets that ended are handed to the cells before any new cooling
        stepHanding(work);
        if (!markTrace(domain, work)) return null;
        if (sprinting && !sprintExact) {
            // the reduced model reads the column and runs within the budget; the live model waits until its write-back is done
            if (coarse == null) coarse = new CoarseSprint(this, domain, (sprintTargetS - sprintDoneS) / YEAR_S, sprintThrough);
            if (!coarse.finished && !coarse.run(work)) return null;
            if (coarse.writeBack(work)) completeCoarse();
            return null;
        }
        double base = dtWorldS * settings.get(Settings.SPEED_PLUMBING);
        double slow = base * pace(base);
        if (sprinting) slow = Math.min(slow, sprintTargetS - sprintDoneS);
        silent = sprinting;
        // the conduits run on the world's clock; inside a sprint they run with everything else
        double fast = sprinting ? slow : dtWorldS, conduction = dtWorldS * domain.conductionSpeed();
        ageS += slow;
        stepOutgassedKgPerS = stepTremorW = 0;
        stepFailures = 0;

        source.supplyM3PerS = siteSupplyM3PerS() * slow / fast;
        // A source at its rupture limit that may not send a dike takes no more: the supply is driven by
        // the pressure difference below, and the back-pressure stops it (nothing is booked).
        sourceBlocked = dikesHeld() && source.overpressurePa() >= source.ruptureLimitPa;
        // a held source keeps its pressure: the supply does not enter it either
        if (sourceBlocked || source.held()) source.supplyM3PerS = 0;
        manualSourceSupply = false;
        for (int i = 0; i < conduits.size(); i++) {
            ConduitState c = conduits.get(i);
            if (c.manual == null) continue;
            holdMode(c);
            if (c.manual.supply) supplyManual(c);
            else c.manual.inflowM3PerS = 0;
        }
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid || r.cells() == 0 || !(r.heldSupplyM3PerS > 0) || r.holdPressurePa == r.holdPressurePa) continue;
            // a guided eruption's held recharge, on the eruption's clock
            double v = r.heldSupplyM3PerS * fast;
            r.excessM3 += v;
            r.changed();
            budget.add(MagmaBudget.HELD_IN, v, r.magma);
        }
        return new ConduitStep(slow, fast, conduction);
    }

    /** The conduits' part of a step and what follows them; false while the conduits are not done. */
    private boolean finishStep(ScaleDomain domain, StepBudget work) {
        ConduitStep step = conduitStep;
        if (!stepConduits(step, domain, work)) return false;
        conduitStep = null;
        conduitsDone.clear();
        double slow = step.slow, fast = step.fast, conduction = step.conduction, sourceEruptingS = step.onSource, delivered = 0;
        if (source.supplyM3PerS > 0) {
            // a manual eruption's supply hold is the source's only supply: in manual mode the site supplies none
            int booked = manualSourceSupply ? MagmaBudget.MANUAL_IN : MagmaBudget.SUPPLIED;
            source.supply(fast - sourceEruptingS, booked);
            // what came in while a conduit drew on the source went straight out through it
            budget.add(booked, source.supplyM3PerS * sourceEruptingS, site.supply);
            everHeld = true;
        }
        if (source.storedM3 > 0 && source.overpressurePa() >= source.ruptureLimitPa) nucleate(source, domain);
        for (int i = 0; i < world.finder.reservoirs.size(); i++) {
            Reservoir r = world.finder.reservoirs.get(i);
            if (r.ownerUid == uid && r.cells() > 0) kinetics(r, slow, domain);
        }
        for (int i = 0; i < dikes.size(); i++) {
            Dike d = dikes.get(i);
            delivered += stepDike(d, slow, conduction, domain, work);
            if (d.state == Dike.State.FROZEN) dikes.remove(i--);
        }
        for (int i = 0; i < sills.size(); i++) if (stepSill(sills.get(i), conduction, domain, work)) sills.remove(i--);
        for (int i = 0; i < flows.size(); i++) {
            CavityFlow f = flows.get(i);
            // lava in a cavity cools like any thin body, and is cells of rock once it has frozen
            if (!(f.volumeM3 > 0) || !cool(f, conduction, work)) continue;
            handOver(f, domain, true);
            flows.remove(i--);
        }
        if (slow > 0) {
            double window = Math.max(slow, Math.min(10 * reposeEstimateS(), 1e12));
            deliveredMeanM3PerS += (delivered / slow - deliveredMeanM3PerS) * Math.min(1, slow / window);
        }
        seismic(work, domain);
        calderas(work, domain, fast);
        unrest(slow);
        if (sprinting) {
            sprintDoneS += slow;
            if (sprintDoneS >= sprintTargetS * (1 - 1e-12)) endSprint(false);
        }
        silent = false;
        forecastStep(work);
        return true;
    }

    /**
     * The quake rate: each failure adds one to an exponential average over a day of volcano time (a
     * count with the kernel e^(−t/day) per day), and that rate is averaged over a year, the volcano's
     * own background for the alert. A step's failures count as spread evenly over it, so a long step
     * (a sprint's) gives the same rate as many short ones: n (1 − e^(−x)) / x with x = dt / day.
     */
    private void unrest(double dtS) {
        if (dtS > 0) {
            quakesPerDay = dayRate(quakesPerDay, stepFailures, dtS);
            meanQuakesPerDay += (quakesPerDay - meanQuakesPerDay) * -Math.expm1(-dtS / YEAR_S);
        } else {
            quakesPerDay += stepFailures;
        }
        double gas = stepOutgassedKgPerS;
        VentOutput main = new VentOutput();
        boolean started = false, ended = false;
        for (ConduitState c : conduits) {
            gas += c.lastOutput.gasKgPerS;
            if (c.vent.equals(mainVent)) {
                main = c.lastOutput;
                started = c.pollStarted;
                ended = c.pollEnded;
            }
        }
        unrest = new Unrest(quakesPerDay, meanQuakesPerDay, stepTremorW, world.deformation.upM(ventX, ventZ), gas);
        lastTick = new EruptionDriver.Tick(main, unrest, started, ended, alert(), false);
    }

    /**
     * The day-kernel rate after a step of {@code dtS} seconds with {@code count} failures in it, spread
     * evenly over the step: steady failures give the same rate whatever the step's length.
     */
    static double dayRate(double before, double count, double dtS) {
        double x = dtS / 86400, weight = x < 1e-9 ? 1 : -Math.expm1(-x) / x;
        return before * Math.exp(-x) + count * weight;
    }

    // ---- failure of the crust ----

    /** Ids of the bodies in the stress field: reservoirs by their own id, sheets above 2^32, the deep source −1. */
    private static final long SHEET_IDS = 1L << 32, SOURCE_ID = -1;
    /**
     * The inner surface patch the stress field loads in 16-block cells: this many a side, centred on the
     * site. Rings of coarser cells reach out from it as far as the deepest body needs ({@link #stressRings}).
     */
    static final int STRESS_PATCH_CELLS = 32;
    /** Rings of coarse load cells around the inner patch: grown to what the deepest body needs, never shrunk while this lives. */
    private int stressRings;

    /** The clock the stress field last relaxed by (s); NaN before it is made. */
    double stressClockS() {
        return seismicity == null ? Double.NaN : seismicity.clockS();
    }

    /** The stress field of the bodies as they are now: re-tests what their changes can break, within the budget. */
    private void seismic(StepBudget work, ScaleDomain domain) {
        ArrayList<Seismicity.Body> now = bodies(domain);
        stressRings = Math.max(stressRings, ringsFor(now, domain));
        seismicity(domain);
        // a field being rebuilt reads its ground first; it takes over once it has
        if (building != null && building.step(work)) install();
        // afterslip and the creep of hot rock go on by the clock the bodies grow by: the volcano's age, sprints and speed.plumbing included
        seismicity.update(now, ageS, work, r -> quake(r, true, domain));
    }

    /**
     * Rings the load patch needs so that relief outside it leaves out less than
     * {@link StressField#NEGLECTED_LOAD_SHARE} of the topographic stress at every body: for each, its
     * horizontal reach from the site plus {@link StressField#PATCH_PER_DEPTH} times its lowest point's
     * depth below the ground at the site.
     */
    private int ringsFor(List<Seismicity.Body> now, ScaleDomain domain) {
        double block = domain.scale.horizontalMetresPerBlock(), top = surfaceM(site.x + 0.5, site.z + 0.5, domain), need = 0;
        if (!Double.isFinite(top)) top = site.crust.surfaceM();
        for (Seismicity.Body b : now) {
            double reach, lowest;
            if (b instanceof Seismicity.Sphere sp) {
                reach = Math.hypot(sp.x() - site.x - 0.5, sp.z() - site.z - 0.5) * block + sp.radiusM();
                lowest = sp.elevationM() - sp.radiusM();
            } else {
                Seismicity.Sheet sh = (Seismicity.Sheet) b;
                double sd = Math.sin(sh.dipRad()), cd = Math.abs(Math.cos(sh.dipRad()));
                reach = Math.hypot(sh.x() - site.x - 0.5, sh.z() - site.z - 0.5) * block + Math.max(Math.abs(sh.l1()), Math.abs(sh.l2()))
                        + Math.max(Math.abs(sh.w1()), Math.abs(sh.w2())) * cd;
                lowest = sh.referenceM() + Math.min(0, Math.min(sh.w1() * sd, sh.w2() * sd));
            }
            need = Math.max(need, reach + StressField.PATCH_PER_DEPTH * Math.max(0, top - lowest));
        }
        return StressField.ringsFor(need, STRESS_PATCH_CELLS / 2, block);
    }

    /** The bodies of the stress field, in a fixed order: the deep source, the reservoirs, the dikes, the sills. */
    private ArrayList<Seismicity.Body> bodies(ScaleDomain domain) {
        double block = domain.scale.horizontalMetresPerBlock();
        ArrayList<Seismicity.Body> now = new ArrayList<>();
        if (source.storedM3 > 0)
            now.add(new Seismicity.Sphere(SOURCE_ID, site.x + 0.5, source.elevationM, site.z + 0.5, radiusM(source.volumeM3), source.overpressurePa()));
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid || r.cells() == 0 || !(r.volumeM3 > 0)) continue;
            now.add(new Seismicity.Sphere(r.id, r.centreX, r.centreM, r.centreZ, radiusM(r.volumeM3), r.overpressurePa()));
        }
        for (Dike d : dikes) {
            double length = d.breadthM + d.lateralM, height = d.heightM();
            if (!(length > 0 && height > 0 && d.volumeM3 > 0)) continue;
            now.add(Seismicity.Sheet.dike(SHEET_IDS + d.id, d.middleX(block), d.middleZ(block), d.strikeRad, length, d.baseM, d.tipM,
                    d.volumeM3 / (length * height)));
        }
        for (Sill sill : sills) {
            if (!(sill.volumeM3 > 0 && sill.areaM2 > 0)) continue;
            now.add(Seismicity.Sheet.sill(SHEET_IDS + sill.id, sill.x, sill.elevationM, sill.z, sill.radiusM, sill.volumeM3 / sill.areaM2));
        }
        return now;
    }

    /** A shear failure in the reach of one of the bodies: its ring is traced again ({@link Caldera}). */
    private void broke(Seismicity.Rupture f, ScaleDomain domain) {
        double block = domain.scale.horizontalMetresPerBlock();
        for (int i = 0; i < world.finder.reservoirs.size(); i++) {
            Reservoir r = world.finder.reservoirs.get(i);
            if (r.ownerUid != uid || r.cells() == 0 || !(r.volumeM3 > 0)) continue;
            if (!Caldera.inReach(f.x() + 0.5, f.z() + 0.5, f.elevationM(), r.centreX, r.centreZ, r.centreM, radiusM(r.volumeM3),
                    surfaceM(r.centreX, r.centreZ, domain), block)) continue;
            Caldera c = calderas.get(r.id);
            if (c == null) calderas.put(r.id, c = new Caldera(r.id));
            c.due = true;
        }
    }

    /**
     * The calderas over this volcano's bodies, within the budget: first each linked ring's block moves
     * on by the friction on its ring ({@link Caldera#advance}) over the step's {@code spanS}, then the
     * rings the cascade broke rock around are traced again (a trace under way is finished first;
     * failures that came during it start another). A body that is gone takes its ring with it. Runs
     * whether or not a conduit erupts: the cascade and the force balance decide, not the vent.
     */
    private void calderas(StepBudget work, ScaleDomain domain, double spanS) {
        if (calderas.isEmpty()) return;
        for (java.util.Iterator<Caldera> it = calderas.values().iterator(); it.hasNext(); ) {
            Caldera c = it.next();
            Reservoir r = world.finder.byId(c.reservoirId);
            if (r == null || r.ownerUid != uid || r.cells() == 0 || !(r.volumeM3 > 0)) {
                it.remove();
                continue;
            }
            piston(c, r, domain, spanS, work);
        }
        for (Caldera c : calderas.values()) {
            Reservoir r = world.finder.byId(c.reservoirId);
            if (c.trace == null) {
                if (!c.due) continue;
                c.due = false;
                c.trace = new Caldera.Trace(world.stress, domain.grid.shift, domain.scale, (x, z) -> world.surfaceM(domain, x, z), r.centreX, r.centreZ,
                        r.centreM, radiusM(r.volumeM3), surfaceM(r.centreX, r.centreZ, domain));
            }
            if (!c.trace.step(work)) return;
            c.take(c.trace);
            c.trace = null;
            c.sigmaPa = ringSigmaPa(c, r, domain);
        }
    }

    /** The slips of the caldera being stepped: reused. */
    private final ArrayList<Caldera.Slip> slips = new ArrayList<>(1);
    private RateStateFriction ringFriction;

    /** Friction of the ring faults by the settings: made again only when they change. */
    private RateStateFriction ringFriction() {
        double a = settings.get(Settings.CALDERA_RATE_STATE_A), b = Math.max(0, a + settings.get(Settings.CALDERA_RATE_STATE_B_MINUS_A));
        double f0 = settings.get(Settings.STRESS_FRICTION), dc = settings.get(Settings.CALDERA_SLIP_WEAKENING);
        RateStateFriction f = ringFriction;
        if (f == null || f.a != a || f.b != b || f.f0 != f0 || f.dcM != dc) ringFriction = f = new RateStateFriction(a, b, f0, dc);
        return f;
    }

    /** Overpressure of a body at the height its ring leaves it (Pa): its own, less the magma and plus the rock between there and its centre. */
    private static double roofPa(Reservoir r, double roofM) {
        return r.overpressurePa() + (r.crustDensityKgPerM3 - r.magma.density()) * Magma.GRAVITY * (roofM - r.centreM);
    }

    /**
     * Moves a caldera's block on over a step, presses what it dropped into the body, and tells what
     * dropped in an event. A body whose pressure a user holds keeps its block where it is: the hold
     * fixes the pressure that the drop would raise, and that is what stops a falling block.
     */
    private void piston(Caldera c, Reservoir r, ScaleDomain domain, double spanS, StepBudget work) {
        if (c.shape() == Caldera.Shape.NONE || r.holdPressurePa == r.holdPressurePa || !(c.sigmaPa == c.sigmaPa)) {
            c.stopPiston();
            return;
        }
        double roofM = c.roofM(), radius = c.roofRadiusM(), height = surfaceM(r.centreX, r.centreZ, domain) - roofM;
        double share = (double) c.linkedSectors() / c.sectors();
        Caldera.Block block = new Caldera.Block(radius, height, share, r.crustDensityKgPerM3, c.sigmaPa, r.capacityM3PerPa(), ringFriction());
        ArrayList<Caldera.Slip> slips = this.slips;
        slips.clear();
        double drop = c.advance(spanS, roofPa(r, roofM), block, work, slips::add);
        if (drop != 0) {
            // the ground over the block drops with it (floor, below): the cells it presses out book no point source
            boolean was = world.bookDisplaced;
            world.bookDisplaced = false;
            try {
                double left = press(r, block.areaM2() * drop, domain);
                if (left != 0) c.pressedShort(left / block.areaM2(), left / block.capacityM3PerPa());
            } finally {
                world.bookDisplaced = was;
            }
        }
        floor(c, r, domain);
        double quiet = c.quietDrop(domain.scale.horizontalMetresPerBlock());
        if (quiet > 0 && campaign != null) campaign.collapsed(block.areaM2() * quiet);
        for (Caldera.Slip s : slips) {
            double volume = block.areaM2() * s.slipM();
            event(new PlumbingEvent.CalderaSlip(r.id, (int) Math.floor(r.centreX), (int) Math.floor(r.centreZ), radius, height, share, s.slipM(),
                    s.pressurePa(), volume, s.durationS()));
            // the ring's quake: its moment is the rock's shear modulus times the slipping ring's area times the slip
            double moment = mu * 2 * Math.PI * radius * height * share * Math.max(0, s.slipM());
            int qx = (int) Math.floor(r.centreX + radius / domain.scale.horizontalMetresPerBlock());
            int qy = (int) Math.floor(domain.scale.yAtElevation(roofM + height / 2));
            event(new PlumbingEvent.Quake(SeismicEvent.of(qx, qy, (int) Math.floor(r.centreZ), moment, 0, Math.PI / 2, -Math.PI / 2)));
            if (!silent) failures++;
            stepFailures++;
            if (campaign != null) campaign.collapsed(volume);
        }
    }

    /**
     * How far the floor may lag the block (blocks of the surface): the drop is booked into the ground's
     * deformation once it is this far from what was booked (flagged: a cost limit; the stick phase
     * creeps by fractions of a millimetre, which a floor of whole blocks cannot show, and each booking
     * goes over the whole ring).
     */
    static final double FLOOR_LAG_BLOCKS = 0.25;

    /**
     * Books the drop of a caldera's block not booked yet into the ground's deformation, on the ring as
     * it is now ({@link Deformation#caldera}); the writer writes it to blocks by the whole-block rule.
     */
    private void floor(Caldera c, Reservoir r, ScaleDomain domain) {
        double mpb = domain.scale.horizontalMetresPerBlock(), owed = c.dropM - c.bookedM;
        if (!(Math.abs(owed) >= FLOOR_LAG_BLOCKS * mpb)) return;
        Caldera.Floor floor = c.floor(r.centreX, r.centreZ, mpb);
        if (floor == null || !floor.valid()) return;
        world.deformation.caldera(floor, owed);
        c.bookedM = c.dropM;
    }

    /**
     * Effective normal stress on a ring fault (Pa), averaged over its height and its linked sectors:
     * lithostatic by the crust over the body less the pore pressure (Terzaghi), as Segall &amp; Anderson
     * (2021) take it a priori (lithostatic less hydrostatic). Flagged: on a vertical fault the normal
     * stress is the horizontal one, taken here as lithostatic; the stress field's own is not read.
     */
    private double ringSigmaPa(Caldera c, Reservoir r, ScaleDomain domain) {
        int n = c.sectors();
        if (c.shape() == Caldera.Shape.NONE) return Double.NaN;
        double block = domain.scale.horizontalMetresPerBlock(), sum = 0;
        int count = 0;
        for (int s = 0; s < n; s++) {
            if (!c.linked(s)) continue;
            double az = (s + 0.5) / n * 2 * Math.PI, rad = c.surfaceRadiusM[s];
            int bx = (int) Math.floor(r.centreX + rad * Math.cos(az) / block), bz = (int) Math.floor(r.centreZ + rad * Math.sin(az) / block);
            double ground = surfaceM(bx + 0.5, bz + 0.5, domain), bottom = c.roofM[s];
            if (!Double.isFinite(ground) || !(ground > bottom)) continue;
            double table = world.water != null ? world.water.headM(bx, bz) : Double.NaN;
            for (int k = 0; k < RING_SAMPLES; k++) {
                double el = bottom + (ground - bottom) * (k + 0.5) / RING_SAMPLES;
                double lith = r.crustDensityKgPerM3 * Magma.GRAVITY * (ground - el), pore = 0;
                if (el < table) {
                    int y = (int) Math.floor(domain.scale.yAtElevation(el));
                    pore = PorePressure.pressurePa(el, table, ground, world.heat.temperatureC(bx, y, bz), thermalExcessPa(bx, el, bz));
                }
                sum += lith - pore;
                count++;
            }
        }
        return count == 0 ? Double.NaN : sum / count;
    }

    /** Depths at which the ring's effective normal stress is sampled per linked sector. */
    private static final int RING_SAMPLES = 16;

    /**
     * Magma a caldera block pressed out of the body's cells (m³; negative: room it made when it rose):
     * the cells at the top of the body give it, and it is stored elastically, so what the body holds
     * stays the same. Returns what no cell could give.
     */
    private double press(Reservoir r, double m3, ScaleDomain domain) {
        if (m3 < 0) {
            double left = world.cells.intrude(r.roofX, r.roofY, r.roofZ, -m3, r.magma, world.topY(domain, r.roofX, r.roofZ));
            budget.energy(MagmaBudget.DISPLACED, world.cells.lastDisplacedJ);
            r.excessM3 -= -m3 - left;
            r.changed();
            return -left;
        }
        double left = m3 - fromRoof(r, r.roofX, r.roofY, r.roofZ, m3);
        if (left <= 0) return 0;
        // more than the roof cell holds: the cells of the body from the top down
        long[] order = new long[r.cells()];
        int[] at = new int[3];
        for (int i = 0; i < order.length; i++) {
            ReservoirFinder.position(r, i, at);
            order[i] = ((long) -at[1] << 32) | i; // highest first; ties in member order
        }
        java.util.Arrays.sort(order);
        for (int i = 0; i < order.length && left > 0; i++) {
            ReservoirFinder.position(r, (int) order[i], at);
            left -= fromRoof(r, at[0], at[1], at[2], left);
        }
        return Math.max(0, left);
    }

    /**
     * Takes magma out of a cell at the top of a body into its elastic store: rock at its background
     * closes in where it was ({@code refilled}), and the pool takes the difference of the heat. Returns what it took.
     */
    private double fromRoof(Reservoir r, int x, int y, int z, double m3) {
        double take = world.cells.remove(x, y, z, m3);
        r.excessM3 += take;
        budget.energy(MagmaBudget.REFILLED, world.cells.lastRefilledJ);
        // the roof's magma joins the store, which is held at the pool's enthalpy: the pool's cells take the difference
        r.pendingJ += world.cells.lastTakenJ + world.cells.lastRefilledJ - take * world.cells.enthalpyJPerM3(r.magma);
        r.changed();
        return take;
    }

    /** The calderas' part of a step alone, over a span of the body's time: for tests. */
    void stepCalderas(double spanS, StepBudget work) {
        calderas(work, domainOf.get(), spanS);
    }

    /**
     * The caldera whose ring holds a column and whose block has dropped, or null. {@code floorM[0]}
     * takes the drop booked at the column (m): the block's booked drop times its share there. For the
     * inspect tool and reports, not for a tick.
     */
    public Caldera calderaAt(int x, int z, double[] floorM) {
        ScaleDomain domain = domainOf.get();
        if (domain == null) return null;
        double mpb = domain.scale.horizontalMetresPerBlock();
        for (Caldera c : calderas.values()) {
            if (c.bookedM == 0) continue;
            Reservoir r = world.finder.byId(c.reservoirId);
            Caldera.Floor floor = r == null ? null : c.floor(r.centreX, r.centreZ, mpb);
            if (floor == null || !floor.inside(x + 0.5, z + 0.5)) continue;
            if (floorM != null) floorM[0] = c.bookedM * floor.share(x + 0.5, z + 0.5);
            return c;
        }
        return null;
    }

    /** The ring fault the cascade broke over a reservoir, or null where it broke none near it yet. */
    public Caldera caldera(int reservoirId) {
        return calderas.get(reservoirId);
    }

    /** A failure of the crust is a quake; unless a body's own opening already moved the ground for it, its slip or opening does. */
    private void quake(Seismicity.Rupture r, boolean moveGround, ScaleDomain domain) {
        stepFailures++;
        if (r.mode() == me.alex4386.typhon.core.stress.Failure.Mode.SHEAR) broke(r, domain);
        if (!silent) failures++; // a sprint is silent: the next poll feels nothing of it
        event(new PlumbingEvent.Quake(SeismicEvent.of(r.x(), r.y(), r.z(), r.momentNm(), r.strikeRad(), r.dipRad(), r.rakeRad())));
        if (!moveGround) return;
        double block = domain.scale.horizontalMetresPerBlock();
        double depth = surfaceM(r.x() + 0.5, r.z() + 0.5, domain) - r.elevationM();
        if (r.mode() == me.alex4386.typhon.core.stress.Failure.Mode.SHEAR) {
            world.deformation.shear(r.x() + 0.5, r.z() + 0.5, depth, r.strikeRad(), r.dipRad(), r.rakeRad(), r.slipM(), r.radiusM(), nu, block);
        } else {
            world.deformation.tensile(r.x() + 0.5, r.z() + 0.5, depth, r.strikeRad(), r.dipRad(), r.slipM(), r.radiusM(), nu, block);
        }
    }

    /**
     * The plane a dike's tip opens in at block x, z and an elevation, with the magma
     * {@code overpressurePa} over the confining pressure there ({@link DikePlane}): normal to σ3 of the
     * field without the dike itself, or a failed plane the magma can open. Strike and dip; the caller
     * gives them to the dike once its tip moves (a stalled dike does not turn, so its body stays put).
     */
    private double[] plane(Dike d, double x, double elevationM, double z, double overpressurePa, ScaleDomain domain) {
        Seismicity s = seismicity(domain);
        StressField.Sample sample = new StressField.Sample();
        s.stressWithout(SHEET_IDS + d.id, x, elevationM, z, sample);
        double magmaPa = s.field.lithostaticPa(x, elevationM, z) + overpressurePa;
        int y = (int) Math.floor(domain.scale.yAtElevation(elevationM));
        return DikePlane.choose(sample.stress, magmaPa, s.failedAt((int) Math.floor(x), y, (int) Math.floor(z)), d.tipStrikeRad, d.dipRad);
    }

    /** Gives a new dike the plane at its start: its blade takes that strike, and keeps it. */
    private void steer(Dike d, double x, double elevationM, double z, double overpressurePa, ScaleDomain domain) {
        double[] plane = plane(d, x, elevationM, z, overpressurePa, domain);
        d.strikeRad = d.tipStrikeRad = plane[0];
        d.dipRad = plane[1];
    }

    private static double radiusM(double volumeM3) {
        return Math.cbrt(3 * volumeM3 / (4 * Math.PI));
    }

    /**
     * Whether the volcano has a {@link Seismicity}. With none (after a load) the first one's ground is
     * read here: within {@code work}, or not at all with null (a reader outside the step only starts it).
     */
    private boolean firstSeismicity(ScaleDomain domain, StepBudget work) {
        if (seismicity != null) return true;
        if (building == null) {
            stressRings = Math.max(stressRings, ringsFor(bodies(domain), domain));
            building = newBuild(domain);
        }
        if (work == null || !building.step(work)) return false;
        install();
        return true;
    }

    private SeismicityBuild newBuild(ScaleDomain domain) {
        return newBuild(seismicityOf(domain), domain);
    }

    private SeismicityBuild newBuild(Object[] of, ScaleDomain domain) {
        return new SeismicityBuild(of, domain, (Double) of[5], (Double) of[6], (Double) of[7]);
    }

    /** What a Seismicity is made of: when any of it changes, it is made again. */
    private Object[] seismicityOf(ScaleDomain domain) {
        double friction = settings.get(Settings.STRESS_FRICTION), residual = settings.get(Settings.STRESS_RESIDUAL_FRICTION);
        double differential = settings.get(Settings.STRESS_REGIONAL_DIFFERENTIAL);
        return new Object[] {site.crust, domain.grid, world.bottomY(), mu, nu, friction, residual, differential, site.stressAzimuthRad, stressRings};
    }

    /** The volcano's {@link Seismicity}: made again (all margins unknown) when the crust, the grid or a constant of it changed. */
    private Seismicity seismicity(ScaleDomain domain) {
        if (seismicity == null) stressRings = Math.max(stressRings, ringsFor(bodies(domain), domain));
        Object[] of = seismicityOf(domain);
        if (seismicity != null && java.util.Arrays.equals(of, seismicityMadeOf)) {
            building = null; // a rebuild for a constant that changed back is not needed
            return seismicity;
        }
        if (building == null || !java.util.Arrays.equals(of, building.of)) building = newBuild(of, domain);
        // the field in use serves until the new one has read its ground ({@link #seismic} reads it within the budget);
        // with none in use, it is read now
        if (seismicity != null) return seismicity;
        building.step(null);
        return install();
    }

    /** A Seismicity being rebuilt: its ground patch and rings are read a few cells per step; null when none. */
    private SeismicityBuild building;

    private Seismicity install() {
        SeismicityBuild b = building;
        building = null;
        seismicityMadeOf = b.of;
        ScaleDomain domain = b.domain;
        Seismicity s = new Seismicity(world.stress, domain.grid, site.crust, (x, z) -> world.surfaceM(domain, x, z), world.bottomY(), site.x, site.z,
                mu, nu, b.friction, b.residual);
        s.regional(site.stressAzimuthRad, b.differential);
        s.field.surface(b.cx0, b.cz0, STRESS_PATCH_CELLS, STRESS_PATCH_CELLS, b.ground, b.rings, b.ringM);
        // the bodies are in the field before a dike asks it for a plane in this step, not only after the step's update
        s.sources(bodies(domain));
        // rock past the plastic onset of its minerals creeps: its temperature is the heat field's, and whether
        // it carries quartz is read from its silica, the world's for the crust's own rock
        s.heat(world.heat::temperatureC);
        s.silica(k -> world.heat.silicaWt(k.ordinal()));
        if (world.water != null) {
            s.weakness(world.water::alteration);
            s.field.pore((x, elevation, z) -> {
                int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
                double table = world.water.headM(bx, bz);
                if (!(elevation < table)) return 0;
                int y = (int) Math.floor(domain.scale.yAtElevation(elevation));
                return PorePressure.pressurePa(elevation, table, surfaceM(bx, bz, domain), world.heat.temperatureC(bx, y, bz),
                        thermalExcessPa(bx, elevation, bz));
            });
        }
        return seismicity = s;
    }

    /** The ground a new Seismicity's load is made of, read within the budget: the patch, then the rings. */
    private final class SeismicityBuild {
        final Object[] of;
        final ScaleDomain domain;
        final double friction, residual, differential;
        final int rings, cx0, cz0, half;
        final double[] ground, ringM;
        private int at;

        SeismicityBuild(Object[] of, ScaleDomain domain, double friction, double residual, double differential) {
            this.of = of;
            this.domain = domain;
            this.friction = friction;
            this.residual = residual;
            this.differential = differential;
            rings = stressRings;
            half = STRESS_PATCH_CELLS / 2;
            cx0 = (site.x >> Deformation.CELL_SHIFT) - half;
            cz0 = (site.z >> Deformation.CELL_SHIFT) - half;
            ground = new double[STRESS_PATCH_CELLS * STRESS_PATCH_CELLS];
            ringM = new double[rings * StressField.RING_CELLS * StressField.RING_CELLS];
        }

        /**
         * A row of cells at least (of the patch, or of a ring), then while the budget lasts: a field
         * whose step comes after the budget is spent still gets on, and a volcano's first one is read
         * in a few dozen steps rather than a step per cell.
         *
         * @param work null: to the end
         */
        boolean step(StepBudget work) {
            int c = 1 << Deformation.CELL_SHIFT, patch = ground.length, perRing = StressField.RING_CELLS * StressField.RING_CELLS;
            int least = at + (at < patch ? STRESS_PATCH_CELLS : StressField.RING_CELLS);
            // a budget of time does not wait for the disk: a column whose ground is still on disk is read off
            // the world's thread, and the build goes on from it in a later step
            boolean timed = work != null && work.timed();
            while (at < patch + ringM.length) {
                if (at < patch) {
                    int i = at % STRESS_PATCH_CELLS, j = at / STRESS_PATCH_CELLS;
                    int x = (cx0 + i) * c + c / 2, z = (cz0 + j) * c + c / 2;
                    if (timed && world.surfaceOnDisk(x, z)) return false;
                    ground[at] = world.loadSurfaceM(domain, x, z);
                } else {
                    int r = at - patch, k = r / perRing + 1;
                    int[] cell = StressField.ringCell(cx0, cz0, half, k, r % perRing);
                    if (cell != null && timed && world.surfaceOnDisk(cell[0] * c + c / 2, cell[1] * c + c / 2)) return false;
                    ringM[r] = cell == null ? Double.NaN : world.loadSurfaceM(domain, cell[0] * c + c / 2, cell[1] * c + c / 2);
                }
                at++;
                if (work == null) continue;
                work.work(1);
                if (at >= least && work.spent()) return at >= patch + ringM.length;
            }
            return true;
        }
    }

    /** A water patch stepped: the pore pressure of the cells in it may have changed. */
    void poreChanged(long patchKey) {
        if (seismicity != null) seismicity.poreChanged(patchKey);
    }

    /** Acid altered the rock of a column: its cells are tested again with the weaker rock. */
    void weakened(int x, int z) {
        if (seismicity != null) seismicity.weakened(x, z);
        porousChanged(x, z);
    }

    // ---- the pore water's thermal pressurisation (products P22d) ----

    /** The excess pore pressure of heated pore water under the volcano; null until the first step that can make it. */
    private me.alex4386.typhon.core.water.ThermalPressure thermal;
    /** Told of the block columns whose excess moved: the flank search reads them again. */
    private me.alex4386.typhon.core.water.ThermalPressure.Listener thermalListener;

    /** The volcano's thermal pressurisation, or null while it has none. */
    public me.alex4386.typhon.core.water.ThermalPressure thermal() {
        return thermal;
    }

    /** Who is told of the block columns whose excess pore pressure moved (besides the stress test). */
    public void onThermalChanged(me.alex4386.typhon.core.water.ThermalPressure.Listener listener) {
        this.thermalListener = listener;
    }

    /** The excess pore pressure at a block column and elevation (Pa); 0 where none is kept. */
    public double thermalExcessPa(int x, double elevationM, int z) {
        return thermal == null ? 0 : thermal.excessPa(x, elevationM, z);
    }

    void heatStepped(long sectionKey) {
        if (thermal != null) thermal.sectionStepped(sectionKey);
    }

    /** The rock of a cell column changed its pores (alteration, a failure's fractures): its permeability is read again. */
    void porousChanged(int x, int z) {
        if (thermal == null) return;
        int c = me.alex4386.typhon.core.water.ThermalPressure.CELL, x0 = Math.floorDiv(x, c) * c, z0 = Math.floorDiv(z, c) * c;
        thermal.groundChanged(x0, z0, x0 + c - 1, z0 + c - 1);
    }

    /**
     * Goes on with the thermal pressurisation within the budget: made on the first step with a scale domain, the
     * groundwater and a place to solve, over the stress field's inner patch (16-block columns, the heat field's
     * sections from the bottom of the world to its ceiling).
     */
    void stepThermal(double clockS, StepBudget work) {
        if (thermal == null) {
            ScaleDomain domain = domainOf.get();
            if (domain == null || world.water == null || world.workers == null || !(mu > 0)) return;
            int half = STRESS_PATCH_CELLS / 2, cell = me.alex4386.typhon.core.water.ThermalPressure.CELL;
            int x0 = ((site.x >> 4) - half) * cell, z0 = ((site.z >> 4) - half) * cell;
            int ceiling = world.heat.ceilingY();
            // a world that does not say its ceiling: sixteen sections over the vent (flagged)
            int sy1 = ceiling != me.alex4386.typhon.core.platform.HostWorld.UNKNOWN ? (ceiling - 1) >> 4 : (ventY >> 4) + 16;
            int sy0 = world.bottomY() >> 4;
            if (sy1 < sy0) return;
            thermal = new me.alex4386.typhon.core.water.ThermalPressure(domain.scale, x0, z0, STRESS_PATCH_CELLS, STRESS_PATCH_CELLS, sy0, sy1, mu, nu,
                    domain::hydrothermalSpeed, new ThermalWorld(domain), world.workers);
            thermal.listen((ax0, az0, ax1, az1) -> {
                // the stress test reads the pore pressure of the columns again, and so does the flank search
                for (int x = ax0; x <= ax1; x += 256) {
                    for (int z = az0; z <= az1; z += 256) poreChanged(Seismicity.patchOf(x, z));
                }
                poreChanged(Seismicity.patchOf(ax1, az1));
                if (thermalListener != null) thermalListener.changed(ax0, az0, ax1, az1);
            });
        }
        thermal.step(clockS, work);
    }

    /** What the thermal pressurisation reads of the world: the heat field, the groundwater, the ground and the rock. */
    private final class ThermalWorld implements me.alex4386.typhon.core.water.ThermalPressure.World {
        private final ScaleDomain domain;
        private double[] temperatures = new double[0];

        ThermalWorld(ScaleDomain domain) {
            this.domain = domain;
        }

        @Override
        public double sectionMeanC(long sectionKey) {
            me.alex4386.typhon.core.heat.HeatSection sec = world.heat.heldSection(sectionKey);
            if (sec == null) return Double.NaN;
            me.alex4386.typhon.core.field.CellGrid grid = sec.domain.grid;
            int n = grid.cellsPerSection();
            if (temperatures.length < n) temperatures = new double[n];
            world.heat.temperatures(sec, temperatures);
            // weighted by the cells' heights: a block layer is a layer of cells
            int y0 = me.alex4386.typhon.core.platform.Keys.sectionY(sectionKey) << 4;
            double sum = 0, weight = 0;
            for (int l = 0; l < 16; l++) {
                double dy = grid.dyM(y0 + l), layer = 0;
                for (int i = l * grid.layer, end = i + grid.layer; i < end; i++) layer += temperatures[i];
                sum += layer * dy;
                weight += grid.layer * dy;
            }
            return weight > 0 ? sum / weight : Double.NaN;
        }

        @Override
        public double backgroundC(int x, int y, int z) {
            return world.heat.backgroundC(x, y, z);
        }

        @Override
        public double tableM(int x, int z) {
            return world.water.headM(x, z);
        }

        @Override
        public double groundM(int x, int z) {
            return world.surfaceM(domain, x, z);
        }

        @Override
        public double permeabilityM2(int x, int z, double depthM) {
            double speed = domain.hydrothermalSpeed();
            if (!(speed > 0)) return 0;
            return world.water.conductivity(x, z, depthM) / speed / me.alex4386.typhon.core.field.RockTable.CONDUCTIVITY_PER_PERMEABILITY;
        }

        @Override
        public me.alex4386.typhon.core.platform.BlockKind kind(int x, int y, int z) {
            me.alex4386.typhon.core.platform.BlockKind k = world.heat.material(x, y, z);
            return k != null ? k : site.crust.kindAt(domain.scale.elevationM(y + 0.5));
        }
    }

    /**
     * The observed ground at a column changed: the load on the crust follows where it is the centre of
     * a load cell. What the deformation wrote there is no load ({@link PlumbingWorld#loadSurfaceM}).
     */
    void surfaceChanged(int x, int z) {
        if (seismicity == null) return;
        int c = 1 << Deformation.CELL_SHIFT, cx = Math.floorDiv(x, c) * c + c / 2, cz = Math.floorDiv(z, c) * c + c / 2;
        int cell = me.alex4386.typhon.core.field.SurfaceModel.CELL;
        if (Math.floorDiv(cx, cell) != Math.floorDiv(x, cell) || Math.floorDiv(cz, cell) != Math.floorDiv(z, cell)) return;
        seismicity.surfaceChanged(x, z, world.loadSurfaceM(domainOf.get(), cx, cz));
    }

    // ---- conduits ----

    /** The volcano's conduit, clast and column coefficients as its settings say now. */
    public ConduitConfig conduitConfig() {
        return config;
    }

    /** The aquifer inflow of each conduit (kg/s) in place of the groundwater's, or null: for tests, which have no groundwater. */
    java.util.function.ToDoubleFunction<ConduitState> aquiferForTests;

    /**
     * The surroundings of a conduit now. The ground it crosses is sampled ({@code Groundwater.conduitAquifer}); each conduit
     * solve works out the inflow at its own pressure. The inflow and its depth given with it are those at the conduit's
     * pressure now, from one drain solve: what the surroundings are compared by ({@link StyleSolver.Holds}).
     */
    VentEnvironment environment(ConduitState c, ScaleDomain domain) {
        double water = world.waterDepthM(domain, c.ventX, c.ventZ), aquifer = 0;
        me.alex4386.typhon.core.physics.Aquifer ground = null;
        me.alex4386.typhon.core.physics.ConduitHole hole = null;
        if (aquiferForTests != null) {
            aquifer = Math.max(0, aquiferForTests.applyAsDouble(c));
        } else if (world.water != null) {
            double top = domain.scale.elevationM(c.ventY + 1);
            ground = world.water.conduitAquifer(c.ventX, c.ventZ, top, top - c.lengthM);
            hole = hole(c, top, domain);
        }
        // a pipe meets the lava over its vent column, a fissure's slots each the mean over their own columns
        boolean pipe = c.segments().isEmpty();
        VentEnvironment env = new VentEnvironment(water, aquifer, air(c, water, domain)).withPond(pipe ? pond(world.lava.depthM(c.ventX, c.ventZ)) : 0,
                pipe ? null : pond(c.perSegment(domain.scale.metresPerBlock(), world.lava)))
                .withRimHead(water > 0 ? rimHeadM(c.ventX, c.ventZ, domain) : Double.NaN).withHole(hole);
        // under snow and ice, the vault's meltwater at the ice's weight (products P26d)
        env = underIce(c, env, water, domain);
        // its weight on the conduit's exit at its own density, vesicles in: a fissure's the mean over its slots' columns by depth
        if (env.pondDepthM() > 0 || env.slotPondDepthM() != null) env = env.withPondDensity(pondDensity(c, pipe, domain));
        // the clots falling back into the opening drain into the top of the column: a pipe's at its vent column, a fissure's slots
        // each what falls on their own columns (Greenland, Okamura & Stokes 1988)
        PlumbingWorld.StandingLava drained = world.bombs.drainback(uid, c.vent);
        if (drained != null) env = env.withDrainback(pipe ? drainback(drained.depthM(c.ventX, c.ventZ)) : 0,
                pipe ? null : drainback(c.perSegmentSum(domain.scale.metresPerBlock(), drained)));
        if (ground == null) return env;
        me.alex4386.typhon.core.physics.ConduitPressure now = magmaPressure(c, env);
        me.alex4386.typhon.core.physics.Aquifer.Inflow in = now == null ? me.alex4386.typhon.core.physics.Aquifer.Inflow.NONE
                : ground.inflow(now, c.radiusM, env.air().pressurePa(), config.waterDensityKgPerM3);
        return env.withAquifer(ground, in.kgPerS(), wettedDepth(in.depthM()));
    }

    /**
     * What stands in a conduit over its magma's level (products maar-confinement): the groundwater floods it up to the table at
     * the vent, and where the vent's explosions dug a crater, the debris from the ground at the vent down to the deepest of
     * them fills it: what fell back into the crater, and the column they brecciated. While the crater is being dug, its floor is
     * taken for the top of the fill: the explosion has thrown out what the blocks still show. The debris is taken as loose debris, which
     * the ejecta that fall back into the crater land as: the diatreme's fill is unconsolidated and an aquifer (Valentine et al.
     * 2017) ({@link RockTable}; flag: what stands over the crater's floor is not read by kind). Null where the table
     * at the vent is not known. Flow runs through it (products wet-fill) while the conduit erupts or is held open: the mix carries
     * its water up; else it is at rest.
     *
     * @param groundM the vent's ground (m): the top of its block
     */
    private me.alex4386.typhon.core.physics.ConduitHole hole(ConduitState c, double groundM, ScaleDomain domain) {
        double head = world.water.headM(c.ventX, c.ventZ);
        if (!(head == head)) return null;
        WetBlasts w = wetBlasts.get(c.vent);
        double top = 0, bottom = 0;
        if (w != null && (w.crater.depthM > 0 || w.deepestM > 0)) {
            top = groundM - surfaceM(c.ventX + 0.5, c.ventZ + 0.5, domain);
            // a crater still being dug is open down to its floor already: the ground there is the rock it threw out (products maar-fill)
            if (world.craters.digging(c.ventX, c.ventZ)) top = Math.max(top, w.crater.depthM);
            bottom = Math.max(w.crater.depthM, w.deepestM);
        }
        return new me.alex4386.typhon.core.physics.ConduitHole(groundM - head, top, bottom,
                RockTable.density(ExplosionCrater.FILL), RockTable.porosity(ExplosionCrater.FILL),
                config.waterDensityKgPerM3, c.heldOpen() || c.system.erupting);
    }

    /** The magma's pressure down a conduit at its feed's pressure now (one drain solve), or null where it has no magma. */
    private me.alex4386.typhon.core.physics.ConduitPressure magmaPressure(ConduitState c, VentEnvironment env) {
        Magma magma = c.feed != null ? c.feed.magma() : null;
        if (magma == null) return null;
        return Conduit.pressure(new ConduitInput(c.lengthM, c.radiusM, c.crustDensityKgPerM3, config, c.fissure()), magma, c.overpressurePa(), env);
    }

    /**
     * The standing water's head over the rim it runs over to reach a vent (m; products P15b): its surface over the spill level
     * of the depression the vent lies in (the terrain's filled ground, G5). On open ground the spill level is the vent's own
     * floor and the head the depth over it. Where the spill level is at or above the water's surface, the depression holds a
     * closed lake: its water runs in over the vent's own edge, and the head is the depth over the vent (NaN). NaN where the
     * floor or the ground is not known yet.
     */
    double rimHeadM(int x, int z, ScaleDomain domain) {
        int blocks = world.waterBlocks(x, z), floor = world.waterFloorY(x, z);
        if (blocks <= 0 || floor == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN || world.terrain == null) return Double.NaN;
        world.terrain.require(x - 1, z - 1, x + 1, z + 1);
        double spill = world.terrain.filledY(x, z), surface = floor + 1 + blocks;
        if (!(spill == spill) || spill >= surface) return Double.NaN;
        return domain.scale.blocksToMetres(surface - Math.max(spill, floor + 1));
    }

    /** Whether the water over a vent is a closed lake: the spill level of its depression at or above the water's surface. */
    private boolean closedLake(int x, int z) {
        int blocks = world.waterBlocks(x, z), floor = world.waterFloorY(x, z);
        if (blocks <= 0 || floor == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN || world.terrain == null) return false;
        double spill = world.terrain.filledY(x, z);
        return spill == spill && spill >= floor + 1 + blocks;
    }

    /**
     * Most columns a closed lake is counted over (performance bound, flag): water reaching further is taken as the sea, whose
     * water the vent does not run out of.
     */
    static final int LAKE_COLUMNS = 4096;
    /** Stream of {@link me.alex4386.typhon.core.StateHash} for the order of a lake's columns of the same height. */
    private static final int LAKE_TIE = 15;
    /** Water blocks taken out of closed crater lakes since this was made, for tests and the books. */
    public long lakeBlocksTaken;

    /**
     * The water a vent draws from a closed crater lake (products P15b): the weir's inflow over the step is owed against the
     * lake's water, the blocks standing in the depression as the world reads hold them. Each whole block's mass owed takes a
     * block away through the block writer: the top block of the column whose water stands highest, ties by
     * {@link me.alex4386.typhon.core.StateHash#unit}. What other paths take (boiling off, deposits filling it) shows in the
     * reads and is not owed twice. When the water over the vent is gone the vent is dry.
     */
    private void takeLake(ConduitState c, VentOutput out, double dtS, ScaleDomain domain) {
        double inflow = Math.max(0, out.rimWaterKgPerS) * dtS;
        if (!(inflow > 0) || !closedLake(c.ventX, c.ventZ)) {
            c.lakeOwedKg = 0;
            return;
        }
        double blockKg = config.waterDensityKgPerM3 * domain.scale.cubicMetresPerBlock();
        c.lakeOwedKg += inflow;
        if (c.lakeOwedKg < blockKg) return;
        // the lake: the columns of standing water joined to the vent's, as the reads hold them
        it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        it.unimi.dsi.fastutil.longs.LongArrayList lake = new it.unimi.dsi.fastutil.longs.LongArrayList(), queue = new it.unimi.dsi.fastutil.longs.LongArrayList();
        it.unimi.dsi.fastutil.ints.IntArrayList top = new it.unimi.dsi.fastutil.ints.IntArrayList(), floors = new it.unimi.dsi.fastutil.ints.IntArrayList();
        long start = me.alex4386.typhon.core.platform.Keys.column(c.ventX, c.ventZ);
        queue.add(start);
        seen.add(start);
        for (int i = 0; i < queue.size(); i++) {
            long k = queue.getLong(i);
            int x = me.alex4386.typhon.core.platform.Keys.columnX(k), z = me.alex4386.typhon.core.platform.Keys.columnZ(k);
            int floor = world.waterFloorY(x, z);
            if (floor == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN) return; // not read yet: owed until it is
            int blocks = world.waterBlocks(x, z);
            if (blocks <= 0) continue; // the shore
            lake.add(k);
            top.add(floor + blocks);
            floors.add(floor);
            if (lake.size() > LAKE_COLUMNS) {
                c.lakeOwedKg = 0; // the sea
                return;
            }
            for (int d = 0; d < 4; d++) {
                long n = me.alex4386.typhon.core.platform.Keys.column(x + (d == 0 ? 1 : d == 1 ? -1 : 0), z + (d == 2 ? 1 : d == 3 ? -1 : 0));
                if (seen.add(n)) queue.add(n);
            }
        }
        // what the lake does not hold was never there to take (a long step draws past its last block)
        long blocksLeft = 0;
        for (int i = 0; i < lake.size(); i++) blocksLeft += top.getInt(i) - floors.getInt(i);
        c.lakeOwedKg = Math.min(c.lakeOwedKg, blocksLeft * blockKg);
        double[] tie = new double[lake.size()];
        java.util.PriorityQueue<Integer> order = new java.util.PriorityQueue<>((a, b) -> top.getInt(a) != top.getInt(b)
                ? Integer.compare(top.getInt(b), top.getInt(a)) : Double.compare(tie[a], tie[b]));
        for (int i = 0; i < lake.size(); i++) {
            tie[i] = lakeTie(lake.getLong(i), top.getInt(i));
            order.add(i);
        }
        while (c.lakeOwedKg >= blockKg && !order.isEmpty()) {
            int best = order.poll();
            long k = lake.getLong(best);
            if (!world.drainWater(me.alex4386.typhon.core.platform.Keys.columnX(k), me.alex4386.typhon.core.platform.Keys.columnZ(k))) return;
            top.set(best, top.getInt(best) - 1);
            c.lakeOwedKg -= blockKg;
            lakeBlocksTaken++;
            if (top.getInt(best) > floors.getInt(best)) {
                tie[best] = lakeTie(k, top.getInt(best));
                order.add(best);
            }
        }
    }

    // ---- subglacial vents (products P26d) ----

    /**
     * The surroundings of a vent under snow and ice ({@link IceCover#frozen} over its column): the ice's thickness, and while
     * its vault holds meltwater, that water at the ice's weight. The confining pressure is the overburden, ρ_i g H (with any
     * water standing over the ice), as a depth of water ρ_i H / ρ_w; the water runs in under the vault's head
     * ({@link #vaultHeadM}). A vault without water leaves the vent dry. Unchanged where no ice stands over the vent.
     */
    private VentEnvironment underIce(ConduitState c, VentEnvironment env, double waterM, ScaleDomain domain) {
        int frozen = world.ice.frozen(c.ventX, c.ventZ);
        if (frozen == 0) return env;
        double mpb = domain.scale.metresPerBlock(), iceM = IceCover.blocks(frozen) * mpb;
        SubglacialVault v = c.vault;
        double vault = v != null ? quantised(v.waterKg) : 0;
        if (!(vault > 0)) return env.withIce(iceM, 0, env.waterDepthM(), env.rimHeadM());
        double rw = config.waterDensityKgPerM3, depth = Math.max(0, waterM) + IceCover.kgPerM2(frozen, mpb) / rw;
        return env.withIce(iceM, vault, depth, Math.min(depth, vaultHeadM(vault, rw)));
    }

    /**
     * The height of a vault's water over the vent (m): the radius of a half sphere of its volume, (3 V / 2π)^{1/3} (flag: the
     * vault's shape; Gudmundsson et al. 2004, not read, **verify**). The head its water runs into the conduit under.
     */
    static double vaultHeadM(double waterKg, double waterDensity) {
        return Math.cbrt(3 * (waterKg / waterDensity) / (2 * Math.PI));
    }

    /** A vault's water to two significant figures (numerical, flagged): a smaller change is not new surroundings. */
    static double quantised(double kg) {
        if (!(kg > 0)) return 0;
        double unit = Math.pow(10, Math.floor(Math.log10(kg)) - 1);
        return Math.rint(kg / unit) * unit;
    }

    /** Most blocks a vent's ice cauldron sinks in one step, and most columns it looks at (performance bounds, flag). */
    static final int MAX_SINKS = 1024, MAX_LOOKS = 4096;
    /** Ice melted and blocks sunk by the vaults of this volcano since this was made, for tests and the books. */
    public long iceBlocksSunk;

    /**
     * A step of a vent under snow and ice (products P26d). Its vault is made the first time the vent erupts under ice, with
     * the footprint π H² of the ice H over it then (at least the conduit's own; flag: the cauldron's width, Gudmundsson et
     * al. 2004, not read, **verify**). While ice stands over the vent:
     * <ul>
     *   <li>Heat to the vault: the erupted magma's heat down to the temperature it reaches with the water,
     *       ṁ C_m (T_m − T_e) over the step ({@link me.alex4386.typhon.core.physics.MagmaWater}). T_e is the step's, where its
     *       water mixed; else the mix of most work at the ice's overburden, with water at 0 °C (a dry vault: the magma meets
     *       the ice).
     *   <li>Less the steam that left with the column, of the vault's water by its share of the inflow, at its enthalpy over
     *       water at 0 °C, saturated at the air's pressure (flag).
     *   <li>What is left melts ice at the air's temperature, at most 0 °C ({@link SubglacialVault#melt}).
     * </ul>
     * Then the cauldron sinks by the volume melted ({@link #sinkCauldron}), and the vault is told to the ice cover, whose
     * water drains under the ice (products P26e, {@link IceCover#vault}). Once no ice stands over the vent (breakthrough) the
     * vault melts no more. Flag: the erupted products are laid as on any vent, so the
     * heat that melts the ice is also in them.
     */
    private void subglacial(ConduitState c, VentOutput out, double dtS, VentEnvironment env, ScaleDomain domain) {
        if (world.ice == IceCover.NONE) return;
        int frozen = world.ice.frozen(c.ventX, c.ventZ);
        SubglacialVault v = c.vault;
        double mpb = domain.scale.metresPerBlock();
        boolean erupted = out.massRateKgPerS > 0 && dtS > 0 && c.feed != null && c.feed.magma() != null;
        if (v == null) {
            if (frozen == 0 || !erupted) return;
            double r = Math.max(IceCover.blocks(frozen) * mpb, c.radiusM);
            c.vault = v = new SubglacialVault(Math.PI * r * r);
        }
        if (frozen != 0 && erupted) {
            Magma m = c.feed.magma();
            double tm = m.temperatureK(), cm = config.clastHeatCapacityJPerKgK, air = env.air().pressurePa();
            double te = out.steamTemperatureK > 0 ? out.steamTemperatureK : contactK(tm, cm, air + Magma.GRAVITY * IceCover.kgPerM2(frozen, mpb), air);
            double heat = out.massRateKgPerS * cm * Math.max(0, tm - te) * dtS;
            // the steam that left is the vault's by its share of the water that ran in
            double rim = Math.max(0, out.rimWaterKgPerS), ground = Math.max(0, out.aquiferKgPerS);
            double steam = rim > 0 ? Math.max(0, out.columnSteamKgPerS) * dtS * rim / (rim + ground) : 0;
            double density = IceCover.kgPerM2(frozen, mpb) / (IceCover.blocks(frozen) * mpb);
            v.melt(heat, steam, steamJPerKg(air), world.ice.iceC(c.ventX, c.ventZ), density);
        }
        sinkCauldron(c, v, domain);
        // its water drains under the ice (products P26e)
        world.ice.vault(c.ventX, c.ventZ, v, domain.scale);
    }

    /** Water at 0 °C (the triple point), as IAPWS-IF97 region 1 has it. */
    private static final double MELT_K = 273.16;

    /**
     * The temperature magma reaches with water at 0 °C at the mix of most work under {@code pressurePa}, let out at
     * {@code airPa} ({@link me.alex4386.typhon.core.physics.MagmaWater#peak}): what it gives a vault that holds no water yet.
     */
    static double contactK(double magmaK, double heatCapacity, double pressurePa, double airPa) {
        me.alex4386.typhon.core.physics.MagmaWater.Peak peak = me.alex4386.typhon.core.physics.MagmaWater.peak(
                new me.alex4386.typhon.core.physics.MagmaWater.Conditions(magmaK, heatCapacity, MELT_K, pressurePa, airPa));
        return peak.mix() != null && peak.conversion() > 0 ? peak.mix().temperatureK() : MELT_K;
    }

    /** A kg of steam saturated at {@code airPa} over a kg of water at 0 °C (J/kg): IAPWS-IF97 regions 2 and 1. */
    private final double[] steamScratch = new double[5], waterScratch = new double[5];

    double steamJPerKg(double airPa) {
        double p = Math.clamp(airPa, me.alex4386.typhon.core.field.Iapws97.saturationPressurePa(MELT_K + 1),
                me.alex4386.typhon.core.field.Iapws97.MAX_PRESSURE_PA);
        double[] g = steamScratch, f = waterScratch;
        me.alex4386.typhon.core.field.Iapws97.region2(p, me.alex4386.typhon.core.field.Iapws97.saturationTemperatureK(p), g);
        me.alex4386.typhon.core.field.Iapws97.region1(p, MELT_K, f);
        return g[me.alex4386.typhon.core.field.Iapws97.H] - f[me.alex4386.typhon.core.field.Iapws97.H];
    }

    /**
     * The ice cauldron over a vault sinks by the volume of ice melted under it ({@link SubglacialVault#owedM3}): a block at a
     * time off the top of the snow and ice, through the alteration class ({@link IceCover#sink}). The vent's column first,
     * then ring by ring around it out to the footprint's radius, then the next layer the same way; a column with no snow or
     * ice on top, or not read now, is passed over (flag). A block sinks once a whole block's volume is owed. Where a whole pass
     * over the footprint finds no snow or ice to sink, what is owed is taken as melted beyond it ({@link SubglacialVault#widenedM3},
     * flag). Ice flowing into the void is not modelled (flag).
     */
    private final int[] ringScratch = new int[2];

    private void sinkCauldron(ConduitState c, SubglacialVault v, ScaleDomain domain) {
        double mpb = domain.scale.metresPerBlock(), block = domain.scale.cubicMetresPerBlock();
        double radius = Math.sqrt(v.areaM2 / Math.PI) / mpb;
        int rings = (int) Math.floor(radius), columns = SubglacialVault.ringColumns(rings);
        double r2 = radius * radius;
        int[] at = ringScratch;
        for (int sunk = 0, looked = 0, empty = 0; v.owedM3 >= block && sunk < MAX_SINKS && looked < MAX_LOOKS; looked++) {
            SubglacialVault.ring(v.cursor % columns, at);
            int x = c.ventX + at[0], z = c.ventZ + at[1];
            double top = at[0] * at[0] + at[1] * at[1] <= r2 ? world.ice.top(x, z) : 0;
            if (top > 0) {
                if (!world.ice.sink(x, z)) return; // the writer has no room now: owed
                v.owedM3 -= block;
                v.sunkM3 += block;
                iceBlocksSunk++;
                sunk++;
                empty = 0;
            } else if (top == 0 && ++empty >= columns) {
                // the footprint is bare: the rest melted beyond it
                v.widenedM3 += v.owedM3;
                v.owedM3 = 0;
                return;
            }
            v.cursor = (v.cursor + 1) % columns;
        }
    }

    /** The order of a lake's columns whose water stands equally high: by {@link me.alex4386.typhon.core.StateHash#unit} of the block. */
    private double lakeTie(long column, int topY) {
        return me.alex4386.typhon.core.StateHash.unit(uid, me.alex4386.typhon.core.platform.Keys.columnX(column), topY,
                me.alex4386.typhon.core.platform.Keys.columnZ(column), LAKE_TIE);
    }

    /**
     * Lava standing over a vent as its jet meets it (m), to the centimetre (numerical, flagged): a pond that changes
     * by less does not count as new surroundings, so the solved styles are not checked again every step.
     */
    /**
     * Where the groundwater meets a conduit's magma (m below the vent), to the metre (numerical, flagged): a water table that
     * moves by less does not count as new surroundings.
     */
    static double wettedDepth(double depthM) {
        return depthM == depthM ? Math.rint(depthM) : depthM;
    }

    /** A drainback rate (kg/s) to three significant figures (numerical, flagged): a smaller change is not new surroundings. */
    static double drainback(double kgPerS) {
        if (!(kgPerS > 0)) return 0;
        double unit = Math.pow(10, Math.floor(Math.log10(kgPerS)) - 2);
        return Math.rint(kgPerS / unit) * unit;
    }

    static double[] drainback(double[] kgPerS) {
        if (kgPerS == null) return null;
        boolean any = false;
        for (int i = 0; i < kgPerS.length; i++) any |= (kgPerS[i] = drainback(kgPerS[i])) > 0;
        return any ? kgPerS : null;
    }

    /**
     * The bulk density of the lava standing over a conduit's vent (kg/m³), to 10 kg/m³ so that a solved style is not asked again for
     * less: a pipe's over its vent column, a fissure's the mean over its slots' columns by depth (flag: one density for all its
     * slots). NaN where the world does not know it: the conduit takes its magma's own.
     */
    private double pondDensity(ConduitState c, boolean pipe, ScaleDomain domain) {
        PlumbingWorld.StandingLava at = world.lava;
        double density;
        if (pipe) {
            density = at.densityKgPerM3(c.ventX, c.ventZ);
        } else {
            double mpb = domain.scale.metresPerBlock();
            double[] depth = c.perSegment(mpb, at), mass = c.perSegment(mpb, (x, z) -> {
                double h = at.depthM(x, z);
                return h > 0 ? h * at.densityKgPerM3(x, z) : 0;
            });
            double d = 0, m = 0;
            for (int i = 0; i < depth.length; i++) {
                d += depth[i];
                m += mass[i];
            }
            density = d > 0 ? m / d : Double.NaN;
        }
        return density > 0 ? Math.rint(density / 10) * 10 : Double.NaN;
    }

    static double pond(double depthM) {
        return depthM > 0 ? Math.rint(depthM * 100) / 100 : 0;
    }

    static double[] pond(double[] depthsM) {
        if (depthsM == null) return null;
        boolean any = false;
        for (int i = 0; i < depthsM.length; i++) any |= (depthsM[i] = pond(depthsM[i])) > 0;
        return any ? depthsM : null;
    }

    /**
     * The surroundings of a vent at a block that has no conduit state (the coarse sprint's): the water standing over it,
     * the aquifer a conduit of that length and radius crosses, and the air ({@code air}, or the world's there now if null).
     */
    VentEnvironment environmentAt(int x, int ventY, int z, double lengthM, double radiusM, me.alex4386.typhon.core.physics.Column.Air air,
                                  ScaleDomain domain) {
        VentEnvironment env = new VentEnvironment(world.waterDepthM(domain, x, z), 0, air != null ? air : airAt(x, ventY, z, domain));
        double top = domain.scale.elevationM(ventY + 1);
        me.alex4386.typhon.core.physics.Aquifer ground = world.water != null ? world.water.conduitAquifer(x, z, top, top - lengthM) : null;
        if (ground == null) return env;
        // no pressure is known here: the inflow given is the open conduit's (each solve works out its own)
        me.alex4386.typhon.core.physics.Aquifer.Inflow open = ground.inflow(null, radiusM, env.air().pressurePa(), config.waterDensityKgPerM3);
        return env.withAquifer(ground, open.kgPerS(), wettedDepth(open.depthM()));
    }

    /**
     * The air over a vent block now: the world's atmosphere there, or the standard one. Under standing water it is the air
     * over the water's surface, where the column starts (products P15a).
     */
    me.alex4386.typhon.core.physics.Column.Air airAt(int x, int ventY, int z, ScaleDomain domain) {
        double ventM = domain.scale.elevationM(ventY + 1) + surfaceOver(world.waterDepthM(domain, x, z));
        if (world.atmosphere == null) return me.alex4386.typhon.core.physics.Column.Air.standard(ventM);
        double clock = world.clockS();
        return me.alex4386.typhon.core.physics.Column.Air.of(world.atmosphere.column(x, z), world.atmosphere.input(), x, z, ventM, clock == clock ? clock : 0);
    }

    /** The water standing over a vent (m) as the air's base rises by it: none on dry land. */
    private static double surfaceOver(double waterDepthM) {
        return waterDepthM > 0 ? waterDepthM : 0;
    }

    /**
     * The air over a conduit's vent, over the water's surface where {@code waterDepthM} stands over it: the world's atmosphere
     * there, kept while nothing in it changed.
     */
    private me.alex4386.typhon.core.physics.Column.Air air(ConduitState c, double waterDepthM, ScaleDomain domain) {
        double ventM = domain.scale.elevationM(c.ventY + 1) + surfaceOver(waterDepthM);
        if (world.atmosphere == null) {
            if (c.air == null || c.air.ventM != ventM) c.air = me.alex4386.typhon.core.physics.Column.Air.standard(ventM);
            return c.air;
        }
        double clock = world.clockS();
        c.air = me.alex4386.typhon.core.physics.Column.Air.of(c.air, world.atmosphere.column(c.ventX, c.ventZ), world.atmosphere.input(),
                c.ventX, c.ventZ, ventM, clock == clock ? clock : 0);
        return c.air;
    }

    /**
     * After a relabel: a manual eruption whose reservoir merged into another follows it, with its hold
     * (the merged body has the excess of both). Where the heir is another volcano's body, or a pressure
     * hold already holds it, the eruption is not moved: it ends in the next step like any conduit whose
     * body is gone.
     *
     * @param heirs id of each reservoir that is gone, to the id of the one most of its cells joined
     */
    void followHeirs(it.unimi.dsi.fastutil.ints.Int2IntMap heirs) {
        ScaleDomain domain = domainOf.get();
        for (ConduitState c : conduits) {
            if (c.manual == null || c.feedId <= 0 || world.finder.byId(c.feedId) != null || !(c.feed instanceof Reservoir old)) continue;
            Reservoir heir = world.finder.byId(heirs.getOrDefault(c.feedId, 0));
            if (heir == null || heir.ownerUid != uid || heir.holdPressurePa == heir.holdPressurePa && manualOn(heir.id) == null) continue;
            world.mark(c, domain, false);
            c.feedId = heir.id;
            c.feed = heir;
            if (domain != null) {
                double surfaceM = domain.scale.elevationM(c.ventY + 1);
                c.lengthM = Math.max(1, surfaceM - heir.topM);
                c.crustDensityKgPerM3 = site.crust.meanDensity(surfaceM - c.lengthM, surfaceM);
            }
            world.mark(c, domain, true);
            heir.holdPressurePa = old.holdPressurePa; // solved again below on the merged magma
            heir.changed();
            c.manual.solvedFor = null;
        }
    }

    /**
     * The conduits' part of a step, within the budget: each conduit's step is solved sub-step by
     * sub-step, and one cut by the budget goes on where it was. Adds to {@code step.onSource} the time
     * conduits on the deep source erupted (s).
     *
     * <p>The rest of a conduit's step is cut too, under a budget of time: reading its surroundings, the
     * solve of a manual eruption's pressure, and what follows its sub-steps (the books, the column and
     * the clots it launches, the other products, the split of the flow between a fissure's segments).
     * Each part goes on at the next call once the budget is spent, so the time they take counts against
     * it. A budget of units does not count them: runs under one are cut where they were.
     *
     * @return whether every conduit has taken its step
     */
    private boolean stepConduits(ConduitStep step, ScaleDomain domain, StepBudget work) {
        double dtS = step.fast;
        java.util.function.BooleanSupplier stop = () -> {
            work.work(CONDUIT_SUBSTEP_WORK);
            return work.spent();
        };
        java.util.function.BooleanSupplier late = () -> overTime(work);
        // under a budget of time a column is solved on a worker and the step waits for it; without one (a save, a
        // test, a budget of units) it is solved here, so that the step ends where it is asked to
        boolean columns = work.timed();
        // each call takes one part at least
        boolean progressed = false;
        for (int i = 0; i < conduits.size(); i++) {
            ConduitState c = conduits.get(i);
            if (conduitsDone.contains(c)) continue;
            if (step.at != c) {
                if (progressed && overTime(work)) return false;
                if (c.feedId > 0) c.feed = world.finder.byId(c.feedId);
                if (c.feed == null) {
                    if (c.system.erupting) ended(c);
                    c.system.erupting = false;
                    drop(c);
                    i--;
                    if (c.manual == null) onDead.accept(c.vent);
                    continue;
                }
                step.at = c;
                step.env = c.system.erupting || c.open() ? environment(c, domain) : VentEnvironment.DRY;
                step.part = ConduitStep.READ;
                step.after = 0;
                progressed = true;
                if (overTime(work)) return false;
            }
            VentEnvironment env = step.env;
            if (step.part == ConduitStep.READ) {
                if (c.manual != null && !holdManual(c, env, late)) return false;
                if (c.feed instanceof GuidedFeed solved) {
                    if (!c.system.erupting) solved.recharge(dtS);
                    resolve(c, solved, env, domain);
                    followRadius(c, solved, env, stop);
                }
                if (c.repeats()) c.quietS = 0; // the plug keeps the path; it is what closes the conduit between eruptions
                c.system.begin(dtS, c);
                step.part = ConduitStep.BEGUN;
                progressed = true;
                if (overTime(work)) return false;
            }
            if (step.part == ConduitStep.BEGUN) {
                MagmaSystem.Step r = c.system.advance(c, env, stop, columns ? c.columns : null);
                if (r == null) return false;
                step.done = r;
                step.part = ConduitStep.AFTER;
                progressed = true;
            }
            if (!after(c, step, domain, work, progressed)) return false;
            progressed = true;
            step.at = null;
            step.env = null;
            step.done = null;
            conduitsDone.add(c);
            // a conduit physics opened that froze shut is gone; one a user opened stays until the user closes it
            if (c.manual == null && !c.repeats() && !c.system.erupting && !c.open()) {
                drop(c);
                i--;
                onDead.accept(c.vent);
            }
        }
        return true;
    }

    /** Whether a budget of time is spent; a budget of units or none never is here. */
    private static boolean overTime(StepBudget work) {
        return work.timed() && work.remainingNanos() == 0;
    }

    /**
     * What follows a conduit's sub-steps ({@code step.done}), part by part from {@code step.after}: its
     * books and record, the column and the clots it launches, its other products, the split of its flow
     * between the segments, its rest. Under a budget of time it stops between two parts once the budget
     * is spent (after one part at least where nothing else was done in this call).
     *
     * @return true once every part is done
     */
    private boolean after(ConduitState c, ConduitStep step, ScaleDomain domain, StepBudget work, boolean progressed) {
        MagmaSystem.Step r = step.done;
        VentEnvironment env = step.env;
        double dtS = step.fast, conductionS = step.conduction, erupting = r.eruptingS();
        for (; step.after < AFTER_PARTS; step.after++, progressed = true) {
            if (progressed && overTime(work)) return false;
            switch (step.after) {
                case 0 -> {
                    if (c.manual != null) influx(c, dtS, erupting);
                    c.lastOutput = r.vent();
                    // first: an explosion leads the step's output, and a conduit that refills shows nothing
                    plug(c, r.vent(), dtS, erupting, env, domain);
                    dome(c, domain);
                    if (r.started()) event(new PlumbingEvent.EruptionStarted(c.vent));
                    if (r.eruptingS() > 0 && c.record(r.vent(), dtS, r.eruptingS())) {
                        // the collapse that stands for the eruption's density currents, summarised now so that it is saved with the record
                        Magma m = c.magma();
                        c.recCollapsed = world.pdc.summary(c.recCollapse, config, m != null ? m.silicaWt() : Double.NaN);
                    }
                    if (r.ended()) ended(c, env, domain);
                    c.aged(dtS); // the magma's own clock: its transit and contact are on it
                    c.heated(erupting * conductionS / dtS, conductionS * (1 - erupting / dtS), !c.system.erupting); // the walls heat while it flows
                    if (erupting > 0) {
                        c.quietS = 0;
                        if (c.feedId == ConduitState.SOURCE) step.onSource += erupting;
                        // a manual eruption holds its conduit's radius with the rest of its state
                        if (c.manual == null && c.segments.isEmpty()) c.balance(erupting * conductionS / dtS, r.vent().ascentSpeedMPerS);
                    }
                }
                case 1 -> {
                    if (erupting > 0) launch(c, r.vent(), dtS, Math.max(erupting, c.blastS), domain);
                }
                case 2 -> {
                    if (erupting > 0) products(c, r.vent(), dtS, Math.max(erupting, c.blastS), env, domain);
                }
                case 3 -> {
                    if (erupting > 0 && c.manual == null && !c.segments.isEmpty()) {
                        // the flow while it erupted, bubble-free, split between the segments
                        double flux = r.vent().magmaDensityKgPerM3 > 0 ? r.vent().massRateKgPerS / r.vent().magmaDensityKgPerM3 * dtS / erupting : 0;
                        if (c.flow(erupting * conductionS / dtS, flux)) focus(c, domain);
                    }
                }
                default -> {
                    if (!c.system.erupting) {
                        c.quietS += conductionS * (1 - erupting / dtS);
                        c.rested(conductionS * (1 - erupting / dtS)); // and cool back while it rests
                    }
                    stepTremorW += r.unrest().tremorPowerW();
                    // the start is told with the output of the step it began in: a budget may cut the step between its parts,
                    // and a poll in between would see an eruption that started with nothing out yet
                    if (r.started()) c.pollStarted = true;
                    if (!silent) {
                        c.pollOut.add(r.vent(), dtS);
                        c.pollS += dtS;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Drumbeat quakes told per conduit and step (products plan P17a, owner question 6): every slip of a dome plug is
     * booked, at most this many are told as quakes, the felt-amplitude rule deciding the shaking. Presentation, not
     * physics; flagged.
     */
    static final int DRUMBEATS_TOLD_PER_STEP = 8;

    /**
     * A conduit's dome plug over its step (products plan P17a): a pipe whose flow leaves the vent unfragmented and
     * degassed until it jams forms one ({@link DomePlug#form}); a flow that fragments below it clears it. Under way, the
     * flow over the step comes in under it and all of it solidifies onto its base (B = Q, flag), and its slips are
     * told as quakes at the vent.
     *
     * <p>Its rock has the tensile strength of the kind its magma sets as ({@link RockTable#tensileStrengthPa}); where the
     * pressure under it reaches that over its weight first, it fails and is thrown out ({@link #explode}, products plan
     * P17b). The flow then refills the conduit it emptied before anything reaches the vent or a plug forms again: the
     * explosions repeat as the feed refills the conduit (Voight et al. 1999: each 11.5 h cycle at 5–8 m³/s brought up the
     * conduit's top few hundred metres).
     */
    private void plug(ConduitState c, VentOutput out, double dtS, double eruptingS, VentEnvironment env, ScaleDomain domain) {
        Magma m = c.magma();
        c.blastS = 0;
        c.shakeMPerS2 = 0;
        boolean flowing = eruptingS > 0 && out.massRateKgPerS > 0;
        if (c.refillKg > 0) {
            // what the conduit lacks takes the flow first; only the rest reaches the vent
            double flowKg = flowing ? out.massRateKgPerS * dtS : 0, into = Math.min(c.refillKg, flowKg);
            c.refillKg -= into;
            if (into > 0) out.scaleRates(1 - into / flowKg);
            if (c.refillKg > 0) return;
            c.refillKg = 0;
            flowing = flowing && out.massRateKgPerS > 0;
        }
        if (flowing && out.fragmentationDepthM > 0) c.plug = null;
        else if (c.plug == null && flowing && c.segments.isEmpty()) {
            c.plug = DomePlug.form(m, out, c.radiusM, c.lengthM, c.crustDensityKgPerM3, mu, settings.get(Settings.PLUMBING_MELT_COMPRESSIBILITY),
                    RockTable.tensileStrengthPa(MagmaCells.law(m.silicaWt())));
            // it forms at its static limit with the lava standing over the vent on it (products P17c)
            if (c.plug != null) {
                c.plug.loadPa = env != null ? env.pondLoadPa(env.pondDepthM(), m.density()) : 0;
                c.plug.pressurePa = c.plug.staticLimitPa();
            }
        }
        DomePlug p = c.plug;
        if (p == null) return;
        // the lava standing over the vent weighs on its top (products P17c): a dome's collapse unloads it
        p.loadPa = env != null ? env.pondLoadPa(env.pondDepthM(), m.density()) : 0;
        // the step's mean flow, as magma at the base's density
        double q = flowing ? out.massRateKgPerS / p.magmaDensityKgPerM3 : 0;
        p.step(dtS, q, q);
        long slips = p.takeQuakes();
        if (slips > 0) c.shakeMPerS2 = p.lastPeakAccelMPerS2;
        if (p.failed) explode(c, p, out, dtS, env, domain);
        if (silent) return; // a sprint is silent
        double moment = p.lastMomentNm();
        for (long i = 0; i < Math.min(slips, DRUMBEATS_TOLD_PER_STEP); i++) {
            event(new PlumbingEvent.Quake(SeismicEvent.of(c.ventX, c.ventY, c.ventZ, moment, Double.NaN, Double.NaN, Double.NaN)));
        }
    }

    /**
     * A failed plug is thrown out (products plan P17b): a {@link Vulcanian} explosion. Its output leads the step's
     * ({@link VentOutput#lead}), its whole mass within the step (flag: an explosion longer than a step is put in that step),
     * so that its blocks, column, ash and density currents go through the products as any eruption's; the classifier
     * observes it over its duration. The conduit is empty down to where its magma stopped breaking up: the flow refills it
     * ({@link ConduitState#refillKg}) before a plug forms again. Its energy at the plug's base widens the vent's crater as a
     * phreatomagmatic explosion's does ({@link ExplosionCrater#blast}, dug by the {@link CraterListener}).
     */
    private void explode(ConduitState c, DomePlug p, VentOutput out, double dtS, VentEnvironment env, ScaleDomain domain) {
        double[] air = new double[5];
        env.air().at(0, air);
        Vulcanian v = Vulcanian.of(p, c.lengthM, air[1], air[0], config);
        c.plug = null;
        c.refillKg = v.solidsKg();
        vulcanians++;
        Magma m = c.magma();
        VentOutput x = v.output(m, config, env.air());
        if (v.durationS() > 0 && dtS > 0) {
            out.lead(x, v.durationS() / dtS);
            c.blastS = Math.min(dtS, v.durationS());
            c.system.classifier.observe(x, v.durationS());
        }
        if (silent) return;
        event(new PlumbingEvent.VulcanianExplosion(c.vent, c.ventX, c.ventY, c.ventZ, v.baseDepthM(), v.energyJ(), v.massKg(), v.pressurePa(),
                v.durationS(), v.fragmentationDepthM()));
        // its air blast, at the vent (P17d)
        if (domain != null) world.blasts.blast(uid, c.ventX, c.ventY + 1, c.ventZ, v.blastJ(), 0, domain.scale);
        WetBlasts w = wetBlasts.computeIfAbsent(c.vent, k -> new WetBlasts());
        ExplosionCrater.Blast b = w.crater.blast(v.baseDepthM(), v.energyJ());
        if (!b.contained() && b.grew())
            world.craters.grew(uid, c.ventX, c.ventY + 1, c.ventZ, b, air[1] + v.pressurePa(), m.temperatureK(), domain.scale, settings);
    }

    /**
     * The gas a conduit's top puts into the dome over it, and the dome's stability (products plan P17c): the pressure under
     * its plug, or the air's where it has none, is recorded on its carapace history, and the dome's listener is told. A sprint
     * tells nobody (flag: no dome collapses within a sprint).
     */
    private void dome(ConduitState c, ScaleDomain domain) {
        if (!c.segments.isEmpty()) return; // a fissure forms no plug and no dome cavity
        c.carapace.record(ageS, c.plug != null && c.refillKg <= 0 ? Math.max(0, c.plug.pressurePa) : 0);
        if (silent || domain == null) return;
        world.dome.step(uid, c, ageS, c.shakeMPerS2, config, domain.scale);
    }

    /** Vulcanian explosions since this was made; for tests. Not saved. */
    long vulcanians;

    /** The parts of {@link #after}. */
    private static final int AFTER_PARTS = 5;

    /** Work units counted for a sub-step of a conduit's step (a solve of the conduit takes some microseconds). */
    private static final int CONDUIT_SUBSTEP_WORK = 8;

    private void ended(ConduitState c) {
        ScaleDomain domain = domainOf.get();
        ended(c, c.solvedFor, domain);
    }

    private void ended(ConduitState c, VentEnvironment env, ScaleDomain domain) {
        c.pollEnded = true;
        if (c.guidedStyle != null && !c.repeats() && !Double.isInfinite(c.guidedTargetS) && c.feed instanceof Reservoir r) {
            r.heldSupplyM3PerS = 0; // the duration target's recharge ends with its eruption
        }
        event(new PlumbingEvent.EruptionEnded(c.vent));
        if (campaign != null) campaign.eruptionEnded(c);
        // the record: live eruptions placed their products as they ran; those of a sprint are built from it
        Magma m = c.magma();
        double silica = m != null ? m.silicaWt() : Double.NaN, crystals = m != null ? m.crystalFraction() : 0;
        AgedEruption e = new AgedEruption(ageS, c.system.eruptedM3, c.system.classifier.style(), c.vent, c.ventX, c.ventY, c.ventZ, silica, crystals,
                c.recLavaKg, c.recBombKg, c.recAshKg, c.recPdcKg, c.recWetKg, env != null ? env.waterDepthM() : 0, c.recTopM, c.recS, silent);
        VentOutput peak = c.recPeak != null ? c.recPeak : c.lastOutput;
        double[] collapsed = e.pdcKg() > 0 ? c.recCollapsed : null;
        c.clearRecord();
        if (aged.size() >= MAX_AGED) aged.remove(0);
        aged.add(e);
        if (!silent || peak == null || domain == null) return;
        double umbrellaM = peak.column != null && peak.column.buoyant()
                ? peak.column.umbrellaRadiusM(e.durationS() / 2, config.umbrellaShape) : 0;
        double[] tephra = e.ashKg() > 0 ? world.tephra.summary(c.ventX, c.ventZ, silica, peak, umbrellaM, settings) : null;
        agedBuild.addLast(AgedProducts.of(e, peak, c.radiusM, m != null ? m.temperatureC() : Double.NaN,
                m != null ? m.density() : peak.magmaDensityKgPerM3, tephra, collapsed));
    }

    /**
     * Hands the eruptions of sprints to the edifice ({@link AgedListener}), each when it is ready for the next,
     * within the step budget. Their products are built from the record, not as they ran.
     */
    private void handOverAged(ScaleDomain domain, StepBudget work) {
        if (domain == null) return;
        while (!agedBuild.isEmpty() && world.aged.ready(uid)) {
            world.aged.build(uid, agedBuild.pollFirst(), domain.scale, settings);
            work.work(4);
            if (work.spent()) break;
        }
    }

    /** Hands over what the edifice is ready for now (tests). */
    void buildAged(StepBudget work) {
        handOverAged(domainOf.get(), work);
    }

    /** Eruptions of sprints waiting for the edifice to take their products. */
    public int agedToBuild() {
        return agedBuild.size();
    }

    /** The first part of an eruption's products: its column, and the ballistic clasts it launches. */
    private void launch(ConduitState c, VentOutput out, double dtS, double eruptingS, ScaleDomain domain) {
        if (silent) return; // a sprint places nothing in the world's surface fields
        // the umbrella grows while a buoyant column feeds it
        me.alex4386.typhon.core.physics.Column.Result col = out.column;
        c.umbrellaAgeS = col != null && col.buoyant() ? c.umbrellaAgeS + eruptingS : 0;
        // the column's share above the tropopause leaves the surface fields: the upper gas layer's (D25)
        double umbrellaM = col != null ? col.umbrellaRadiusM(c.umbrellaAgeS, config.umbrellaShape) : 0;
        world.columns.step(uid, c.vent, c.ventX, c.ventY + 1, c.ventZ, out, umbrellaM, dtS, domain.scale, settings);
        // the ballistic clasts land around the vent (products P3)
        world.bombs.step(uid, c, out, dtS, domain.scale, settings);
    }

    /**
     * The rest of an eruption's products, after {@link #launch}: its ash, density currents, gas, the
     * groundwater it took, its explosions with water, and the heat it left in the walls.
     */
    private void products(ConduitState c, VentOutput out, double dtS, double eruptingS, VentEnvironment env, ScaleDomain domain) {
        if (silent) return; // a sprint places nothing in the world's surface fields
        me.alex4386.typhon.core.physics.Column.Result col = out.column;
        double umbrellaM = col != null ? col.umbrellaRadiusM(c.umbrellaAgeS, config.umbrellaShape) : 0;
        // the column's ash falls from its umbrella, all of it, above the tropopause too (products P6)
        double hfTakenKg = world.tephra.step(uid, c, out, umbrellaM, dtS, domain.scale, settings);
        // the collapse's solids run over the ground as dense density currents (products P11); its gas stays in the surface field
        world.pdc.step(uid, c, out, config, dtS, domain.scale);
        double up = col != null && out.ashKgPerS > 0 ? col.stratosphereShare() : 0;
        // the gas the buoyant column carries: the column's own, less what collapses with the density currents; the gas of the
        // lava, the bombs and the collapse stays in the surface field
        double buoyantGas = up > 0 ? out.buoyantGasShare() : 0;
        double gasUp = up * buoyantGas, stay = 1 - gasUp;
        if (up > 0) {
            double ventM = col.air().ventM, g = dtS * gasUp;
            double base = ventM + Math.max(col.tropopauseM(), col.umbrellaBaseM());
            // the HF the ash took is on the ash, not in the gas: the plume keeps the rest, the lofted part its share of it
            double plumeHf = out.hfKgPerS * dtS * buoyantGas, hfLeft = plumeHf > 0 ? Math.clamp(1 - hfTakenKg / plumeHf, 0, 1) : 1;
            world.injection.inject(new ColumnInjection.Lofted(c.vent, c.ventX, c.ventZ, base, ventM + col.topM(),
                    out.h2oKgPerS * g, out.co2KgPerS * g, out.so2KgPerS * g, out.h2sKgPerS * g, out.hclKgPerS * g, out.hfKgPerS * g * hfLeft));
        }
        if (world.gas != null) {
            world.gas.injectSurface(c.ventX, c.ventZ, GasSpecies.H2O, out.h2oKgPerS * dtS * stay, uid);
            world.gas.injectSurface(c.ventX, c.ventZ, GasSpecies.CO2, out.co2KgPerS * dtS * stay, uid);
            world.gas.injectSurface(c.ventX, c.ventZ, GasSpecies.SO2, out.so2KgPerS * dtS * stay, uid);
            world.gas.injectSurface(c.ventX, c.ventZ, GasSpecies.H2S, out.h2sKgPerS * dtS * stay, uid);
        }
        // the groundwater that flowed in at the conduit's pressure: the step's mean rate, over the step
        if (world.water != null && out.aquiferKgPerS > 0)
            world.water.withdrawKg(c.ventX, c.ventZ, out.aquiferKgPerS * dtS, WaterBudget.Use.CONDUIT);
        // the water's work on the magma goes off as discrete explosions where it meets the magma (products P14b)
        phreatomagmatic(c, out, dtS, env, domain);
        // the water it drew from a closed crater lake is gone from the lake (products P15b)
        takeLake(c, out, dtS, domain);
        // under snow and ice the magma's heat melts the vault and the cauldron sinks (products P26d)
        subglacial(c, out, dtS, env, domain);
        // the wall loss of the flowing conduit warms the columns it crosses: a pipe its vent's, each segment of a fissure its own,
        // from that column's ground down to the conduit's base, which is the same for all (the body or dike that feeds it)
        int y0 = wallBaseY(c, domain);
        Magma flowing = c.feed.magma();
        BlockKind law = MagmaCells.law(flowing.silicaWt());
        double hotJ = world.heat.enthalpyJPerM3(law, flowing.temperatureC()), given = 0;
        if (c.segments.isEmpty()) {
            given = wallHeat(c.wallHeatJ(null, eruptingS), c.ventX, c.ventZ, y0, c.ventY, law, hotJ, domain);
        } else {
            for (Segment s : c.segments) given += wallHeat(c.wallHeatJ(s, eruptingS), s.blockX(), s.blockZ(), y0, wallTopY(s, domain), law, hotJ, domain);
        }
        // the erupted magma left that heat in the walls
        if (given > 0) budget.add(MagmaBudget.ERUPTED, 0, 0, -given, 0, 0, 0);
    }

    // ---- phreatomagmatic explosions (products P14b) ----

    /** Stream of {@link me.alex4386.typhon.core.StateHash} for the order of bands that come due in one step. */
    private static final int BLAST_TIE = 14;
    /** Inflow of each band of a conduit, reused (kg/s). */
    private double[] bandInflow = new double[0];

    /**
     * The water's work on a wet conduit's magma ({@link VentOutput#wetWorkW} over the step) is owed by
     * depth band, one block row each. The standing water's share goes to the band at the vent; the
     * aquifer's to the bands where it meets the magma, by each sample's part of Hvorslev's inflow at the magma's
     * pressure ({@link me.alex4386.typhon.core.physics.Aquifer#weight}), or where none is known to the
     * depth of the inflow, else the middle of the conduit. A band fires each time it owes one explosion's
     * energy ({@link ExplosionCrater#eventEnergyJ}): nothing is drawn.
     */
    private void phreatomagmatic(ConduitState c, VentOutput out, double dtS, VentEnvironment env, ScaleDomain domain) {
        if (!(out.wetWorkW > 0) || !(out.wetKgPerS > 0) || !(dtS > 0) || !(c.radiusM > 0)) return;
        double energy = ExplosionCrater.eventEnergyJ(c.radiusM, out.magmaDensityKgPerM3, out.wetWorkW / out.wetKgPerS);
        if (!(energy > 0) || Double.isInfinite(energy)) return;
        WetBlasts w = wetBlasts.computeIfAbsent(c.vent, k -> new WetBlasts());
        double work = out.wetWorkW * dtS;
        // the rates are the step's means
        double rim = Math.max(0, out.rimWaterKgPerS), aquifer = Math.max(0, out.aquiferKgPerS);
        double standing = rim + aquifer > 0 ? work * rim / (rim + aquifer) : work;
        w.accrue(c.ventY, standing);
        if (work - standing > 0) groundBands(c, w, work - standing, env, domain);
        fire(c, w, energy, out, domain);
    }

    /**
     * Shares the groundwater's part of the work out over the bands of a conduit by the inflow each takes: each sample of the
     * ground ({@link VentEnvironment#aquifer}) by its part of the inflow at the magma's pressure, into the block row where its
     * water meets the magma: the sample's own, or the magma's level where the sample lies over it. The pressure is the
     * conduit's at the end of the step (flag: its sub-steps each had their own).
     */
    private void groundBands(ConduitState c, WetBlasts w, double joules, VentEnvironment env, ScaleDomain domain) {
        me.alex4386.typhon.core.settings.GeoScale scale = domain.scale;
        double groundM = scale.elevationM(c.ventY + 1);
        int bottom = Math.min(c.ventY, wallBaseY(c, domain));
        me.alex4386.typhon.core.physics.Aquifer ground = env.aquifer();
        me.alex4386.typhon.core.physics.ConduitPressure magma = ground != null ? magmaPressure(c, env) : null;
        if (magma != null) {
            int n = ground.size();
            if (bandInflow.length < n) bandInflow = new double[n];
            double sum = 0, air = env.air().pressurePa();
            for (int i = 0; i < n; i++) sum += bandInflow[i] = ground.weight(i, magma, air, config.waterDensityKgPerM3);
            if (sum > 0) {
                for (int i = 0; i < n; i++) {
                    if (!(bandInflow[i] > 0)) continue;
                    int y = (int) Math.floor(scale.yAtElevation(groundM - magma.meetsAtM(ground.depthM()[i])));
                    w.accrue(Math.clamp(y, bottom, c.ventY), joules * (bandInflow[i] / sum));
                }
                return;
            }
        }
        // where the inflow by band is not known: the depth of the inflow, else the middle of the conduit
        double depth = env.aquiferDepthM();
        if (!(depth == depth)) depth = c.lengthM / 2;
        int y = (int) Math.floor(scale.yAtElevation(groundM - Math.clamp(depth, 0, c.lengthM)));
        w.accrue(Math.clamp(y, bottom, c.ventY), joules);
    }

    /**
     * Fires every band that owes an explosion's energy, the band owing most first (ties by
     * {@link me.alex4386.typhon.core.StateHash}), each as often as it owes one. An explosion under the
     * contained limit widens the crater toward its many-blast limit ({@link ExplosionCrater#blast}); what
     * a band's explosions of the step widened is dug by the listener once, and what it held thrown. A
     * contained one writes breccia from the crater's floor down to it.
     *
     * <p>Bounded per step: a band's explosions are worked one by one until one leaves the crater as it
     * was, at most {@link ExplosionCrater#SETTLED} of them; the rest are the same explosion again. At
     * most {@link #MAX_EVENTS} of a band's are told: the queue keeps no more of a swarm.
     */
    private void fire(ConduitState c, WetBlasts w, double energy, VentOutput out, ScaleDomain domain) {
        me.alex4386.typhon.core.settings.GeoScale scale = domain.scale;
        double groundM = scale.elevationM(c.ventY + 1);
        it.unimi.dsi.fastutil.ints.IntArrayList due = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (var e : w.owed.int2DoubleEntrySet()) if (e.getDoubleValue() >= energy) due.add(e.getIntKey());
        if (due.isEmpty()) return;
        due.sort((it.unimi.dsi.fastutil.ints.IntComparator) (a, b) -> {
            int by = Double.compare(w.owed.get(b), w.owed.get(a));
            return by != 0 ? by : Long.compareUnsigned(me.alex4386.typhon.core.StateHash.bits(uid, c.ventX, a, c.ventZ, BLAST_TIE),
                    me.alex4386.typhon.core.StateHash.bits(uid, c.ventX, b, c.ventZ, BLAST_TIE));
        });
        for (int k = 0; k < due.size(); k++) {
            int y = due.getInt(k);
            double depthM = groundM - 0.5 * (scale.elevationM(y) + scale.elevationM(y + 1));
            double owed = w.owed.get(y);
            long count = (long) Math.floor(owed / energy);
            w.owed.put(y, Math.max(0, owed - count * energy));
            w.firedJ += count * energy;
            w.fired += count;
            ExplosionCrater.Blast first = null, b = null;
            long worked = 0;
            for (; worked < Math.min(count, ExplosionCrater.SETTLED); worked++) {
                double r = w.crater.radiusM, h = w.crater.depthM;
                b = w.crater.blast(depthM, energy);
                if (first == null) first = b;
                told(c, y, energy, b);
                if (w.crater.radiusM == r && w.crater.depthM == h) {
                    worked++;
                    break;
                }
            }
            // the rest are the same explosion again: told up to what the queue keeps
            for (long i = worked; i < Math.min(count, MAX_EVENTS); i++) told(c, y, energy, b);
            // one air blast for the band's explosions of the step (P17d; flag: the rest are the same blast again)
            if (!silent && !b.contained()) world.blasts.blast(uid, c.ventX, c.ventY + 1, c.ventZ, energy, b.depthM(), scale);
            w.deepestM = Math.max(w.deepestM, b.explosionDepthM());
            if (b.contained()) {
                double top = groundM - b.brecciaTopDepthM(), bottom = groundM - b.brecciaBottomDepthM();
                if (world.water != null && top > bottom && !(top <= w.brecciaTopM && bottom >= w.brecciaBottomM)) {
                    world.water.breccia(c.ventX, c.ventZ, c.radiusM, top, bottom);
                    w.brecciaTopM = w.brecciaTopM == w.brecciaTopM ? Math.max(w.brecciaTopM, top) : top;
                    w.brecciaBottomM = w.brecciaBottomM == w.brecciaBottomM ? Math.min(w.brecciaBottomM, bottom) : bottom;
                }
            } else {
                ExplosionCrater.Blast widened = ExplosionCrater.widened(first, b);
                // what widened the crater dug it; what did not empties the room under its fill, into which the floor sinks
                if (widened != null)
                    world.craters.grew(uid, c.ventX, c.ventY + 1, c.ventZ, widened, out.steamPressurePa, out.steamTemperatureK, scale, settings);
                else subside(c, w, b.explosionDepthM(), energy, count, groundM, out, domain);
            }
        }
    }

    /**
     * The crater's floor sinks by the room a band's explosions empty under it (products maar-fill). Each explosion that is not
     * contained breaks up and throws out its single-blast crater's room from under the top of the fill
     * ({@link ExplosionCrater#emptiedM3}); what lay over it sinks into that room (White &amp; Ross 2011, read: excavation at depth
     * undermines what lies higher, and the crater deepens or fills by what is ejected for good against what falls back).
     *
     * <ul>
     * <li>The fill's top is the ground at the vent now. The room is spread over the crater as a cone of its radius, so the
     * floor sinks most at the middle.</li>
     * <li>The floor sinks no deeper than the explosions, nor than the crater's walls at repose from its rim.</li>
     * <li>Explosions are worked one by one, each from the floor the last left, at most {@link ExplosionCrater#SETTLED} of them
     * (numerical, as the widening).</li>
     * <li>What sank is dug and its room thrown out through the bomb field ({@link CraterListener#subsided}), at the fill's dry
     * bulk density; what falls back into the crater fills it again.</li>
     * <li>None while the vent's crater is being dug (its growth or a sinking): the ground at the vent is not yet lowered there
     * (flag: what the explosions empty meanwhile is not kept).</li>
     * </ul>
     */
    private void subside(ConduitState c, WetBlasts w, double explosionDepthM, double energy, long count, double groundM, VentOutput out,
                         ScaleDomain domain) {
        double radius = w.crater.radiusM;
        if (!(radius > 0) || count <= 0 || world.craters.digging(c.ventX, c.ventZ)) return;
        double floor = groundM - surfaceM(c.ventX + 0.5, c.ventZ + 0.5, domain), deepest = Math.min(explosionDepthM, radius * ExplosionCrater.WALL_TAN);
        double at = floor, cone = Math.PI / 3 * radius * radius;
        for (long k = 0; k < Math.min(count, ExplosionCrater.SETTLED) && at < deepest; k++) {
            double room = ExplosionCrater.emptiedM3(explosionDepthM - at, energy);
            if (!(room > 0)) break;
            at = Math.min(deepest, at + room / cone);
        }
        double sink = at - floor;
        if (!(sink > 0)) return;
        double kg = cone * sink * RockTable.density(ExplosionCrater.FILL);
        w.sunkM3 += cone * sink;
        world.craters.subsided(uid, c.ventX, c.ventY + 1, c.ventZ, radius, sink, explosionDepthM - floor, kg, out.steamPressurePa,
                out.steamTemperatureK, domain.scale, settings);
    }

    /** Tells the host of one phreatomagmatic explosion. */
    private void told(ConduitState c, int y, double energy, ExplosionCrater.Blast b) {
        event(new PlumbingEvent.PhreatomagmaticExplosion(c.ventX, y, c.ventZ, b.depthM(), energy, b.contained() ? 0 : b.radiusM(), b.contained()));
    }

    /** A vent's phreatomagmatic state, or null where no water has worked on its magma yet; for tests and inspection. */
    WetBlasts wetBlasts(String vent) {
        return wetBlasts.get(vent);
    }

    /** The lowest block a conduit's wall heat reaches: its base, the body or dike that feeds it, the same under every segment. */
    int wallBaseY(ConduitState c, ScaleDomain domain) {
        return Math.max(world.bottomY(), (int) Math.floor(domain.scale.yAtElevation(domain.scale.elevationM(c.ventY + 1) - c.lengthM)));
    }

    /** The highest block a fissure segment's wall heat reaches: the ground of its own column, as a flank vent is placed. */
    int wallTopY(Segment s, ScaleDomain domain) {
        return (int) Math.floor(domain.scale.yAtElevation(surfaceM(s.x, s.z, domain))) - 1;
    }

    /**
     * Gives a column's cells from y0 to y1 a share each of {@code joules}, none past the magma that
     * heats it; returns what the heat field took (J). Heat for a cell the field does not hold is
     * rejected there, and stays with the erupted magma.
     */
    private double wallHeat(double joules, int x, int z, int y0, int y1, BlockKind law, double hotJ, ScaleDomain domain) {
        if (!(joules > 0) || y1 < y0) return 0;
        double each = joules / (y1 - y0 + 1), given = 0;
        for (int y = y0; y <= y1; y++) {
            double room = (hotJ - world.heat.enthalpyJPerM3(law, world.heat.temperatureC(x, y, z))) * domain.grid.volumeM3(y);
            if (room > 0) {
                double rejected = world.heat.budget.rejectedJ, put = Math.min(each, room);
                world.heat.addJ(x, y, z, put);
                given += put - (world.heat.budget.rejectedJ - rejected);
            }
        }
        return given;
    }

    // ---- bodies ----

    private Body body(int id) {
        if (id == ConduitState.SOURCE) return source;
        return id > 0 ? world.finder.byId(id) : null;
    }

    /** A body at its rupture limit sends a dike, unless a hold or the cap keeps the pressure in. */
    private void nucleate(Body from, ScaleDomain domain) {
        // while a dike still drains the body its pressure has a way out
        for (Dike d : dikes) {
            if (d.feed == from.bodyId() && attached(d, from) && d.state != Dike.State.STALLED_MOLTEN && d.state != Dike.State.FROZEN) return;
        }
        // a held body keeps its pressure in: a manual eruption is its only way out
        if (dikesHeld() || manualOn(from.bodyId()) != null) return;
        if (dikes.size() >= (int) settings.get(Settings.PLUMBING_MAX_MOLTEN_DIKES)) {
            // the cap: the coldest dike that waits becomes cells as it is, and its place is free
            dikeCapHits++;
            Dike coldest = null;
            for (Dike d : dikes) {
                if (d.state != Dike.State.STALLED_MOLTEN || d.arrest == Dike.Arrest.SURFACE) continue;
                if (coldest == null || d.temperatureC(world.cells) < coldest.temperatureC(world.cells)) coldest = d;
            }
            if (coldest == null) return;
            close(coldest);
            dam(coldest, domain);
            handOver(coldest, domain, frozen(coldest));
            coldest.state = Dike.State.FROZEN;
            dikes.remove(coldest);
        }
        Dike d = new Dike(nextSheet++, from.magma());
        d.feed = from.bodyId();
        d.baseX = d.tipX = from.centreX();
        d.baseZ = d.tipZ = from.centreZ();
        if (from instanceof Reservoir r) {
            d.baseX = d.tipX = r.roofX + 0.5;
            d.baseZ = d.tipZ = r.roofZ + 0.5;
        }
        d.baseM = d.tipM = from.topM();
        boolean ring = from instanceof Reservoir r && ringRoot(r, d, domain, ringRoot);
        if (ring) {
            d.baseX = d.tipX = ringRoot[0];
            d.baseZ = d.tipZ = ringRoot[1];
            d.baseM = d.tipM = Math.min(from.topM(), ringRoot[2]);
        }
        // a blade is taken no broader than it can grow tall (flagged closure: breadth is not solved for)
        d.breadthM = Math.max(domain.grid.dxM(), Math.min(from.breadthM(), surfaceM(d.baseX, d.baseZ, domain) - d.baseM));
        // the plane normal to σ3 just above the body (or a failed plane there; on a ring, the ring's own plane at its root);
        // where σ3 is not resolved, the regional strike
        d.strikeRad = d.tipStrikeRad = site.stressAzimuthRad;
        d.dipRad = Math.PI / 2;
        double above = ring ? ringRoot[2] : d.tipM + domain.grid.dyM((int) Math.floor(domain.scale.yAtElevation(d.tipM))) / 2;
        steer(d, d.tipX, above, d.tipZ, Math.max(0, from.overpressurePa()), domain);
        dikes.add(d);
        everHeld = true;
    }

    private final double[] ringRoot = new double[3];

    /**
     * Where a dike leaving a body starts when the cascade broke a ring fault over it (products P21.3):
     * at the ring's root, where it leaves the body, in the linked sector whose failed plane the magma
     * opens by the most (its pressure over the plane's normal stress, {@link DikePlane#openingMarginPa};
     * Delaney et al. 1986, as a tip takes a failed plane on its way). A failed plane has no tensile
     * strength left, so the magma goes there before it breaks the intact rock over the body's top:
     * ring dikes and ring-fault vents (Anderson 1936). Per sector the failed cell is looked for at the
     * root and then in the cells round it at its level (the ring keeps the root's radius per sector,
     * not its cell). False where no ring plane opens: the dike starts at the top.
     *
     * @param out block x, z and the elevation (m) of the root taken
     */
    private boolean ringRoot(Reservoir r, Dike d, ScaleDomain domain, double[] out) {
        Caldera c = calderas.get(r.id);
        if (c == null || c.shape() == Caldera.Shape.NONE) return false;
        Seismicity s = seismicity(domain);
        StressField.Sample sample = new StressField.Sample();
        double mpb = domain.scale.horizontalMetresPerBlock(), best = 0, pressure = Math.max(0, r.overpressurePa());
        int size = 1 << domain.grid.shift, n = c.sectors();
        boolean found = false;
        for (int k = 0; k < n; k++) {
            if (!c.linked(k)) continue;
            double az = (k + 0.5) / n * 2 * Math.PI, el = c.roofM[k];
            double x = r.centreX + c.roofRadiusM[k] * Math.cos(az) / mpb, z = r.centreZ + c.roofRadiusM[k] * Math.sin(az) / mpb;
            int y = (int) Math.floor(domain.scale.yAtElevation(el));
            me.alex4386.typhon.core.stress.StressCells.Cell cell = null;
            double cx = x, cz = z;
            for (int i = 0; i < 9 && cell == null; i++) {
                int j = (i + 4) % 9; // the root's own cell first
                cx = x + (j % 3 - 1) * size;
                cz = z + (j / 3 - 1) * size;
                cell = s.failedAt((int) Math.floor(cx), y, (int) Math.floor(cz));
            }
            if (cell == null) continue;
            s.stressWithout(SHEET_IDS + d.id, cx, el, cz, sample);
            double margin = DikePlane.openingMarginPa(sample.stress, s.field.lithostaticPa(cx, el, cz) + pressure, cell);
            if (!(margin > best)) continue;
            best = margin;
            out[0] = cx;
            out[1] = cz;
            out[2] = el;
            found = true;
        }
        return found;
    }

    /**
     * A share of the gas that is exsolved at a pressure leaves a body of magma of {@code massKg}.
     * Puts the kg of H2O, CO2 and S that left into {@code outKg[0..2]} and returns the magma that stays.
     */
    static Magma outgas(Magma m, double pressurePa, double massKg, double share, double[] outKg) {
        double[] wt = new double[3];
        m.exsolved(pressurePa, wt);
        // exsolved() gives wt%: a mass is wt% / 100 of the magma
        for (int i = 0; i < 3; i++) outKg[i] = massKg * wt[i] / 100 * share;
        return new Magma(m.silicaWt(), m.temperatureC(), Math.max(0, m.waterWt() - wt[0] * share), Math.max(0, m.co2Wt() - wt[1] * share),
                Math.max(0, m.sulfurWt() - wt[2] * share), m.crystalFraction(), m.metals());
    }

    /** Settling, outgassing, wall creep, rupture and the roof of one reservoir over {@code dtS} of volcano time. */
    private void kinetics(Reservoir r, double dtS, ScaleDomain domain) {
        double p = r.overpressurePa();
        Magma m = r.magma;
        if (r.convecting && !r.holdState && dtS > 0) {
            double melt = m.meltViscosity(m.waterWt()), size = settings.get(Settings.PLUMBING_CRYSTAL_SIZE), phi = Math.clamp(m.crystalFraction(), 0, 0.99);
            // hindered Stokes settling over the floor of the body
            double settling = CRYSTAL_CONTRAST * Magma.GRAVITY * size * size / (18 * melt) * Math.pow(1 - phi, HINDERED_EXPONENT);
            r.settledM3 += Math.min(phi * r.volumeM3, phi * settling * r.volumeM3 / r.heightM() * dtS);
            // exsolved gas leaves at the roof: e-folding time 2R / v_Stokes of a bubble
            double[] gas = new double[3];
            if (m.exsolved(r.lithostaticPa + p, null) > 0) {
                double rise = m.density() * Magma.GRAVITY * RESERVOIR_BUBBLE_M * RESERVOIR_BUBBLE_M / (18 * melt);
                double share = -Math.expm1(-dtS * rise / r.heightM()), mass = r.volumeM3 * m.density();
                r.magma = m = outgas(m, r.lithostaticPa + p, mass, share, gas);
                double h2o = gas[0], co2 = gas[1], sulfur = gas[2];
                r.changed();
                budget.add(MagmaBudget.OUTGASSED, 0, h2o + co2 + sulfur, 0, h2o, co2, sulfur);
                stepOutgassedKgPerS += (h2o + co2 + sulfur) / dtS;
                if (world.gas != null && !silent) {
                    world.gas.injectSubsurface(r.roofX, r.roofY + 1, r.roofZ, GasSpecies.H2O, h2o, uid);
                    world.gas.injectSubsurface(r.roofX, r.roofY + 1, r.roofZ, GasSpecies.CO2, co2, uid);
                    // sulfur leaves a hot body as SO2 (64 g per 32 g of S)
                    world.gas.injectSubsurface(r.roofX, r.roofY + 1, r.roofZ, GasSpecies.SO2, 2 * sulfur, uid);
                }
                p = r.overpressurePa();
            }
            // the fluid takes Cl, Cu and Au; magnetite and sulfide separate and settle (palette note, steps 10 and 11)
            Segregation.step(r, r.lithostaticPa + p, dtS, gas[0], size);
        }
        boolean erupting = false;
        for (ConduitState c : conduits) if (c.feedId == r.id && c.system.erupting) erupting = true;
        if (r.holdPressurePa != r.holdPressurePa) {
            if (r.excessM3 > 0 && p > 0 && dtS > 0) {
                // the wall creeps: what is stored elastically makes room for itself in the roof
                double viscosity = wallViscosityPaS(p, world.heat.temperatureC(r.roofX, r.roofY + 1, r.roofZ));
                double moved = r.excessM3 * -Math.expm1(-dtS * p / viscosity);
                double left = world.cells.intrude(r.roofX, r.roofY, r.roofZ, moved, m, world.topY(domain, r.roofX, r.roofZ));
                budget.energy(MagmaBudget.DISPLACED, world.cells.lastDisplacedJ);
                r.excessM3 -= moved - left;
                r.changed();
            } else if (r.excessM3 < 0 && !erupting) {
                // what an eruption took beyond the elastic store came out of the top of the body: the roof stopes or sags into it.
                // A block inside a ring fault drops by the friction on its ring instead ({@link Caldera})
                fromRoof(r, r.roofX, r.roofY, r.roofZ, -r.excessM3);
            }
        }
        if (r.overpressurePa() >= r.ruptureLimitPa) nucleate(r, domain);
    }

    // ---- sheets ----

    /** Radius at which a penny crack of a volume stops spreading: K_I = K_c. */
    private double closedRadius(double volumeM3) {
        return Math.pow(3 * mu * volumeM3 / (4 * (1 - nu) * toughness * Math.sqrt(Math.PI)), 0.4);
    }

    /** Books the volume a sheet gained since it was last booked as deformation of the ground. */
    void deform(Sheet s, ScaleDomain domain) {
        double dv = s.volumeM3 - s.deformedM3;
        if (Math.abs(dv) < 1 || Math.abs(dv) < 0.02 * s.volumeM3) return;
        double block = domain.scale.horizontalMetresPerBlock();
        if (s instanceof Sill sill) {
            world.deformation.sill(sill.x, sill.z, Math.max(1, surfaceM(sill.x, sill.z, domain) - sill.elevationM), sill.radiusM, dv, nu, block);
        } else if (s instanceof Dike d) {
            double surface = surfaceM(d.tipX, d.tipZ, domain), height = Math.max(1, d.heightM()), length = d.breadthM + d.lateralM;
            world.deformation.dike(d.middleX(block), d.middleZ(block), d.strikeRad, length, Math.max(0, surface - d.tipM),
                    Math.max(1, surface - d.baseM), dv / (length * height), nu, block);
        }
        s.deformedM3 = s.volumeM3;
    }

    /**
     * The heat a sheet lost to its walls, delivered on a geometric schedule of its age: the
     * half-space solution on both faces, 2 A · 2 k ΔT (√t_b − √t_a) / √(π κ).
     *
     * @return whether the sheet ends here: it froze, or it is thick enough to be cells
     */
    private boolean cool(Sheet s, double conductionS, StepBudget work) {
        s.ageS += conductionS;
        if (s.cooling == null) {
            if (s.ageS < (s.deliveredToS <= 0 ? Sheet.FIRST_DELIVERY_S : s.deliveredToS * Sheet.DELIVERY_RATIO) || !(s.volumeM3 > 0)) return false;
            // heat goes only into the cells that are colder than the sheet, each by how much colder it is (CoolPass)
            s.cooling = new CoolPass(this, s);
        }
        if (!s.cooling.step(work)) return false;
        boolean ends = s.cooling.result();
        s.cooling = null;
        return ends;
    }

    boolean frozen(Sheet s) {
        return s.temperatureC(world.cells) < PhaseModel.solidusC(s.composition.silicaWt(), s.composition.waterWt());
    }

    /**
     * The end of a sheet: its magma becomes resolved magma of the cells it crosses, at the temperature
     * it has. Worked within the step budget ({@link HandOver}); the caller takes the sheet out of its list.
     */
    private void handOver(Sheet s, ScaleDomain domain, boolean frozen) {
        handing.add(new HandOver(this, s, domain));
    }

    private Sill sill(int id) {
        for (Sill s : sills) if (s.id == id) return s;
        return null;
    }

    /** @return whether the sill ended (it is cells now) */
    private boolean stepSill(Sill s, double conductionS, ScaleDomain domain, StepBudget work) {
        s.rimFrozen = s.crystalFraction(world.cells) >= lockUp;
        if (!s.rimFrozen && s.volumeM3 > 0) {
            double target = Math.min(closedRadius(s.volumeM3), Math.max(s.depthM, domain.grid.dxM() / 2));
            if (target > s.radiusM && DikeMechanics.sillStressIntensity(s.overpressurePa(mu, nu), s.radiusM) >= toughness) s.radiusM = target;
        }
        s.areaM2 = Math.PI * s.radiusM * s.radiusM;
        deform(s, domain);
        if (!cool(s, conductionS, work)) return false;
        handOver(s, domain, frozen(s));
        return true;
    }

    /** What stopped a dike decides what it does next: it opens a sill, runs along its strike, or waits. */
    private void settle(Dike d, Body body, ScaleDomain domain) {
        d.state = Dike.State.STALLED_MOLTEN;
        d.speedMPerS = 0;
        if (d.arrest == Dike.Arrest.SURFACE || !(d.heightM() > 0) || !(d.volumeM3 > 0)) return;
        Magma magma = d.magma(world.cells);
        double feed = attached(d, body) ? Math.max(0, body.overpressurePa()) : 0;
        double p = feed + DikeMechanics.buoyancyPa(site.crust, magma, d.baseM, d.tipM);
        // a sill opens where the magma's overpressure exceeds the rock's strength by most: at the tip in
        // rock it is buoyant in all the way, at a density step it rose past (the level of neutral buoyancy)
        double level = d.tipM, most = p - site.crust.intactTensileStrengthPa(d.tipM);
        for (int layer = 1; layer < site.crust.layers(); layer++) {
            double z = site.crust.layerTopM(layer);
            if (!(z > d.baseM && z < d.tipM)) continue;
            double over = feed + DikeMechanics.buoyancyPa(site.crust, magma, d.baseM, z) - site.crust.intactTensileStrengthPa(z + 1e-3);
            if (over > most) {
                most = over;
                level = z;
            }
        }
        if (most >= 0) {
            double block = domain.scale.horizontalMetresPerBlock();
            Sill s = null;
            // a dike that stalls inside a molten sill feeds that sill
            for (Sill other : sills) {
                if (Math.abs(other.elevationM - level) <= domain.grid.dyM((int) Math.floor(domain.scale.yAtElevation(level)))
                        && Math.hypot(other.x - d.tipX, other.z - d.tipZ) * block <= other.radiusM) s = other;
            }
            if (s == null) {
                s = new Sill(nextSheet++, magma);
                s.x = d.tipX;
                s.z = d.tipZ;
                s.elevationM = level;
                s.depthM = Math.max(1, surfaceM(d.tipX, d.tipZ, domain) - level);
                s.radiusM = Math.max(domain.grid.dxM() / 2, Math.min(d.breadthM / 2, s.depthM));
                s.areaM2 = Math.PI * s.radiusM * s.radiusM;
                sills.add(s);
                sillsOpened++;
                lastSillM = level;
            }
            d.sill = s.id;
            d.state = Dike.State.FEEDING_SILL;
        } else if (p > 0 && d.arrest == Dike.Arrest.NEUTRAL) {
            d.state = Dike.State.LATERAL;
        }
    }

    /** Whether a dike still reaches down into the body it left. */
    private static boolean attached(Dike d, Body body) {
        return body != null && d.baseM <= body.topM() + 1;
    }

    /** The magma the last {@link #transfer} delivered at the dike's tip. */
    private Magma arriving;

    /**
     * Takes the magma a dike passes on to the body at its tip out of the dike's feed, or, once the
     * dike has left its feed, out of the dike itself. Magma that flows through flushes the dike: what
     * arrives is first the dike's own (cooler) magma, then the feed's, and the dike holds the feed's
     * magma in its place ({@link #arriving}; the energy is moved, not made).
     *
     * @return the volume that moved (m³)
     */
    private double transfer(Dike d, Body body, double pressurePa, double capacityTo, double dtS, Magma magma) {
        arriving = magma;
        if (!(pressurePa > 0)) return 0;
        boolean attached = attached(d, body);
        double conductance = MagmaTransfer.slotConductance(Math.max(d.openingM, d.thicknessM()), d.breadthM, magma.viscosity(magma.waterWt()), d.heightM());
        double from = attached ? body.capacityM3PerPa() : Math.max(1, d.volumeM3) / Math.max(1e5, pressurePa);
        double v = MagmaTransfer.moved(pressurePa, conductance, from, capacityTo, dtS);
        if (attached) {
            v = Math.min(v, Math.max(0, body.overpressurePa()) * body.capacityM3PerPa());
            if (!(v > 0)) return 0;
            Magma in = body.magma();
            body.take(v);
            // what flows through flushes the dike with the feed's magma, and pushes the dike's own ahead of it
            double hIn = world.cells.enthalpyJPerM3(in), flushed = 0;
            if (d.volumeM3 > 0) {
                flushed = Math.min(v, d.volumeM3) * (hIn - d.enthalpyJ / d.volumeM3);
                d.enthalpyJ += flushed;
            }
            arriving = in;
            if (flushed != 0) {
                BlockKind law = MagmaCells.law(in.silicaWt());
                double t = world.heat.temperatureOf(law, hIn - flushed / v);
                arriving = in.withTemperature(t, 1 - PhaseModel.meltFraction(t, in.silicaWt(), in.waterWt()));
            }
        } else {
            v = Math.min(v, d.volumeM3);
            if (!(v > 0)) return 0;
            d.enthalpyJ -= v * d.enthalpyJ / d.volumeM3;
            d.volumeM3 -= v;
        }
        return v;
    }

    /**
     * The tip rises a cell layer per pass while the step budget lasts; where it runs out, the time the
     * tip has not risen through is kept on the dike ({@code Dike.pendingS}) and the next step goes on
     * from there, so no time of the dike is skipped. At least one pass is made per step.
     *
     * @return the volume the dike delivered to a sill or a reservoir (m³)
     */
    private double stepDike(Dike d, double dtS, double conductionS, ScaleDomain domain, StepBudget work) {
        Body body = body(d.feed);
        CrustColumn crust = site.crust;
        double delivered = 0;
        Magma magma = d.magma(world.cells);
        boolean wasErupting = d.state == Dike.State.ERUPTING;
        if (d.state == Dike.State.ARRIVING) arrive(d, body, domain);
        if (d.state == Dike.State.STALLED_MOLTEN && d.arrest != Dike.Arrest.SURFACE && d.volumeM3 > 0) {
            // tried again with what the feed holds now
            boolean attached = attached(d, body);
            double feed = attached ? Math.max(0, body.overpressurePa()) : 0;
            double tip = DikeMechanics.tipOverpressurePa(crust, magma, d.baseM, d.tipM, d.breadthM, feed, attached, toughness);
            if (DikeMechanics.stressIntensity(tip, d.breadthM) >= toughness) d.state = Dike.State.PROPAGATING;
            else settle(d, body, domain);
        }
        double left = dtS + d.pendingS;
        d.pendingS = 0;
        double[] move = new double[2];
        for (int guard = 0; d.state == Dike.State.PROPAGATING && left > 0 && guard < 4096; guard++) {
            if (guard > 0 && work.spent()) {
                d.pendingS = left;
                break;
            }
            work.work(16); // a pass: the tip's mechanics, a heat read, a failed plane and the cells
            double surface = surfaceM(d.tipX, d.tipZ, domain);
            if (d.tipM >= surface - 1e-6) {
                arrive(d, body, domain);
                break;
            }
            boolean attached = attached(d, body);
            double feed = attached ? Math.max(0, body.overpressurePa()) : 0, height = d.heightM();
            double tip = height > 0 ? DikeMechanics.tipOverpressurePa(crust, magma, d.baseM, d.tipM, d.breadthM, feed, attached, toughness) : feed;
            double head = height > 0 ? DikeMechanics.headLengthM(crust, magma, d.tipM, height, d.breadthM, toughness) : 1;
            if (DikeMechanics.stressIntensity(tip, d.breadthM) < toughness) {
                d.arrest = height > 0 && DikeMechanics.buoyancyPa(crust, magma, d.tipM - head, d.tipM) <= 0 ? Dike.Arrest.NEUTRAL : Dike.Arrest.TOUGHNESS;
                settle(d, body, domain);
                break;
            }
            // a crack opens by its shorter dimension
            double w = DikeMechanics.openingM(tip, Math.min(d.breadthM, Math.max(height, DikeMechanics.MIN_HEAD_M)), mu, nu);
            // the gradient that drives the flow: the tip's overpressure over the open length behind it
            double v = DikeMechanics.speedMPerS(w, tip / Math.max(attached ? height : head, DikeMechanics.MIN_HEAD_M), magma.viscosity(magma.waterWt()), magma.density());
            int tipY = (int) Math.floor(domain.scale.yAtElevation(d.tipM));
            double wallC = world.heat.temperatureC((int) Math.floor(d.tipX), tipY, (int) Math.floor(d.tipZ));
            double freezeS = DikeMechanics.solidificationS(w, ConduitState.KAPPA, MagmaBudget.MAGMA_SPECIFIC_HEAT,
                    PhaseModel.solidusC(magma.silicaWt(), magma.waterWt()), wallC);
            // a tip that would freeze before it has run its own head stops
            if (!(v > 0) || v * freezeS < Math.max(head, DikeMechanics.MIN_HEAD_M)) {
                d.arrest = Dike.Arrest.FROZE;
                settle(d, body, domain);
                break;
            }
            double dh = Math.min(Math.min(v * left, domain.grid.dyM(tipY)), surface - d.tipM);
            // the rock ahead decides the plane, once per cell the tip enters
            boolean entering = (int) Math.floor(domain.scale.yAtElevation(d.tipM + dh)) != tipY;
            double[] plane = entering ? plane(d, d.tipX, d.tipM + dh, d.tipZ, tip, domain) : new double[] {d.tipStrikeRad, d.dipRad};
            if (entering) work.work(StepBudget.SAMPLE); // the stress of the rock ahead, over every load and source
            if (plane[1] < DIKE_LEAST_DIP_RAD) {
                d.arrest = Dike.Arrest.TURNED;
                settle(d, body, domain);
                break;
            }
            double need = w * d.breadthM * dh;
            if (attached) {
                // it grows by what the body it left can give
                double got = Math.min(need, feed * body.capacityM3PerPa());
                if (!(got > need * 1e-6)) {
                    d.arrest = Dike.Arrest.TOUGHNESS;
                    settle(d, body, domain);
                    break;
                }
                body.take(got);
                d.add(got, body.magma(), world.cells);
                dh *= got / need;
            } else {
                // nothing comes from below: the tail closes and the crack rises with what it holds (Weertman 1971)
                if (!(d.volumeM3 > 0)) {
                    d.arrest = Dike.Arrest.TOUGHNESS;
                    settle(d, body, domain);
                    break;
                }
                d.baseM = Math.min(d.tipM + dh - 1, d.baseM + dh);
            }
            // it rises in the plane normal to σ3 at its tip: up the dip of that plane (Anderson 1951; Maccaferri et al. 2011)
            d.tipStrikeRad = plane[0];
            d.dipRad = plane[1];
            DikePlane.upDip(d.tipStrikeRad, d.dipRad, dh, domain.scale.horizontalMetresPerBlock(), move);
            d.tipX += move[0];
            d.tipZ += move[1];
            d.tipM += dh;
            // the rock it entered broke in that plane: a line of failed cells behind the tip (step 2's layer)
            Seismicity.Rupture opened = !(d.tipM < surface) ? null : seismicity(domain).opened((int) Math.floor(d.tipX), (int) Math.floor(domain.scale.yAtElevation(d.tipM)),
                    (int) Math.floor(d.tipZ), d.tipStrikeRad, d.dipRad);
            if (opened != null) quake(opened, false, domain);
            d.openingM = w;
            d.speedMPerS = v;
            d.areaM2 = d.breadthM * Math.max(1, d.heightM());
            left -= dh / v;
            int at = world.cells.body((int) Math.floor(d.tipX), (int) Math.floor(domain.scale.yAtElevation(d.tipM)), (int) Math.floor(d.tipZ));
            if (at != 0 && at != d.feed) {
                d.state = Dike.State.CONNECTED;
                d.arrest = Dike.Arrest.MERGED;
                d.target = at;
            }
        }
        switch (d.state) {
            case LATERAL -> {
                boolean attached = attached(d, body);
                double feed = attached ? Math.max(0, body.overpressurePa()) : 0, height = Math.max(1, d.heightM());
                double p = feed + DikeMechanics.buoyancyPa(crust, magma, d.baseM, d.tipM);
                double w = DikeMechanics.openingM(p, Math.min(height, d.breadthM), mu, nu);
                double v = DikeMechanics.speedMPerS(w, p / (d.breadthM + d.lateralM), magma.viscosity(magma.waterWt()), magma.density());
                double run = v * dtS, need = w * height * run, got = attached ? Math.min(need, feed * body.capacityM3PerPa()) : 0;
                if (p > 0 && DikeMechanics.stressIntensity(p, height) >= toughness && got > 0) {
                    body.take(got);
                    d.add(got, body.magma(), world.cells);
                    d.lateralM += run * got / need;
                    d.areaM2 = (d.breadthM + d.lateralM) * height;
                }
                if (!(got > 0) || got < need) {
                    d.state = Dike.State.STALLED_MOLTEN;
                    d.arrest = Dike.Arrest.TOUGHNESS;
                }
            }
            case FEEDING_SILL -> {
                Sill s = sill(d.sill);
                if (s == null) {
                    d.sill = 0;
                    d.state = Dike.State.STALLED_MOLTEN;
                } else {
                    double feed = attached(d, body) ? Math.max(0, body.overpressurePa()) : 0;
                    double p = feed + DikeMechanics.buoyancyPa(crust, magma, d.baseM, Math.min(d.tipM, s.elevationM)) - s.overpressurePa(mu, nu);
                    double v = transfer(d, body, p, s.compliance(mu, nu), dtS, magma);
                    if (v > 0) {
                        s.add(v, arriving, world.cells);
                        delivered += v;
                    }
                }
            }
            case CONNECTED -> {
                Reservoir to = world.finder.byId(d.target);
                if (to == null || to.cells() == 0) {
                    d.target = 0;
                    d.state = Dike.State.STALLED_MOLTEN;
                    d.arrest = Dike.Arrest.TOUGHNESS;
                } else {
                    double feed = attached(d, body) ? Math.max(0, body.overpressurePa()) : 0;
                    double p = feed + DikeMechanics.buoyancyPa(crust, magma, d.baseM, d.tipM) - to.overpressurePa();
                    double v = transfer(d, body, p, to.capacityM3PerPa(), dtS, magma);
                    if (v > 0) {
                        world.finder.recharge(to, v, arriving);
                        delivered += v;
                    }
                }
            }
            case ERUPTING -> {
                ConduitState c = null;
                for (ConduitState each : conduits) if (each.dikeId == d.id) c = each;
                if (c == null) {
                    d.state = Dike.State.STALLED_MOLTEN;
                } else if (c.system.erupting && d.volumeM3 > 0) {
                    // the flow keeps the dike at the feed's temperature: the heat is the erupting magma's
                    double hot = d.volumeM3 * world.cells.enthalpyJPerM3(body == null ? magma : body.magma());
                    budget.add(MagmaBudget.ERUPTED, 0, 0, d.enthalpyJ - hot, 0, 0, 0);
                    d.enthalpyJ = hot;
                    d.ageS = d.deliveredToS = 0;
                    d.owedJ = 0;
                    if (d.cooling != null) d.cooling.toAgeS = 0; // a delivery under way delivers nothing more of the old heat
                }
            }
            default -> {}
        }
        deform(d, domain);
        // a dike that reached the surface in this step has not yet had its conduit stepped: it cools from the next step on,
        // so that a long step (a sprint's) does not freeze it before the conduit could flow
        if (d.state == Dike.State.PROPAGATING || d.state == Dike.State.ERUPTING && !wasErupting) return delivered;
        if (!(d.volumeM3 > 0)) {
            // it gave everything it held to the body at its tip, or never took anything
            world.mark(d, false);
            close(d);
            d.state = Dike.State.FROZEN;
        } else if (cool(d, conductionS, work)) {
            close(d);
            dam(d, domain);
            handOver(d, domain, frozen(d));
            d.state = Dike.State.FROZEN;
        }
        return delivered;
    }

    /**
     * A dike that froze is massive rock across its plane: its blade dams the groundwater (its thickness
     * over its conductivity on every water face its trace crosses). The conductivity is the coarse row
     * of its silica: a dike is crystalline and unvesicular, as the plutonic rows are (flagged: its grain
     * does not set it, the lack of vesicles and joints does; a thin dike's own block is the lava row).
     */
    private void dam(Dike d, ScaleDomain domain) {
        if (world.water == null || domain == null) return;
        double length = d.breadthM + d.lateralM, height = d.heightM();
        if (!(length > 0 && height > 0 && d.volumeM3 > 0)) return;
        double opening = d.volumeM3 / (length * height);
        double k = RockTable.hydraulicConductivity(me.alex4386.typhon.core.field.IgneousRock.name(d.composition.silicaWt(),
                me.alex4386.typhon.core.field.IgneousRock.Grain.COARSE));
        if (!(k > 0)) return;
        double block = domain.scale.horizontalMetresPerBlock(), half = length / 2 / block, cx = d.middleX(block), cz = d.middleZ(block);
        double ex = Math.cos(d.strikeRad) * half, ez = Math.sin(d.strikeRad) * half;
        world.water.dam(cx - ex, cz - ez, cx + ex, cz + ez, opening / k, d.tipM);
    }

    /**
     * A conduit that closes leaves a pipe of breccia from its vent down its length, frozen or not, in
     * the groundwater's ground; no deeper than {@link me.alex4386.typhon.core.field.GroundStructure#BRECCIA_DEPTH_M}.
     */
    private void breccia(ConduitState c) {
        ScaleDomain domain = domainOf.get();
        if (world.water == null || domain == null || !(c.lengthM > 0)) return;
        double top = domain.scale.elevationM(c.ventY);
        world.water.breccia(c.ventX, c.ventZ, c.radiusM, top, top - Math.min(c.lengthM, me.alex4386.typhon.core.field.GroundStructure.BRECCIA_DEPTH_M));
    }

    /** The conduit a dike opened goes with the dike. */
    private void close(Dike d) {
        for (ConduitState c : new ArrayList<>(conduits)) {
            if (c.dikeId != d.id) continue;
            c.closed = true;
            if (c.system.erupting) ended(c);
            c.system.erupting = false;
            drop(c);
            onDead.accept(c.vent);
        }
    }

    /** A dike at the surface opens a conduit on the body it left: at the main vent if its blade passes it, else at a new flank vent. */
    void arrive(Dike d, Body body, ScaleDomain domain) {
        int x = (int) Math.floor(d.tipX), z = (int) Math.floor(d.tipZ);
        double seen = world.surfaceM(domain, x, z);
        if (seen != seen && !sprinting) {
            // nobody has seen the ground there: it breaks out when the column is first observed
            d.state = Dike.State.ARRIVING;
            world.requestSurface(x, z);
            return;
        }
        d.arrest = Dike.Arrest.SURFACE;
        d.state = Dike.State.STALLED_MOLTEN;
        if (!attached(d, body) || !(body instanceof MagmaFeed feed)) return; // a pulse with nothing behind it freezes where it is
        if (!mode.selfErupting()) return; // guided and manual: no conduit opens unless a user asks; the dike stalls under the surface
        double block = domain.scale.horizontalMetresPerBlock(), surface = surfaceM(d.tipX, d.tipZ, domain);
        int y = (int) Math.floor(domain.scale.yAtElevation(surface)) - 1;
        // distance of the main vent from the blade
        double cos = Math.cos(d.strikeRad), sin = Math.sin(d.strikeRad);
        double rx = ventX + 0.5 - d.tipX, rz = ventZ + 0.5 - d.tipZ, along = Math.clamp(rx * cos + rz * sin, d.alongMinM() / block, d.alongMaxM() / block);
        String vent = mainVent;
        // the stretch the blade opened at the surface, in segments of about one heat cell (see fissure)
        double extent = Math.max(1, d.breadthM + d.lateralM);
        int count = 2 * (int) Math.floor(extent / (2 * domain.grid.dxM())) + 1;
        double middle = (d.alongMinM() + d.alongMaxM()) / 2 / block;
        if (Math.hypot(rx - along * cos, rz - along * sin) <= MAIN_VENT_BLOCKS) {
            x = ventX;
            z = ventZ;
            y = ventY;
        } else {
            vent = "flank-" + ++flankCount;
            // the record's place is the middle of the trace, its length the trace's
            x = (int) Math.floor(d.tipX + middle * cos);
            z = (int) Math.floor(d.tipZ + middle * sin);
            y = (int) Math.floor(domain.scale.yAtElevation(surfaceM(x + 0.5, z + 0.5, domain))) - 1;
            PlumbingEvent.FlankBreakout e = new PlumbingEvent.FlankBreakout(x, y, z, d.strikeRad,
                    count > 1 ? Math.max(2, (int) Math.round(extent / block)) : 1, vent);
            onFlank.accept(e);
            event(e);
        }
        ConduitState old = conduit(vent);
        if (old != null) {
            if (old.manual != null) return; // the user's conduit is there already
            drop(old);
        }
        ConduitState c = new ConduitState(vent, x, y, z, d.feed, feed, config);
        c.dikeId = d.id;
        c.lengthM = Math.max(1, Math.hypot(d.tipM - d.baseM, Math.hypot(d.tipX - d.baseX, d.tipZ - d.baseZ) * block));
        fissure(c, d, extent, count, domain);
        c.crustDensityKgPerM3 = site.crust.meanDensity(d.baseM, d.tipM);
        c.wallC = world.heat.backgroundC(x, (int) Math.floor(domain.scale.yAtElevation((d.baseM + d.tipM) / 2)), z);
        conduits.add(c);
        world.mark(c, domain, true);
        d.state = Dike.State.ERUPTING;
        if (sprinting && !sprintThrough) endSprint(true);
    }

    /**
     * Lays out the fissure a dike opened at the surface: {@code count} segments (odd, so the middle
     * one is the widest) over the whole stretch of its blade, each about one heat cell long. Their
     * widths follow the elliptical opening of a pressurised crack, w = w_max √(1 − (2s/b)²)
     * (Sneddon 1946; Pollard 1987), w_max the dike's opening, or 4/π its mean thickness where that is
     * more. Each has the wall rock of its own column.
     */
    private void fissure(ConduitState c, Dike d, double extent, int count, ScaleDomain domain) {
        double block = domain.scale.horizontalMetresPerBlock(), cos = Math.cos(d.strikeRad), sin = Math.sin(d.strikeRad);
        double widest = Math.max(d.openingM, 4 / Math.PI * d.thicknessM()), length = extent / count;
        int mid = (int) Math.floor(domain.scale.yAtElevation((d.baseM + d.tipM) / 2));
        c.strikeRad = d.strikeRad;
        c.segments.clear();
        for (int i = 0; i < count; i++) {
            double s = d.alongMinM() + (i + 0.5) * length, f = (s - (d.alongMinM() + d.alongMaxM()) / 2) / (extent / 2);
            double w = widest * Math.sqrt(Math.max(0, 1 - f * f));
            double x = d.tipX + s * cos / block, z = d.tipZ + s * sin / block;
            if (!(w > 0)) continue;
            c.segments.add(new Segment(x, z, length, world.heat.backgroundC((int) Math.floor(x), mid, (int) Math.floor(z)), w));
        }
        if (c.segments.isEmpty()) c.segments.add(new Segment(d.tipX, d.tipZ, length, world.heat.backgroundC((int) Math.floor(d.tipX), mid,
                (int) Math.floor(d.tipZ)), Math.max(widest, 1e-3)));
        c.fitRadius();
    }

    /**
     * Lays out the fissure of a vent a user or guided mode opens along its record's line, as a dike's
     * ({@link #fissure(ConduitState, Dike, double, int, ScaleDomain)}): an odd count of segments of about
     * one heat cell over the line's length, centred on the vent, opening as an elliptical crack,
     * w = w_max √(1 − (2s/b)²) (Sneddon 1946; Pollard 1987), each with the wall rock of its own column.
     * w_max is what gives the segments the conductance of the pipe the conduit has now (the user's, or
     * the one the style solver chose): Σ l w³ / 12 = π r⁴ / 8, summed over the segments as laid out.
     *
     * The magma in a slot cools as it rises, and a cooler magma is stiffer: where the flow it is
     * opened for is known, the widths are sized with the split of that flow ({@link ConduitState#size(double, double)}).
     *
     * @param midM elevation halfway down the conduit (m), where the wall rock is read
     * @param fluxM3PerS the flow it is opened for (m³/s), or NaN for none known (as hot as it came)
     */
    void fissure(ConduitState c, Line line, double midM, double fluxM3PerS, ScaleDomain domain) {
        double block = domain.scale.horizontalMetresPerBlock(), extent = Math.max(block, line.lengthBlocks() * block);
        int count = segmentsAlong(extent, domain);
        double length = extent / count, cos = Math.cos(line.strikeRad()), sin = Math.sin(line.strikeRad());
        int mid = (int) Math.floor(domain.scale.yAtElevation(midM));
        double radius = c.radiusM;
        c.strikeRad = line.strikeRad();
        c.segments.clear();
        for (int i = 0; i < count; i++) {
            double s = -extent / 2 + (i + 0.5) * length, f = s / (extent / 2);
            double x = c.ventX + 0.5 + s * cos / block, z = c.ventZ + 0.5 + s * sin / block;
            c.segments.add(new Segment(x, z, length, world.heat.backgroundC((int) Math.floor(x), mid, (int) Math.floor(z)), Math.sqrt(1 - f * f)));
        }
        c.size(radius, fluxM3PerS);
    }

    /** Segments of a fissure of that stretch (m): an odd count, so the middle one is the widest, each about one heat cell. */
    private static int segmentsAlong(double extentM, ScaleDomain domain) {
        return 2 * (int) Math.floor(extentM / (2 * domain.grid.dxM())) + 1;
    }

    /**
     * The fissure a conduit at a vent opens as, for the style solver to solve its slots: the conduit's own segments where
     * it has them, else the vent's line laid out as {@link #fissure(ConduitState, Line, double, double, ScaleDomain)} lays
     * it (the same segments and elliptical opening, as hot as the magma came: the cooling of the flow it is opened for is
     * not known before the solve; flag). Null for a crater.
     */
    me.alex4386.typhon.core.physics.Fissure shapeOf(String vent, ConduitState c, ScaleDomain domain) {
        if (c != null && !c.segments.isEmpty()) return c.fissure();
        Line line = ventLine.apply(vent);
        if (line == null) return null;
        double block = domain.scale.horizontalMetresPerBlock(), extent = Math.max(block, line.lengthBlocks() * block);
        int count = segmentsAlong(extent, domain);
        double[] l = new double[count], w = new double[count], f = new double[count];
        for (int i = 0; i < count; i++) {
            double s = -extent / 2 + (i + 0.5) * extent / count, x = s / (extent / 2);
            l[i] = extent / count;
            w[i] = Math.sqrt(1 - x * x);
            f[i] = 1;
        }
        return new me.alex4386.typhon.core.physics.Fissure(l, w, f);
    }

    /**
     * A fissure froze down to its last segment: the vent is a crater there. A flank vent a dike opened
     * moves to that segment's column; the main vent, and a vent a user or guided mode opened as a
     * fissure, stay where their record is.
     */
    private void focus(ConduitState c, ScaleDomain domain) {
        Segment last = c.segments.get(0);
        if (!c.vent.equals(mainVent) && c.dikeId != 0) {
            world.mark(c, domain, false);
            c.ventX = last.blockX();
            c.ventZ = last.blockZ();
            c.ventY = (int) Math.floor(domain.scale.yAtElevation(surfaceM(last.x, last.z, domain))) - 1;
            world.mark(c, domain, true);
        }
        PlumbingEvent.FissureFocused e = new PlumbingEvent.FissureFocused(c.vent, c.ventX, c.ventY, c.ventZ);
        onFocused.accept(e);
        event(e);
    }

    /**
     * The ground's deformation moved a block column (products P20c): the blocks from {@code fromY} up
     * rose or sank by {@code dy}. A vent on that column moves with its ground (a caldera floor takes
     * the vents on it down, P21.3), and a conduit opening there keeps its base: its length takes the
     * move. Under the world lock, on the thread that flushed the move.
     */
    public void columnMoved(int x, int z, int fromY, int dy) {
        if (dy == 0) return;
        if (ventX == x && ventZ == z && ventY >= fromY) ventY += dy;
        ScaleDomain domain = domainOf.get();
        for (ConduitState c : conduits) {
            if (c.ventX != x || c.ventZ != z || c.ventY < fromY) continue;
            if (domain == null) {
                c.ventY += dy;
                continue;
            }
            boolean marked = c.marked;
            if (marked) world.mark(c, domain, false);
            double base = domain.scale.elevationM(c.ventY + 1) - c.lengthM;
            c.ventY += dy;
            c.lengthM = Math.max(0, domain.scale.elevationM(c.ventY + 1) - base);
            if (marked) world.mark(c, domain, true);
        }
    }

    /** A flank vent was retired by its volcano: the hosts are told. */
    public void retired(String vent) {
        event(new PlumbingEvent.VentRetired(vent));
    }

    // ---- the site's crust ----

    /** The kinds of one 16-block run of the site's column, read from the world: the crust is rebuilt from the runs read so far. */
    void observed(int sectionY, byte[] kinds16) {
        column.put(sectionY, kinds16);
        ScaleDomain domain = domainOf.get();
        int bottom = world.bottomY(), top = Integer.MIN_VALUE;
        for (int sy : column.keySet()) top = Math.max(top, (sy << 4) + 15);
        BlockKind[] all = BlockKind.values();
        BlockKind below = null;
        // from the bottom up: where the rock kind changes; a run nobody read continues what is under it
        ArrayList<int[]> runs = new ArrayList<>();
        int surfaceY = bottom;
        for (int y = bottom; y <= top; y++) {
            byte[] run = column.get(y >> 4);
            BlockKind kind = run == null ? below : all[run[y & 15]];
            if (kind == null || RockTable.isVoid(kind)) continue;
            if (kind != below) runs.add(new int[] {y, kind.ordinal()});
            below = kind;
            surfaceY = y;
        }
        if (runs.isEmpty()) return;
        double[] tops = new double[runs.size()];
        BlockKind[] kinds = new BlockKind[runs.size()];
        for (int i = runs.size() - 1, n = 0; i >= 0; i--, n++) {
            tops[n] = domain.scale.elevationM((i == runs.size() - 1 ? surfaceY : runs.get(i + 1)[0] - 1) + 1);
            kinds[n] = all[runs.get(i)[1]];
        }
        CrustColumn crust = new CrustColumn(tops, kinds);
        if (!crust.equals(site.crust)) site.crust = crust; // the same rock read again keeps the stress field and its margins
        site.crustObserved = true;
    }

    // ---- volcano.json ----

    public static JsonObject magma(Magma m) {
        JsonObject o = new JsonObject();
        o.addProperty("silicaWt", m.silicaWt());
        o.addProperty("temperatureC", m.temperatureC());
        o.addProperty("waterWt", m.waterWt());
        o.addProperty("co2Wt", m.co2Wt());
        o.addProperty("sulfurWt", m.sulfurWt());
        o.addProperty("crystalFraction", m.crystalFraction());
        Magma.Metals t = m.metals();
        JsonObject metals = new JsonObject();
        metals.addProperty("feoWt", t.feoWt());
        metals.addProperty("mgoWt", t.mgoWt());
        metals.addProperty("niPpm", t.niPpm());
        metals.addProperty("crPpm", t.crPpm());
        metals.addProperty("cuPpm", t.cuPpm());
        metals.addProperty("auPpb", t.auPpb());
        metals.addProperty("pgePpb", t.pgePpb());
        metals.addProperty("clWt", t.clWt());
        metals.addProperty("fWt", t.fWt());
        metals.addProperty("fo2Dfmq", t.fo2Dfmq());
        o.add("metals", metals);
        return o;
    }

    public static Magma magma(JsonObject o) throws IOException {
        Json.keys(o, "magma", "silicaWt", "temperatureC", "waterWt", "co2Wt", "sulfurWt", "crystalFraction", "metals");
        JsonObject t = Json.object(o, "metals");
        Json.keys(t, "metals", "feoWt", "mgoWt", "niPpm", "crPpm", "cuPpm", "auPpb", "pgePpb", "clWt", "fWt", "fo2Dfmq");
        Magma.Metals metals = new Magma.Metals(Json.number(t, "feoWt"), Json.number(t, "mgoWt"), Json.number(t, "niPpm"), Json.number(t, "crPpm"),
                Json.number(t, "cuPpm"), Json.number(t, "auPpb"), Json.number(t, "pgePpb"), Json.number(t, "clWt"),
                Json.number(t, "fWt"), Json.number(t, "fo2Dfmq"));
        if (!metals.finite()) throw new IOException("metals that are not numbers");
        return new Magma(Json.number(o, "silicaWt"), Json.number(o, "temperatureC"), Json.number(o, "waterWt"), Json.number(o, "co2Wt"),
                Json.number(o, "sulfurWt"), Json.number(o, "crystalFraction"), metals);
    }

    static ScaleDomain domainOf(MagmaCells cells, double x, double z) {
        return cells.domainAt((int) Math.floor(x), (int) Math.floor(z));
    }

    /** The {@code plumbing} section of volcano.json. */
    public JsonObject toJson() {
        ensureSource();
        JsonObject o = new JsonObject();
        JsonObject s = new JsonObject();
        s.addProperty("x", site.x);
        s.addProperty("z", site.z);
        s.add("supply", magma(site.supply));
        s.addProperty("stressAzimuth", site.stressAzimuthRad);
        s.add("crust", site.crust.toJson());
        s.addProperty("crustObserved", site.crustObserved);
        s.addProperty("tectonic", site.inferred == null ? "none" : site.inferred.key());
        JsonObject halogens = new JsonObject();
        if (!Double.isNaN(site.chlorineWt)) halogens.addProperty("clWt", site.chlorineWt);
        if (!Double.isNaN(site.fluorineWt)) halogens.addProperty("fWt", site.fluorineWt);
        s.add("halogens", halogens);
        o.add("site", s);
        JsonObject src = new JsonObject();
        src.addProperty("storedM3", source.storedM3);
        src.addProperty("pressureHeld", source.held());
        src.addProperty("holdPressurePa", source.held() ? source.holdPressurePa : 0);
        o.add("source", src);
        JsonObject manual = new JsonObject();
        manual.add("magma", magma(manualMagma));
        manual.addProperty("fluxM3PerS", manualFluxM3PerS);
        o.add("manual", manual);
        JsonArray list = new JsonArray();
        for (Dike d : dikes) list.add(d.toJson());
        o.add("dikes", list);
        list = new JsonArray();
        for (Sill sill : sills) list.add(sill.toJson());
        o.add("sills", list);
        list = new JsonArray();
        for (CavityFlow f : flows) list.add(f.toJson());
        o.add("flows", list);
        list = new JsonArray();
        for (ConduitState c : conduits) list.add(c.toJson());
        o.add("conduits", list);
        list = new JsonArray();
        for (Reservoir r : world.finder.reservoirs) {
            if (r.ownerUid != uid) continue;
            JsonObject saved = r.toJson();
            // a coarse sprint under way holds the excess it took from the body; the save has it where it was
            if (coarse != null && !coarse.finished) saved.addProperty("excessM3", r.excessM3 + coarse.taken(r));
            list.add(saved);
        }
        o.add("reservoirs", list);
        list = new JsonArray();
        for (Caldera c : calderas.values()) list.add(c.toJson());
        o.add("calderas", list);
        JsonObject holds = new JsonObject();
        holds.addProperty("dikes", holdDikes);
        o.add("holds", holds);
        o.add("budget", budget.toJson());
        JsonObject sprint = new JsonObject();
        sprint.addProperty("active", sprinting);
        sprint.addProperty("targetS", sprintTargetS);
        sprint.addProperty("doneS", sprintDoneS);
        sprint.addProperty("through", sprintThrough);
        // a coarse sprint still running keeps nothing of its column: after a load it starts again from the world as it is;
        // one writing its column back keeps the column and its cursor, and goes on writing
        sprint.addProperty("exact", sprintExact);
        sprint.add("writing", writingBack() ? coarse.writingJson() : com.google.gson.JsonNull.INSTANCE);
        sprint.addProperty("freezeQueued", freezeQueued);
        JsonArray trace = new JsonArray();
        if (traceY <= traceY1) {
            trace.add(traceY);
            trace.add(traceY1);
        }
        sprint.add("trace", trace);
        JsonArray queued = new JsonArray();
        if (queuedSprint != null) for (double v : queuedSprint) queued.add(v);
        sprint.add("queued", queued);
        o.add("sprint", sprint);
        list = new JsonArray();
        for (AgedEruption e : aged) list.add(agedJson(e));
        o.add("aged", list);
        list = new JsonArray();
        for (var e : wetBlasts.entrySet()) list.add(e.getValue().toJson(e.getKey()));
        o.add("phreatomagmatic", list);
        list = new JsonArray();
        for (AgedProducts b : agedBuild) list.add(b.toJson());
        o.add("building", list);
        JsonObject state = new JsonObject();
        state.addProperty("ageS", ageS);
        state.addProperty("nextSheet", nextSheet);
        state.addProperty("flankCount", flankCount);
        state.addProperty("dikeCapHits", dikeCapHits);
        state.addProperty("deliveredMeanM3PerS", deliveredMeanM3PerS);
        state.addProperty("everHeld", everHeld);
        state.addProperty("quakesPerDay", quakesPerDay);
        state.addProperty("meanQuakesPerDay", meanQuakesPerDay);
        state.addProperty("failures", failures);
        // and the excess it took from a body that is gone since is the plumbing's, placed after the load
        double gone = coarse != null && !coarse.finished ? coarse.takenFromGone() : 0;
        Reservoir goneBody = gone != 0 && (coarseExcessM3 == 0 || coarseExcessMagma == null) ? coarse.firstGone() : null;
        state.addProperty("coarseExcessM3", coarseExcessM3 + gone);
        state.addProperty("coarseExcessTopM", goneBody != null ? goneBody.topM() : coarseExcessTopM);
        state.add("coarseExcessMagma", magma(goneBody != null ? goneBody.magma : coarseExcessMagma != null ? coarseExcessMagma : site.supply));
        o.add("state", state);
        if (!handing.isEmpty() || freezing != null) {
            // work an ended sheet or a freeze left: the sheets' magma not yet handed over, and whether the cells still cool
            JsonObject left = new JsonObject();
            JsonArray sheets = new JsonArray();
            for (HandOver h : handing) {
                JsonObject e = new JsonObject();
                Sheet sheet = h.sheet;
                e.addProperty("kind", sheet instanceof Dike ? "dike" : sheet instanceof Sill ? "sill" : "flow");
                e.add("sheet", sheet instanceof Dike d ? d.toJson() : sheet instanceof Sill sill ? sill.toJson() : ((CavityFlow) sheet).toJson());
                sheets.add(e);
            }
            left.add("handing", sheets);
            left.addProperty("freezing", freezing != null);
            o.add("leftover", left);
        }
        if (campaign != null) o.add("campaign", campaign.toJson());
        return o;
    }

    /** Sets the plumbing to what {@link #toJson} wrote. Strict: a missing or unknown key fails the load. */
    public void load(JsonObject o) throws IOException {
        ArrayList<String> keys = new ArrayList<>(List.of("site", "source", "manual", "dikes", "sills", "flows", "conduits", "reservoirs", "calderas", "holds", "budget",
                "sprint", "aged", "phreatomagmatic", "building", "state"));
        if (o.has("leftover")) keys.add("leftover");
        if (o.has("campaign")) keys.add("campaign");
        Json.keys(o, "plumbing", keys.toArray(String[]::new));
        campaign = o.has("campaign") ? Campaign.load(Json.object(o, "campaign")) : null;
        handing.clear();
        freezing = null;
        if (o.has("leftover")) {
            JsonObject left = Json.object(o, "leftover");
            Json.keys(left, "leftover", "handing", "freezing");
            for (JsonElement e : Json.array(left, "handing")) {
                JsonObject h = object(e);
                Json.keys(h, "handing", "kind", "sheet");
                JsonObject sheet = Json.object(h, "sheet");
                Sheet each = switch (Json.string(h, "kind")) {
                    case "dike" -> Dike.fromJson(sheet);
                    case "sill" -> Sill.fromJson(sheet);
                    case "flow" -> CavityFlow.fromJson(sheet);
                    default -> throw new IOException("a sheet being handed over of a kind this version does not know");
                };
                handing.add(new HandOver(this, each, null));
            }
            if (Json.bool(left, "freezing")) freezing = world.new FreezeSweep(domainOf);
        }
        JsonObject s = Json.object(o, "site");
        Json.keys(s, "site", "x", "z", "supply", "stressAzimuth", "crust", "crustObserved", "tectonic", "halogens");
        site.x = Json.int32(s, "x");
        site.z = Json.int32(s, "z");
        site.supply = magma(Json.object(s, "supply"));
        site.stressAzimuthRad = Json.number(s, "stressAzimuth");
        site.crust = CrustColumn.fromJson(Json.object(s, "crust"));
        site.crustObserved = Json.bool(s, "crustObserved");
        String tectonic = Json.string(s, "tectonic");
        site.inferred = null;
        if (!tectonic.equals("none")) {
            for (TectonicSetting t : TectonicSetting.values()) if (t.key().equals(tectonic)) site.inferred = t;
            if (site.inferred == null) throw new IOException("an unknown tectonic setting: " + tectonic);
        }
        JsonObject halogens = Json.object(s, "halogens");
        for (String key : halogens.keySet()) if (!key.equals("clWt") && !key.equals("fWt")) throw new IOException("halogens: unknown key \"" + key + "\"");
        site.chlorineWt = halogens.has("clWt") ? Json.number(halogens, "clWt") : Double.NaN;
        site.fluorineWt = halogens.has("fWt") ? Json.number(halogens, "fWt") : Double.NaN;
        if (site.chlorineWt < 0 || site.fluorineWt < 0) throw new IOException("halogens below zero");
        ensureSource();
        JsonObject src = Json.object(o, "source");
        Json.keys(src, "source", "storedM3", "pressureHeld", "holdPressurePa");
        source.storedM3 = Json.number(src, "storedM3");
        source.holdPressurePa = Json.bool(src, "pressureHeld") ? Json.number(src, "holdPressurePa") : Double.NaN;
        JsonObject manual = Json.object(o, "manual");
        Json.keys(manual, "manual", "magma", "fluxM3PerS");
        manualMagma = magma(Json.object(manual, "magma"));
        manualFluxM3PerS = Json.number(manual, "fluxM3PerS");
        dikes.clear();
        for (JsonElement e : Json.array(o, "dikes")) dikes.add(Dike.fromJson(object(e)));
        sills.clear();
        for (JsonElement e : Json.array(o, "sills")) sills.add(Sill.fromJson(object(e)));
        flows.clear();
        for (JsonElement e : Json.array(o, "flows")) flows.add(CavityFlow.fromJson(object(e)));
        for (Reservoir r : new ArrayList<>(world.finder.reservoirs)) if (r.ownerUid == uid) world.finder.forget(r);
        for (JsonElement e : Json.array(o, "reservoirs")) {
            Reservoir r = Reservoir.fromJson(object(e));
            if (world.finder.byId(r.id) != null) throw new IOException("two volcanoes keep reservoir " + r.id);
            r.ownerUid = uid;
            r.budget = budget;
            world.finder.restore(r);
        }
        calderas.clear();
        for (JsonElement e : Json.array(o, "calderas")) {
            Caldera c = Caldera.fromJson(object(e));
            calderas.put(c.reservoirId, c);
        }
        conduits.clear();
        conduitStep = null;
        conduitsDone.clear();
        for (JsonElement e : Json.array(o, "conduits")) {
            JsonObject c = object(e);
            Json.keys(c, "conduit", ConduitState.KEYS);
            int feedId = Json.int32(c, "feed");
            MagmaFeed feed = feedId == ConduitState.SOURCE ? source : feedId > 0 ? world.finder.byId(feedId) : null;
            GuidedFeed solved = null;
            if (feedId == ConduitState.GUIDED) {
                JsonObject g = Json.object(c, "guided");
                if (!g.has("feed")) throw new IOException("a guided conduit without its feed");
                feed = solved = GuidedFeed.fromJson(Json.object(g, "feed"), budget);
                solved.open = true;
            }
            ConduitState state = new ConduitState(Json.string(c, "vent"), Json.int32(c, "x"), Json.int32(c, "y"), Json.int32(c, "z"), feedId, feed, config);
            state.read(c);
            if (solved != null) {
                solved.radiusM = state.radiusM;
                solved.lengthM = state.lengthM;
                solved.crustDensityKgPerM3 = state.crustDensityKgPerM3;
            }
            conduits.add(state);
        }
        JsonObject holds = Json.object(o, "holds");
        Json.keys(holds, "holds", "dikes");
        holdDikes = Json.bool(holds, "dikes");
        budget.load(Json.object(o, "budget"));
        JsonObject sprint = Json.object(o, "sprint");
        if (sprint.has("trace")) Json.keys(sprint, "sprint", "active", "targetS", "doneS", "through", "exact", "writing", "freezeQueued", "queued", "trace");
        else if (sprint.has("writing")) Json.keys(sprint, "sprint", "active", "targetS", "doneS", "through", "exact", "writing", "freezeQueued", "queued");
        else Json.keys(sprint, "sprint", "active", "targetS", "doneS", "through", "exact");
        sprinting = Json.bool(sprint, "active");
        sprintTargetS = Json.number(sprint, "targetS");
        sprintDoneS = Json.number(sprint, "doneS");
        sprintThrough = Json.bool(sprint, "through");
        sprintExact = Json.bool(sprint, "exact");
        coarse = null;
        freezeQueued = false;
        queuedSprint = null;
        traceY = 0;
        traceY1 = -1;
        if (sprint.has("trace")) {
            JsonArray trace = Json.array(sprint, "trace");
            if (trace.size() == 2) {
                traceY = trace.get(0).getAsInt();
                traceY1 = trace.get(1).getAsInt();
            } else if (!trace.isEmpty()) throw new IOException("sprint: \"trace\" is not a range of layers");
        }
        if (sprint.has("writing")) {
            JsonElement writing = sprint.get("writing");
            if (writing.isJsonObject()) coarse = new CoarseSprint(this, domainOf.get(), writing.getAsJsonObject());
            else if (!writing.isJsonNull()) throw new IOException("sprint: \"writing\" is not an object");
            freezeQueued = Json.bool(sprint, "freezeQueued");
            JsonArray queued = Json.array(sprint, "queued");
            if (queued.size() == 3) queuedSprint = new double[]{queued.get(0).getAsDouble(), queued.get(1).getAsDouble(), queued.get(2).getAsDouble()};
            else if (!queued.isEmpty()) throw new IOException("sprint: \"queued\" is not a sprint");
        }
        aged.clear();
        for (JsonElement e : Json.array(o, "aged")) aged.add(agedOf(e));
        wetBlasts.clear();
        for (JsonElement e : Json.array(o, "phreatomagmatic")) {
            JsonObject w = object(e);
            if (wetBlasts.put(Json.string(w, "vent"), WetBlasts.fromJson(w)) != null) throw new IOException("two phreatomagmatic states of one vent");
        }
        agedBuild.clear();
        for (JsonElement e : Json.array(o, "building")) agedBuild.addLast(AgedProducts.fromJson(e));
        JsonObject state = Json.object(o, "state");
        Json.keys(state, "plumbing state", "ageS", "nextSheet", "flankCount", "dikeCapHits", "deliveredMeanM3PerS", "everHeld", "quakesPerDay",
                "meanQuakesPerDay", "failures", "coarseExcessM3", "coarseExcessTopM", "coarseExcessMagma");
        ageS = Json.number(state, "ageS");
        nextSheet = Json.int32(state, "nextSheet");
        flankCount = Json.int32(state, "flankCount");
        dikeCapHits = Json.integer(state, "dikeCapHits");
        deliveredMeanM3PerS = Json.number(state, "deliveredMeanM3PerS");
        everHeld = Json.bool(state, "everHeld");
        quakesPerDay = Json.number(state, "quakesPerDay");
        meanQuakesPerDay = Json.number(state, "meanQuakesPerDay");
        failures = Json.integer(state, "failures");
        coarseExcessM3 = Json.number(state, "coarseExcessM3");
        coarseExcessTopM = Json.number(state, "coarseExcessTopM");
        coarseExcessMagma = magma(Json.object(state, "coarseExcessMagma"));
    }

    private static JsonObject object(JsonElement e) throws IOException {
        if (!e.isJsonObject()) throw new IOException("an entry of the plumbing is not an object");
        return e.getAsJsonObject();
    }
}
