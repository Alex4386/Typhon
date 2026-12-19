package me.alex4386.typhon.core.express;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.field.CellGrid;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.field.PhaseModel;
import me.alex4386.typhon.core.field.RockTable;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.heat.HeatSection;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.plumbing.CavityFlow;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.Dike;
import me.alex4386.typhon.core.plumbing.MagmaCells;
import me.alex4386.typhon.core.plumbing.OreCell;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.plumbing.PlumbingWorld;
import me.alex4386.typhon.core.plumbing.Reservoir;
import me.alex4386.typhon.core.plumbing.Sheet;
import me.alex4386.typhon.core.plumbing.Sill;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * The {@code express} engine: writes the magma of a world into its blocks, and takes back what
 * players do to those blocks. The simulation is authoritative; blocks are its expression, written
 * late, within the world's block budget, and only where sections are loaded.
 *
 * <ul>
 * <li><b>Cells.</b> A cell of {@code MagmaCells} with magma fraction m shows
 * {@code round(m × blocksPerCell)} blocks: lava while it is a reservoir member, magma blocks while
 * it is mush or a wall that is melting. Magma that froze through is written once as plutonic rock of
 * its silica and is the world's from then on. Which blocks of a cell: those where the fraction
 * interpolated from the neighbouring cells is highest, with a per-block hash breaking near-ties, so
 * that a body is smooth and a melting wall speckles before it closes up.
 * <li><b>Sheets.</b> A dike, a sill, a conduit and a cavity flow are drawn as the blocks their
 * plane, axis or fill crosses, from {@code scale.sheetDisplayThickness} on. These blocks stand for
 * the sheet, not for a cell's volume.
 * <li><b>Change-driven.</b> A section is looked at when its cells changed, when a sheet crossing
 * it changed shape, or when it was observed. What it shows is kept as bit masks with the magma
 * cells ({@code shown}, {@code mush}, {@code sheet}, {@code sheetMush}); the comparison of those
 * with what the cells want is all the catching up there is. Nothing is kept for sections that are
 * not loaded.
 * <li><b>Blocks win.</b> A section is closed to expression until a bulk read of it was served. A
 * drawn block that is no longer there took its share of magma and heat with it; water beside
 * drawn lava is boiled off; air beside drawn lava of a body under pressure is a {@link Breach}.
 * </ul>
 *
 * Runs last in a tick and never touches the world: it reads through {@link #sectionObserved} and
 * writes through the world's {@link BlockWriter} (class {@code MAGMA}, and {@code ALTER} for the
 * aureole). Used under the world lock.
 */
public final class BlockExpression implements Engine {
    /** How far (blocks) from a changed block a body is looked for behind rock: the thin-wall probe. Flagged in the design's table. */
    public static final int WALL_PROBE = 4;
    /** Weight of the per-block hash against the interpolated fraction when a cell's blocks are ranked. */
    static final double JITTER = 0.05;
    private static final double WATER_DENSITY = 1000, WATER_HEAT_CAPACITY = 4186, VAPORISATION_J_PER_KG = 2.26e6;
    private static final BlockKind[] KINDS = BlockKind.values();
    private static final int LAVA = BlockKind.LAVA.ordinal(), CRUST = BlockKind.MOLTEN_CRUST.ordinal(), AIR = BlockKind.AIR.ordinal(),
            WATER = BlockKind.WATER.ordinal(), OTHER = BlockKind.OTHER.ordinal();
    private static final boolean[] NATURAL = new boolean[KINDS.length];
    /** Ore, magmatic or the world's own: not taken for booked ore. */
    private static final boolean[] ORE_KIND = new boolean[KINDS.length];
    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DY = {0, 0, 1, -1, 0, 0}, DZ = {0, 0, 0, 0, 1, -1};

    static {
        for (BlockKind kind : KINDS)
            NATURAL[kind.ordinal()] = HostWorld.ground(kind) && kind != BlockKind.ICE && kind != BlockKind.SNOW;
        for (BlockKind kind : KINDS) ORE_KIND[kind.ordinal()] = kind == BlockKind.ORE || OreTable.ore(kind);
    }

    /** What expression keeps of one 16³ section while the world runs. Nothing of it is saved. */
    private static final class Open {
        final long key;
        final int sx, sy, sz;
        /** The magma cells of the section, where the masks are kept; null where it has none. */
        MagmaCells.Section magma;
        /** Masks of a section without magma cells (a cavity flow in open air), and what its sheet blocks freeze to (as {@link MagmaCells.Section#sheetSilica}). */
        long[] sheet, sheetMush;
        float[] sheetSilica;
        byte[] sheetGrain, sheetAxis;
        /** Observed since it loaded: {@link #kinds} is what its blocks are. */
        boolean open, requested, wanted, queued, nearBody;
        /** Something was drawn in it: its six neighbours are {@link #nearBody} too. */
        boolean ringed;
        /** Counted in {@link #drawnChunks}: something is drawn in it, or is being. */
        boolean counted;
        byte[] kinds;
        int voids, inFlight;
        final long[] pendingSheet = new long[64];
        LongArrayList probes;

        Open(long key) {
            this.key = key;
            sx = Keys.sectionX(key);
            sy = Keys.sectionY(key);
            sz = Keys.sectionZ(key);
        }
    }

    private static final int DIKE = 0, SILL = 1, CONDUIT = 2, FLOW = 3;

    /** A dike, sill, conduit or cavity flow as it was last drawn. */
    private static final class Item {
        Object ref;
        Plumbing plumbing;
        int kind;
        boolean drawn, mush, seen;
        long sig;
        int x0, y0, z0, x1, y1, z1;
        // raster parameters, in blocks
        double ax, az, bx, bz, cos, sin, from, extent, radius;
        int ya, yb;
        /** The sections it is drawn in as last rastered (those its blocks fall in, not its bounding box); null while not drawn. */
        LongOpenHashSet footprint;
        /** The shape it takes once its footprint is built ({@link #reshaping}); null while none is being built. */
        Item next;
        /** How far the build of this (next) shape's footprint got: boxes are walked layer, row, section; dikes level and sub-step. */
        long cursor;

        void raster(Item from) {
            ax = from.ax;
            az = from.az;
            bx = from.bx;
            bz = from.bz;
            cos = from.cos;
            sin = from.sin;
            this.from = from.from;
            extent = from.extent;
            radius = from.radius;
            ya = from.ya;
            yb = from.yb;
        }
    }

    /** A footprint whose sections are wanted again, a budget's worth at a time; keys in {@code skip} are passed over. */
    private record Wanting(it.unimi.dsi.fastutil.longs.LongIterator keys, LongOpenHashSet skip) {}

    private final PlumbingWorld plumbing;
    private final MagmaCells cells;
    private final HeatField heat;
    private final SurfaceModel surface;
    private final WorldService service;
    private final BlockWriter writer;
    private final FieldView view;
    private final SettingsLayer settings;

    private final Long2ObjectOpenHashMap<Open> sections = new Long2ObjectOpenHashMap<>();
    private final ArrayList<Open> queue = new ArrayList<>();
    private final IdentityHashMap<Object, Item> items = new IdentityHashMap<>();
    private final ArrayList<Item> drawn = new ArrayList<>();
    /** Items whose new shape waits for its footprint, built within the budget; the old one is drawn meanwhile. */
    private final ArrayList<Item> reshaping = new ArrayList<>();
    /** Footprints left or taken, whose sections are wanted again within the budget. */
    private final java.util.ArrayDeque<Wanting> wanting = new java.util.ArrayDeque<>();
    /** Where {@link #item} works out a shape before it is compared with the drawn one. */
    private final Item scratch = new Item();
    private final ArrayList<Breach> breaches = new ArrayList<>();
    private final Long2ObjectOpenHashMap<Breach> fills = new Long2ObjectOpenHashMap<>();
    /** Water blocks being boiled off, by the lava block that does it. */
    private final Long2LongOpenHashMap dry = new Long2LongOpenHashMap();
    /** Sections with something drawn, by chunk column: a column with none is not in it. */
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap drawnChunks = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    /** Where water was boiled off since a host last took the list ({@link CavityFlow#pack}): a steam effect each. */
    public final LongArrayList steam = new LongArrayList();
    /** Since the engine was made: drawn blocks found gone, water blocks boiled off, wall checks run, septa broken, flank breakouts. */
    public long blocksGone, waterBoiled, wallChecks, wallsBroken, breakouts;
    /** Heat taken from the field by removed blocks and boiled water (J). */
    public double removedJ, boiledJ;

    private double clockS = Double.NaN;
    private boolean booted, breachOn = true, starved;
    private int written, awaiting, sortTick;
    private int viewers;
    private int[] viewerX = new int[0], viewerZ = new int[0];

    // scratch of a pass
    private final long[] wantSheet = new long[64], wantMush = new long[64], contacted = new long[64];
    private final short[] owner = new short[4096];
    private final ArrayList<Item> owners = new ArrayList<>();
    private int[] cand = new int[16];
    private double[] score = new double[16];
    private final double[] feed = new double[5];
    private Plumbing sourcePlumbing;
    private int sourceKind, sourceId;

    public BlockExpression(PlumbingWorld plumbing, SurfaceModel surface, WorldService service, BlockWriter writer, FieldView view,
                           SettingsLayer settings) {
        this.plumbing = plumbing;
        this.cells = plumbing.cells;
        this.heat = plumbing.heat;
        this.surface = surface;
        this.service = service;
        this.writer = writer;
        this.view = view;
        this.settings = settings;
        writer.receipt(BlockWriter.MAGMA, this::receipt);
        dry.defaultReturnValue(Long.MIN_VALUE);
    }

    @Override
    public String id() {
        return "express";
    }

    /** Where players are (blocks): sections nearest to one are written first. Positions only; the arrays are copied. */
    public void viewers(int n, int[] xs, int[] zs) {
        if (viewerX.length < n) {
            viewerX = new int[n];
            viewerZ = new int[n];
        }
        System.arraycopy(xs, 0, viewerX, 0, n);
        System.arraycopy(zs, 0, viewerZ, 0, n);
        viewers = n;
    }

    // ---- bits ----

    private static boolean get(long[] bits, int i) {
        return bits != null && (bits[i >> 6] & 1L << i) != 0;
    }

    private static void set(long[] bits, int i) {
        bits[i >> 6] |= 1L << i;
    }

    private static void clear(long[] bits, int i) {
        if (bits != null) bits[i >> 6] &= ~(1L << i);
    }

    private static boolean any(long[] bits) {
        if (bits != null) for (long b : bits) if (b != 0) return true;
        return false;
    }

