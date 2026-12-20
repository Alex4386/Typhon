package me.alex4386.typhon.core.heat;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntSupplier;

/**
 * The temperature of the ground of one world: conduction of heat through rock, sparse in every
 * direction. A section of cells exists only where rock departs from the background geotherm or a
 * source touches; everything else reads as background and costs nothing.
 *
 * <p>State is the volumetric enthalpy of each cell above that of its background temperature;
 * temperature follows from it through {@link PhaseModel}, so rock that passes its solidus takes up
 * latent heat. Conduction acts on the departure from the background (the geotherm is taken as the
 * steady state it is, whatever the rock conducts), so the background itself never drifts and cells
 * that were never allocated stay exact. Storing the departure rather than the absolute enthalpy
 * keeps a float exact at the background and precise for small anomalies: an observation that moves
 * the background (a surface, a climate) changes no stored energy.
 *
 * <p>Stepping is event driven. Each section has a step of 2^rate seconds, chosen from how fast its
 * cells change and bounded by the explicit stability limit, and is due at multiples of it. A face
 * between two sections is exchanged pairwise by the slower side over the time since that face was
 * last exchanged, with the energy applied to both cells at once: exactly conservative. Neighbours
 * differ by at most one class. Nothing here reads the world: surfaces, materials and climate arrive
 * as observations ({@link SurfaceModel}, {@link #sectionObserved}).
 *
 * <p>Used under the world lock.
 */
public final class HeatField implements Engine, HeatSink, SurfaceModel.Listener {
    /** Picks the geometry of a section that has to be allocated: the domain of the nearest volcano, or the world's own. Null: none can be had. */
    public interface DomainAt {
        ScaleDomain at(int x, int z);
    }

    /**
     * The bottom boundary inside the footprint of a melt source: the temperature the deep melt holds
     * the base of the crust at (°C), or NaN outside every footprint, where the base stays at its
     * background.
     */
    public interface Bottom {
        double temperatureC(int x, int z);

        /**
         * The discs (centre and radius in blocks) that hold every column where {@link #temperatureC}
         * is not NaN. The field makes the sections of the bottom row over them exist, so that the
         * whole footprint conducts from the start.
         */
        default void footprints(Footprints out) {}
    }

    /** Takes the discs of {@link Bottom#footprints}. */
    public interface Footprints {
        void disc(double x, double z, double radiusBlocks);
    }

    // ---- chosen constants (all in the design's table of thresholds) ----
    /** A boundary cell this far (K) from its background makes the section beyond it exist. */
    public static final double ALLOCATE_K = 1;
    /** A section whose every cell is within this (K) of the background, and that no source touches, is freed. */
    public static final double RELAXED_K = 0.25;
    /** Heat transfer from a bare rock surface to air and to standing water (W/m²/K), the hephaestus values. */
    public static final double AIR_W_PER_M2K = 20, WATER_W_PER_M2K = 500;
    /** Share of the explicit stability limit a step may use. */
    static final double STABILITY = 0.4;
    /** A section steps so that its fastest cell changes by about this (K) per step, sixteen such steps apart at most. */
    static final double RATE_K = 0.05;
    static final int RATE_STEPS = 16;
    /** The grade from which the highest temperature of a cell is remembered (°C): where rock starts to bake. */
    public static final double AUREOLE_C = 300;
    /** A section owing more than this many of its own steps, past {@link #maxLagS}, is caught up in closed form. */
    static final int CATCH_UP_STEPS = 8;
    static final byte MIN_RATE = -20, MAX_RATE = 40;
    /** A region stays in memory while a section of it steps at least this often (s). */
    static final double KEEP_AWAKE_S = 86_400;

    /**
     * Physical time (s) work may be behind the clock before it is given up: caught up in closed form
     * where nothing feeds the section, skipped and counted in {@link EngineStats#skippedS} otherwise.
     */
    public double maxLagS = 600;
    /**
     * Whether a hot boundary cell makes the section beyond it exist. False closes the field at the
     * sections it has (an insulated box): for tests against analytic solutions, never for a world.
     */
    public boolean halo = true;

    private final SurfaceModel surface;
    private final Domains domains;
    private final DomainAt domainAt;
    private final SettingsLayer settings;
    private final WorldService service;
    private final LayerStore<HeatLayer.Region> layer;
    private IntSupplier bottomY = () -> HostWorld.UNKNOWN;
    private IntSupplier ceilingY = () -> HostWorld.UNKNOWN;
    private Bottom bottom;
    private java.util.function.LongConsumer sectionListener;
    private me.alex4386.typhon.core.field.FieldView view;

    private final Long2ObjectOpenHashMap<HeatSection> sections = new Long2ObjectOpenHashMap<>();
    /** Sections in memory per chunk column: what the column operators of the water engine look up. */
    private final Long2IntOpenHashMap columns = new Long2IntOpenHashMap();
    private long lastKey;
    private HeatSection lastSection;
    private HeatSection[] heap = new HeatSection[64];
    private int heapSize;
    private final ArrayList<HeatSource> sources = new ArrayList<>();
    private double[] sourceJ = new double[0];
    /** Up to when each source has delivered (s); NaN until its first delivery. */
    private double[] sourceFromS = new double[0];
    private int deliverAt;
    private int delivering = -1;
    private final ArrayList<HeatSection> reshape = new ArrayList<>();
    /** Sections with a face to the air whose temperatures changed since the last {@link #publish}. */
    private final ArrayList<HeatSection> surfaced = new ArrayList<>();
    /** Regions that have a file or had sections this session; those of them in memory; those waiting to be read after the world opened. */
    private final LongOpenHashSet known = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<HeatLayer.Region> regions = new Long2ObjectOpenHashMap<>();
    private final LongArrayFIFOQueue toLoad = new LongArrayFIFOQueue();
    private final ArrayList<HeatLayer.Region> dirty = new ArrayList<>();
    private int minSy = Integer.MAX_VALUE, maxSy = Integer.MIN_VALUE;

    public final HeatBudget budget = new HeatBudget();
    private double clockS, deliveredS = Double.NaN, lagS, skippedS;
    /** Energy of the sections that are on disk and not in memory (J). */
    private double awayJ;
    private long steps, cellSteps, caughtUp, allocated, freed;

    // material properties by BlockKind ordinal, at the world's rock silica
    private static final int KINDS = BlockKind.values().length;
    private final boolean[] isVoid = new boolean[KINDS];
    private final double[] rhoC = new double[KINDS], invRhoC = new double[KINDS], rho = new double[KINDS], halfR = new double[KINDS],
            hSolidus = new double[KINDS], solidusC = new double[KINDS], liquidusC = new double[KINDS], exponent = new double[KINDS], silica = new double[KINDS], water = new double[KINDS],
            kappa = new double[KINDS];
    private double crustSilica = Double.NaN, deepSilica = Double.NaN, gradientKPerM = Double.NaN;

    // scratch, sized for the finest grid
    private final double[] theta = new double[4096], dE = new double[4096], resist = new double[4096];
    private final int[] counts = new int[KINDS];
    private final byte[] majority = new byte[4096];

    /**
     * @param settings the world layer: {@code heat.geothermalGradient} and the rock silica settings are read from it
     * @param store null keeps the field in memory
     * @param service where bulk reads and surface probes are asked for; null in tools that feed observations themselves
     */
    public HeatField(SurfaceModel surface, Domains domains, DomainAt domainAt, SettingsLayer settings, WorldStore store,
                     WorldService service) {
        this.surface = surface;
        this.domains = domains;
        this.domainAt = domainAt;
        this.settings = settings;
        this.service = service;
        HeatLayer heatLayer = new HeatLayer(this, domains);
        if (store == null) {
            layer = LayerStore.inMemory(heatLayer);
        } else {
            layer = store.layer(heatLayer);
            // nothing is read now: the regions come in over the first steps, inside the budget
            // every region on disk is known and read when asked for; only those active at the last save are read now
            for (long key : layer.stored()) known.add(key);
            for (long key : layer.activeStored()) if (known.contains(key)) toLoad.enqueue(key);
        }
        surface.listen(this);
        properties();
    }

    /** The Y of the lowest layer of rock: the melt-source level. {@link HostWorld#UNKNOWN} if the world has none. */
    public void bottomY(IntSupplier bottomY) {
        this.bottomY = bottomY;
    }

    /** The Y above the highest block the world can hold, or {@link HostWorld#UNKNOWN}. */
    public void ceilingY(IntSupplier ceilingY) {
        this.ceilingY = ceilingY;
    }

    /** The Y above the highest block the world can hold, or {@link HostWorld#UNKNOWN}. */
    public int ceilingY() {
        return ceilingY.getAsInt();
    }

    /**
     * Is told the key of every section whose clock moved (stepped, caught up, or its time given up): the magma looks at
     * those only, and the thermal pressurisation of the pore water. Listeners add up.
     */
    public void onStepped(java.util.function.LongConsumer listener) {
        this.steppedListener = steppedListener == null ? listener : steppedListener.andThen(listener);
    }

    private java.util.function.LongConsumer steppedListener;

    private void stepped(HeatSection sec) {
        if (steppedListener != null) steppedListener.accept(sec.key);
    }

    /** Who is told the key of every section that comes into memory, allocated or read: the groundwater, which has to exist over heat. */
    public void onSection(java.util.function.LongConsumer listener) {
        this.sectionListener = listener;
    }

    public void bottom(Bottom bottom) {
        this.bottom = bottom;
    }

    @Override
    public String id() {
        return "heat";
    }

    // ---- materials ----

    /** Reads the settings the material arrays and backgrounds depend on; a change re-bases every section. */
    private void properties() {
        double crust = settings.get(Settings.ROCK_CRUST_SILICA), deep = settings.get(Settings.ROCK_DEEP_CRUST_SILICA);
        double gradient = settings.get(Settings.HEAT_GEOTHERMAL_GRADIENT) / 1000;
        boolean rocks = crust != crustSilica || deep != deepSilica;
        if (!rocks && gradient == gradientKPerM) return;
        boolean first = crustSilica != crustSilica;
        if (rocks) {
            crustSilica = crust;
            deepSilica = deep;
            BlockKind[] kinds = BlockKind.values();
            for (int i = 0; i < KINDS; i++) {
                BlockKind kind = kinds[i];
                isVoid[i] = RockTable.isVoid(kind);
                if (isVoid[i]) {
                    halfR[i] = Double.POSITIVE_INFINITY;
                    continue;
                }
                rho[i] = RockTable.density(kind);
                rhoC[i] = rho[i] * RockTable.specificHeat(kind);
                invRhoC[i] = 1 / rhoC[i];
                halfR[i] = 1 / (2 * RockTable.conductivity(kind));
                kappa[i] = RockTable.conductivity(kind) / rhoC[i];
                silica[i] = RockTable.silicaWt(kind, crust, deep);
                water[i] = RockTable.waterWt(kind);
                solidusC[i] = PhaseModel.solidusC(silica[i], water[i]);
                liquidusC[i] = PhaseModel.liquidusC(silica[i], water[i]);
                exponent[i] = PhaseModel.exponent(silica[i]);
                hSolidus[i] = rhoC[i] * solidusC[i];
            }
        }
        double oldGradient = gradientKPerM;
        gradientKPerM = gradient;
        if (first || gradient == oldGradient) return;
        // The geotherm changed: every cell keeps its departure from the background. The sections take the new background within
        // the step budget (rebase), and each before it is stepped, whichever comes first.
        geotherm++;
        rebase.clear();
        rebase.addAll(sections.values());
        rebaseAt = 0;
    }