    private long[] sheetBits(Open o, boolean create) {
        if (o.magma != null) {
            if (o.magma.sheet == null && create) o.magma.sheet = new long[64];
            return o.magma.sheet;
        }
        if (o.sheet == null && create) o.sheet = new long[64];
        return o.sheet;
    }

    private long[] sheetMushBits(Open o, boolean create) {
        if (o.magma != null) {
            if (o.magma.sheetMush == null && create) o.magma.sheetMush = new long[64];
            return o.magma.sheetMush;
        }
        if (o.sheetMush == null && create) o.sheetMush = new long[64];
        return o.sheetMush;
    }

    /** Whether the block is one expression drew as lava and believes is still there. */
    public boolean holds(int x, int y, int z) {
        Open o = sections.get(Keys.sectionOf(x, y, z));
        if (o == null) return false;
        int i = Keys.local(x, y, z);
        if (o.magma != null && get(o.magma.shown, i) && !get(o.magma.mush, i)) return true;
        return get(sheetBits(o, false), i) && !get(sheetMushBits(o, false), i);
    }

    /** Whether the block is one expression drew, as lava or as a magma block. */
    public boolean shown(int x, int y, int z) {
        Open o = sections.get(Keys.sectionOf(x, y, z));
        if (o == null) return false;
        int i = Keys.local(x, y, z);
        return o.magma != null && get(o.magma.shown, i) || get(sheetBits(o, false), i);
    }

    /** Whether expression has drawn anything in a chunk column: lava there is the simulation's, not a cave's. */
    public boolean draws(int chunkX, int chunkZ) {
        return drawnChunks.containsKey(Keys.column(chunkX, chunkZ));
    }

    /** Publishes the lava expression holds in a section. */
    private void publish(Open o) {
        if (view == null) return;
        long[] shown = o.magma == null ? null : o.magma.shown, mush = o.magma == null ? null : o.magma.mush;
        long[] sheet = sheetBits(o, false), sheetMush = sheetMushBits(o, false);
        if (shown == null && sheet == null) {
            view.hold(FieldView.HOLD_EXPRESS, o.key, null);
            return;
        }
        long[] bits = new long[64];
        for (int w = 0; w < 64; w++) {
            long b = 0;
            if (shown != null) b |= mush == null ? shown[w] : shown[w] & ~mush[w];
            if (sheet != null) b |= sheetMush == null ? sheet[w] : sheet[w] & ~sheetMush[w];
            bits[w] = b;
        }
        view.hold(FieldView.HOLD_EXPRESS, o.key, bits);
    }

    // ---- sections ----

    private Open open(long key) {
        Open o = sections.get(key);
        if (o == null) sections.put(key, o = new Open(key));
        return o;
    }

    private void bind(Open o, MagmaCells.Section sec) {
        if (o.magma == sec || sec == null) return;
        o.magma = sec;
        if (o.sheet != null) {
            if (sec.sheet == null) sec.sheet = o.sheet;
            else for (int w = 0; w < 64; w++) sec.sheet[w] |= o.sheet[w];
            o.sheet = null;
        }
        if (o.sheetMush != null) {
            if (sec.sheetMush == null) sec.sheetMush = o.sheetMush;
            else for (int w = 0; w < 64; w++) sec.sheetMush[w] |= o.sheetMush[w];
            o.sheetMush = null;
        }
    }

    /** The section has something to compare: it is looked at once it is open, and a bulk read is asked for if it is not. */
    private void want(Open o) {
        o.wanted = true;
        if (o.open) {
            if (!o.queued) {
                o.queued = true;
                queue.add(o);
            }
        } else if (!o.requested && service != null) {
            o.requested = true;
            service.requestSection(o.key, 1); // what expression draws in comes before the walk that looks for caves
        }
    }

    /** A drawn block makes its section and the six around it places where a changed block is checked against the body. */
    private void near(Open o) {
        if (!o.counted) {
            o.counted = true;
            drawnChunks.addTo(Keys.column(o.sx, o.sz), 1);
        }
        // a section can be near the body before anything is drawn in it (beside a drawn one): its own
        // neighbours are marked once it draws, whichever of the two drew first
        if (o.ringed) return;
        o.ringed = true;
        o.nearBody = true;
        for (int d = 0; d < 6; d++) {
            Open n = open(Keys.section(o.sx + DX[d], o.sy + DY[d], o.sz + DZ[d]));
            if (n.nearBody) continue;
            n.nearBody = true;
            // what is beside the body has to be known: a cave there is where it breaches
            if (!n.open && !n.requested && service != null) {
                n.requested = true;
                service.requestSection(n.key, 0);
            }
        }
    }

    private void boot() {
        booted = true;
        for (MagmaCells.Section sec : cells.sections()) {
            Open o = open(sec.key);
            bind(o, sec);
            if (any(sec.shown) || any(sec.sheet)) {
                near(o);
                publish(o);
            }
            want(o);
        }
        for (Plumbing p : plumbing.volcanoes()) {
            for (CavityFlow f : p.flows()) {
                for (int i = 0; i < f.blocks.size(); i++) {
                    long b = f.blocks.getLong(i);
                    int x = CavityFlow.x(b), y = CavityFlow.y(b), z = CavityFlow.z(b);
                    Open o = open(Keys.sectionOf(x, y, z));
                    if (o.magma == null) bind(o, cells.section(o.key));
                    long[] sheet = sheetBits(o, true);
                    if (!get(sheet, Keys.local(x, y, z))) {
                        set(sheet, Keys.local(x, y, z));
                        publish(o);
                    }
                    near(o);
                    want(o);
                }
            }
        }
    }

    // ---- the engine ----

    @Override
    public void step(double clockS, StepBudget budget) {
        double dt = this.clockS == this.clockS ? Math.max(0, clockS - this.clockS) : 0;
        this.clockS = clockS;
        if (!booted) boot();
        breachOn = settings.get(Settings.EFFECTS_BREACH) != 0;
        // the sections that changed and the heat sections that baked are worked off while the budget
        // lasts (at least one of each); the rest wait, still flagged, for the next step
        if (!cells.changed.isEmpty()) {
            int i = 0;
            do {
                MagmaCells.Section sec = cells.changed.get(i++);
                sec.expressDirty = false;
                Open o = open(sec.key);
                bind(o, sec);
                want(o);
                budget.work(8);
            } while (i < cells.changed.size() && !budget.spent());
            if (i == cells.changed.size()) cells.changed.clear();
            else cells.changed.subList(0, i).clear();
        }
        if (!heat.baked.isEmpty()) {
            var it = heat.baked.iterator();
            do {
                long key = it.nextLong();
                it.remove();
                if (bakeDue(key)) budget.work(64);
            } while (it.hasNext() && !budget.spent());
        }
        items();
        reshape(budget);
        process(budget);
        if (breachOn && !breaches.isEmpty()) breaches(dt);
    }

    /** Flags the cells of a heat section that passed the aureole grade and were not baked yet. */
    /** Flags the cells of a baked heat section that are due to bake; false when there was nothing to scan. */
    private boolean bakeDue(long key) {
        HeatSection hs = heat.section(key);
        float[] peaks = hs == null ? null : heat.peaks(hs);
        if (peaks == null) return false;
        MagmaCells.Section sec = cells.sectionFor(Keys.sectionX(key) << 4, Keys.sectionY(key) << 4, Keys.sectionZ(key) << 4);
        if (sec == null || sec.flags.length != peaks.length) return false;
        boolean any = false;
        for (int i = 0; i < peaks.length; i++) {
            if (peaks[i] < HeatField.AUREOLE_C || (sec.flags[i] & (MagmaCells.BAKE_DUE | MagmaCells.BAKED)) != 0) continue;
            sec.flags[i] |= MagmaCells.BAKE_DUE;
            any = true;
        }
        if (any) cells.touch(sec);
        return true;
    }

    // ---- sheets: what is drawn of dikes, sills, conduits and cavity flows ----

    private void items() {
        for (Item item : drawn) item.seen = false;
        java.util.List<Plumbing> volcanoes = plumbing.volcanoes();
        for (int v = 0; v < volcanoes.size(); v++) {
            Plumbing p = volcanoes.get(v);
            ScaleDomain domain = p.domain();
            if (domain == null) continue;
            double display = p.settings().get(Settings.SCALE_SHEET_DISPLAY_THICKNESS);
            for (Dike d : p.dikes()) item(d, p, DIKE, domain, display);
            for (Sill s : p.sills()) item(s, p, SILL, domain, display);
            for (ConduitState c : p.conduits()) item(c, p, CONDUIT, domain, display);
            for (CavityFlow f : p.flows()) item(f, p, FLOW, domain, display);
        }
        for (int i = drawn.size() - 1; i >= 0; i--) {
            Item item = drawn.get(i);
            if (item.seen) continue;
            // gone: what it drew turns to rock where it was
            if (item.footprint != null) wanting.add(new Wanting(item.footprint.iterator(), null));
            if (item.next != null) reshaping.remove(item);
            items.remove(item.ref);
            drawn.remove(i);
        }
    }