    /** Counts changes of the geotherm: a section whose {@code HeatSection.geotherm} is behind has the old background. */
    private int geotherm;
    private final ArrayList<HeatSection> rebase = new ArrayList<>();
    private int rebaseAt;

    /** A section takes the background of the geotherm now, if it has not yet. */
    private void rebased(HeatSection sec) {
        if (sec.geotherm == geotherm) return;
        sec.geotherm = geotherm;
        background(sec);
    }

    /** Departure from the background (K) of a rock cell holding {@code a} J/m³ above the enthalpy of its background {@code bg}. */
    double theta(int kind, double a, double bg) {
        if (bg <= solidusC[kind] && rhoC[kind] * bg + a <= hSolidus[kind]) return a * invRhoC[kind];
        return PhaseModel.temperatureC(enthalpy(kind, bg) + a, rhoC[kind], rho[kind], solidusC[kind], liquidusC[kind], exponent[kind]) - bg;
    }

    double enthalpy(int kind, double tC) {
        return tC <= solidusC[kind] ? rhoC[kind] * tC
                : rhoC[kind] * tC + rho[kind] * PhaseModel.LATENT_HEAT_J_PER_KG * PhaseModel.meltFraction(tC, solidusC[kind], liquidusC[kind], exponent[kind]);
    }

    // ---- sections ----

    /** The section if the field holds one there; reads its region if that is on disk and not in memory. */
    public HeatSection section(long key) {
        if (lastSection != null && lastKey == key) return lastSection;
        HeatSection sec = sections.get(key);
        if (sec == null && !known.isEmpty()) {
            long regionKey = Keys.regionOfSection(key);
            HeatLayer.Region region = regions.get(regionKey);
            if (region == null && known.contains(regionKey)) {
                load(regionKey);
                sec = sections.get(key);
            } else if (region != null && region.toAdopt != null) {
                // read, and not yet taken up: this one is taken up now, before its turn
                HeatSection waiting = region.sections.get(Keys.sectionInRegion(key));
                if (waiting != null && sections.get(waiting.key) != waiting) adopt(waiting);
                sec = sections.get(key);
            }
        }
        if (sec != null) {
            if (Keys.regionOfSection(key) != Keys.regionOfSection(lastKey)) layer.touch(Keys.regionOfSection(key)); // not idle to the store
            lastKey = key;
            lastSection = sec;
        }
        return sec;
    }

    /**
     * Whether {@link #section} would read the section's region from disk now: it is on disk and not in
     * memory. Its read is then queued with the regions the field reads in its own step (off the world's
     * thread, taken up within the budget), so a caller with a budget of time can come back for it later.
     */
    public boolean onDisk(long key) {
        if (known.isEmpty() || lastSection != null && lastKey == key || sections.containsKey(key)) return false;
        long regionKey = Keys.regionOfSection(key);
        if (regions.containsKey(regionKey) || !known.contains(regionKey)) return false;
        if (wanted.add(regionKey)) toLoad.enqueue(regionKey);
        return true;
    }

    /** Regions {@link #onDisk} queued for reading, until they are read. */
    private final LongOpenHashSet wanted = new LongOpenHashSet();

    /** The sections in memory whose region comes within {@code range} blocks of x, z: one test per region, then its sections. */
    public void sectionsNear(double x, double z, double range, java.util.function.Consumer<HeatSection> each) {
        for (HeatLayer.Region region : regions.values()) {
            if (!regionNear(region.key, x, z, range)) continue;
            for (HeatSection sec : region.sections.values()) if (region.toAdopt == null || sections.get(sec.key) == sec) each.accept(sec);
        }
    }

    /** Whether a region's column (256 blocks square) comes within {@code range} of x, z horizontally. */
    private static boolean regionNear(long key, double x, double z, double range) {
        int x0 = Keys.regionX(key) << Keys.REGION_SHIFT, z0 = Keys.regionZ(key) << Keys.REGION_SHIFT;
        double dx = Math.clamp(x, x0, x0 + (1 << Keys.REGION_SHIFT)) - x, dz = Math.clamp(z, z0, z0 + (1 << Keys.REGION_SHIFT)) - z;
        return dx * dx + dz * dz <= range * range;
    }

    /** Every section held in memory, in no order: for readers that pick what is near a player (the visual feed). */
    public Iterable<HeatSection> sections() {
        return sections.values();
    }

    /** Sections in memory. */
    public int sectionCount() {
        return sections.size();
    }

    /** Sections that step at least once a day of physical time. */
    public int sectionsActive() {
        int n = 0;
        for (HeatSection sec : sections.values()) if (sec.stepS() <= KEEP_AWAKE_S) n++;
        return n;
    }

    /**
     * Makes the section exist in the given geometry (a source is about to touch it). Returns the
     * section there, which keeps the domain it was first claimed with; null where no rock can be.
     */
    public HeatSection claim(long sectionKey, ScaleDomain domain) {
        HeatSection sec = section(sectionKey);
        return sec != null ? sec : allocate(sectionKey, domain, clockS);
    }

    private HeatLayer.Region region(long sectionKey) {
        long regionKey = Keys.regionOfSection(sectionKey);
        HeatLayer.Region region = regions.get(regionKey);
        if (region == null) region = load(regionKey);
        return region;
    }

    /** Brings a region into memory (from its file, if it has one) and takes up its sections, all at once. */
    private HeatLayer.Region load(long regionKey) {
        HeatLayer.Region region = loadLater(regionKey);
        if (region.toAdopt != null) {
            for (HeatSection sec; (sec = region.toAdopt.poll()) != null; ) if (sections.get(sec.key) != sec) adopt(sec);
            region.toAdopt = null;
            adopting.remove(region);
        }
        return region;
    }

    /** Regions read whose sections are taken up a few per step ({@link #adoptSome}). */
    private final java.util.ArrayDeque<HeatLayer.Region> adopting = new java.util.ArrayDeque<>();

    /**
     * Brings a region into memory; its sections are taken up later, within the step budget. Until
     * then the energy they hold is booked as away, and a section asked for is taken up at once.
     */
    private HeatLayer.Region loadLater(long regionKey) {
        HeatLayer.Region region = layer.region(regionKey);
        regions.put(regionKey, region);
        known.add(regionKey);
        wanted.remove(regionKey);
        for (HeatSection sec : region.sections.values()) sec.region = region;
        if (!region.sections.isEmpty()) {
            region.toAdopt = new java.util.ArrayDeque<>(region.sections.values());
            adopting.add(region);
        }
        return region;
    }

    /** Takes up read sections while the budget lasts. */
    private void adoptSome(StepBudget budget) {
        while (!adopting.isEmpty()) {
            HeatLayer.Region region = adopting.peekFirst();
            for (HeatSection sec; region.toAdopt != null && (sec = region.toAdopt.peekFirst()) != null; ) {
                if (budget.spent()) return;
                region.toAdopt.pollFirst();
                if (sections.get(sec.key) == sec || region.sections.get(Keys.sectionInRegion(sec.key)) != sec) continue;
                adopt(sec);
                budget.work(1 + (sec.h.length >> 6));
            }
            region.toAdopt = null;
            adopting.pollFirst();
        }
    }

    /** A section read from disk: shaped, linked and scheduled; its materials wait for a new observation. */
    private void adopt(HeatSection sec) {
        sec.geotherm = geotherm; // read with the background of the geotherm now
        awayJ -= energyJ(sec);
        sections.put(sec.key, sec);
        columns.addTo(Keys.column(sec.sx, sec.sz), 1);
        if (sectionListener != null) sectionListener.accept(sec.key);
        lastSection = null;
        shape(sec);
        link(sec);
        Arrays.fill(sec.faceS, sec.lastStepS);
        for (int d = 0; d < 6; d++) if (sec.link[d] != null) sec.faceS[d] = sec.link[d].faceS[d ^ 1];
        sec.dueS = nextDue(sec.lastStepS, sec.rate);
        push(sec);
        minSy = Math.min(minSy, sec.sy);
        maxSy = Math.max(maxSy, sec.sy);
        sec.materialVerified = false;
        if (service != null) service.requestSection(sec.key, 1);
    }