    private void item(Object ref, Plumbing p, int kind, ScaleDomain domain, double displayM) {
        Item item = items.get(ref);
        if (item == null) {
            item = new Item();
            item.ref = ref;
            item.plumbing = p;
            item.kind = kind;
            items.put(ref, item);
            drawn.add(item);
        }
        item.seen = true;
        Item g = scratch;
        double block = domain.scale.horizontalMetresPerBlock();
        boolean show, mush;
        long sig;
        int x0, y0, z0, x1, y1, z1;
        switch (kind) {
            case DIKE -> {
                Dike d = (Dike) ref;
                show = d.volumeM3 > 0 && Math.max(d.openingM, d.thicknessM()) >= displayM;
                mush = !p.flows(d);
                g.ya = (int) Math.floor(domain.scale.yAtElevation(d.baseM));
                g.yb = Math.max(g.ya, (int) Math.ceil(domain.scale.yAtElevation(d.tipM)) - 1);
                g.ax = d.baseX;
                g.az = d.baseZ;
                g.bx = d.tipX;
                g.bz = d.tipZ;
                g.cos = Math.cos(d.strikeRad);
                g.sin = Math.sin(d.strikeRad);
                g.from = -d.breadthM / 2 / block;
                g.extent = (d.breadthM + d.lateralM) / block;
                double ex = Math.abs(g.cos) * (Math.abs(g.from) + g.extent) + 1, ez = Math.abs(g.sin) * (Math.abs(g.from) + g.extent) + 1;
                x0 = (int) Math.floor(Math.min(g.ax, g.bx) - ex);
                x1 = (int) Math.ceil(Math.max(g.ax, g.bx) + ex);
                z0 = (int) Math.floor(Math.min(g.az, g.bz) - ez);
                z1 = (int) Math.ceil(Math.max(g.az, g.bz) + ez);
                y0 = g.ya;
                y1 = g.yb;
                sig = 31L * (31L * (31L * (31L * Math.round(g.ax * 2) + Math.round(g.az * 2)) + Math.round(g.bx * 2)) + Math.round(g.bz * 2))
                        + 7L * Math.round(g.extent * 2) + 13L * Math.round(g.from * 2) + 1009L * g.ya + 9176L * g.yb + Math.round(d.strikeRad * 4096);
            }
            case SILL -> {
                Sill s = (Sill) ref;
                show = s.volumeM3 > 0 && s.thicknessM() >= displayM;
                mush = !p.flows(s);
                g.ax = s.x;
                g.az = s.z;
                g.radius = s.radiusM / block;
                g.ya = g.yb = (int) Math.floor(domain.scale.yAtElevation(s.elevationM));
                x0 = (int) Math.floor(s.x - g.radius);
                x1 = (int) Math.ceil(s.x + g.radius);
                z0 = (int) Math.floor(s.z - g.radius);
                z1 = (int) Math.ceil(s.z + g.radius);
                y0 = y1 = g.ya;
                sig = 31L * (31L * (31L * (long) Math.floor(s.x) + (long) Math.floor(s.z)) + (long) Math.floor(g.radius)) + g.ya;
            }
            case CONDUIT -> {
                ConduitState c = (ConduitState) ref;
                show = !c.closed && 2 * c.radiusM >= displayM;
                mush = !c.system.erupting;
                g.ax = c.ventX;
                g.az = c.ventZ;
                g.radius = c.radiusM / block;
                g.yb = c.ventY;
                g.ya = Math.max(plumbing.floorY(), (int) Math.floor(domain.scale.yAtElevation(domain.scale.elevationM(c.ventY + 1) - c.lengthM)));
                int r = (int) Math.floor(g.radius);
                x0 = c.ventX - r;
                x1 = c.ventX + r;
                z0 = c.ventZ - r;
                z1 = c.ventZ + r;
                y0 = g.ya;
                y1 = g.yb;
                sig = 31L * (31L * (31L * c.ventX + c.ventZ) + g.ya) + g.yb + 977L * r;
            }
            default -> {
                CavityFlow f = (CavityFlow) ref;
                show = !f.blocks.isEmpty();
                mush = !p.flows(f);
                x0 = y0 = z0 = Integer.MAX_VALUE;
                x1 = y1 = z1 = Integer.MIN_VALUE;
                for (int i = 0; i < f.blocks.size(); i++) {
                    long b = f.blocks.getLong(i);
                    x0 = Math.min(x0, CavityFlow.x(b));
                    x1 = Math.max(x1, CavityFlow.x(b));
                    y0 = Math.min(y0, CavityFlow.y(b));
                    y1 = Math.max(y1, CavityFlow.y(b));
                    z0 = Math.min(z0, CavityFlow.z(b));
                    z1 = Math.max(z1, CavityFlow.z(b));
                }
                sig = f.blocks.size();
            }
        }
        sig = sig * 4 + (show ? 2 : 0) + (mush ? 1 : 0);
        if (item.next != null) return; // the shape being built is taken first; this one is compared after
        if (sig == item.sig && show == item.drawn) {
            item.raster(g);
            return;
        }
        // the sections it was drawn in and those it is drawn in now compare again, once the new
        // footprint is built: until then the old shape stays drawn
        Item next = new Item();
        next.kind = kind;
        next.raster(g);
        next.sig = sig;
        next.drawn = show;
        next.mush = mush;
        next.x0 = x0;
        next.y0 = y0;
        next.z0 = z0;
        next.x1 = x1;
        next.y1 = y1;
        next.z1 = z1;
        next.footprint = show ? new LongOpenHashSet() : null;
        item.next = next;
        reshaping.add(item);
    }

    /**
     * Builds the footprints of reshaped items and wants the sections they left or took, while the
     * budget lasts (at least one step of each). An item takes its new shape only when its footprint
     * is complete, so a half-built footprint is never drawn.
     */
    private void reshape(StepBudget budget) {
        boolean first = true;
        while (!reshaping.isEmpty() && (first || !budget.spent())) {
            first = false;
            Item item = reshaping.get(0);
            Item next = item.next;
            if (next.footprint != null && !build(next, budget)) return;
            reshaping.remove(0);
            item.next = null;
            LongOpenHashSet was = item.footprint;
            item.sig = next.sig;
            item.drawn = next.drawn;
            item.mush = next.mush;
            item.x0 = next.x0;
            item.y0 = next.y0;
            item.z0 = next.z0;
            item.x1 = next.x1;
            item.y1 = next.y1;
            item.z1 = next.z1;
            item.raster(next);
            item.footprint = next.footprint;
            if (was != null) wanting.add(new Wanting(was.iterator(), null));
            if (item.footprint != null) wanting.add(new Wanting(item.footprint.iterator(), was));
        }
        first = true;
        while (!wanting.isEmpty() && (first || !budget.spent())) {
            first = false;
            Wanting w = wanting.peek();
            for (int n = 0; n < 64 && w.keys.hasNext(); n++) {
                long key = w.keys.nextLong();
                if (w.skip != null && w.skip.contains(key)) continue;
                want(open(key));
                budget.work(1);
            }
            if (!w.keys.hasNext()) wanting.poll();
        }
    }

    /**
     * Adds to an item's footprint the sections its blocks fall in, from its cursor while the budget
     * lasts (at least one row); true once complete. A dike's blade is walked level by level as {@link
     * #raster} draws it, each level's segment through the 16-block grid, so a slanted blade wants
     * the sections it crosses and not its whole bounding box.
     */
    private static boolean build(Item item, StepBudget budget) {
        LongOpenHashSet keys = item.footprint;
        if (item.x0 > item.x1) return true;
        if (item.kind != DIKE) {
            int sx0 = item.x0 >> 4, sz0 = item.z0 >> 4, sy0 = item.y0 >> 4;
            int nx = (item.x1 >> 4) - sx0 + 1, nz = (item.z1 >> 4) - sz0 + 1, ny = (item.y1 >> 4) - sy0 + 1;
            long rows = (long) ny * nz;
            do {
                if (item.cursor >= rows) return true;
                int sy = sy0 + (int) (item.cursor / nz), sz = sz0 + (int) (item.cursor % nz);
                for (int i = 0; i < nx; i++) keys.add(Keys.section(sx0 + i, sy, sz));
                item.cursor++;
                budget.work(1 + (nx >> 4));
            } while (!budget.spent());
            return item.cursor >= rows;
        }
        int span = item.yb - item.ya;
        double lean = span == 0 ? 0 : Math.max(Math.abs(item.bx - item.ax), Math.abs(item.bz - item.az)) / span;
        int sub = Math.max(1, (int) Math.ceil(lean));
        long steps = (long) (span + 1) * sub;
        double s0 = item.from, s1 = item.from + item.extent;
        do {
            if (item.cursor >= steps) return true;
            int y = item.ya + (int) (item.cursor / sub), k = (int) (item.cursor % sub);
            double f = span == 0 ? 0 : Math.min(1, (y - item.ya + (double) k / sub) / span);
            double cx = item.ax + (item.bx - item.ax) * f, cz = item.az + (item.bz - item.az) * f;
            segment(cx + s0 * item.cos, cz + s0 * item.sin, cx + s1 * item.cos, cz + s1 * item.sin, y >> 4, keys);
            item.cursor++;
            budget.work(1);
        } while (!budget.spent());
        return item.cursor >= steps;
    }

    /** Adds the sections of layer {@code sy} a horizontal segment passes through (a grid walk over 16-block cells). */
    static void segment(double x0, double z0, double x1, double z1, int sy, LongOpenHashSet keys) {
        int cx = (int) Math.floor(x0) >> 4, cz = (int) Math.floor(z0) >> 4;
        int ex = (int) Math.floor(x1) >> 4, ez = (int) Math.floor(z1) >> 4;
        keys.add(Keys.section(cx, sy, cz));
        double dx = x1 - x0, dz = z1 - z0;
        int stepX = dx > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        double tx = dx == 0 ? Double.POSITIVE_INFINITY : ((stepX > 0 ? (cx + 1) * 16 : cx * 16) - x0) / dx;
        double tz = dz == 0 ? Double.POSITIVE_INFINITY : ((stepZ > 0 ? (cz + 1) * 16 : cz * 16) - z0) / dz;
        double ddx = dx == 0 ? Double.POSITIVE_INFINITY : 16 / Math.abs(dx), ddz = dz == 0 ? Double.POSITIVE_INFINITY : 16 / Math.abs(dz);
        for (int guard = Math.abs(ex - cx) + Math.abs(ez - cz) + 2; (cx != ex || cz != ez) && guard > 0; guard--) {
            if (tx < tz) {
                cx += stepX;
                tx += ddx;
            } else {
                cz += stepZ;
                tz += ddz;
            }
            keys.add(Keys.section(cx, sy, cz));
        }
    }

    private interface BlockVisitor {
        void block(int local);
    }