    private HeatSection allocate(long key, ScaleDomain domain, double nowS) {
        if (domain == null) return null;
        int sy = Keys.sectionY(key), floor = bottomY.getAsInt(), ceiling = ceilingY.getAsInt();
        if (floor != HostWorld.UNKNOWN && (sy << 4) + 15 < floor) return null;
        if (ceiling != HostWorld.UNKNOWN && sy << 4 >= ceiling) return null;
        // nothing but air, as guess() would make it: not worth a section, and none is made to find that out (36 KiB a
        // section at scale 1, thrown away; performance, the same sections)
        int layer = domain.grid.layer;
        if (shapeTop.length < layer) shapeTop = new short[layer];
        tops(domain, Keys.sectionX(key), Keys.sectionZ(key), shapeTop);
        int lo = sy << 4, hi = lo + 15;
        if (floor != HostWorld.UNKNOWN) lo = Math.max(lo, floor);
        boolean solid = false;
        for (int c = 0; c < layer && !solid; c++) solid = lo <= Math.min(hi, shapeTop[c]);
        if (!solid) return null;
        HeatSection sec = new HeatSection(key, domain);
        System.arraycopy(shapeTop, 0, sec.top, 0, layer);
        guess(sec, null);
        sec.surfC = surface.climateC((sec.sx << 4) + 8, (sec.sz << 4) + 8);
        background(sec);
        sec.geotherm = geotherm;
        shape(sec);
        if (sec.solid == 0) return null; // nothing but air: not worth a section
        sec.lastStepS = nowS;
        Arrays.fill(sec.faceS, nowS);
        sec.paces = paces(domain);
        sec.epoch = sec.paces.epochAt(nowS);
        sec.rate = rateFor(sec, Double.POSITIVE_INFINITY);
        sec.region = region(key);
        sec.region.sections.put(Keys.sectionInRegion(key), sec);
        touch(sec.region);
        sections.put(key, sec);
        columns.addTo(Keys.column(sec.sx, sec.sz), 1);
        if (sectionListener != null) sectionListener.accept(key);
        lastSection = null;
        domains.retain(domain);
        link(sec);
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb == null) continue;
            sec.faceS[d] = nb.faceS[d ^ 1] = Math.max(nowS, nb.lastStepS);
            if (nb.rate + 1 < sec.rate) sec.rate = (byte) (nb.rate + 1);
        }
        sec.dueS = nextDue(nowS, sec.rate);
        push(sec);
        minSy = Math.min(minSy, sy);
        maxSy = Math.max(maxSy, sy);
        allocated++;
        if (service != null) {
            service.requestSection(key, 1);
            boolean seen = true;
            int step = 1 << SurfaceModel.SHIFT;
            for (int dz = step >> 1; dz < 16 && seen; dz += step)
                for (int dx = step >> 1; dx < 16 && seen; dx += step) seen = surface.observed((sec.sx << 4) + dx, (sec.sz << 4) + dz);
            if (!seen || !surface.climateKnown(sec.sx << 4, sec.sz << 4)) service.requestSurface(sec.sx, sec.sz);
        }
        return sec;
    }

    private static final int[] DX = {-1, 1, 0, 0, 0, 0}, DY = {0, 0, -1, 1, 0, 0}, DZ = {0, 0, 0, 0, -1, 1};

    private void link(HeatSection sec) {
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sections.get(Keys.section(sec.sx + DX[d], sec.sy + DY[d], sec.sz + DZ[d]));
            sec.link[d] = nb;
            if (nb != null) {
                nb.link[d ^ 1] = sec;
                nb.closed &= ~(1 << (d ^ 1));
            }
        }
    }

    private void unlink(HeatSection sec) {
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb != null) nb.link[d ^ 1] = null;
            sec.link[d] = null;
        }
        if (sec.heapSlot >= 0) remove(sec);
        if (sections.remove(sec.key) != null) {
            long column = Keys.column(sec.sx, sec.sz);
            if (columns.addTo(column, -1) == 1) columns.remove(column);
        }
        lastSection = null;
    }

    /** A fully relaxed section leaves the field; what it still held is booked. */
    private void free(HeatSection sec) {
        write(sec, false);
        budget.relaxedJ += energyJ(sec);
        unlink(sec);
        sec.region.sections.remove(Keys.sectionInRegion(sec.key));
        touch(sec.region);
        domains.release(sec.domain);
        freed++;
    }

    /** The section's surface temperatures have to be published again. */
    private void surfaced(HeatSection sec) {
        if (sec.published || sec.exposed.length == 0) return;
        sec.published = true;
        surfaced.add(sec);
    }

    /** A ground this close (K) to its background is published as "not warmed". */
    static final double VIEW_K = 0.5;

    /**
     * Writes the ground temperatures that changed since the last call into the lock-free view (the
     * caller swaps it in). Costs nothing while no section with a surface stepped.
     */
    public void publish() {
        if (surfaced.isEmpty()) return;
        for (int s = 0; s < surfaced.size(); s++) {
            HeatSection sec = surfaced.get(s);
            sec.published = false;
            if (sections.get(sec.key) == sec) write(sec, true);
        }
        surfaced.clear();
    }

    /** Writes the temperatures of a section's exposed cells into the view, or takes them out of it. */
    private void write(HeatSection sec, boolean live) {
        if (view == null) return;
        int cell = 1 << SurfaceModel.SHIFT;
        CellGrid grid = sec.domain.grid;
        int size = Math.max(cell, 1 << grid.shift), layer = grid.layer;
        for (int e = 0; e < sec.exposed.length; e++) {
            int i = sec.exposed[e], c = i % layer;
            double theta = live ? theta(sec.mat[i], sec.h[i], sec.bg[i]) : 0;
            float value = Math.abs(theta) < VIEW_K ? Float.NaN : (float) (sec.bg[i] + theta);
            int x0 = (sec.sx << 4) + ((c % grid.side) << grid.shift), z0 = (sec.sz << 4) + ((c / grid.side) << grid.shift);
            for (int dz = 0; dz < size; dz += cell) for (int dx = 0; dx < size; dx += cell) view.groundC(x0 + dx, z0 + dz, value);
        }
    }

    /** The lock-free view the ground temperatures are written to; null: none. */
    public void view(me.alex4386.typhon.core.field.FieldView view) {
        this.view = view;
    }

    private void touch(HeatLayer.Region region) {
        if (region.dirty) return;
        region.dirty = true;
        dirty.add(region);
    }

    // ---- geometry of a section: tops, assumed materials, background, exposed faces ----

    /** Reads the top of every column of cells from the surface model. Returns whether one changed. */
    private boolean tops(HeatSection sec) {
        CellGrid grid = sec.domain.grid;
        int n = grid.side, half = (1 << grid.shift) >> 1, datum = sec.domain.scale.datumY();
        boolean changed = false;
        for (int zc = 0; zc < n; zc++) {
            for (int xc = 0; xc < n; xc++) {
                int x = (sec.sx << 4) + (xc << grid.shift) + half, z = (sec.sz << 4) + (zc << grid.shift) + half;
                short top = (short) Math.clamp(surface.topY(x, z, datum), Short.MIN_VALUE, Short.MAX_VALUE);
                if (sec.top[zc * n + xc] != top) changed = true;
                sec.top[zc * n + xc] = top;
            }
        }
        return changed;
    }

    /** The tops {@link #tops(HeatSection)} gives a section of {@code domain} at section column sx, sz, into {@code out}. */
    private void tops(ScaleDomain domain, int sx, int sz, short[] out) {
        CellGrid grid = domain.grid;
        int n = grid.side, half = (1 << grid.shift) >> 1, datum = domain.scale.datumY();
        for (int zc = 0; zc < n; zc++)
            for (int xc = 0; xc < n; xc++)
                out[zc * n + xc] = (short) Math.clamp(surface.topY((sx << 4) + (xc << grid.shift) + half, (sz << 4) + (zc << grid.shift) + half, datum),
                        Short.MIN_VALUE, Short.MAX_VALUE);
    }

    /**
     * The materials of a section nobody has read: the generic crust up to the top of each column, void
     * above it and below the melt-source level. With {@code before} (the tops as they were), cells
     * that turn out to be air give what they held to the air, and cells that turn out to be rock
     * start at their background.
     */
    private void guess(HeatSection sec, short[] before) {
        CellGrid grid = sec.domain.grid;
        int layer = grid.layer, floor = bottomY.getAsInt();
        for (int j = 0; j < 16; j++) {
            int y = (sec.sy << 4) + j;
            for (int c = 0; c < layer; c++) {
                int i = j * layer + c;
                byte kind = (byte) guessed(y, sec.top[c], floor).ordinal();
                if (before != null) remat(sec, i, j, kind);
                else sec.mat[i] = kind;
            }
        }
    }

    /** The material {@link #guess} gives a cell at a height, under a column top and over the melt-source level. */
    private static BlockKind guessed(int y, int top, int floor) {
        return y > top || floor != HostWorld.UNKNOWN && y < floor ? BlockKind.AIR : BlockKind.ROCK;
    }

    /**
     * The material the field takes the cell of a block to be until a read of the world says otherwise:
     * what a section it makes there starts with ({@link #guess}), whether or not it holds one now. A
     * model that stands in for the field where it holds no section (the coarse sprint) steps that rock.
     */
    public BlockKind assumedMaterial(ScaleDomain domain, int x, int y, int z) {
        CellGrid grid = domain.grid;
        int half = (1 << grid.shift) >> 1;
        int cx = (x >> grid.shift << grid.shift) + half, cz = (z >> grid.shift << grid.shift) + half;
        int top = Math.clamp(surface.topY(cx, cz, domain.scale.datumY()), Short.MIN_VALUE, Short.MAX_VALUE);
        return guessed(y, top, bottomY.getAsInt());
    }

    /** Changes the material of one cell, keeping its temperature and booking what that does to the energy. */
    private void remat(HeatSection sec, int i, int j, byte kind) {
        byte old = sec.mat[i];
        if (old == kind) return;
        boolean wasVoid = isVoid[old], nowVoid = isVoid[kind];
        sec.mat[i] = kind;
        if (wasVoid && nowVoid) return;
        if (nowVoid) {
            // it would have been lost through the surface
            budget.lostToAirJ += sec.h[i] * sec.vol[j];
            sec.h[i] = 0;
        } else if (wasVoid) {
            sec.h[i] = 0; // rock that was not known of starts at its background
        } else if (sec.h[i] != 0) {
            double bg = sec.bg[i], t = bg + theta(old, sec.h[i], bg);
            float h = (float) (enthalpy(kind, t) - enthalpy(kind, bg));
            budget.materialJ += (h - sec.h[i]) * sec.vol[j];
            sec.h[i] = h;
        }
    }

    /**
     * Background temperature at a block height: the air temperature at the datum, colder with height
     * above it, plus the geotherm below the column's surface.
     */
    private double backgroundC(GeoScale scale, double surfC, int topY, double y) {
        double surfaceM = scale.elevationM(topY + 1);
        return surfC - SurfaceModel.LAPSE_K_PER_M * Math.max(0, surfaceM) + gradientKPerM * Math.max(0, surfaceM - scale.elevationM(y));
    }

    /** Fills the background of every cell. What each cell holds above its background stays what it is. */
    void background(HeatSection sec) {
        int layer = sec.domain.grid.layer;
        for (int j = 0; j < 16; j++) {
            double y = (sec.sy << 4) + j + 0.5;
            for (int c = 0; c < layer; c++) sec.bg[j * layer + c] = (float) backgroundC(sec.domain.scale, sec.surfC, sec.top[c], y);
        }
    }

    /** {@link #shape}'s lists before they are cut to length, kept from call to call (world thread). */
    private int[] shapeList = new int[0];
    private boolean[] shapeWet = new boolean[0];
    /** The tops of a section {@link #allocate} may make, before it is made. */
    private short[] shapeTop = new short[0];

    /** Derives what stepping needs from the materials and tops: exposed faces, the stability limit, the count of rock cells. */
    private void shape(HeatSection sec) {
        CellGrid grid = sec.domain.grid;
        int layer = grid.layer, n = grid.side, solid = 0, exposed = 0;
        if (shapeList.length < layer) {
            shapeList = new int[layer];
            shapeWet = new boolean[layer];
        }
        int[] list = shapeList;
        boolean[] wet = shapeWet;
        double dx = grid.dxM(), limit = Double.POSITIVE_INFINITY;
        int half = (1 << grid.shift) >> 1;
        for (int c = 0; c < layer; c++) {
            int top = sec.top[c], jTop = top - (sec.sy << 4);
            for (int j = 0; j < 16; j++) {
                int kind = sec.mat[j * layer + c];
                if (isVoid[kind]) continue;
                solid++;
                limit = Math.min(limit, STABILITY / (2 * kappa[kind] * (2 / (dx * dx) + 1 / (sec.dy[j] * sec.dy[j]))));
            }
            // the face to the air: the cell at the top, or the one under it where the top cell itself reads as void
            int j = -1;
            if (jTop >= 0 && jTop < 16 && !isVoid[sec.mat[jTop * layer + c]]) j = jTop;
            else if (jTop >= 1 && jTop <= 16 && !isVoid[sec.mat[(jTop - 1) * layer + c]] && (jTop == 16 || isVoid[sec.mat[jTop * layer + c]])) j = jTop - 1;
            if (j < 0) continue;
            wet[exposed] = surface.wet((sec.sx << 4) + ((c % n) << grid.shift) + half, (sec.sz << 4) + ((c / n) << grid.shift) + half);
            list[exposed++] = j * layer + c;
        }
        sec.exposed = Arrays.copyOf(list, exposed);
        sec.exposedWet = Arrays.copyOf(wet, exposed);
        sec.solid = solid;
        sec.stableS = limit;
        sec.closed = 0;
    }

    @Override
    public void surfaceChanged(int x, int z, int oldTopY, int topY) {
        mark(x >> 4, z >> 4);
    }

    @Override
    public void climateChanged(int chunkX, int chunkZ) {
        mark(chunkX, chunkZ);
    }

    /** The surface or the climate of a chunk was observed: its sections look again at the next step. */
    private void mark(int sx, int sz) {
        if (sections.isEmpty()) return;
        for (int sy = minSy; sy <= maxSy; sy++) {
            HeatSection sec = sections.get(Keys.section(sx, sy, sz));
            if (sec == null || sec.reshape) continue;
            sec.reshape = true;
            reshape.add(sec);
        }
    }

    /** Reshapes the marked sections while the budget lasts; a marked section is reshaped before it is stepped in any case. */
    private void reshape(StepBudget stepBudget) {
        while (reshapeAt < reshape.size() && !stepBudget.spent()) {
            HeatSection sec = reshape.get(reshapeAt);
            reshape.set(reshapeAt++, null);
            if (!sec.reshape) continue; // done already, before it stepped
            reshapeOne(sec);
            stepBudget.work(1 + (sec.h.length >> 6));
        }
        if (reshapeAt == reshape.size()) {
            reshape.clear();
            reshapeAt = 0;
        }
    }

    private int reshapeAt;

    private void reshapeOne(HeatSection sec) {
        {
            sec.reshape = false;
            if (sections.get(sec.key) != sec) return;
            rebased(sec);
            short[] before = sec.top.clone();
            boolean moved = tops(sec);
            double surfC = surface.climateC((sec.sx << 4) + 8, (sec.sz << 4) + 8);
            if (moved && !sec.materialVerified) guess(sec, before);
            if (moved || surfC != sec.surfC) {
                sec.surfC = surfC;
                background(sec);
            }
            write(sec, false); // the columns its surface was on may no longer be its own
            shape(sec);
            surfaced(sec);
            wake(sec, clockS);
            touch(sec.region);
        }
    }

    // ---- observations ----

    @Override
    public void blockChanged(int x, int y, int z) {
        if (sections.isEmpty()) return;
        HeatSection sec = sections.get(Keys.sectionOf(x, y, z));
        if (sec == null || !sec.materialVerified) return;
        sec.materialVerified = false; // one flag per section, however many blocks change
        if (service != null) service.requestSection(sec.key, 1);
    }

    /** A bulk read was served: each cell takes the kind of most of its blocks. */
    @Override
    public void sectionObserved(long sectionKey, byte[] kinds) {
        HeatSection sec = sections.get(sectionKey);
        if (sec == null) return;
        CellGrid grid = sec.domain.grid;
        int n = grid.side, s = grid.shift, size = 1 << s, layer = grid.layer, floor = bottomY.getAsInt();
        byte air = (byte) BlockKind.AIR.ordinal();
        for (int j = 0; j < 16; j++) {
            int y = (sec.sy << 4) + j;
            for (int zc = 0; zc < n; zc++) {
                for (int xc = 0; xc < n; xc++) {
                    byte kind;
                    if (floor != HostWorld.UNKNOWN && y < floor) {
                        kind = air;
                    } else if (s == 0) {
                        kind = kinds[j << 8 | zc << 4 | xc];
                    } else {
                        int voids = 0, best = -1, bestCount = 0, voidKind = air, voidCount = 0;
                        for (int dz = 0; dz < size; dz++) {
                            int row = j << 8 | (zc << s) + dz << 4 | xc << s;
                            for (int dx = 0; dx < size; dx++) counts[kinds[row + dx]]++;
                        }
                        for (int k = 0; k < KINDS; k++) {
                            int count = counts[k];
                            if (count == 0) continue;
                            counts[k] = 0;
                            if (isVoid[k]) {
                                voids += count;
                                if (count > voidCount) {
                                    voidCount = count;
                                    voidKind = k;
                                }
                            } else if (count > bestCount) {
                                bestCount = count;
                                best = k;
                            }
                        }
                        kind = (byte) (best < 0 || 2 * voids > size * size ? voidKind : best);
                    }
                    majority[(j * n + zc) * n + xc] = kind;
                }
            }
        }
        for (int j = 0; j < 16; j++) {
            for (int c = 0; c < layer; c++) {
                // a cell that is mostly magma keeps the magma's law: its blocks read as lava, whatever the magma is
                int law = magmaLaw.lawOf(sectionKey, j * layer + c);
                remat(sec, j * layer + c, j, law >= 0 ? (byte) law : majority[j * layer + c]);
            }
        }
        sec.materialVerified = true;
        write(sec, false);
        shape(sec);
        surfaced(sec);
        wake(sec, clockS);
        touch(sec.region);
        if (sec.solid == 0 && sec.peakC == null) free(sec);
    }

    @Override
    public void sectionUnloaded(long sectionKey) {
        // nothing: the field does not depend on loaded sections
    }

    // ---- sources ----

    public void addSource(HeatSource source) {
        sources.add(source);
        sourceJ = Arrays.copyOf(sourceJ, sources.size());
        sourceFromS = Arrays.copyOf(sourceFromS, sources.size());
        sourceFromS[sources.size() - 1] = Double.NaN;
    }

    public void removeSource(HeatSource source) {
        int i = sources.indexOf(source);
        if (i < 0) return;
        sources.remove(i);
        System.arraycopy(sourceJ, i + 1, sourceJ, i, sourceJ.length - i - 1);
        sourceJ = Arrays.copyOf(sourceJ, sources.size());
        System.arraycopy(sourceFromS, i + 1, sourceFromS, i, sourceFromS.length - i - 1);
        sourceFromS = Arrays.copyOf(sourceFromS, sources.size());
    }

    /** Joules each source has delivered since the field was made, in the order they were added. */
    public double deliveredJ(HeatSource source) {
        int i = sources.indexOf(source);
        return i < 0 ? 0 : sourceJ[i];
    }

    @Override
    public void addJ(int x, int y, int z, double joules) {
        if (joules == 0) return;
        if (!add(x, y, z, joules)) {
            budget.rejectedJ += joules;
            return;
        }
        budget.sourceJ += joules;
        if (delivering >= 0) sourceJ[delivering] += joules;
    }

    /** Heat that magma leaving the cell of a block carries out of the ground (erupted, bucketed): booked as {@code takenJ}. */
    public void takeJ(int x, int y, int z, double joules) {
        if (joules == 0) return;
        if (!add(x, y, z, -joules)) return;
        budget.takenJ += joules;
    }

    /** Heat arriving on the surface of a column (ash, bombs, pyroclastic flows of later stages). */
    public void addSurfaceHeat(int x, int z, double joules) {
        if (joules == 0) return;
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null || !add(x, surface.topY(x, z, domain.scale.datumY()), z, joules)) budget.rejectedJ += joules;
        else budget.surfaceJ += joules;
    }

    private boolean add(int x, int y, int z, double joules) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        if (sec == null) sec = allocate(Keys.sectionOf(x, y, z), domainAt.at(x, z), clockS);
        CellGrid grid;
        int i;
        if (sec == null || isVoid[sec.mat[i = (grid = sec.domain.grid).cell(x, y, z)]]) {
            // above the ground (or in a cave): the top rock cell of the column takes it
            ScaleDomain domain = sec != null ? sec.domain : domainAt.at(x, z);
            if (domain == null) return false;
            int top = sec != null ? sec.top[sec.domain.grid.column(x, z)] : surface.topY(x, z, domain.scale.datumY());
            if (top >= y) top = y - 1;
            for (int tries = 0; ; tries++, top--) {
                if (tries == 4) return false;
                sec = section(Keys.sectionOf(x, top, z));
                if (sec == null) sec = allocate(Keys.sectionOf(x, top, z), domain, clockS);
                if (sec == null) continue;
                grid = sec.domain.grid;
                if (!isVoid[sec.mat[i = grid.cell(x, top, z)]]) break;
            }
        }
        float was = sec.h[i];
        double vol = sec.vol[i / grid.layer];
        sec.h[i] = (float) (was + joules / vol);
        budget.roundedJ += joules - ((double) sec.h[i] - was) * vol;
        sec.touched = true;
        surfaced(sec);
        peak(sec, i);
        wake(sec, clockS);
        touch(sec.region);
        return true;
    }

    // ---- what the column operators of the water engine use (Hydrothermal) ----

    /** Whether a source (lava) lies on a block column and has closed the ground's face to the air there. */
    public boolean covered(int x, int z) {
        for (int s = 0; s < sources.size(); s++) if (sources.get(s).coversAny() && sources.get(s).covers(x, z)) return true;
        return false;
    }

    /** Whether the field holds a section in memory in this chunk column. */
    public boolean holdsColumn(int sectionX, int sectionZ) {
        return !columns.isEmpty() && columns.containsKey(Keys.column(sectionX, sectionZ));
    }

    /** The lowest and highest section Y the field holds in memory; lowest above highest while it holds none. */
    public int minSectionY() {
        return minSy;
    }

    public int maxSectionY() {
        return maxSy;
    }

    /** The section if it is in memory. Reads nothing. */
    HeatSection held(int sx, int sy, int sz) {
        return sections.get(Keys.section(sx, sy, sz));
    }

    /** The section if it is in memory. Reads nothing. */
    public HeatSection heldSection(long key) {
        return sections.get(key);
    }

    /** Makes the section of a chunk column exist in the geometry of the sections around it; null where no rock can be. */
    HeatSection claimNow(int sx, int sy, int sz, ScaleDomain domain) {
        HeatSection sec = section(Keys.section(sx, sy, sz));
        return sec != null ? sec : allocate(Keys.section(sx, sy, sz), domain, clockS);
    }

    boolean isVoid(int kind) {
        return isVoid[kind];
    }

    /** Heat capacity (J/m³/K), thermal resistance of half a metre (m·K/W ÷ 1 m) and solidus (°C) of a kind of rock. */
    double rhoC(int kind) {
        return rhoC[kind];
    }

    double halfR(int kind) {
        return halfR[kind];
    }

    double solidusC(int kind) {
        return solidusC[kind];
    }

    /** Departure of a cell of a section from its background (K); 0 in a void cell. */
    double thetaOf(HeatSection sec, int i) {
        float a = sec.h[i];
        return a == 0 ? 0 : theta(sec.mat[i], a, sec.bg[i]);
    }

    /**
     * Moves heat into (or out of) one rock cell of a section in memory. Books nothing but the float
     * rounding: the caller moves the same energy out of another cell, or books where it went.
     */
    void move(HeatSection sec, int i, double joules) {
        if (joules == 0) return;
        float was = sec.h[i];
        double vol = sec.vol[i / sec.domain.grid.layer];
        sec.h[i] = (float) (was + joules / vol);
        budget.roundedJ += joules - ((double) sec.h[i] - was) * vol;
        sec.touched = true;
        surfaced(sec);
        peak(sec, i);
        wake(sec, clockS);
        touch(sec.region);
    }

    private void peak(HeatSection sec, int i) {
        int kind = sec.mat[i];
        if (sec.h[i] < rhoC[kind] * (AUREOLE_C - sec.bg[i])) return;
        float t = (float) (sec.bg[i] + theta(kind, sec.h[i], sec.bg[i]));
        if (sec.peakC == null) sec.peakC = new float[sec.h.length];
        if (t > sec.peakC[i]) {
            if (sec.peakC[i] < AUREOLE_C && t >= AUREOLE_C) baked.add(sec.key); // the cell's first time past the grade
            sec.peakC[i] = t;
        }
    }

    /** Sections with a cell that passed the aureole grade for the first time since block expression last took the set. */
    public final it.unimi.dsi.fastutil.longs.LongOpenHashSet baked = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** Says which cells are magma whatever their blocks read as: such a cell keeps the law the magma gave it. */
    public interface MagmaLaw {
        /** The {@code BlockKind} ordinal of the law of a cell, or −1 where the blocks decide. */
        int lawOf(long sectionKey, int cell);
    }

    private MagmaLaw magmaLaw = (key, cell) -> -1;

    public void magmaLaw(MagmaLaw law) {
        this.magmaLaw = law;
    }

    /** Highest temperature each cell of a section reached (°C), or null while none passed the aureole grade. The array is the field's: read only. */
    public float[] peaks(HeatSection sec) {
        return sec.peakC;
    }

    // ---- reading ----

    /** Temperature of the rock cell holding a block (°C); the background where the field holds nothing or the cell is void. */
    @Override
    public double temperatureC(int x, int y, int z) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        if (sec == null) return backgroundC(x, y, z);
        int i = sec.domain.grid.cell(x, y, z), kind = sec.mat[i];
        return isVoid[kind] ? sec.bg[i] : sec.bg[i] + theta(kind, sec.h[i], sec.bg[i]);
    }

    /** The background at a block: what the field reads where nothing has heated the ground. */
    public double backgroundC(int x, int y, int z) {
        ScaleDomain domain = domainAt.at(x, z);
        if (domain == null) return surface.climateC(x, z);
        return backgroundC(domain.scale, surface.climateC(x, z), surface.topY(x, z, domain.scale.datumY()), y + 0.5);
    }

    /** Departure of a cell from its background (K); 0 where the field holds nothing; NaN in a void cell. */
    private double thetaAt(int x, int y, int z) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        if (sec == null) return 0;
        int i = sec.domain.grid.cell(x, y, z), kind = sec.mat[i];
        return isVoid[kind] ? Double.NaN : theta(kind, sec.h[i], sec.bg[i]);
    }

    /**
     * Temperature at a block (°C), interpolated between the centres of the cells around it (cells are
     * one block high, so between the four nearest of its layer). Void cells are left out.
     */
    public double interpolatedC(int x, int y, int z) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        ScaleDomain domain = sec != null ? sec.domain : domainAt.at(x, z);
        if (domain == null) return surface.climateC(x, z);
        int s = domain.grid.shift;
        double base = sec != null ? sec.bg[domain.grid.cell(x, y, z)]
                : backgroundC(domain.scale, surface.climateC(x, z), surface.topY(x, z, domain.scale.datumY()), y + 0.5);
        if (s == 0) {
            double theta = thetaAt(x, y, z);
            return base + (theta == theta ? theta : 0);
        }
        int size = 1 << s;
        double fx = (x + 0.5) / size - 0.5, fz = (z + 0.5) / size - 0.5;
        int x0 = (int) Math.floor(fx), z0 = (int) Math.floor(fz);
        double wx = fx - x0, wz = fz - z0, sum = 0, weight = 0;
        for (int k = 0; k < 4; k++) {
            double w = ((k & 1) == 0 ? 1 - wx : wx) * ((k & 2) == 0 ? 1 - wz : wz);
            if (w == 0) continue;
            double theta = thetaAt((x0 + (k & 1)) << s, y, (z0 + (k >> 1)) << s);
            if (theta != theta) continue;
            sum += w * theta;
            weight += w;
        }
        return weight > 0 ? base + sum / weight : base;
    }

    /** Highest temperature the cell holding a block reached (°C): its present temperature where no peak is kept. */
    public double peakC(int x, int y, int z) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        if (sec == null) return backgroundC(x, y, z);
        int i = sec.domain.grid.cell(x, y, z);
        double now = isVoid[sec.mat[i]] ? sec.bg[i] : sec.bg[i] + theta(sec.mat[i], sec.h[i], sec.bg[i]);
        return sec.peakC == null ? now : Math.max(now, sec.peakC[i]);
    }

    /** Temperatures of the cells of one block column from {@code yFrom} up to {@code yTo} (inclusive) into {@code out}. */
    public void profile(int x, int z, int yFrom, int yTo, double[] out) {
        for (int y = yFrom; y <= yTo; y++) out[y - yFrom] = temperatureC(x, y, z);
    }

    /** The clock a section is stepped up to (s). */
    public double steppedToS(HeatSection sec) {
        return sec.lastStepS;
    }

    /** The background of the cell of a block in a section the field holds (°C). */
    public double backgroundOf(HeatSection sec, int x, int y, int z) {
        return sec.bg[sec.domain.grid.cell(x, y, z)];
    }

    /** Material the field takes the cell of a block to be. */
    public BlockKind material(int x, int y, int z) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        return sec == null ? null : BlockKind.of(sec.mat[sec.domain.grid.cell(x, y, z)]);
    }

    /** Energy the section holds above its background (J). */
    public double energyJ(HeatSection sec) {
        double sum = 0;
        int layer = sec.domain.grid.layer;
        for (int j = 0; j < 16; j++) {
            double layerSum = 0;
            for (int i = j * layer, end = i + layer; i < end; i++) layerSum += sec.h[i]; // 0 in void cells
            sum += layerSum * sec.vol[j];
        }
        return sum;
    }

    /**
     * Energy the whole field holds above the background (J): the sections in memory, and what those
     * held that are only on disk ({@link #stored}). Walks every cell in memory: for tests and reports.
     */
    public double energyJ() {
        double sum = awayJ;
        for (HeatSection sec : sections.values()) sum += energyJ(sec);
        return sum;
    }

    // ---- what the plumbing uses: magma is cells of this field ----

    /**
     * Changes the conduction speed of a domain (a sprint of its volcano begins, changes pace or ends)
     * without a step ever spanning the change, and without stepping anything now: each section keeps
     * the pace its current step was scheduled with ({@link Paces}), steps no further than the change,
     * and takes up the new pace from there. The sections of the domain are made due at the change in
     * pieces inside the step budget ({@link #step}), so that none waits past it on a step class of the
     * old pace.
     */
    public void changeSpeed(ScaleDomain domain, Runnable change) {
        Paces p = paces(domain);
        change.run();
        p.add(clockS, domain.sprint());
        // a wake of the domain still under way does: it brings its sections to an earlier change, past which none steps either
        for (Wake w : waking) if (w.domain == domain) return;
        waking.addLast(new Wake(domain, clockS, Arrays.copyOf(heap, heapSize)));
    }

    /** Sections of a domain to be made due at a change of its pace, worked through inside the budget. */
    private static final class Wake {
        final ScaleDomain domain;
        final double atS;
        final HeatSection[] list;
        int next;

        Wake(ScaleDomain domain, double atS, HeatSection[] list) {
            this.domain = domain;
            this.atS = atS;
            this.list = list;
        }
    }

    private final java.util.ArrayDeque<Wake> waking = new java.util.ArrayDeque<>();
    private final java.util.IdentityHashMap<ScaleDomain, Paces> paces = new java.util.IdentityHashMap<>();

    private Paces paces(ScaleDomain domain) {
        return paces.computeIfAbsent(domain, Paces::new);
    }

    /** σ_κ of a section over its current step: the pace it was scheduled with. */
    private double speed(HeatSection sec) {
        return sec.paces == null ? sec.domain.conductionSpeed() : sec.domain.conductionSpeedAt(sec.paces.pace(sec.epoch));
    }

    /** σ_κ of a section's domain at a time (s). */
    private double speedAt(HeatSection sec, double tS) {
        Paces p = sec.paces;
        return p == null ? sec.domain.conductionSpeed() : sec.domain.conductionSpeedAt(p.pace(p.epochAt(tS)));
    }

    /** σ_κ a neighbour may step at soon: the faster of its own pace and its domain's newest. */
    private double speedAhead(HeatSection sec) {
        Paces p = sec.paces;
        return p == null ? sec.domain.conductionSpeed() : sec.domain.conductionSpeedAt(Math.max(p.pace(sec.epoch), p.pace(p.latest())));
    }

    /** Where the section's current pace ends (s): no step of it runs past this. */
    private static double capS(HeatSection sec) {
        return sec.paces == null ? Double.POSITIVE_INFINITY : sec.paces.endS(sec.epoch);
    }

    /** A section that has stepped up to the end of its pace takes up the next; true if it did. */
    private static boolean advance(HeatSection sec) {
        if (sec.paces == null) return false;
        boolean moved = false;
        while (sec.lastStepS >= sec.paces.endS(sec.epoch)) {
            sec.paces.enter(sec.epoch + 1);
            sec.paces.leave(sec.epoch);
            sec.epoch++;
            moved = true;
        }
        return moved;
    }

    /** After a change of pace: the step class the new pace allows, and the next step from where the section is. */
    private void rerate(HeatSection sec) {
        byte rate = rateFor(sec, Math.scalb(1.0, sec.rate));
        if (rate < sec.rate) sec.rate = rate;
        sec.dueS = Math.min(nextDue(sec.lastStepS, sec.rate), capS(sec));
    }

    /** Makes the sections of a domain due at a change of its pace, while the budget lasts. */
    private void wakeForPaces(StepBudget stepBudget) {
        while (!waking.isEmpty() && !stepBudget.spent()) {
            Wake w = waking.peekFirst();
            if (w.next >= w.list.length) {
                waking.removeFirst();
                continue;
            }
            HeatSection sec = w.list[w.next];
            w.list[w.next++] = null;
            stepBudget.work(1);
            if (sec.domain != w.domain || sec.heapSlot < 0) continue;
            if (advance(sec)) {
                rerate(sec);
                sift(sec);
            } else if (sec.lastStepS < w.atS && sec.dueS > w.atS) {
                sec.dueS = w.atS;
                sift(sec);
            }
        }
    }

    /** Temperatures of every cell of a section (°C) into {@code out}; the background in void cells. */
    public void temperatures(HeatSection sec, double[] out) {
        for (int i = 0, n = sec.h.length; i < n; i++) {
            int kind = sec.mat[i];
            out[i] = isVoid[kind] || sec.h[i] == 0 ? sec.bg[i] : sec.bg[i] + theta(kind, sec.h[i], sec.bg[i]);
        }
    }

    /** {@code BlockKind} ordinal of the material of every cell of a section, as the field takes it to be. The array is the field's: read only. */
    public byte[] materials(HeatSection sec) {
        return sec.mat;
    }

    /**
     * Makes the cell of a block a given material at the temperature it has (a cell that became
     * magma, or froze to plutonic rock). What that does to the stored energy is booked as {@code materialJ}.
     */
    public void material(int x, int y, int z, BlockKind kind) {
        HeatSection sec = section(Keys.sectionOf(x, y, z));
        if (sec == null) sec = allocate(Keys.sectionOf(x, y, z), domainAt.at(x, z), clockS);
        if (sec == null) return;
        int i = sec.domain.grid.cell(x, y, z);
        if (sec.mat[i] == kind.ordinal()) return;
        remat(sec, i, i / sec.domain.grid.layer, (byte) kind.ordinal());
        sec.touched = true;
        wake(sec, clockS);
        touch(sec.region);
    }

    /** Volumetric enthalpy of a material at a temperature (J/m³, from 0 °C), by the law the field steps its cells with. */
    public double enthalpyJPerM3(BlockKind kind, double tC) {
        return enthalpy(kind.ordinal(), tC);
    }

    /** Inverse of {@link #enthalpyJPerM3}. */
    public double temperatureOf(BlockKind kind, double hJPerM3) {
        int k = kind.ordinal();
        return PhaseModel.temperatureC(hJPerM3, rhoC[k], rho[k], solidusC[k], liquidusC[k], exponent[k]);
    }

    /** SiO2 and bound H2O (wt%) the field takes a material to have: the rock a magma assimilates. */
    public double silicaWt(int kindOrdinal) {
        return silica[kindOrdinal];
    }

    public double waterWt(int kindOrdinal) {
        return water[kindOrdinal];
    }

    public double rockSolidusC(int kindOrdinal) {
        return isVoid[kindOrdinal] ? Double.POSITIVE_INFINITY : solidusC[kindOrdinal];
    }

    // ---- stepping ----

    @Override
    public void step(double clockS, StepBudget stepBudget) {
        this.clockS = clockS;
        properties();
        // regions are read and inflated on the store's writer; those read are taken up while the budget lasts
        layer.takeRead(toLoad, regions::containsKey, this::loadLater, stepBudget);
        adoptSome(stepBudget);
        while (rebaseAt < rebase.size() && !stepBudget.spent()) {
            HeatSection sec = rebase.get(rebaseAt);
            rebase.set(rebaseAt++, null);
            if (sections.get(sec.key) == sec) rebased(sec);
            stepBudget.work(1 + (sec.h.length >> 6));
        }
        if (rebaseAt == rebase.size() && rebaseAt > 0) {
            rebase.clear();
            rebaseAt = 0;
        }
        if (!reshape.isEmpty()) reshape(stepBudget);
        if (bottom != null) cover(stepBudget);
        if (!sources.isEmpty()) {
            // each source delivers over the time since it last did, from where the last step stopped, while the budget lasts: one not
            // reached this step delivers the whole interval in a later one
            for (int n = 0, size = sources.size(); n < size && !stepBudget.spent(); n++) {
                if (deliverAt >= sources.size()) deliverAt = 0;
                int i = deliverAt++;
                double from = sourceFromS[i] == sourceFromS[i] ? sourceFromS[i] : deliveredS == deliveredS ? deliveredS : clockS;
                delivering = i;
                boolean owed = sources.get(i).owes();
                sources.get(i).deliver(from, clockS, this);
                sources.get(i).sections(this::keepAwake);
                sourceFromS[i] = clockS;
                if (owed) stepBudget.work(StepBudget.SAMPLE);
            }
            delivering = -1;
        }
        deliveredS = clockS;
        wakeForPaces(stepBudget);
        while (heapSize > 0 && heap[0].dueS <= clockS && !stepBudget.spent()) {
            HeatSection sec = heap[0];
            if (sec.reshape) {
                // a marked section never steps against a stale surface
                reshapeOne(sec);
                stepBudget.work(1 + (sec.h.length >> 6));
            }
            rebased(sec);
            if (sec.heapSlot != 0 || sec.dueS > clockS) continue; // the reshape woke or moved it
            if (advance(sec)) {
                // stepped up to a change of pace before: the step class of the new one
                rerate(sec);
                sift(sec);
                continue;
            }
            double cap = capS(sec);
            if (sec.dueS > cap) {
                // scheduled at a pace that has since changed: no further than the change
                sec.dueS = cap;
                sift(sec);
                continue;
            }
            double lag = clockS - sec.dueS, dt = sec.stepS();
            if (lag > maxLagS && lag > CATCH_UP_STEPS * dt) {
                double to = Math.max(sec.lastStepS, Math.min(cap, Math.floor(clockS / dt) * dt));
                if (sec.touched) {
                    // fed and too far behind: the time is given up, said aloud
                    skippedS += to - sec.lastStepS;
                    sec.lastStepS = to;
                    stepped(sec);
                    for (int d = 0; d < 6; d++) face(sec, d, to);
                    sec.dueS = nextDue(to, sec.rate);
                    if (advance(sec)) rerate(sec);
                    sec.dueS = Math.min(sec.dueS, capS(sec));
                    sift(sec);
                    continue;
                }
                catchUp(sec, to);
            } else {
                step(sec, sec.dueS);
            }
            stepBudget.work(1 + (sec.h.length >> 6));
            if (halo && !sec.touched && sec.maxAbsTheta < RELAXED_K && relaxed(sec)) {
                if (sec.peakC == null) {
                    free(sec);
                    continue;
                }
                settle(sec);
            }
            sec.touched = false;
            touch(sec.region);
            surfaced(sec);
            if (sec.heapSlot >= 0) sift(sec);
        }
        lagS = heapSize > 0 && heap[0].dueS < clockS ? clockS - heap[0].dueS : 0;
    }

    /**
     * A relaxed section that is kept for the peak temperatures it remembers: what it still holds is
     * booked as relaxed, so that its later steps have nothing to conduct.
     */
    private void settle(HeatSection sec) {
        if (sec.maxAbsTheta == 0) return;
        budget.relaxedJ += energyJ(sec);
        Arrays.fill(sec.h, 0);
        sec.maxAbsTheta = 0;
    }

    // ---- the footprint of the deep melt: the bottom row exists over all of it ----

    /** The discs (x, z, radius) last covered, those being covered now, and those the bottom gives this step. */
    private double[] covered = new double[0], covering;
    private final it.unimi.dsi.fastutil.doubles.DoubleArrayList footprintsNow = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();
    /** The cursor of the pass that covers {@link #covering}: the disc, and the section column within its square. */
    private int coverDisc, coverSx, coverSz;
    private long coverAllocated;

    /**
     * Makes the sections of the bottom row exist over every footprint of a melt source, within the
     * budget. Without them the held base drives only the sections something else opened, and the
     * rest of the footprint waits for heat to creep in sideways. A pass starts when the footprints
     * change; a section whose region is on disk is read first, and the pass waits for it.
     */
    private void cover(StepBudget stepBudget) {
        int floor = bottomY.getAsInt();
        if (floor == HostWorld.UNKNOWN) return;
        if (covering == null) {
            footprintsNow.clear();
            bottom.footprints((x, z, r) -> {
                footprintsNow.add(x);
                footprintsNow.add(z);
                footprintsNow.add(r);
            });
            if (Arrays.equals(covered, footprintsNow.toDoubleArray())) return;
            covering = footprintsNow.toDoubleArray();
            coverDisc = -3;
            coverSx = coverSz = Integer.MAX_VALUE;
        }
        int sy = floor >> 4;
        while (!stepBudget.spent()) {
            if (coverDisc < 0 || coverSz > (int) Math.floor((covering[coverDisc + 1] + covering[coverDisc + 2]) / 16)) {
                coverDisc += 3;
                if (coverDisc >= covering.length) {
                    covered = covering;
                    covering = null;
                    return;
                }
                coverSx = (int) Math.floor((covering[coverDisc] - covering[coverDisc + 2]) / 16);
                coverSz = (int) Math.floor((covering[coverDisc + 1] - covering[coverDisc + 2]) / 16);
                continue;
            }
            long key = Keys.section(coverSx, sy, coverSz);
            stepBudget.work(1);
            if (!sections.containsKey(key)) {
                if (onDisk(key)) return; // its region is read in a later step
                ScaleDomain domain = domainAt.at((coverSx << 4) + 8, (coverSz << 4) + 8);
                if (domain != null) stepBudget.work(domain.grid.layer >> 4);
                if (domain != null && section(key) == null && held(coverSx, coverSz, domain.grid)) {
                    HeatSection sec = allocate(key, domain, clockS);
                    if (sec != null) {
                        coverAllocated++;
                        stepBudget.work(1 + (sec.h.length >> 6));
                    }
                }
            }
            if (++coverSx > (int) Math.floor((covering[coverDisc] + covering[coverDisc + 2]) / 16)) {
                coverSx = (int) Math.floor((covering[coverDisc] - covering[coverDisc + 2]) / 16);
                coverSz++;
            }
        }
    }

    /** Whether the bottom holds the base of any cell column of a section column, at the cells' centres as {@link #step} reads them. */
    private boolean held(int sx, int sz, CellGrid grid) {
        int n = grid.side, half = (1 << grid.shift) >> 1;
        for (int c = 0; c < grid.layer; c++) {
            double t = bottom.temperatureC((sx << 4) + ((c % n) << grid.shift) + half, (sz << 4) + ((c / n) << grid.shift) + half);
            if (t == t) return true;
        }
        return false;
    }

    /** Sections the footprint passes allocated since the field was made. */
    public long coverAllocated() {
        return coverAllocated;
    }

    /** Whether a footprint pass is under way. */
    public boolean covering() {
        return covering != null;
    }

    private void keepAwake(long sectionKey) {
        HeatSection sec = section(sectionKey);
        if (sec == null) sec = allocate(sectionKey, domainAt.at((Keys.sectionX(sectionKey) << 4) + 8, (Keys.sectionZ(sectionKey) << 4) + 8), clockS);
        if (sec == null) return;
        sec.touched = true;
        wake(sec, clockS);
    }

    /** Whether no neighbour would bring the section straight back. */
    private boolean relaxed(HeatSection sec) {
        for (int d = 0; d < 6; d++) if (sec.link[d] != null && sec.link[d].maxAbsTheta >= ALLOCATE_K) return false;
        return true;
    }

    private void face(HeatSection sec, int d, double t) {
        if (sec.faceS[d] >= t) return;
        sec.faceS[d] = t;
        if (sec.link[d] != null) sec.link[d].faceS[d ^ 1] = t;
    }

    private static double nextDue(double afterS, int rate) {
        double dt = Math.scalb(1.0, rate);
        return (Math.floor(afterS / dt) + 1) * dt;
    }

    /** Makes the section due now, at the latest. */
    private void wake(HeatSection sec, double nowS) {
        if (sec.heapSlot < 0 || sec.dueS <= nowS) return;
        if (nowS <= sec.lastStepS) return; // it just stepped up to here
        sec.dueS = nowS;
        sift(sec);
    }

    /** The step class for a section whose fastest cell changes by {@code kPerS}: the accuracy rule within the stability limit of itself and its neighbours. */
    private byte rateFor(HeatSection sec, double dtAccuracy) {
        double sigma = speed(sec), dt = Math.min(dtAccuracy, sec.stableS / sigma);
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb != null) dt = Math.min(dt, nb.stableS / speedAhead(nb));
        }
        if (!(dt < Double.POSITIVE_INFINITY)) return MAX_RATE;
        return (byte) Math.clamp(Math.getExponent(dt), MIN_RATE, MAX_RATE);
    }

    /** One explicit step of a section up to {@code t1}. */
    private void step(HeatSection sec, double t1) {
        double dt = t1 - sec.lastStepS;
        if (dt < 0) dt = 0;
        CellGrid grid = sec.domain.grid;
        final int n = grid.side, layer = grid.layer, cells = sec.h.length;
        final float[] h = sec.h, bg = sec.bg;
        final byte[] mat = sec.mat;
        final double[] th = theta, e = dE, r = resist;
        double sigma = speed(sec), maxTheta = 0;
        // a step that ends where the pace changes exchanges every face, so that no face's span runs across the change
        boolean atChange = t1 >= capS(sec);
        for (int i = 0; i < cells; i++) {
            int kind = mat[i];
            e[i] = 0;
            if (isVoid[kind]) {
                th[i] = 0;
                r[i] = Double.POSITIVE_INFINITY;
                continue;
            }
            double a = h[i], d = a == 0 ? 0 : theta(kind, a, bg[i]);
            th[i] = d;
            r[i] = halfR[kind];
            if (d > maxTheta) maxTheta = d;
            else if (-d > maxTheta) maxTheta = -d;
        }
        double maxRate = 0;
        // the bottom of a melt-source footprint drives a section that holds nothing yet
        int floorY = bottomY.getAsInt();
        boolean driven = bottom != null && floorY != HostWorld.UNKNOWN && floorY >> 4 == sec.sy;
        if (dt > 0 && sigma > 0 && (maxTheta > 0 || driven)) {
            // faces inside the section: each is visited from its low cell
            double dx = grid.dxM(), k = sigma * dt, areaTop = grid.areaTopM2();
            for (int j = 0; j < 16; j++) {
                double side = grid.areaSideM2((sec.sy << 4) + j) / dx * k, up = j < 15 ? areaTop * k : 0;
                double dyj = sec.dy[j], dyUp = j < 15 ? sec.dy[j + 1] : 0;
                for (int zc = 0; zc < n; zc++) {
                    int i = (j * n + zc) * n;
                    for (int xc = 0; xc < n; xc++, i++) {
                        double ri = r[i];
                        if (ri == Double.POSITIVE_INFINITY) continue;
                        double ti = th[i];
                        if (xc + 1 < n) {
                            double q = side * (ti - th[i + 1]) / (ri + r[i + 1]);
                            e[i] -= q;
                            e[i + 1] += q;
                        }
                        if (zc + 1 < n) {
                            double q = side * (ti - th[i + n]) / (ri + r[i + n]);
                            e[i] -= q;
                            e[i + n] += q;
                        }
                        if (j < 15) {
                            double q = up * (ti - th[i + layer]) / (dyj * ri + dyUp * r[i + layer]);
                            e[i] -= q;
                            e[i + layer] += q;
                        }
                    }
                }
            }
            // the face to the air or to standing water: Robin; closed where a source lies on it and books that loss itself
            HeatSource cover = null;
            for (int s = 0; s < sources.size(); s++) if (sources.get(s).coversAny()) cover = sources.get(s);
            double lost = 0;
            for (int x = 0; x < sec.exposed.length; x++) {
                int i = sec.exposed[x], j = i / layer;
                if (th[i] == 0) continue;
                double open = cover == null ? 1 : open(sec, i - j * layer, cover);
                if (open == 0) continue;
                double g = areaTop * open / (1 / (sec.exposedWet[x] ? WATER_W_PER_M2K : AIR_W_PER_M2K) + sec.dy[j] * r[i] / sigma);
                double q = g * th[i] * dt;
                e[i] -= q;
                lost += q;
            }
            budget.lostToAirJ += lost;
            // the bottom boundary, at the melt-source level
            int floor = bottomY.getAsInt(), jb = floor - (sec.sy << 4);
            if (floor != HostWorld.UNKNOWN && jb >= 0 && jb < 16) {
                int half = (1 << grid.shift) >> 1;
                double in = 0, out = 0;
                for (int c = 0; c < layer; c++) {
                    int i = jb * layer + c;
                    if (r[i] == Double.POSITIVE_INFINITY) continue;
                    double g = areaTop * k / (sec.dy[jb] * r[i]);
                    double held = bottom == null ? Double.NaN
                            : bottom.temperatureC((sec.sx << 4) + ((c % n) << grid.shift) + half, (sec.sz << 4) + ((c / n) << grid.shift) + half);
                    if (held == held) {
                        double q = g * (held - bg[i] - th[i]);
                        e[i] += q;
                        in += q;
                        sec.touched = true; // fed by the melt: never relaxed away while it holds the base
                    } else {
                        double q = g * th[i];
                        e[i] -= q;
                        out += q;
                    }
                }
                budget.sourceConductedJ += in;
                budget.deepJ += out;
            }
            // commit
            boolean hot = false;
            double rounded = 0;
            for (int j = 0; j < 16; j++) {
                double vol = sec.vol[j], inv = 1 / vol;
                for (int i = j * layer, end = i + layer; i < end; i++) {
                    double de = e[i];
                    if (de == 0) continue;
                    int kind = mat[i];
                    double dh = de * inv;
                    float was = h[i];
                    h[i] = (float) (was + dh);
                    rounded += de - ((double) h[i] - was) * vol;
                    double change = Math.abs(dh) * invRhoC[kind];
                    if (change > maxRate) maxRate = change;
                    if (h[i] >= rhoC[kind] * (AUREOLE_C - bg[i])) hot = true;
                }
            }
            budget.roundedJ += rounded;
            if (hot || sec.peakC != null) for (int i = 0; i < cells; i++) if (!isVoid[mat[i]]) peak(sec, i);
            maxRate /= dt;
        }
        sec.maxAbsTheta = (float) maxTheta;
        sec.lastStepS = t1;
        stepped(sec);
        steps++;
        cellSteps += sec.solid;

        // faces to other sections: the slower side exchanges, over the time since the face was last exchanged
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb == null) {
                if (!halo || (sec.closed >> d & 1) != 0 || maxTheta < ALLOCATE_K || !boundaryHot(sec, d)) continue;
                nb = section(Keys.section(sec.sx + DX[d], sec.sy + DY[d], sec.sz + DZ[d])); // on disk, perhaps
                if (nb == null) nb = allocate(Keys.section(sec.sx + DX[d], sec.sy + DY[d], sec.sz + DZ[d]),
                        domainAt.at(((sec.sx + DX[d]) << 4) + 8, ((sec.sz + DZ[d]) << 4) + 8), t1);
                if (nb == null) {
                    sec.closed |= 1 << d;
                    continue;
                }
            }
            if (atChange || sec.rate > nb.rate || sec.rate == nb.rate && (d & 1) == 0) {
                double span = t1 - sec.faceS[d];
                if (span > 0) exchange(sec, nb, d, span, t1);
                sec.faceS[d] = nb.faceS[d ^ 1] = t1;
            }
        }

        // the next step, at the pace from here on
        advance(sec);
        double fastest = Math.max(maxRate, sec.faceRate);
        sec.faceRate = 0;
        byte rate = rateFor(sec, fastest > 0 ? RATE_STEPS * RATE_K / fastest : Double.POSITIVE_INFINITY);
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb != null && nb.rate + 1 < rate) rate = (byte) (nb.rate + 1);
        }
        sec.rate = rate;
        sec.dueS = Math.min(nextDue(t1, rate), capS(sec));
        for (int d = 0; d < 6; d++) {
            HeatSection nb = sec.link[d];
            if (nb == null || nb.rate <= rate + 1) continue;
            nb.rate = (byte) (rate + 1);
            double due = Math.min(nextDue(Math.max(nb.lastStepS, t1), nb.rate), capS(nb));
            if (due < nb.dueS) {
                nb.dueS = due;
                sift(nb);
            }
        }
    }

    /** Share of an exposed cell's top that no source covers. */
    private double open(HeatSection sec, int column, HeatSource cover) {
        CellGrid grid = sec.domain.grid;
        int size = 1 << grid.shift, x0 = (sec.sx << 4) + ((column % grid.side) << grid.shift), z0 = (sec.sz << 4) + ((column / grid.side) << grid.shift);
        int covered = 0;
        for (int dz = 0; dz < size; dz++) for (int dx = 0; dx < size; dx++) if (cover.covers(x0 + dx, z0 + dz)) covered++;
        return 1 - (double) covered / (size * size);
    }

    /** Whether a cell on the face towards {@code d} is far enough from its background to need the section beyond. */
    private boolean boundaryHot(HeatSection sec, int d) {
        int n = sec.domain.grid.side, layer = n * n;
        final double[] th = theta;
        switch (d >> 1) {
            case 0 -> {
                int xc = (d & 1) == 0 ? 0 : n - 1;
                for (int i = xc; i < sec.h.length; i += n) if (Math.abs(th[i]) >= ALLOCATE_K) return true;
            }
            case 1 -> {
                int from = (d & 1) == 0 ? 0 : 15 * layer;
                for (int i = from; i < from + layer; i++) if (Math.abs(th[i]) >= ALLOCATE_K) return true;
            }
            default -> {
                int zc = (d & 1) == 0 ? 0 : n - 1;
                for (int j = 0; j < 16; j++)
                    for (int i = (j * n + zc) * n, end = i + n; i < end; i++) if (Math.abs(th[i]) >= ALLOCATE_K) return true;
            }
        }
        return false;
    }

    /**
     * Exchanges heat across the face of {@code a} towards {@code d} with its neighbour {@code b} for
     * {@code span} seconds. Each side contributes its own half cell, material, conduction speed and
     * block size, so the face is defined across the datum and between two domains; where the cells of
     * the two sides differ in size, the finer side's cells are paired with the coarser cell they touch.
     */
    private void exchange(HeatSection a, HeatSection b, int d, double span, double t1) {
        CellGrid ga = a.domain.grid, gb = b.domain.grid;
        // each side at the pace its domain ran at over the span
        double mid = t1 - span / 2, sa = speedAt(a, mid), sb = speedAt(b, mid);
        if (!(sa > 0 && sb > 0)) return;
        int shift = Math.min(ga.shift, gb.shift), fine = 16 >> shift, size = 1 << shift;
        int axis = d >> 1;
        boolean high = (d & 1) != 0;
        double scaleA = ga.scale.horizontalMetresPerBlock(), scaleB = gb.scale.horizontalMetresPerBlock();
        double volumeA = ga.scale.volumeScale(), volumeB = gb.scale.volumeScale();
        double moved = 0;
        if (axis == 1) {
            int ja = high ? 15 : 0, jb = high ? 0 : 15;
            double area = size * size * Math.min(scaleA * scaleA * volumeA, scaleB * scaleB * volumeB);
            double halfA = a.dy[ja] / sa, halfB = b.dy[jb] / sb;
            for (int zf = 0; zf < fine; zf++) {
                for (int xf = 0; xf < fine; xf++) {
                    int ia = (ja * ga.side + (zf << shift >> ga.shift)) * ga.side + (xf << shift >> ga.shift);
                    int ib = (jb * gb.side + (zf << shift >> gb.shift)) * gb.side + (xf << shift >> gb.shift);
                    moved += pair(a, ia, ja, b, ib, jb, area, halfA, halfB, span);
                }
            }
        } else {
            int ca = high ? ga.side - 1 : 0, cb = high ? 0 : gb.side - 1;
            double halfA = ga.dxM() / sa, halfB = gb.dxM() / sb;
            for (int j = 0; j < 16; j++) {
                double area = size * Math.min(scaleA * a.dy[j] * volumeA, scaleB * b.dy[j] * volumeB);
                for (int f = 0; f < fine; f++) {
                    int oa = f << shift >> ga.shift, ob = f << shift >> gb.shift;
                    int ia = axis == 0 ? (j * ga.side + oa) * ga.side + ca : (j * ga.side + ca) * ga.side + oa;
                    int ib = axis == 0 ? (j * gb.side + ob) * gb.side + cb : (j * gb.side + cb) * gb.side + ob;
                    moved += pair(a, ia, j, b, ib, j, area, halfA, halfB, span);
                }
            }
        }
        if (moved != 0) touch(b.region);
    }

    /** One pair of cells across a face; returns the energy moved (J, absolute). */
    private double pair(HeatSection a, int ia, int ja, HeatSection b, int ib, int jb, double area, double halfA, double halfB,
                        double span) {
        int ka = a.mat[ia], kb = b.mat[ib];
        if (isVoid[ka] || isVoid[kb]) return 0;
        double ta = theta(ka, a.h[ia], a.bg[ia]), tb = theta(kb, b.h[ib], b.bg[ib]);
        double difference = ta - tb;
        if (difference == 0) return 0;
        double q = area / (halfA * halfR[ka] + halfB * halfR[kb]) * difference * span;
        // never past half way to equal temperatures, whatever the span
        double capA = rhoC[ka] * a.vol[ja], capB = rhoC[kb] * b.vol[jb];
        double most = 0.5 * Math.abs(difference) * capA * capB / (capA + capB);
        if (q > most) q = most;
        else if (q < -most) q = -most;
        float wasA = a.h[ia], wasB = b.h[ib];
        a.h[ia] = (float) (wasA - q / a.vol[ja]);
        b.h[ib] = (float) (wasB + q / b.vol[jb]);
        budget.roundedJ -= ((double) a.h[ia] - wasA) * a.vol[ja] + ((double) b.h[ib] - wasB) * b.vol[jb];
        double rate = Math.abs(q) / span;
        a.faceRate = Math.max(a.faceRate, rate / capA);
        b.faceRate = Math.max(b.faceRate, rate / capB);
        peak(b, ib);
        peak(a, ia);
        double tbNew = Math.abs(tb + q / capB);
        if (tbNew > b.maxAbsTheta) b.maxAbsTheta = (float) tbNew;
        return Math.abs(q);
    }

    /**
     * Brings a section that nothing feeds up to {@code to} in closed form: its departure from the
     * background decays as the slowest mode of a box the size of the run of sections it sits in,
     * θ ← θ exp(−κ π² Δt (1/Lx² + 1/Ly² + 1/Lz²)). An approximation (the heat is taken to have left,
     * and is booked as such), used only for time that would otherwise be given up.
     */
    private void catchUp(HeatSection sec, double to) {
        double dt = to - sec.lastStepS;
        if (dt > 0 && sec.solid > 0) {
            CellGrid grid = sec.domain.grid;
            double mean = 0;
            for (int i = 0; i < sec.h.length; i++) if (!isVoid[sec.mat[i]]) mean += kappa[sec.mat[i]];
            mean = mean / sec.solid * speed(sec);
            double height = 0;
            for (int j = 0; j < 16; j++) height += sec.dy[j];
            double lx = 16 * grid.scale.horizontalMetresPerBlock() * run(sec, 0), ly = height * run(sec, 2), lz = 16 * grid.scale.horizontalMetresPerBlock() * run(sec, 4);
            double factor = Math.exp(-mean * Math.PI * Math.PI * dt * (1 / (lx * lx) + 1 / (ly * ly) + 1 / (lz * lz)));
            double before = energyJ(sec);
            float max = 0;
            for (int i = 0; i < sec.h.length; i++) {
                int kind = sec.mat[i];
                if (isVoid[kind] || sec.h[i] == 0) continue;
                sec.h[i] = (float) (sec.h[i] * factor);
                max = Math.max(max, (float) Math.abs(theta(kind, sec.h[i], sec.bg[i])));
            }
            sec.maxAbsTheta = max;
            budget.catchUpJ += before - energyJ(sec);
        }
        caughtUp++;
        sec.lastStepS = to;
        stepped(sec);
        for (int d = 0; d < 6; d++) face(sec, d, to);
        sec.dueS = nextDue(to, sec.rate);
        if (advance(sec)) rerate(sec);
        sec.dueS = Math.min(sec.dueS, capS(sec));
    }

    /** Sections in a row through this one along an axis (d = 0, 2 or 4), up to eight each way. */
    private static int run(HeatSection sec, int d) {
        int n = 1;
        for (HeatSection s = sec.link[d]; s != null && n < 9; s = s.link[d]) n++;
        for (HeatSection s = sec.link[d + 1]; s != null && n < 17; s = s.link[d + 1]) n++;
        return n;
    }

    // ---- the due heap: by time, then by key so that the order is the same on every run ----

    private static boolean before(HeatSection a, HeatSection b) {
        return a.dueS < b.dueS || a.dueS == b.dueS && a.key < b.key;
    }

    private void push(HeatSection sec) {
        sec.paces = paces(sec.domain);
        sec.epoch = sec.paces.epochAt(sec.lastStepS);
        sec.paces.enter(sec.epoch);
        sec.dueS = Math.min(sec.dueS, capS(sec));
        if (heapSize == heap.length) heap = Arrays.copyOf(heap, heapSize * 2);
        sec.heapSlot = heapSize;
        heap[heapSize++] = sec;
        up(sec.heapSlot);
    }

    private void remove(HeatSection sec) {
        int slot = sec.heapSlot;
        sec.paces.leave(sec.epoch);
        HeatSection moved = heap[--heapSize];
        heap[heapSize] = null;
        sec.heapSlot = -1;
        if (moved == sec) return;
        heap[slot] = moved;
        moved.heapSlot = slot;
        sift(moved);
    }

    private void sift(HeatSection sec) {
        up(sec.heapSlot);
        down(sec.heapSlot);
    }

    private void up(int slot) {
        HeatSection sec = heap[slot];
        while (slot > 0) {
            int parent = (slot - 1) >> 1;
            if (!before(sec, heap[parent])) break;
            heap[slot] = heap[parent];
            heap[slot].heapSlot = slot;
            slot = parent;
        }
        heap[slot] = sec;
        sec.heapSlot = slot;
    }

    private void down(int slot) {
        HeatSection sec = heap[slot];
        for (int child; (child = 2 * slot + 1) < heapSize; slot = child) {
            if (child + 1 < heapSize && before(heap[child + 1], heap[child])) child++;
            if (!before(heap[child], sec)) break;
            heap[slot] = heap[child];
            heap[slot].heapSlot = slot;
        }
        heap[slot] = sec;
        sec.heapSlot = slot;
    }

    // ---- saving ----

    /**
     * The world was opened and its sections are all on disk still: what they held at the last save
     * ({@link HeatBudget#storedJ}) counts as held until each is read.
     */
    public void stored(double joules) {
        awayJ = joules;
    }

    @Override
    public void beforeSave() {
        // what the field holds is what its books say it holds (they close to the precision of double, the
        // float rounding is booked): no walk over every cell in memory at each save
        budget.storedJ = budget.expectedJ();
        for (HeatLayer.Region region : dirty) {
            region.dirty = false;
            layer.markDirty(region.key);
        }
        dirty.clear();
    }

    /** Call after the store dropped idle regions from memory: their sections leave the field until they are asked for again. */
    public void afterSave() {
        // the next use of a region misses the cache and stamps the region as used for the store
        lastSection = null;
        lastKey = Long.MIN_VALUE;
        if (regions.isEmpty()) return;
        for (var it = regions.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            if (layer.ifLoaded(entry.getLongKey()) != null) continue;
            for (HeatSection sec : entry.getValue().sections.values()) {
                if (sections.get(sec.key) != sec) continue; // never taken up: its energy is still booked as away
                awayJ += energyJ(sec);
                unlink(sec);
            }
            adopting.remove(entry.getValue());
            it.remove();
        }
    }

    boolean keep(HeatLayer.Region region) {
        if (region.toAdopt != null && !region.toAdopt.isEmpty()) return true; // still being taken up
        for (HeatSection sec : region.sections.values()) if (sec.touched || sec.stepS() <= KEEP_AWAKE_S || sec.reshape) return true;
        return false;
    }

    // ---- reports ----

    @Override
    public EngineStats stats() {
        int active = 0, quiet = 0, awaiting = 0;
        for (HeatSection sec : sections.values()) {
            if (sec.stepS() <= KEEP_AWAKE_S) active += sec.solid;
            else quiet += sec.solid;
            if (!sec.materialVerified) awaiting += sec.h.length;
        }
        return new EngineStats(0, 0, active, quiet, lagS, skippedS, 0, awaiting);
    }

    /** Section steps, cell updates, sections caught up in closed form, allocated and freed, since the field was made. */
    public long steps() {
        return steps;
    }

    public long cellSteps() {
        return cellSteps;
    }

    public long caughtUp() {
        return caughtUp;
    }

    public long allocated() {
        return allocated;
    }

    public long freed() {
        return freed;
    }

    public double clockS() {
        return clockS;
    }

    /** The time the next section is due, or +∞ when nothing is scheduled. */
    public double nextDueS() {
        return heapSize == 0 ? Double.POSITIVE_INFINITY : heap[0].dueS;
    }

}