    /** The blocks of one section an item is drawn as. */
    private void raster(Item item, Open o, BlockVisitor visitor) {
        int bx = o.sx << 4, by = o.sy << 4, bz = o.sz << 4;
        if (!item.drawn || item.x1 < bx || item.x0 > bx + 15 || item.y1 < by || item.y0 > by + 15 || item.z1 < bz || item.z0 > bz + 15) return;
        if (item.footprint != null && !item.footprint.contains(o.key)) return; // in its box, but its blade misses the section
        switch (item.kind) {
            case DIKE -> {
                int span = item.yb - item.ya;
                // a leaning blade moves sideways by more than a block per level: the levels between are filled in
                double lean = span == 0 ? 0 : Math.max(Math.abs(item.bx - item.ax), Math.abs(item.bz - item.az)) / span;
                int sub = Math.max(1, (int) Math.ceil(lean)), along = Math.max(1, (int) Math.ceil(item.extent * 2));
                for (int y = Math.max(item.ya, by); y <= Math.min(item.yb, by + 15); y++) {
                    for (int k = 0; k < sub; k++) {
                        double f = span == 0 ? 0 : Math.min(1, (y - item.ya + (double) k / sub) / span);
                        double cx = item.ax + (item.bx - item.ax) * f, cz = item.az + (item.bz - item.az) * f;
                        for (int a = 0; a <= along; a++) {
                            double s = item.from + item.extent * a / along;
                            int x = (int) Math.floor(cx + s * item.cos), z = (int) Math.floor(cz + s * item.sin);
                            if (x >> 4 == o.sx && z >> 4 == o.sz) visitor.block(Keys.local(x, y, z));
                        }
                    }
                }
            }
            case SILL, CONDUIT -> {
                double r2 = item.radius * item.radius;
                int cx = (int) Math.floor(item.ax), cz = (int) Math.floor(item.az);
                for (int y = Math.max(item.ya, by); y <= Math.min(item.yb, by + 15); y++) {
                    for (int z = Math.max(item.z0, bz); z <= Math.min(item.z1, bz + 15); z++) {
                        for (int x = Math.max(item.x0, bx); x <= Math.min(item.x1, bx + 15); x++) {
                            double dx = item.kind == SILL ? x + 0.5 - item.ax : x - cx, dz = item.kind == SILL ? z + 0.5 - item.az : z - cz;
                            if (dx * dx + dz * dz <= r2 || x == cx && z == cz) visitor.block(Keys.local(x, y, z));
                        }
                    }
                }
            }
            default -> {
                CavityFlow f = (CavityFlow) item.ref;
                for (int i = 0; i < f.blocks.size(); i++) {
                    long b = f.blocks.getLong(i);
                    int x = CavityFlow.x(b), y = CavityFlow.y(b), z = CavityFlow.z(b);
                    if (x >> 4 == o.sx && y >> 4 == o.sy && z >> 4 == o.sz) visitor.block(Keys.local(x, y, z));
                }
            }
        }
    }

    /** Fills the scratch masks with what the sheets crossing a section want drawn, and who wants each block. */
    private void rasterSheets(Open o) {
        Arrays.fill(wantSheet, 0);
        Arrays.fill(wantMush, 0);
        owners.clear();
        for (int i = 0; i < drawn.size(); i++) {
            Item item = drawn.get(i);
            int before = owners.size();
            short id = (short) (before + 1);
            boolean[] hit = {false};
            raster(item, o, local -> {
                set(wantSheet, local);
                if (item.mush) set(wantMush, local);
                else clear(wantMush, local);
                owner[local] = id;
                hit[0] = true;
            });
            if (hit[0]) owners.add(item);
        }
    }

    // ---- the comparison ----

    private final ArrayList<Open> again = new ArrayList<>();

    private void process(StepBudget budget) {
        awaiting = 0;
        if (queue.isEmpty()) return;
        if (viewers > 0 && queue.size() > 1 && (sortTick++ & 15) == 0) queue.sort((a, b) -> Long.compare(distance(a), distance(b)));
        starved = false;
        int kept = 0, n = queue.size(), i = 0, passes = 0;
        for (; i < n; i++) {
            Open o = queue.get(i);
            if (!o.open) {
                o.queued = false; // closed meanwhile: it is asked for again and comes back when observed
                continue;
            }
            if (o.inFlight > 0 || starved || passes > 0 && budget.spent()) {
                queue.set(kept++, o);
                continue;
            }
            passes++;
            boolean complete = pass(o);
            budget.work(64);
            if (complete) {
                o.queued = false;
                o.wanted = false;
                settle(o);
            } else {
                again.add(o);
            }
        }
        for (int k = queue.size() - 1; k >= kept; k--) queue.remove(k);
        // a section that is not done goes behind those that had no turn: with time for one section a
        // tick, one that stays unfinished (writes refused, alterations waiting) must not keep the rest out
        queue.addAll(again);
        again.clear();
        if (starved) writer.unmet(BlockWriter.MAGMA, Math.max(1, queue.size()) * 16);
    }

    /**
     * After a complete pass: a section with nothing drawn in it any more leaves {@link #drawnChunks},
     * and one that nothing refers to (no magma, nothing drawn or under way, not beside a body) is
     * forgotten with its block kinds; it is read again if something wants it later.
     */
    private void settle(Open o) {
        if (o.inFlight > 0) return;
        boolean drawsAny = o.magma != null && (any(o.magma.shown) || any(o.magma.sheet)) || any(o.sheet);
        if (o.counted && !drawsAny) {
            o.counted = false;
            long column = Keys.column(o.sx, o.sz);
            if (drawnChunks.addTo(column, -1) <= 1) drawnChunks.remove(column);
        }
        forgetIfIdle(o);
    }

    private void forgetIfIdle(Open o) {
        if (o.inFlight > 0 || o.counted || o.nearBody || o.wanted || o.queued || o.magma != null || any(o.sheet) || any(o.sheetMush)
                || any(o.pendingSheet) || o.probes != null && !o.probes.isEmpty()) return;
        sections.remove(o.key);
    }

    private long distance(Open o) {
        long best = Long.MAX_VALUE;
        int x = (o.sx << 4) + 8, z = (o.sz << 4) + 8;
        for (int v = 0; v < viewers; v++) {
            long dx = viewerX[v] - x, dz = viewerZ[v] - z;
            best = Math.min(best, dx * dx + dz * dz);
        }
        return best;
    }

    /** Queues one block of the magma class. False when the tick's allowance is used up. */
    private boolean put(Open o, int local, BlockKind kind, byte mode, boolean sheetLayer) {
        return put(o, local, kind, mode, HostWorld.AXIS_Y, sheetLayer);
    }

    /** {@link #put(Open, int, BlockKind, byte, boolean)} with the block's axis. */
    private boolean put(Open o, int local, BlockKind kind, byte mode, byte axis, boolean sheetLayer) {
        if (writer.allowance(BlockWriter.MAGMA) <= 0) {
            starved = true;
            return false;
        }
        written++;
        int x = (o.sx << 4) + Keys.localX(local), y = (o.sy << 4) + Keys.localY(local), z = (o.sz << 4) + Keys.localZ(local);
        writer.place(BlockWriter.MAGMA, x, y, z, kind, mode, axis);
        o.inFlight++;
        if (sheetLayer) set(o.pendingSheet, local);
        else clear(o.pendingSheet, local);
        // held from the tick it is queued in: the lava must not run in the tick it appears
        if (kind == BlockKind.LAVA && view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, true);
        return true;
    }

    /** The fraction of a cell that is drawn: its magma, or what froze and is still to be written. */
    private double fill(int x, int y, int z) {
        MagmaCells.Section sec = cells.sectionAt(x, y, z);
        if (sec == null) return 0;
        int i = sec.domain.grid.cell(x, y, z);
        return sec.m[i] > 0 ? sec.m[i] : sec.pluton[i];
    }

    private static double hash(int x, int y, int z) {
        long h = x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** Rank of a block within its cell: the fraction interpolated between cell centres at the block, and a hash for near-ties. */
    private double rank(int x, int y, int z, int size, double own) {
        if (size == 1) return own + JITTER * hash(x, y, z);
        double u = ((x & size - 1) + 0.5) / size - 0.5, w = ((z & size - 1) + 0.5) / size - 0.5;
        int x2 = x + (u < 0 ? -size : size), z2 = z + (w < 0 ? -size : size);
        double au = Math.abs(u), aw = Math.abs(w);
        double value = own * (1 - au) * (1 - aw) + fill(x2, y, z) * au * (1 - aw) + fill(x, y, z2) * (1 - au) * aw + fill(x2, y, z2) * au * aw;
        return value + JITTER * hash(x, y, z);
    }

    /**
     * Compares what one open section shows with what its cells and the sheets crossing it want, and
     * queues the difference within the allowance.
     *
     * @return whether nothing was left for a later tick
     */
    private boolean pass(Open o) {
        if (o.magma == null) bind(o, cells.section(o.key));
        MagmaCells.Section sec = o.magma;
        rasterSheets(o);
        Arrays.fill(contacted, 0);
        boolean complete = true, wroteLava = false;
        int before = written;
        if (sec != null) complete = cells(o, sec);
        if (complete) complete = sheets(o, sec);
        if (complete && sec != null) complete = bake(o, sec);
        // booked ore goes on rock that is the world's: after the rest of the section is written and its receipts are in
        if (complete && sec != null && sec.ore != null && oreDue(sec)) complete = written == before && ore(o, sec);
        wroteLava = written != before;
        if (o.voids > 0 || neighbourVoids(o)) detect(o, sec);
        if (wroteLava && sec != null) cells.touch(sec); // the masks change with the receipts: saved, and looked at once more
        return complete && !starved;
    }

    private boolean cells(Open o, MagmaCells.Section sec) {
        CellGrid grid = sec.domain.grid;
        int size = 1 << grid.shift, side = grid.side, layer = grid.layer, bpc = size * size, n = sec.m.length;
        if (cand.length < bpc) {
            cand = new int[bpc];
            score = new double[bpc];
        }
        int x0 = o.sx << 4, y0 = o.sy << 4, z0 = o.sz << 4;
        byte[] kinds = o.kinds;
        for (int i = 0; i < n; i++) {
            float m = sec.m[i], frozen = sec.pluton[i];
            int j = i / layer, c = i % layer, zc = c / side, xc = c % side, base = j << 8 | zc << grid.shift << 4 | xc << grid.shift;
            int shownN = 0;
            if (sec.shown != null) {
                for (int dz = 0; dz < size; dz++)
                    for (int dx = 0; dx < size; dx++) if (get(sec.shown, base + (dz << 4) + dx)) shownN++;
            }
            if (!(m > 0) && !(frozen > 0) && shownN == 0) continue;
            double silica = sec.silica[i] > 0 ? sec.silica[i] : heat.silicaWt(heat.material(x0 + (xc << grid.shift), y0 + j, z0 + (zc << grid.shift)).ordinal());
            BlockKind rock = IgneousRock.name(silica, MagmaCells.grain(sec, i, y0 + j));
            if (m > 0) {
                boolean lava = sec.member(i);
                BlockKind kind = lava ? BlockKind.LAVA : BlockKind.MOLTEN_CRUST;
                int count = Math.round(m * bpc);
                // drawn as the other molten kind: redrawn
                if (shownN > 0) {
                    for (int dz = 0; dz < size; dz++) {
                        for (int dx = 0; dx < size; dx++) {
                            int local = base + (dz << 4) + dx;
                            if (get(sec.shown, local) && get(sec.mush, local) == lava && !put(o, local, kind, BlockWriter.MODE_OWN, false)) return false;
                        }
                    }
                }
                if (shownN < count) {
                    if (!grow(o, sec, base, size, x0, y0 + j, z0, m, count - shownN, kind, kinds)) return false;
                } else if (shownN > count) {
                    if (!shrink(o, sec, base, size, x0, y0 + j, z0, m, shownN - count, rock)) return false;
                }
            } else {
                // frozen through, or gone: what is drawn is rock now, and what froze unseen is written once
                if (shownN > 0) {
                    for (int dz = 0; dz < size; dz++) {
                        for (int dx = 0; dx < size; dx++) {
                            int local = base + (dz << 4) + dx;
                            if (get(sec.shown, local) && !put(o, local, rock, BlockWriter.MODE_OWN, false)) return false;
                        }
                    }
                }
                int more = Math.round(frozen * bpc) - shownN;
                if (more > 0 && !grow(o, sec, base, size, x0, y0 + j, z0, frozen, more, rock, kinds)) return false;
                // the rock is the world's from here on; the grain stays, for the drawn blocks whose receipts are still to come
                if (frozen > 0) sec.pluton[i] = 0;
            }
        }
        return true;
    }

    /** Whether a cell of the section that is rock now has booked ore still to be written. */
    private static boolean oreDue(MagmaCells.Section sec) {
        for (var e : sec.ore.int2ObjectEntrySet()) {
            int i = e.getIntKey();
            if (!(sec.m[i] > 0) && !(sec.pluton[i] > 0) && e.getValue().pending() > 0) return true;
        }
        return false;
    }

    /**
     * Writes the ore booked to cells that are rock now ({@link OreCell}): in place of natural ground of
     * the cell, the body's own rock first, as the mineral's variant in the host the cell froze to
     * ({@link OreTable#variant}) whatever the wall was. Blocks of the cell's level only, by the
     * flagged hash.
     */
    private boolean ore(Open o, MagmaCells.Section sec) {
        if (o.kinds == null) return true;
        CellGrid grid = sec.domain.grid;
        int size = 1 << grid.shift, side = grid.side, layer = grid.layer, bpc = size * size;
        if (cand.length < bpc) {
            cand = new int[bpc];
            score = new double[bpc];
        }
        int x0 = o.sx << 4, y0 = o.sy << 4, z0 = o.sz << 4;
        byte[] kinds = o.kinds;
        for (var e : sec.ore.int2ObjectEntrySet()) {
            int i = e.getIntKey();
            OreCell cell = e.getValue();
            if (sec.m[i] > 0 || sec.pluton[i] > 0 || cell.pending() == 0) continue;
            int j = i / layer, c = i % layer, zc = c / side, xc = c % side, base = j << 8 | zc << grid.shift << 4 | xc << grid.shift;
            double silica = sec.silica[i] > 0 ? sec.silica[i] : heat.silicaWt(heat.material(x0 + (xc << grid.shift), y0 + j, z0 + (zc << grid.shift)).ordinal());
            BlockKind rock = IgneousRock.name(silica, MagmaCells.grain(sec, i, y0 + j));
            int n = 0;
            for (int dz = 0; dz < size; dz++) {
                for (int dx = 0; dx < size; dx++) {
                    int local = base + (dz << 4) + dx;
                    int k = kinds[local];
                    if (get(sec.shown, local) || !NATURAL[k] || ORE_KIND[k]) continue;
                    cand[n] = local;
                    score[n++] = (k == rock.ordinal() ? 1 : 0) + hash(x0 + Keys.localX(local), y0 + j, z0 + Keys.localZ(local));
                }
            }
            for (OreTable.Mineral m : OreTable.Mineral.values()) {
                BlockKind kind = OreTable.variant(m, rock);
                if (kind == null) continue;
                for (int left = cell.pending(m); left > 0 && n > 0; left--) {
                    int best = 0;
                    for (int k = 1; k < n; k++) if (score[k] > score[best]) best = k;
                    int local = cand[best];
                    cand[best] = cand[--n];
                    score[best] = score[n];
                    if (!put(o, local, kind, BlockWriter.MODE_NATURAL, false)) return false;
                    cell.queued[m.ordinal()]++;
                }
            }
        }
        return true;
    }

    /** The receipt of an ore block: booked as written, or planned again. */
    private void oreReceipt(Open o, int x, int y, int z, BlockKind kind, boolean done) {
        MagmaCells.Section sec = o.magma;
        if (sec == null || sec.ore == null) return;
        OreCell cell = sec.ore.get(sec.domain.grid.cell(x, y, z));
        if (cell == null) return;
        OreTable.Mineral m = OreTable.mineral(kind);
        if (m == OreTable.Mineral.MASSIVE_SULFIDE && cell.queued[m.ordinal()] == 0) m = OreTable.Mineral.MASSIVE_OXIDE;
        if (cell.queued[m.ordinal()] > 0) cell.queued[m.ordinal()]--;
        if (done) cell.written[m.ordinal()] = Math.min(cell.planned[m.ordinal()], cell.written[m.ordinal()] + 1);
        else {
            if (o.kinds != null) o.kinds[Keys.local(x, y, z)] = (byte) OTHER; // not ground after all: left alone until it is read again
            want(o);
        }
        cells.dirty(sec);
    }

    /** Draws {@code more} blocks of a cell: the best ranked of those that are natural ground and not drawn yet. */
    private boolean grow(Open o, MagmaCells.Section sec, int base, int size, int x0, int y, int z0, double own, int more, BlockKind kind, byte[] kinds) {
        int n = 0, target = kind.ordinal();
        boolean molten = kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST;
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                int local = base + (dz << 4) + dx;
                if (get(sec.shown, local) || !NATURAL[kinds[local]] || !molten && kinds[local] == target) continue;
                cand[n] = local;
                score[n++] = rank(x0 + Keys.localX(local), y, z0 + Keys.localZ(local), size, own);
            }
        }
        for (; more > 0 && n > 0; more--) {
            int best = 0;
            for (int k = 1; k < n; k++) if (score[k] > score[best]) best = k;
            int local = cand[best];
            cand[best] = cand[--n];
            score[best] = score[n];
            if (!put(o, local, kind, BlockWriter.MODE_NATURAL, false)) return false;
            if (molten) contact(o, sec, local);
        }
        return true;
    }

    /** Takes {@code fewer} blocks of a cell back: the worst ranked of those drawn become rock of the magma. */
    private boolean shrink(Open o, MagmaCells.Section sec, int base, int size, int x0, int y, int z0, double own, int fewer, BlockKind rock) {
        int n = 0;
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                int local = base + (dz << 4) + dx;
                if (!get(sec.shown, local)) continue;
                cand[n] = local;
                score[n++] = rank(x0 + Keys.localX(local), y, z0 + Keys.localZ(local), size, own);
            }
        }
        for (; fewer > 0 && n > 0; fewer--) {
            int worst = 0;
            for (int k = 1; k < n; k++) if (score[k] < score[worst]) worst = k;
            int local = cand[worst];
            cand[worst] = cand[--n];
            score[worst] = score[n];
            if (!put(o, local, rock, BlockWriter.MODE_OWN, false)) return false;
        }
        return true;
    }

    /**
     * The rock beside a new molten block is contact rock, to the grade the heat reaches through it
     * ({@link AlterationTable#contact}): queued in the alteration class while that has room. The body is
     * taken as thin as its grain class allows, and at least half a cell: the least it can heat.
     */
    private void contact(Open o, MagmaCells.Section sec, int local) {
        CellGrid grid = sec.domain.grid;
        int lx = Keys.localX(local), ly = Keys.localY(local), lz = Keys.localZ(local);
        int mx = (o.sx << 4) + lx, my = (o.sy << 4) + ly, mz = (o.sz << 4) + lz;
        double magmaC = heat.temperatureC(mx, my, mz), blockH = grid.dxM() / (1 << grid.shift), blockV = grid.dyM(my);
        double half = Math.max(0.5 * Math.min(grid.dxM(), blockV), IgneousRock.leastHalfThicknessM(MagmaCells.grain(sec, grid.cell(lx, ly, lz), my)));
        for (int d = 0; d < 6; d++) {
            int x = lx + DX[d], y = ly + DY[d], z = lz + DZ[d];
            if ((x | y | z) < 0 || x > 15 || y > 15 || z > 15) continue;
            int n = y << 8 | z << 4 | x;
            if (get(contacted, n) || !NATURAL[o.kinds[n]] || get(sec.shown, n) || get(wantSheet, n)) continue;
            // only wall rock: a block of a cell that holds magma is drawn over soon enough
            if (sec.m[grid.cell(x, y, z)] > 0) continue;
            if (writer.allowance(BlockWriter.ALTER) <= 0) {
                writer.unmet(BlockWriter.ALTER, 1);
                return;
            }
            set(contacted, n);
            int wx = (o.sx << 4) + x, wy = (o.sy << 4) + y, wz = (o.sz << 4) + z;
            Alteration op = AlterationTable.contact(magmaC, heat.temperatureC(wx, wy, wz), half, DY[d] != 0 ? blockV : blockH);
            writer.alter(BlockWriter.ALTER, wx, wy, wz, op.ordinal());
        }
    }

    private boolean sheets(Open o, MagmaCells.Section sec) {
        long[] sheet = sheetBits(o, false), sheetMush = sheetMushBits(o, false);
        long[] shown = sec == null ? null : sec.shown;
        byte[] kinds = o.kinds;
        for (int w = 0; w < 64; w++) {
            long want = shown == null ? wantSheet[w] : wantSheet[w] & ~shown[w], have = sheet == null ? 0 : sheet[w];
            long all = want | have;
            while (all != 0) {
                int bit = Long.numberOfTrailingZeros(all), local = w << 6 | bit;
                all &= all - 1;
                boolean wanted = (want >>> bit & 1) != 0, has = (have >>> bit & 1) != 0, mush = get(wantMush, local);
                if (wanted) keepSheetRock(o, sec, local);
                if (wanted && !has) {
                    if (NATURAL[kinds[local]] && !put(o, local, mush ? BlockKind.MOLTEN_CRUST : BlockKind.LAVA, BlockWriter.MODE_NATURAL, true)) return false;
                } else if (has && !wanted) {
                    if (!put(o, local, rockAt(o, sec, local), BlockWriter.MODE_OWN, axisAt(o, sec, local), true)) return false;
                } else if (has && get(sheetMush, local) != mush) {
                    if (!put(o, local, mush ? BlockKind.MOLTEN_CRUST : BlockKind.LAVA, BlockWriter.MODE_OWN, true)) return false;
                }
            }
        }
        return true;
    }

    /**
     * Keeps what a wanted sheet block freezes to: the silica of the sheet that wants it, the grain
     * class of its half-thickness, and the axis its columns grow along ({@link #sheetAxis}).
     */
    private void keepSheetRock(Open o, MagmaCells.Section sec, int local) {
        int id = owner[local];
        if (id <= 0 || id > owners.size()) return;
        Item item = owners.get(id - 1);
        Object ref = item.ref;
        double silica, half;
        if (ref instanceof Sheet sheet) {
            silica = sheet.composition.silicaWt();
            half = sheet.thicknessM() / 2;
        } else if (ref instanceof ConduitState c && c.magma() != null) {
            silica = c.magma().silicaWt();
            half = c.radiusM;
        } else {
            return;
        }
        float[] silicas;
        byte[] grains, axes;
        if (sec != null) {
            if (sec.sheetSilica == null) {
                sec.sheetSilica = new float[4096];
                sec.sheetGrain = new byte[4096];
                sec.sheetAxis = new byte[4096];
            }
            silicas = sec.sheetSilica;
            grains = sec.sheetGrain;
            axes = sec.sheetAxis;
        } else {
            if (o.sheetSilica == null) {
                o.sheetSilica = new float[4096];
                o.sheetGrain = new byte[4096];
                o.sheetAxis = new byte[4096];
            }
            silicas = o.sheetSilica;
            grains = o.sheetGrain;
            axes = o.sheetAxis;
        }
        byte grain = MagmaCells.grainCode(IgneousRock.grain(half));
        ScaleDomain domain = item.plumbing.domain();
        byte axis = sheetAxis(ref, domain == null ? 1 : domain.scale.horizontalMetresPerBlock());
        if (silicas[local] == (float) silica && grains[local] == grain && axes[local] == axis) return;
        silicas[local] = (float) silica;
        grains[local] = grain;
        axes[local] = axis;
        if (sec != null) cells.dirty(sec);
    }

    /**
     * The axis the columns of a frozen sheet grow along: normal to its walls, the cooling surfaces
     * (DeGraff &amp; Aydin 1987), as the block axis nearest that normal. A dike's walls hold its strike
     * and its rise from base to tip (its dip); a sill's are horizontal. A conduit cools inward from a
     * cylinder, so its columns are radial and have no one axis: they stand upright, as cavity flows do.
     */
    static byte sheetAxis(Object ref, double metresPerBlock) {
        if (!(ref instanceof Dike d)) return HostWorld.AXIS_Y;
        double sx = Math.cos(d.strikeRad), sz = Math.sin(d.strikeRad);
        double lx = (d.tipX - d.baseX) * metresPerBlock, ly = d.tipM - d.baseM, lz = (d.tipZ - d.baseZ) * metresPerBlock;
        double nx, ny, nz;
        if (ly > 0) {
            // the strike crossed with the rise
            nx = -sz * ly;
            ny = sz * lx - sx * lz;
            nz = sx * ly;
        } else {
            // a blade without height stands vertical
            nx = -sz;
            ny = 0;
            nz = sx;
        }
        double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (ay > ax && ay > az) return HostWorld.AXIS_Y;
        return ax >= az ? HostWorld.AXIS_X : HostWorld.AXIS_Z;
    }

    /** The axis kept for a block of a frozen sheet ({@link #keepSheetRock}); upright without a record. */
    private static byte axisAt(Open o, MagmaCells.Section sec, int local) {
        if (sec != null && sec.sheetGrain != null && sec.sheetGrain[local] > 0) return sec.sheetAxis[local];
        if (o.sheetGrain != null && o.sheetGrain[local] > 0) return o.sheetAxis[local];
        return HostWorld.AXIS_Y;
    }

    /**
     * The rock a block of a frozen sheet becomes: by the silica and grain kept while the sheet wanted it.
     * Without that record (a sheet drawn before the record was kept): the silica its cell last held, else
     * the rock's around it, else the crust's; and the finest grain, as a sheet is thin.
     */
    private BlockKind rockAt(Open o, MagmaCells.Section sec, int local) {
        // kept with the cells, or with the section while it had none (cells may have come since)
        if (sec != null && sec.sheetGrain != null && sec.sheetGrain[local] > 0)
            return IgneousRock.name(sec.sheetSilica[local], IgneousRock.Grain.values()[sec.sheetGrain[local] - 1]);
        if (o.sheetGrain != null && o.sheetGrain[local] > 0)
            return IgneousRock.name(o.sheetSilica[local], IgneousRock.Grain.values()[o.sheetGrain[local] - 1]);
        int x = (o.sx << 4) + Keys.localX(local), y = (o.sy << 4) + Keys.localY(local), z = (o.sz << 4) + Keys.localZ(local);
        double silica = sec == null ? 0 : sec.silica[sec.domain.grid.cell(x, y, z)];
        if (!(silica > 0)) {
            BlockKind around = heat.material(x, y, z);
            silica = heat.silicaWt((around != null ? around : BlockKind.ROCK).ordinal());
        }
        return IgneousRock.name(silica, IgneousRock.Grain.FINE);
    }

    /** Bakes the blocks of the cells that passed the aureole grade: once per cell. */
    private boolean bake(Open o, MagmaCells.Section sec) {
        CellGrid grid = sec.domain.grid;
        int size = 1 << grid.shift, side = grid.side, layer = grid.layer, bpc = size * size;
        boolean any = false;
        for (int i = 0; i < sec.flags.length; i++) {
            if ((sec.flags[i] & MagmaCells.BAKE_DUE) == 0) continue;
            if (writer.allowance(BlockWriter.ALTER) < bpc) {
                writer.unmet(BlockWriter.ALTER, bpc);
                if (any) cells.touch(sec);
                return false;
            }
            int j = i / layer, c = i % layer, zc = c / side, xc = c % side, base = j << 8 | zc << grid.shift << 4 | xc << grid.shift;
            for (int dz = 0; dz < size; dz++) {
                for (int dx = 0; dx < size; dx++) {
                    int local = base + (dz << 4) + dx;
                    int kind = o.kinds[local];
                    // rock, and the plants on it; not what is drawn, air or fluid
                    if (kind == AIR || kind == WATER || kind == LAVA || kind == CRUST || get(sec.shown, local) || get(sec.sheet, local)) continue;
                    writer.alter(BlockWriter.ALTER, (o.sx << 4) + Keys.localX(local), (o.sy << 4) + j, (o.sz << 4) + Keys.localZ(local), Alteration.BAKE.ordinal());
                }
            }
            sec.flags[i] = (byte) (sec.flags[i] & ~MagmaCells.BAKE_DUE | MagmaCells.BAKED);
            any = true;
        }
        if (any) cells.dirty(sec);
        return true;
    }

    private boolean neighbourVoids(Open o) {
        for (int d = 0; d < 6; d++) {
            Open n = sections.get(Keys.section(o.sx + DX[d], o.sy + DY[d], o.sz + DZ[d]));
            if (n != null && n.open && n.voids > 0) return true;
        }
        return false;
    }

    /** The kind of a block as last observed, or −1 where its section is not open. */
    private int kindAt(Open o, int x, int y, int z) {
        if (x >> 4 == o.sx && y >> 4 == o.sy && z >> 4 == o.sz) return o.kinds[Keys.local(x, y, z)];
        Open n = sections.get(Keys.sectionOf(x, y, z));
        return n != null && n.open ? n.kinds[Keys.local(x, y, z)] : -1;
    }

    /**
     * Looks at what is beside the lava a section shows: water is boiled off, air is where a body
     * under pressure breaches. Uses the scratch of {@link #rasterSheets} for this section.
     */
    private void detect(Open o, MagmaCells.Section sec) {
        long[] shown = sec == null ? null : sec.shown, mush = sec == null ? null : sec.mush;
        long[] sheet = sheetBits(o, false), sheetMush = sheetMushBits(o, false);
        if (shown == null && sheet == null) return;
        for (int w = 0; w < 64; w++) {
            long cellLava = shown == null ? 0 : mush == null ? shown[w] : shown[w] & ~mush[w];
            long sheetLava = sheet == null ? 0 : sheetMush == null ? sheet[w] : sheet[w] & ~sheetMush[w];
            long all = cellLava | sheetLava;
            while (all != 0) {
                int bit = Long.numberOfTrailingZeros(all), local = w << 6 | bit;
                all &= all - 1;
                int x = (o.sx << 4) + Keys.localX(local), y = (o.sy << 4) + Keys.localY(local), z = (o.sz << 4) + Keys.localZ(local);
                boolean sourced = false, hasSource = false;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d], kind = kindAt(o, nx, ny, nz);
                    if (kind == WATER) {
                        boil(nx, ny, nz, x, y, z);
                    } else if (kind == AIR && breachOn) {
                        if (!sourced) {
                            sourced = true;
                            hasSource = source(o, sec, local, (cellLava >>> bit & 1) != 0);
                        }
                        if (hasSource) breach(sourcePlumbing, sourceKind, sourceId).offer(CavityFlow.pack(nx, ny, nz));
                    }
                }
            }
        }
    }

    /** Finds the body behind a block of drawn lava: sets the source fields. False where none can feed a breach. */
    private boolean source(Open o, MagmaCells.Section sec, int local, boolean cellLayer) {
        int x = (o.sx << 4) + Keys.localX(local), y = (o.sy << 4) + Keys.localY(local), z = (o.sz << 4) + Keys.localZ(local);
        if (cellLayer) {
            int body = sec.body[sec.domain.grid.cell(x, y, z)] & 0xffff;
            Reservoir r = body == 0 ? null : plumbing.reservoir(body);
            if (r == null) return false;
            sourcePlumbing = owner(r, x, z);
            sourceKind = CavityFlow.RESERVOIR;
            sourceId = body;
            return sourcePlumbing != null;
        }
        int id = owner[local];
        if (id <= 0 || id > owners.size() || !get(wantSheet, local)) return false;
        Item item = owners.get(id - 1);
        sourcePlumbing = item.plumbing;
        switch (item.kind) {
            case DIKE -> {
                sourceKind = CavityFlow.DIKE;
                sourceId = ((Dike) item.ref).id;
            }
            case SILL -> {
                sourceKind = CavityFlow.SILL;
                sourceId = ((Sill) item.ref).id;
            }
            case CONDUIT -> {
                ConduitState c = (ConduitState) item.ref;
                if (c.feedId <= 0) return false; // the deep source or a solved feed: the conduit is the way out
                sourceKind = CavityFlow.RESERVOIR;
                sourceId = c.feedId;
            }
            default -> {
                CavityFlow f = (CavityFlow) item.ref;
                sourceKind = f.feedKind;
                sourceId = f.feedId;
            }
        }
        return true;
    }

    private Plumbing owner(Reservoir r, int x, int z) {
        for (Plumbing p : plumbing.volcanoes()) if (p.uid == r.ownerUid) return p;
        return plumbing.volcanoAt(x, z);
    }

    private Breach breach(Plumbing p, int kind, int id) {
        for (int i = 0; i < breaches.size(); i++) {
            Breach b = breaches.get(i);
            if (b.plumbing == p && b.feedKind == kind && b.feedId == id) return b;
        }
        Breach b = new Breach(p, kind, id);
        breaches.add(b);
        return b;
    }

    /** Water beside drawn lava: the block is taken as steam, and its heat of vaporisation leaves the lava's cell when the write is made. */
    private void boil(int wx, int wy, int wz, int x, int y, int z) {
        long key = CavityFlow.pack(wx, wy, wz);
        if (dry.containsKey(key)) return;
        if (writer.allowance(BlockWriter.MAGMA) <= 0) {
            starved = true;
            return;
        }
        Open o = sections.get(Keys.sectionOf(wx, wy, wz));
        if (o == null) return;
        written++;
        dry.put(key, CavityFlow.pack(x, y, z));
        o.inFlight++;
        writer.place(BlockWriter.MAGMA, wx, wy, wz, BlockKind.AIR, BlockWriter.MODE_DRY);
    }

    // ---- breaches ----

    private void breaches(double dt) {
        for (int i = breaches.size() - 1; i >= 0; i--) {
            Breach b = breaches.get(i);
            if (b.frontier.isEmpty() && b.inFlight == 0) {
                breaches.remove(i);
                continue;
            }
            if (b.frontier.isEmpty() || b.inFlight > 0) continue;
            if (!b.plumbing.feedState(b.feedKind, b.feedId, feed)) {
                // the body is gone or locked up: nothing flows, the opening stays as it is
                b.frontier.clear();
                b.seen.clear();
                continue;
            }
            boolean earned = false;
            double available = feed[Plumbing.FEED_VOLUME];
            while (!b.frontier.isEmpty()) {
                long block = b.frontier.firstLong();
                int x = CavityFlow.x(block), y = CavityFlow.y(block), z = CavityFlow.z(block);
                ScaleDomain domain = cells.domainAt(x, z);
                if (domain == null) {
                    b.frontier.dequeueLong();
                    continue;
                }
                double level = domain.scale.elevationM(y + 0.5);
                double drive = Breach.drivingPressurePa(feed[Plumbing.FEED_PRESSURE], feed[Plumbing.FEED_ELEVATION], feed[Plumbing.FEED_DENSITY], level);
                if (!(drive > 0)) break; // the level the pressure supports: lowest first, so nothing above goes either
                double volume = domain.grid.blockVolumeM3(y);
                if (!earned) {
                    earned = true;
                    b.creditM3 = Math.min(b.creditM3 + Breach.slotConductance(domain.grid.dyM(y), feed[Plumbing.FEED_VISCOSITY]) * drive * dt,
                            Breach.MAX_CREDIT_BLOCKS * volume);
                }
                if (b.creditM3 < volume || available < volume) break;
                Open o = sections.get(Keys.sectionOf(x, y, z));
                if (o == null || !o.open) {
                    // not known yet whether it is air: asked, and tried when it was read
                    if (o == null) o = open(Keys.sectionOf(x, y, z));
                    if (!o.requested && service != null) {
                        o.requested = true;
                        service.requestSection(o.key, 1);
                    }
                    break;
                }
                if (o.kinds[Keys.local(x, y, z)] != AIR) {
                    b.frontier.dequeueLong();
                    continue;
                }
                if (surface.observed(x, z) && y > surface.topY(x, z, domain.scale.datumY())) {
                    // open sky: the cavity is a way to the surface
                    b.frontier.clear();
                    b.seen.clear();
                    if (b.feedKind == CavityFlow.RESERVOIR) {
                        int conduits = b.plumbing.conduits().size();
                        b.plumbing.breakout(x, y - 1, z, b.feedId);
                        if (b.plumbing.conduits().size() > conduits) breakouts++;
                    }
                    break;
                }
                if (writer.allowance(BlockWriter.MAGMA) <= 0) {
                    writer.unmet(BlockWriter.MAGMA, b.frontier.size());
                    break;
                }
                b.frontier.dequeueLong();
                b.creditM3 -= volume;
                available -= volume;
                b.inFlight++;
                o.inFlight++;
                fills.put(block, b);
                writer.place(BlockWriter.MAGMA, x, y, z, BlockKind.LAVA, BlockWriter.MODE_FILL);
                if (view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, true);
            }
        }
    }

    // ---- receipts: what was really written ----

    private void receipt(int x, int y, int z, int kind, byte mode, boolean done) {
        Open o = sections.get(Keys.sectionOf(x, y, z));
        if (o == null) return;
        if (o.inFlight > 0) o.inFlight--;
        int local = Keys.local(x, y, z);
        if (mode == BlockWriter.MODE_FILL) {
            filled(o, x, y, z, local, done);
        } else if (mode == BlockWriter.MODE_DRY) {
            long lava = dry.remove(CavityFlow.pack(x, y, z));
            if (!done) return;
            if (o.kinds != null) o.kinds[local] = (byte) AIR;
            waterBoiled++;
            steam.add(CavityFlow.pack(x, y, z));
            if (lava == Long.MIN_VALUE) return;
            int lx = CavityFlow.x(lava), ly = CavityFlow.y(lava), lz = CavityFlow.z(lava);
            ScaleDomain domain = cells.domainAt(lx, lz);
            if (domain == null) return;
            double joules = WATER_DENSITY * domain.grid.blockVolumeM3(ly)
                    * (WATER_HEAT_CAPACITY * Math.max(0, 100 - heat.backgroundC(lx, ly, lz)) + VAPORISATION_J_PER_KG);
            heat.addJ(lx, ly, lz, -joules);
            boiledJ += joules;
            want(o); // more water may stand behind it
        } else if (kind == AIR) {
            // a septum that failed
            if (!done) return;
            if (o.kinds != null) o.kinds[local] = (byte) AIR;
            o.voids++;
            for (int d = 0; d < 6; d++) {
                Open n = sections.get(Keys.sectionOf(x + DX[d], y + DY[d], z + DZ[d]));
                if (n != null) want(n);
            }
        } else if (kind == LAVA || kind == CRUST) {
            boolean sheetLayer = get(o.pendingSheet, local);
            if (o.magma == null) bind(o, cells.section(o.key));
            long[] bits = sheetLayer ? sheetBits(o, true) : o.magma == null ? null : o.magma.shown != null ? o.magma.shown : (o.magma.shown = new long[64]);
            if (bits == null) return;
            if (done) {
                long[] mush = sheetLayer ? sheetMushBits(o, true) : o.magma.mush != null ? o.magma.mush : (o.magma.mush = new long[64]);
                set(bits, local);
                if (kind == CRUST) set(mush, local);
                else clear(mush, local);
                if (o.kinds != null) o.kinds[local] = (byte) kind;
                if (view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, kind == LAVA);
                near(o);
            } else {
                boolean was = get(bits, local);
                if (mode == BlockWriter.MODE_OWN && was) {
                    gone(o, x, y, z, local, sheetLayer); // it is not our block any more
                } else {
                    if (o.kinds != null) o.kinds[local] = (byte) OTHER; // not ground after all: left alone until it is read again
                    if (view != null && !holds(x, y, z)) view.hold(FieldView.HOLD_EXPRESS, x, y, z, false);
                }
            }
            if (o.magma != null) cells.dirty(o.magma);
        } else {
            if (OreTable.ore(KINDS[kind])) oreReceipt(o, x, y, z, KINDS[kind], done);
            // rock: the block is the world's whether the write was made or the block was changed before it
            boolean had = o.magma != null && get(o.magma.shown, local) || get(sheetBits(o, false), local);
            if (o.magma != null) {
                clear(o.magma.shown, local);
                clear(o.magma.mush, local);
            }
            clear(sheetBits(o, false), local);
            clear(sheetMushBits(o, false), local);
            if (done && o.kinds != null) o.kinds[local] = (byte) kind;
            if (had && view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, false);
            if (o.magma != null) cells.dirty(o.magma);
        }
    }

    private void filled(Open o, int x, int y, int z, int local, boolean done) {
        long block = CavityFlow.pack(x, y, z);
        Breach b = fills.remove(block);
        if (b == null) return;
        b.inFlight--;
        ScaleDomain domain = cells.domainAt(x, z);
        if (domain == null) return;
        double volume = domain.grid.blockVolumeM3(y);
        if (!done) {
            b.creditM3 += volume;
            if (view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, false);
            if (!o.requested && service != null) {
                o.requested = true;
                service.requestSection(o.key, 1); // it was not air: what it is has to be read again
            }
            return;
        }
        CavityFlow flow = b.plumbing.flow(b.feedKind, b.feedId, domain.grid.areaTopM2() / domain.grid.blocksPerCell());
        if (!(b.plumbing.extrude(flow, block, volume) > 0)) flow.blocks.add(block); // the body emptied meanwhile: the block is drawn, and freezes
        if (o.magma == null) bind(o, cells.section(o.key));
        set(sheetBits(o, true), local);
        clear(sheetMushBits(o, false), local);
        if (o.kinds != null) {
            o.kinds[local] = (byte) LAVA;
            o.voids = Math.max(0, o.voids - 1);
        }
        if (o.magma != null) cells.dirty(o.magma);
        b.filled++;
        near(o);
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d], kind = kindAt(o, nx, ny, nz);
            if (kind == AIR || kind < 0) b.offer(CavityFlow.pack(nx, ny, nz));
            else if (kind == WATER) want(o);
        }
    }

    // ---- reconcile: blocks win against what was written ----

    /** A drawn block is no longer there: its share of the magma and of the heat left with it. */
    private void gone(Open o, int x, int y, int z, int local, boolean sheetLayer) {
        blocksGone++;
        if (view != null) view.hold(FieldView.HOLD_EXPRESS, x, y, z, false);
        ScaleDomain domain = cells.domainAt(x, z);
        if (sheetLayer) {
            clear(sheetBits(o, false), local);
            clear(sheetMushBits(o, false), local);
            int id = owner[local];
            if (domain == null || id <= 0 || id > owners.size() || !get(wantSheet, local)) return;
            Item item = owners.get(id - 1);
            // a display block stands for more than the sheet has there: one block's real volume, at most what the sheet holds
            if (item.ref instanceof Sheet sheet) item.plumbing.debit(sheet, domain.grid.blockVolumeM3(y));
            if (item.ref instanceof CavityFlow flow) flow.blocks.rem(CavityFlow.pack(x, y, z));
            return;
        }
        MagmaCells.Section sec = o.magma;
        clear(sec.shown, local);
        clear(sec.mush, local);
        if (domain == null) return;
        int cell = sec.domain.grid.cell(x, y, z);
        double silica = sec.silica[cell], water = sec.h2o[cell], co2 = sec.co2[cell], sulfur = sec.sulfur[cell];
        double temperature = heat.temperatureC(x, y, z);
        Plumbing p = plumbing.volcanoAt(x, z);
        Magma.Metals metals = sec.metals(cell, p != null ? p.site().supply.metals() : Magma.Metals.BASALT);
        // the cells take the magma's heat out of the ground with it
        double taken = cells.remove(x, y, z, sec.domain.grid.blockVolumeM3(y));
        if (!(taken > 0)) return;
        removedJ += cells.lastTakenJ;
        if (p != null) p.removed(taken, new Magma(silica, temperature, water, co2, sulfur, 1 - PhaseModel.meltFraction(temperature, silica, water), metals), cells.lastRefilledJ);
    }

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {
        Open o = sections.get(sectionKey);
        if (o == null) return;
        if (o.kinds == null) o.kinds = new byte[4096];
        System.arraycopy(kinds4096, 0, o.kinds, 0, 4096);
        o.open = true;
        o.requested = false;
        int voids = 0;
        for (int i = 0; i < 4096; i++) if (kinds4096[i] == AIR || kinds4096[i] == WATER) voids++;
        boolean hadVoids = o.voids > 0;
        o.voids = voids;
        if (o.magma == null) bind(o, cells.section(o.key));
        if (o.inFlight == 0) reconcile(o);
        if (o.probes != null && !o.probes.isEmpty()) {
            boolean on = settings.get(Settings.EFFECTS_BREACH) != 0;
            for (int i = 0; on && i < o.probes.size(); i++) {
                long p = o.probes.getLong(i);
                int x = CavityFlow.x(p), y = CavityFlow.y(p), z = CavityFlow.z(p);
                if (o.kinds[Keys.local(x, y, z)] == AIR) wallCheck(o, x, y, z);
            }
            o.probes.clear();
        }
        if (o.wanted || o.voids > 0 && hasLava(o)) want(o);
        // a cave beside drawn lava of the next section is where that breaches
        if (voids > 0 || hadVoids) {
            for (int d = 0; d < 6; d++) {
                Open n = sections.get(Keys.section(o.sx + DX[d], o.sy + DY[d], o.sz + DZ[d]));
                if (n != null && hasLava(n)) want(n);
            }
        }
    }

    private boolean hasLava(Open o) {
        return o.magma != null && any(o.magma.shown) || any(sheetBits(o, false));
    }

    private void reconcile(Open o) {
        MagmaCells.Section sec = o.magma;
        long[] shown = sec == null ? null : sec.shown, sheet = sheetBits(o, false);
        if (shown == null && sheet == null) return;
        boolean changed = false, rastered = false;
        byte[] kinds = o.kinds;
        for (int w = 0; w < 64; w++) {
            long all = (shown == null ? 0 : shown[w]) | (sheet == null ? 0 : sheet[w]);
            while (all != 0) {
                int bit = Long.numberOfTrailingZeros(all), local = w << 6 | bit;
                all &= all - 1;
                int kind = kinds[local];
                boolean cellLayer = shown != null && (shown[w] >>> bit & 1) != 0;
                if (kind == LAVA || kind == CRUST) {
                    // what it reads as is what it is drawn as
                    long[] mush = cellLayer ? sec.mush : sheetMushBits(o, kind == CRUST);
                    if (get(mush, local) != (kind == CRUST)) {
                        if (kind == CRUST) {
                            if (cellLayer && sec.mush == null) sec.mush = mush = new long[64];
                            set(mush, local);
                        } else {
                            clear(mush, local);
                        }
                        changed = true;
                    }
                    continue;
                }
                if (!cellLayer && !rastered) {
                    rastered = true;
                    rasterSheets(o);
                }
                int x = (o.sx << 4) + Keys.localX(local), y = (o.sy << 4) + Keys.localY(local), z = (o.sz << 4) + Keys.localZ(local);
                gone(o, x, y, z, local, !cellLayer);
                if (cellLayer && sheet != null) clear(sheet, local);
                changed = true;
            }
        }
        if (changed) {
            if (sec != null) cells.touch(sec);
            o.wanted = true;
        }
        publish(o);
    }

    // ---- thin walls ----

    private boolean lavaAt(int x, int y, int z) {
        return holds(x, y, z);
    }

    /**
     * A block turned to air near a body. In each direction: rock, then drawn lava within
     * {@link #WALL_PROBE} blocks, is a plate between the cavity and the body. It breaks where the
     * plate stress of the magma's pressure exceeds the rock's tensile strength; the breach then runs
     * through the opening.
     */
    private void wallCheck(Open o, int x, int y, int z) {
        wallChecks++;
        ScaleDomain domain = cells.domainAt(x, z);
        if (domain == null) return;
        double horizontal = domain.scale.horizontalMetresPerBlock(), vertical = domain.grid.dyM(y);
        for (int d = 0; d < 6; d++) {
            int k = 1;
            for (; k <= WALL_PROBE; k++) {
                int px = x + k * DX[d], py = y + k * DY[d], pz = z + k * DZ[d];
                if (lavaAt(px, py, pz)) break;
                int kind = kindAt(o, px, py, pz);
                if (kind >= 0 && !NATURAL[kind]) {
                    k = WALL_PROBE + 1; // air, water or something built: no plate of rock in this direction
                    break;
                }
            }
            if (k < 2 || k > WALL_PROBE) continue; // 1: the lava is beside the cavity, an ordinary breach
            int lx = x + k * DX[d], ly = y + k * DY[d], lz = z + k * DZ[d];
            Open at = sections.get(Keys.sectionOf(lx, ly, lz));
            if (at == null) continue;
            if (at.magma == null) bind(at, cells.section(at.key));
            int local = Keys.local(lx, ly, lz);
            boolean cellLayer = at.magma != null && get(at.magma.shown, local);
            if (!cellLayer) rasterSheets(at);
            if (!source(at, at.magma, local, cellLayer) || !sourcePlumbing.feedState(sourceKind, sourceId, feed)) continue;
            double pressure = Breach.drivingPressurePa(feed[Plumbing.FEED_PRESSURE], feed[Plumbing.FEED_ELEVATION], feed[Plumbing.FEED_DENSITY],
                    domain.scale.elevationM(ly + 0.5));
            if (!(pressure > 0)) continue;
            double thickness = (k - 1) * (DY[d] != 0 ? vertical : horizontal);
            // half the width of the cavity facing the body: the narrower of its two extents across the direction
            double radius = Double.POSITIVE_INFINITY;
            for (int e = 0; e < 6; e += 2) {
                if (e >> 1 == d >> 1) continue;
                int run = 1;
                for (int s = 1; s <= 2 * WALL_PROBE && kindAt(o, x + s * DX[e], y + s * DY[e], z + s * DZ[e]) == AIR; s++) run++;
                for (int s = 1; s <= 2 * WALL_PROBE && kindAt(o, x - s * DX[e], y - s * DY[e], z - s * DZ[e]) == AIR; s++) run++;
                radius = Math.min(radius, 0.5 * run * (DY[e] != 0 ? vertical : horizontal));
            }
            int first = kindAt(o, x + DX[d], y + DY[d], z + DZ[d]);
            double strength = RockTable.intactTensileStrengthPa(first >= 0 ? KINDS[first] : BlockKind.ROCK);
            if (heat.peakC(x + DX[d], y + DY[d], z + DZ[d]) >= HeatField.AUREOLE_C) strength *= Breach.HOT_ROCK_STRENGTH;
            if (!(Breach.plateStressPa(pressure, radius, thickness) > strength)) continue;
            wallsBroken++;
            for (int s = 1; s < k; s++) {
                int px = x + s * DX[d], py = y + s * DY[d], pz = z + s * DZ[d];
                Open in = sections.get(Keys.sectionOf(px, py, pz));
                if (in == null) continue;
                in.inFlight++;
                writer.place(BlockWriter.MAGMA, px, py, pz, BlockKind.AIR, BlockWriter.MODE_NATURAL);
            }
        }
    }

    @Override
    public void blockChanged(int x, int y, int z) {
        if (sections.isEmpty()) return;
        Open o = sections.get(Keys.sectionOf(x, y, z));
        if (o == null) return; // one lookup: the block is nowhere near magma
        // kept whether or not breaches are on now: the setting is read when the section is read, which may be before this
        // engine steps again (it does not step during a save in pieces)
        if (o.nearBody) {
            if (o.probes == null) o.probes = new LongArrayList();
            o.probes.add(CavityFlow.pack(x, y, z));
        }
        if (!o.requested && service != null) {
            o.requested = true;
            service.requestSection(o.key, 1);
        }
    }

    @Override
    public void sectionUnloaded(long sectionKey) {
        if (sections.isEmpty()) return;
        Open o = sections.get(sectionKey);
        if (o == null) return;
        o.open = false;
        o.kinds = null;
        o.requested = false;
        if (o.probes != null) o.probes.clear();
        // what it still has to compare waits for the section to load again: the request costs nothing until then
        if (o.wanted || o.nearBody) {
            boolean wanted = o.wanted;
            want(o);
            o.wanted = wanted;
        } else {
            forgetIfIdle(o);
        }
    }

    @Override
    public void beforeSave() {}

    /** Active: sections waiting to be compared. Awaiting load: sections with something to draw that are not open. */
    @Override
    public EngineStats stats() {
        int waiting = 0;
        for (Open o : sections.values()) if (o.wanted && !o.open) waiting++;
        return new EngineStats(0, 0, queue.size(), sections.size() - queue.size(), 0, 0,
                writer.written(BlockWriter.MAGMA) + writer.written(BlockWriter.ALTER), waiting);
    }

    public int openSections() {
        int n = 0;
        for (Open o : sections.values()) if (o.open) n++;
        return n;
    }

    public int trackedSections() {
        return sections.size();
    }

    /** Outflows into cavities that are running. */
    public java.util.List<Breach> breaches() {
        return java.util.Collections.unmodifiableList(breaches);
    }
}
