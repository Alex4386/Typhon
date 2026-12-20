package me.alex4386.typhon.core.products.lahar;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.products.ApplyQueue;
import me.alex4386.typhon.core.products.Solvers;
import me.alex4386.typhon.core.products.Tephra;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.terrain.TerrainView;
import me.alex4386.typhon.core.water.Groundwater;
import me.alex4386.typhon.core.water.SurfaceInfiltration;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Rain-made lahars in a world (products plan P26b): rain that the surface of fresh tephra cannot take in runs off, gathers
 * and flows, takes up loose tephra and lays it down downstream, solved off the tick by {@link LaharLayer} and booked into the
 * deposit ledger at each cell's arrival.
 *
 * <p>Where: the ledger tells of every booking ({@link DepositLedger.Bookings}); a square of {@link #TILE} blocks where fine
 * tephra at least {@link #MIN_BED_M} thick came to rest on land is remembered with the time ({@link #tiles}), and forgotten
 * after {@link #FORGET_S}. Nothing else is watched: no scan of the world.
 *
 * <p>When: rain spells. While it rains ({@link World#rainPerDownfall}), the rain per unit of the biome's downfall is summed
 * into the open spell; a spell closes when the rain stops or after {@link #SPELL_S}. Each closed spell is solved over every
 * group of remembered squares: squares within {@link #LINK_TILES} of each other are one group, and its square is their
 * bounding box with {@link #MARGIN_BLOCKS} around it, at most {@link #MAX_CELLS} cells a side. Spells closed while one is
 * solved wait and merge past {@link Tephra#MAX_WAITING}: their rain and wet time add up and run as one spell (flag).
 *
 * <p>Runoff (Hortonian, infiltration excess): each column's rain is the spell's mean rain times its downfall; what passes
 * the surface's capacity ({@link SurfaceInfiltration}: the top ledger layer's kind and age, else the ground's own kind)
 * runs off. The flow then loses water only where the ground has capacity left over the rain (flag: after the rain stops it
 * takes in no more there). Water cells take no runoff and carry no bed.
 *
 * <p>Bed: the loose top layers of the ledger (fine and coarse tephra, debris; not lava rock, tuff or ground) at
 * {@link LaharLayer#PACKING}. Erosion takes thickness off the top of each column of a cell in proportion to its loose bed
 * ({@link DepositLedger#erode}); a deposit is booked as {@link DepositGround.Source#LAHAR}, its fine share as ash and the
 * rest as {@link BlockKind#DEBRIS} by the share of fine tephra in the square's bed (flag), at the bed's mean silica, at the
 * air's temperature. What enters standing water is booked under it at packing; water reaching the sea is counted (D28).
 * Water left ponded at rest stays as a lake ({@link Lakes}, products plan P26e) and stands on its cells at the start of the
 * next flow solved over them, less what went into the ground meanwhile at the cells' capacity.
 *
 * <p>Order: one solve at a time per world, groups in the order of their squares, spells in the order they closed. A
 * group's snapshot starts only once every cell of the solve before it is booked, so each flow runs over what the last one
 * left whatever the workers' speed and the budget (flag, as the density currents: other products booked meanwhile are not
 * held back). A cell is booked when the world's clock reaches its arrival (or the solver's end for a cell never
 * inundated), at once where that is past.
 *
 * <p>Books (m³): water in = water in the deposits' pores + ponded + into standing water + out of the square + still
 * flowing + infiltrated; solids eroded = deposited + into standing water + out + still flowing ({@link #books}).
 *
 * <p>Meltwater (products plan P26c): a density current's melt ({@link #melt}) runs as a spell of its own, in start order
 * with the rain spells and never merged, over one square around it ({@link #meltSquare}), its water flowing in at its
 * cells as it formed.
 *
 * <p>Used on the world's thread only, but for {@link #compute}, which is pure.
 */
public final class Lahars implements DepositLedger.Bookings {
    /** What the lahars read of the world. */
    public interface World {
        double clockS();

        /** Rain at the ground now per unit of the biome's downfall (m/s): {@code Atmosphere.rainPerDownfall}. */
        double rainPerDownfall();

        /** The biome's downfall at a column, 0 to 1; NaN where not known. */
        double downfall(int x, int z);

        /** Asks the terrain model for a rectangle of columns (inclusive). */
        void require(int x0, int z0, int x1, int z1);

        /** The terrain as it is now: immutable. */
        TerrainView terrain();

        /** Whether what the surface model knows around a rectangle (inclusive) is still on disk. */
        boolean onDisk(int x0, int z0, int x1, int z1);

        /** Top of the ground at a column (blocks) where the terrain's view does not hold it. */
        double surfaceY(int x, int z);

        /** Whether water stands on a column, as last observed. */
        boolean wet(int x, int z);

        /** The best known floor of a column now; {@link HostWorld#UNKNOWN} where only estimated. */
        int floorY(int x, int z);

        /** Infiltration capacity of the ground's own surface at a column (m/s): {@link SurfaceInfiltration#ground}; NaN where not known. */
        double groundCapacity(int x, int z);

        /** The scale of the ground at a column, or null where no volcano's scale reaches. */
        GeoScale scale(int x, int z);

        /** Air temperature over a column (°C). */
        double airC(int x, int z);

        /** {@code scale.ashDisplayThickness} (m). */
        double displayM();

        /** Sea level (block y of the water's surface), or {@link HostWorld#UNKNOWN}. */
        default int seaLevelY() {
            return HostWorld.UNKNOWN;
        }
    }

    /**
     * A lahar began (products event): once per solve whose flow inundated ground at least {@link LaharLayer#INUNDATED_M}
     * deep.
     *
     * @param x the reference cell's middle block (the highest cell that ran off), where runout and drop are measured from
     * @param volumeM3 water and solids that flowed (m³)
     * @param erodedM3 solids taken from the bed (m³)
     * @param areaM2 ground inundated
     * @param cv the flow's concentration when the most was flowing, and its class by it
     */
    public record Started(int x, int z, double startS, double volumeM3, double erodedM3, double areaM2, double runoutM, double dropM,
                          double peakOutflowM3PerS, double cv, LaharLayer.FlowClass flowClass) {}

    /** Blocks a remembered square has on a side: a terrain tile's (64). */
    public static final int TILE = 64;
    private static final int TILE_SHIFT = 6;
    /**
     * Fine tephra thinner than this (m) is not remembered (a work bound, flag): Thouret et al. 2007 (read) found no lahars from
     * tephra under 10 cm at Nevado del Ruiz.
     */
    public static final double MIN_BED_M = 0.1;
    /** A square is forgotten this long after fine tephra last came to rest on it (s): three recovery times, about 19 years (a work bound, flag). */
    public static final double FORGET_S = 3 * SurfaceInfiltration.RECOVERY_S;
    /** A rain spell closes after this long (s): the 1-hour intensity the storm is given (flag). */
    public static final double SPELL_S = 3600;
    /** Ground around a group's squares that its solve covers (blocks; a work bound, flag): two tiles. */
    public static final int MARGIN_BLOCKS = 128;
    /** Remembered squares this many tiles apart or nearer are one group, so that two groups' squares never overlap. */
    public static final int LINK_TILES = 2 * MARGIN_BLOCKS / TILE;
    /** Most cells a solve has on a side (a work bound, flag): 1024 blocks. Squares beyond are left out of that solve. */
    public static final int MAX_CELLS = 256;
    /** Longest the solver follows a flow after its rain stops (s; a work bound, flag), as the density currents' {@code MAX_FLOW_S}. */
    public static final double MAX_FLOW_S = 3600;

    /**
     * Meltwater of one density current over snow and ice (products plan P26c), handed over once the current is booked: per
     * cell of {@link LaharLayer#BLOCKS_PER_CELL} blocks, its corner block, the water (m³) and the span it formed over (s on
     * the world's clock).
     */
    public record Melt(GeoScale scale, int[] x, int[] z, double[] waterM3, double[] fromS, double[] toS) {
        public Melt {
            if (scale == null || z.length != x.length || waterM3.length != x.length || fromS.length != x.length || toS.length != x.length)
                throw new IllegalArgumentException("melt arrays disagree");
        }

        /** When the first of it formed (s). */
        double startS() {
            double t = Double.POSITIVE_INFINITY;
            for (double f : fromS) t = Math.min(t, f);
            return t;
        }

        /** When the last of it formed (s). */
        double endS() {
            double t = Double.NEGATIVE_INFINITY;
            for (double f : toS) t = Math.max(t, f);
            return t;
        }

        double totalM3() {
            double m = 0;
            for (double w : waterM3) m += w;
            return m;
        }
    }

    /**
     * A closed rain spell: its start and end on the world's clock, its wet time and its rain per unit downfall (m); or a
     * melt's ({@code melt} not null: no rain, the meltwater flows in at its cells).
     */
    record Spell(long seq, double startS, double endS, double wetS, double depthPerDownfallM, Melt melt) {
        Spell merge(Spell b) {
            return new Spell(seq, startS, b.endS, wetS + b.wetS, depthPerDownfallM + b.depthPerDownfallM, null);
        }

        /** Mean rain while it rained, per unit downfall (m/s). */
        double ratePerDownfall() {
            return wetS > 0 ? depthPerDownfallM / wetS : 0;
        }
    }

    /** A group's square: its corner block, its size in cells, and the scale of its ground. */
    record Square(int originX, int originZ, int nx, int nz, GeoScale scale) {
        int x1() {
            return originX + nx * LaharLayer.BLOCKS_PER_CELL - 1;
        }

        int z1() {
            return originZ + nz * LaharLayer.BLOCKS_PER_CELL - 1;
        }

        /** A cell's area (m²). */
        double cellArea() {
            double c = LaharLayer.cellM(scale);
            return c * c;
        }
    }

    /**
     * What a solve needs: its spell and square, the terrain it was taken over, and per cell the ground (m above the datum; a
     * wet cell's is the larger of its floor and the sea), standing water, loose bed (m), runoff and the capacity left over the
     * rain (m/s); the bed's fine share and silica (wt%), weighed by thickness.
     */
    record Snapshot(Spell spell, Square square, TerrainView view, float[] ground, boolean[] water, float[] bed, float[] runoff, float[] spare,
                    float[] lake, double fineShare, double silicaWt) {}

    /** A solve's result, its cells in booking order. */
    static final class Result implements ApplyQueue.Result {
        final Snapshot snapshot;
        final LaharLayer.Result flow;
        final int[] order;
        final boolean failed;
        Lahars into;

        Result(Snapshot snapshot, LaharLayer.Result flow, int[] order, boolean failed) {
            this.snapshot = snapshot;
            this.flow = flow;
            this.order = order;
            this.failed = failed;
        }

        @Override
        public Object source() {
            return into;
        }

        @Override
        public ApplyQueue.Result merge(ApplyQueue.Result later) {
            throw new IllegalStateException("one lahar solve at a time");
        }

        @Override
        public boolean apply(StepBudget budget) {
            into.arrived = this;
            budget.work(1);
            return true;
        }

        /** World time a cell is booked at (s). */
        double atS(int cell) {
            float a = flow.arrivalS()[cell];
            return snapshot.spell.startS + (Float.isNaN(a) ? flow.endS() : a);
        }
    }

    private final Solvers solvers;
    private final DepositLedger ledger;
    private final World world;
    private Consumer<Started> events = e -> {};
    private Passages passages;

    /** Remembered squares with fine tephra, by tile key ({@link Keys#column} of the tile), and when it last came to rest there. */
    final Long2DoubleOpenHashMap tiles = new Long2DoubleOpenHashMap();
    /** The open spell, if any. */
    private boolean open;
    private double spellStartS, spellWetS, spellDepth, lastS = Double.NaN, lastRain;
    private final ArrayDeque<Spell> waiting = new ArrayDeque<>();
    /** Melts handed over and not taken up yet, in the order they came (products plan P26c). They are not merged. */
    private final ArrayDeque<Melt> melts = new ArrayDeque<>();
    private long nextSeq;
    /** The spell being solved, its groups' squares and the next to take. */
    private Spell current;
    private final ArrayList<Square> squares = new ArrayList<>();
    private int nextSquare;
    private boolean solving;
    /** The result come back, not taken up yet; the one being booked and its next cell. */
    Result arrived;
    private Result booking;
    private int bookNext;

    /** Spells closed, merged while waiting; solves run, failed, with no runoff (skipped), lahars started; squares left out of a solve or with no scale. */
    public long spells, spellsMerged, solves, failures, dry, started, clippedTiles, unscaled;
    /** Books (m³), see the class: water run off into the flows; its routes; solids eroded and their routes. */
    public double waterInM3, poreWaterM3, pondedM3, waterIntoWaterM3, waterLeftM3, waterFlowingM3, infiltratedM3;
    public double solidsErodedM3, solidsDepositedM3, solidsIntoWaterM3, solidsLeftM3, solidsFlowingM3;
    /** Of what went into standing water, what went into the sea (m³, water and solids: D28). */
    public double intoSeaM3;
    /**
     * In the ledger (m³ of bulk deposit, at packing): taken off the beds, wanted but no longer there when booked, booked as
     * lahar deposit on land, booked under water.
     */
    public double ledgerErodedM3, erodeShortM3, ledgerDepositM3, ledgerUnderWaterM3;
    /** Cells booked, and cells a flow passed told to the hosts (products plan P26f). */
    public long cellsBooked, passed;
    /** Melts handed over (products plan P26c), their water (m³), and the water of melt cells outside their solve's square (m³: lost). */
    public long meltsIn;
    public double meltInM3, meltOutsideM3;
    /** The last solve's result (tests). */
    LaharLayer.Result last;
    /** Water left standing by the flows: crater and dammed lakes (products plan P26e). */
    public final Lakes lakes = new Lakes();

    public Lahars(Solvers solvers, DepositLedger ledger, World world) {
        this.solvers = solvers;
        this.ledger = ledger;
        this.world = world;
    }

    /** Where a lahar's start is told. */
    public void events(Consumer<Started> events) {
        this.events = events == null ? e -> {} : events;
    }

    /**
     * A cell a flow passes (products plan P26f), told when its arrival comes on the world's clock: its corner block, the floor
     * under its middle column, the scale of its ground, and the passage. What the hosts draw and what pushes an entity.
     */
    public interface Passages {
        void passage(int x, int z, int floor, double metresPerBlock, me.alex4386.typhon.core.field.FieldView.Mudflow m);
    }

    /** Where the cells a flow passes are told; null: nowhere. */
    public void passages(Passages passages) {
        this.passages = passages;
    }

    /** Whether a spell is open, waiting, solving or being booked. */
    public boolean busy() {
        return open || !waiting.isEmpty() || !melts.isEmpty() || current != null || arrived != null || booking != null;
    }

    // ---- what the ledger books ----

    @Override
    public void booked(int x, int z, DepositGround.Column g, DepositGround.Source source, double thicknessM) {
        if (g.layers() == 0 || g.belowWater || !SurfaceInfiltration.fine(g.kind(0)) || g.thicknessM(0) < MIN_BED_M) return;
        long key = Keys.column(x >> TILE_SHIFT, z >> TILE_SHIFT);
        double at = world.clockS();
        if (!(tiles.containsKey(key) && tiles.get(key) >= at)) tiles.put(key, at);
    }

    /** Remembers a square as holding fine tephra since {@code atS} (tests, and a world that knows of tephra before it was booked here). */
    public void remember(int x, int z, double atS) {
        long key = Keys.column(x >> TILE_SHIFT, z >> TILE_SHIFT);
        if (!(tiles.containsKey(key) && tiles.get(key) >= atS)) tiles.put(key, atS);
    }

    // ---- the engine's step ----

    /**
     * Takes a density current's meltwater (products plan P26c): it runs as a spell of its own, after the spells and melts
     * that started before it, over one square around it.
     */
    public void melt(Melt melt) {
        if (melt == null || melt.x().length == 0 || !(melt.totalM3() > 0)) return;
        melts.addLast(melt);
        meltsIn++;
        meltInM3 += melt.totalM3();
    }

    /** The next spell to solve: the rain spell or the melt that started first, a rain spell on a tie. */
    private Spell nextSpell() {
        Melt m = melts.peekFirst();
        Spell r = waiting.peekFirst();
        if (m != null && (r == null || m.startS() < r.startS)) {
            melts.pollFirst();
            return new Spell(nextSeq++, m.startS(), m.endS(), 0, 0, m);
        }
        return waiting.pollFirst();
    }

    /** Follows the rain, closes spells, starts solves, takes up and books results, within the budget. */
    public void step(double clockS, StepBudget budget) {
        rain(clockS);
        if (current == null && (!waiting.isEmpty() || !melts.isEmpty()) && booking == null && arrived == null) start(nextSpell(), clockS, budget);
        if (current != null && !solving && booking == null && arrived == null) next(budget);
        if (arrived != null && booking == null) {
            takeUp(arrived);
            arrived = null;
            budget.work(1);
        }
        book(clockS, budget);
        if (current != null && !solving && booking == null && arrived == null && nextSquare >= squares.size()) current = null;
    }

    /** Sums the rain into the open spell; opens and closes spells. */
    private void rain(double clockS) {
        double dt = lastS == lastS ? Math.max(0, clockS - lastS) : 0;
        lastS = clockS;
        double r = world.rainPerDownfall();
        if (open && lastRain > 0) {
            spellWetS += dt;
            spellDepth += lastRain * dt;
        }
        lastRain = r > 0 ? r : 0;
        if (!open && r > 0 && !tiles.isEmpty()) {
            open = true;
            spellStartS = clockS;
            spellWetS = spellDepth = 0;
        }
        if (open && (!(r > 0) || clockS - spellStartS >= SPELL_S)) close(clockS);
    }

    /** Closes the open spell now (also tests). */
    void close(double clockS) {
        if (!open) return;
        open = false;
        if (!(spellDepth > 0) || !(spellWetS > 0)) return;
        spells++;
        waiting.addLast(new Spell(nextSeq++, spellStartS, clockS, spellWetS, spellDepth, null));
        while (waiting.size() > Tephra.MAX_WAITING) {
            Spell a = waiting.pollFirst(), b = waiting.pollFirst();
            waiting.addFirst(a.merge(b));
            spellsMerged++;
        }
        // a spell still raining goes on as a new one
        if (lastRain > 0 && !tiles.isEmpty()) {
            open = true;
            spellStartS = clockS;
            spellWetS = spellDepth = 0;
        }
    }

    /** Takes a spell up: forgets old squares, groups the rest. */
    private void start(Spell spell, double clockS, StepBudget budget) {
        current = spell;
        squares.clear();
        nextSquare = 0;
        tiles.long2DoubleEntrySet().removeIf(e -> clockS - e.getDoubleValue() > FORGET_S);
        if (spell.melt != null) meltSquare(spell.melt);
        else groups(budget);
    }

    /**
     * A melt's square: {@link #MAX_CELLS} cells a side around the meltwater's centre, by its water (flag: the most a solve
     * covers, so a lahar on a large cone runs out of it, and meltwater formed outside it is lost, {@link #meltOutsideM3}).
     */
    private void meltSquare(Melt m) {
        int b = LaharLayer.BLOCKS_PER_CELL, most = MAX_CELLS * b;
        double sx = 0, sz = 0, sw = 0;
        for (int i = 0; i < m.x().length; i++) {
            sx += m.waterM3()[i] * (m.x()[i] + 0.5 * b);
            sz += m.waterM3()[i] * (m.z()[i] + 0.5 * b);
            sw += m.waterM3()[i];
        }
        int x0 = Math.floorDiv((int) Math.floor(sx / sw) - most / 2, b) * b, z0 = Math.floorDiv((int) Math.floor(sz / sw) - most / 2, b) * b;
        Square s = new Square(x0, z0, MAX_CELLS, MAX_CELLS, m.scale());
        squares.add(s);
        world.require(s.originX, s.originZ, s.x1(), s.z1());
    }

    /** Groups the remembered squares, in key order: those within {@link #LINK_TILES} of each other are one. */
    private void groups(StepBudget budget) {
        long[] keys = tiles.keySet().toLongArray();
        Arrays.sort(keys);
        Long2IntOpenHashMap group = new Long2IntOpenHashMap(keys.length);
        group.defaultReturnValue(-1);
        LongArrayList stack = new LongArrayList();
        int groups = 0;
        for (long k0 : keys) {
            if (group.get(k0) >= 0) continue;
            int g = groups++;
            group.put(k0, g);
            stack.add(k0);
            int tx0 = Integer.MAX_VALUE, tz0 = Integer.MAX_VALUE, tx1 = Integer.MIN_VALUE, tz1 = Integer.MIN_VALUE;
            long sumX = 0, sumZ = 0, count = 0;
            LongArrayList members = new LongArrayList();
            while (!stack.isEmpty()) {
                long k = stack.popLong();
                members.add(k);
                int tx = Keys.columnX(k), tz = Keys.columnZ(k);
                tx0 = Math.min(tx0, tx);
                tz0 = Math.min(tz0, tz);
                tx1 = Math.max(tx1, tx);
                tz1 = Math.max(tz1, tz);
                sumX += tx;
                sumZ += tz;
                count++;
                for (int dz = -LINK_TILES; dz <= LINK_TILES; dz++)
                    for (int dx = -LINK_TILES; dx <= LINK_TILES; dx++) {
                        long n = Keys.column(tx + dx, tz + dz);
                        if (tiles.containsKey(n) && group.get(n) < 0) {
                            group.put(n, g);
                            stack.add(n);
                        }
                    }
                budget.work(1);
            }
            square(tx0, tz0, tx1, tz1, (double) sumX / count, (double) sumZ / count, members);
        }
    }

    /** A group's square: its tiles' bounding box with the margin, clipped to {@link #MAX_CELLS} around their middle. */
    private void square(int tx0, int tz0, int tx1, int tz1, double midTx, double midTz, LongArrayList members) {
        int b = LaharLayer.BLOCKS_PER_CELL;
        int x0 = (tx0 << TILE_SHIFT) - MARGIN_BLOCKS, z0 = (tz0 << TILE_SHIFT) - MARGIN_BLOCKS;
        int x1 = ((tx1 + 1) << TILE_SHIFT) + MARGIN_BLOCKS - 1, z1 = ((tz1 + 1) << TILE_SHIFT) + MARGIN_BLOCKS - 1;
        int most = MAX_CELLS * b;
        int midX = (int) Math.floor((midTx + 0.5) * TILE), midZ = (int) Math.floor((midTz + 0.5) * TILE);
        if (x1 - x0 + 1 > most) {
            x0 = Math.floorDiv(midX - most / 2, b) * b;
            x1 = x0 + most - 1;
        }
        if (z1 - z0 + 1 > most) {
            z0 = Math.floorDiv(midZ - most / 2, b) * b;
            z1 = z0 + most - 1;
        }
        for (long k : members) {
            int tx = Keys.columnX(k) << TILE_SHIFT, tz = Keys.columnZ(k) << TILE_SHIFT;
            if (tx < x0 || tz < z0 || tx + TILE - 1 > x1 || tz + TILE - 1 > z1) clippedTiles++;
        }
        GeoScale scale = world.scale(midX, midZ);
        if (scale == null) {
            unscaled++;
            return;
        }
        Square s = new Square(x0, z0, (x1 - x0 + 1) / b, (z1 - z0 + 1) / b, scale);
        squares.add(s);
        world.require(s.originX, s.originZ, s.x1(), s.z1());
    }

    /** Starts the snapshot of the spell's next square. */
    private void next(StepBudget budget) {
        if (nextSquare >= squares.size()) return;
        Square s = squares.get(nextSquare++);
        Spell spell = current;
        solving = solvers.submit(this, snapshot(spell, s), snap -> {
            Result r = compute(snap);
            r.into = this;
            return r;
        });
        if (!solving) nextSquare--; // a solve of this world is still in flight: asked again
        budget.work(1);
    }

    private void takeUp(Result r) {
        solving = false;
        solves++;
        meltOutsideM3 += outside(r.snapshot);
        if (r.failed || r.flow == null) {
            if (r.failed) failures++;
            else dry++;
            // the lakes' water was not solved: it stands as it stood
            giveBack(r.snapshot);
            return;
        }
        last = r.flow;
        LaharLayer.Books b = r.flow.books();
        waterInM3 += b.waterInM3();
        poreWaterM3 += b.poreWaterM3();
        pondedM3 += b.pondedM3();
        waterIntoWaterM3 += b.waterIntoWaterM3();
        waterLeftM3 += b.waterLeftM3();
        waterFlowingM3 += b.waterFlowingM3();
        infiltratedM3 += b.infiltratedM3();
        solidsErodedM3 += b.erodedM3();
        solidsDepositedM3 += b.depositedM3();
        solidsIntoWaterM3 += b.solidsIntoWaterM3();
        solidsLeftM3 += b.solidsLeftM3();
        solidsFlowingM3 += b.solidsFlowingM3();
        // what came to rest as water stays as lakes (P26e)
        Snapshot sn = r.snapshot;
        float[] ponded = r.flow.pondedM();
        double cellArea = sn.square.cellArea(), endS = sn.spell.startS + r.flow.endS();
        for (int c = 0; c < ponded.length; c++)
            if (ponded[c] > 0) lakes.put(sn.square.originX + (c % sn.square.nx) * LaharLayer.BLOCKS_PER_CELL,
                    sn.square.originZ + (c / sn.square.nx) * LaharLayer.BLOCKS_PER_CELL, ponded[c] * cellArea, endS);
        LaharLayer.Event ev = r.flow.event();
        if (ev.areaM2() > 0) {
            started++;
            Snapshot s = r.snapshot;
            int ref = reference(s), cb = LaharLayer.BLOCKS_PER_CELL;
            events.accept(new Started(s.square.originX + (ref % s.square.nx) * cb + cb / 2, s.square.originZ + (ref / s.square.nx) * cb + cb / 2,
                    s.spell.startS, ev.volumeM3(), b.erodedM3(), ev.areaM2(), ev.runoutM(), ev.dropM(), ev.peakOutflowM3PerS(), ev.cv(), ev.flowClass()));
        }
        if (r.order.length > 0) {
            booking = r;
            bookNext = 0;
        }
    }

    /** Gives the lakes' water taken into a snapshot back to the lakes. */
    private void giveBack(Snapshot s) {
        if (s.lake == null) return;
        double area = s.square.cellArea(), now = world.clockS();
        for (int c = 0; c < s.lake.length; c++)
            if (s.lake[c] > 0) lakes.back(s.square.originX + (c % s.square.nx) * LaharLayer.BLOCKS_PER_CELL,
                    s.square.originZ + (c / s.square.nx) * LaharLayer.BLOCKS_PER_CELL, s.lake[c] * area, now);
    }

    /** Books the cells whose time has come, in time order, within the budget; a column whose region is being read or whose write is on its way waits. */
    private void book(double clockS, StepBudget budget) {
        while (booking != null && !budget.spent()) {
            int cell = booking.order[bookNext];
            if (booking.atS(cell) > clockS) return;
            if (!bookCell(booking, cell, booking.atS(cell), budget)) return;
            cellsBooked++;
            if (++bookNext >= booking.order.length) booking = null;
        }
    }

    private final int[] floors = new int[LaharLayer.BLOCKS_PER_CELL * LaharLayer.BLOCKS_PER_CELL];
    private final double[] loose = new double[LaharLayer.BLOCKS_PER_CELL * LaharLayer.BLOCKS_PER_CELL];

    /** Books a cell's columns, all at once: true once done, false where one of them has to wait. */
    private boolean bookCell(Result r, int cell, double atS, StepBudget budget) {
        Snapshot s = r.snapshot;
        int b = LaharLayer.BLOCKS_PER_CELL, nx = s.square.nx;
        int x0 = s.square.originX + (cell % nx) * b, z0 = s.square.originZ + (cell / nx) * b;
        double mpb = s.square.scale.metresPerBlock(), area = mpb * mpb;
        double eroded = r.flow.erodedM()[cell], deposit = r.flow.depositM()[cell], into = r.flow.intoWaterM()[cell];
        if (!(eroded > 0 || deposit > 0 || into > 0)) {
            // a cell the flow only passes: nothing for the ledger
            pass(r, cell, x0, z0, budget);
            return true;
        }
        double sumLoose = 0;
        for (int i = 0; i < b * b; i++) {
            int x = x0 + i % b, z = z0 + i / b;
            int floor = floorOf(s, x, z);
            floors[i] = floor;
            budget.work(1);
            if (!ledger.ready(x, floor, z) || ledger.writing(x, z)) return false;
            loose[i] = eroded > 0 ? looseM(ledger.stored(x, floor, z)) : 0;
            sumLoose += loose[i];
        }
        boolean wet = s.water[cell];
        double display = world.displayM(), tempC = world.airC(x0 + b / 2, z0 + b / 2);
        double fine = Math.clamp(s.fineShare, 0, 1);
        // what entered standing water, as solids at packing: the solve's solids share of it
        LaharLayer.Books books = r.flow.books();
        double intoAll = books.waterIntoWaterM3() + books.solidsIntoWaterM3();
        double underM = into > 0 && intoAll > 0 ? into * books.solidsIntoWaterM3() / intoAll / LaharLayer.PACKING : 0;
        for (int i = 0; i < b * b; i++) {
            int x = x0 + i % b, z = z0 + i / b, floor = floors[i];
            if (eroded > 0) {
                double want = sumLoose > 0 ? eroded * b * b * loose[i] / sumLoose : 0;
                double taken = want > 0 ? ledger.erode(x, z, floor, Math.min(want, loose[i]), mpb) : 0;
                if (!(taken >= 0)) taken = 0; // checked above: no write is on its way
                ledgerErodedM3 += taken * area;
                erodeShortM3 += (sumLoose > 0 ? want - taken : eroded) * area;
            }
            if (deposit > 0 && !wet) {
                if (fine > 0)
                    ledger.book(x, z, floor, deposit * fine, mpb, BlockKind.ASH, DepositGround.Source.LAHAR, s.silicaWt, tempC, atS, false, display);
                if (fine < 1)
                    ledger.book(x, z, floor, deposit * (1 - fine), mpb, BlockKind.DEBRIS, DepositGround.Source.LAHAR, s.silicaWt, tempC, atS, false, display);
                ledgerDepositM3 += deposit * area;
            }
            if (underM > 0) {
                if (fine > 0)
                    ledger.book(x, z, floor, underM * fine, mpb, BlockKind.ASH, DepositGround.Source.LAHAR, s.silicaWt, tempC, atS, true, display);
                if (fine < 1)
                    ledger.book(x, z, floor, underM * (1 - fine), mpb, BlockKind.DEBRIS, DepositGround.Source.LAHAR, s.silicaWt, tempC, atS, true, display);
                ledgerUnderWaterM3 += underM * area;
            }
            budget.work(2);
        }
        if (into > 0 && sea(s, cell)) intoSeaM3 += into * s.square.cellArea();
        pass(r, cell, x0, z0, budget);
        return true;
    }

    /** Tells of a cell the flow ran over at least {@link LaharLayer#INUNDATED_M} deep (products plan P26f). */
    private void pass(Result r, int cell, int x0, int z0, StepBudget budget) {
        LaharLayer.Result f = r.flow;
        float arrival = f.arrivalS()[cell];
        if (passages == null || Float.isNaN(arrival) || r.snapshot.water[cell] || !(f.peakDepthM()[cell] > 0)) return;
        Snapshot s = r.snapshot;
        int b = LaharLayer.BLOCKS_PER_CELL;
        double start = s.spell.startS, last = f.lastS()[cell];
        double cv = f.peakCv()[cell];
        passages.passage(x0, z0, floorOf(s, x0 + b / 2, z0 + b / 2), s.square.scale.metresPerBlock(),
                new me.alex4386.typhon.core.field.FieldView.Mudflow(start + arrival, start + (Float.isNaN((float) last) ? arrival : last),
                        f.peakDepthM()[cell], f.peakSpeed()[cell], f.peakX()[cell], f.peakZ()[cell],
                        (float) LaharLayer.mixtureDensity(cv, Magma.anhydrousDensity(s.silicaWt)), (float) cv));
        passed++;
        budget.work(1);
    }

    /** Whether a water cell is the sea: its surface at sea level (flag: a lake at sea level counts as sea). */
    private boolean sea(Snapshot s, int cell) {
        int sea = world.seaLevelY();
        return sea != HostWorld.UNKNOWN && s.ground[cell] <= s.square.scale.elevationM(sea) + 1e-3;
    }

    /** The floor a column is booked on: the world's best known, else the terrain's. */
    private int floorOf(Snapshot s, int x, int z) {
        int floor = world.floorY(x, z);
        if (floor != HostWorld.UNKNOWN) return floor;
        double y = s.view.heldY(x, z);
        if (!(y == y)) y = world.surfaceY(x, z);
        return (int) Math.floor(y) - 1;
    }

    /** Loose deposit on top of a column (m): its top layers down to the first that is not loose. */
    static double looseM(DepositGround.Column g) {
        if (g == null) return 0;
        double m = 0;
        for (int i = 0; i < g.layers(); i++) {
            if (!loose(g, i)) break;
            m += g.thicknessM(i);
        }
        return m;
    }

    /** Whether a layer is loose: tephra or debris, not lava rock. */
    static boolean loose(DepositGround.Column g, int i) {
        if (g.source(i) == DepositGround.Source.LAVA) return false;
        return switch (g.kind(i)) {
            case ASH, PUMICE, SCORIA, RED_SCORIA, DEBRIS -> true;
            default -> false;
        };
    }

    // ---- the snapshot, on the world's thread ----

    /**
     * Takes a square's snapshot a cell at a time: heights over the terrain's view with the ledger's owed deposits, standing
     * water, and from each column's ledger entry its loose bed and capacity; the rain over each column from the spell and
     * its downfall. Waits while the surface model or a ledger region is still on disk.
     */
    private ResumableJob<Snapshot> snapshot(Spell spell, Square s) {
        TerrainView view = world.terrain();
        int n = s.nx * s.nz, b = LaharLayer.BLOCKS_PER_CELL;
        float[] ground = new float[n], bed = new float[n], runoff = new float[n], spare = new float[n], lake = new float[n];
        boolean[] water = new boolean[n];
        int seaY = world.seaLevelY();
        double seaM = seaY == HostWorld.UNKNOWN ? Double.NEGATIVE_INFINITY : s.scale.elevationM(seaY);
        double rate = spell.ratePerDownfall(), now = world.clockS();
        return new ResumableJob<>() {
            int next;
            double fineM, allM, silicaM;

            @Override
            public boolean step(StepBudget budget) {
                while (next < n) {
                    if (budget.spent()) return false;
                    int x0 = s.originX + (next % s.nx) * b, z0 = s.originZ + (next / s.nx) * b;
                    if (world.onDisk(x0, z0, x0 + b - 1, z0 + b - 1)) {
                        budget.work(1);
                        return false;
                    }
                    double sum = 0, bedSum = 0, runSum = 0, spareSum = 0, capSum = 0;
                    int wet = 0, capKnown = 0;
                    for (int dz = 0; dz < b; dz++) {
                        for (int dx = 0; dx < b; dx++) {
                            int x = x0 + dx, z = z0 + dz;
                            double y = view.heldY(x, z);
                            if (!(y == y)) y = world.surfaceY(x, z);
                            int floor = world.floorY(x, z);
                            if (floor == HostWorld.UNKNOWN) floor = (int) Math.floor(y) - 1;
                            if (!ledger.ready(x, floor, z)) {
                                budget.work(1);
                                return false; // the region is being read off the thread
                            }
                        }
                    }
                    for (int dz = 0; dz < b; dz++) {
                        for (int dx = 0; dx < b; dx++) {
                            int x = x0 + dx, z = z0 + dz;
                            double y = view.heldY(x, z);
                            if (!(y == y)) y = world.surfaceY(x, z);
                            int floor = world.floorY(x, z);
                            if (floor == HostWorld.UNKNOWN) floor = (int) Math.floor(y) - 1;
                            double m = s.scale.elevationM(floor + 1);
                            DepositGround.Column g = ledger.storedIfLoaded(x, floor, z);
                            if (g != null && g.topY != floor) g = null;
                            if (g != null && g.blockM > 0) m += (g.owed + Math.max(0, g.residualM) / g.blockM) * s.scale.metresPerBlock();
                            sum += m;
                            boolean w = world.wet(x, z);
                            if (w) {
                                wet++;
                                continue;
                            }
                            double l = looseM(g);
                            bedSum += l;
                            if (l > 0) {
                                double lm = 0;
                                for (int i = 0; i < g.layers() && loose(g, i); i++) {
                                    if (SurfaceInfiltration.fine(g.kind(i))) fineM += g.thicknessM(i);
                                    silicaM += g.thicknessM(i) * g.silica(i);
                                    lm += g.thicknessM(i);
                                }
                                allM += lm;
                            }
                            double downfall = world.downfall(x, z);
                            double rain = rate * (downfall == downfall ? downfall : Groundwater.UNKNOWN_DOWNFALL);
                            double cap = SurfaceInfiltration.capacity(g, now, world.groundCapacity(x, z));
                            // where the capacity is not known, the ground takes in all its rain and none of what runs onto it
                            if (cap == cap) {
                                runSum += Math.max(0, rain - cap);
                                spareSum += Math.max(0, cap - rain);
                                capSum += cap;
                                capKnown++;
                            }
                        }
                    }
                    int cols = b * b;
                    water[next] = 2 * wet > cols;
                    double h = sum / cols;
                    if (water[next]) {
                        h = Math.max(h, seaM);
                    } else {
                        bed[next] = (float) (bedSum / cols);
                        runoff[next] = (float) (runSum / cols);
                        spare[next] = (float) (spareSum / cols);
                    }
                    ground[next] = (float) h;
                    // a lake standing on the cell, less what went into the ground since (none where the capacity is not known)
                    double area = s.cellArea();
                    lake[next] = (float) (lakes.take(x0, z0, now, capKnown > 0 ? capSum / capKnown : 0, area) / area);
                    next++;
                    budget.work(2 * cols);
                }
                return true;
            }

            @Override
            public Snapshot result() {
                double fine = allM > 0 ? fineM / allM : 1, silica = allM > 0 ? silicaM / allM : 60;
                return new Snapshot(spell, s, view, ground, water, bed, runoff, spare, lake, fine, silica);
            }
        };
    }

    // ---- the flow, on a worker ----

    /**
     * The highest land cell with runoff or meltwater, lowest index first: where runout and drop are measured from; 0 where
     * none runs off.
     */
    static int reference(Snapshot s) {
        int best = -1;
        boolean[] melt = new boolean[s.ground.length];
        for (LaharLayer.Hydrograph hg : inflows(s)) melt[hg.cell()] = true;
        for (int c = 0; c < s.ground.length; c++) {
            if (s.water[c] || !(s.runoff[c] > 0 || melt[c])) continue;
            if (best < 0 || s.ground[c] > s.ground[best]) best = c;
        }
        return Math.max(best, 0);
    }

    /**
     * A melt spell's inflows (products plan P26c): each melt cell inside the square, its water at a steady rate over the span
     * it formed in (at least a second), from rest. None for a rain spell.
     */
    static List<LaharLayer.Hydrograph> inflows(Snapshot s) {
        Melt m = s.spell.melt;
        if (m == null) return List.of();
        Square q = s.square;
        int b = LaharLayer.BLOCKS_PER_CELL;
        ArrayList<LaharLayer.Hydrograph> out = new ArrayList<>();
        for (int i = 0; i < m.x().length; i++) {
            int ci = Math.floorDiv(m.x()[i] - q.originX, b), ck = Math.floorDiv(m.z()[i] - q.originZ, b);
            if (ci < 0 || ck < 0 || ci >= q.nx || ck >= q.nz || !(m.waterM3()[i] > 0)) continue;
            double t0 = Math.max(0, m.fromS()[i] - s.spell.startS), t1 = Math.max(m.toS()[i] - s.spell.startS, t0 + 1);
            double rate = m.waterM3()[i] / (t1 - t0);
            out.add(new LaharLayer.Hydrograph(ci + ck * q.nx, new double[]{t0, t1}, new double[]{rate, rate}, new double[]{0, 0}, 0, 0));
        }
        return out;
    }

    /** Whether a cell is booked: something for the ledger, or the flow passed it (products plan P26f: the hosts are told). */
    private static boolean booked(float[] dep, float[] ero, float[] into, float[] arrived, int c) {
        return dep[c] > 0 || ero[c] > 0 || into[c] > 0 || !Float.isNaN(arrived[c]);
    }

    /** Of a melt, the water of its cells outside its square (m³). */
    static double outside(Snapshot s) {
        Melt m = s.spell.melt;
        if (m == null) return 0;
        double all = 0;
        for (LaharLayer.Hydrograph hg : inflows(s)) all += hg.rate(hg.timesS()[0], 0) * (hg.endS() - hg.timesS()[0]);
        return Math.max(0, m.totalM3() - all);
    }

    /**
     * A square's flow: pure, reads only the snapshot. No runoff: no solve (a null flow). The solids are the bed's rock at
     * its mean silica, as dense rock ({@link Magma#anhydrousDensity}); the rheology and erosion are the solver's defaults.
     */
    static Result compute(Snapshot s) {
        try {
            boolean any = false;
            for (float r : s.runoff) {
                if (r > 0) {
                    any = true;
                    break;
                }
            }
            List<LaharLayer.Hydrograph> inflows = inflows(s);
            if (!any && inflows.isEmpty()) return new Result(s, null, new int[0], false);
            Square q = s.square;
            double cellM = LaharLayer.cellM(q.scale), wetS = s.spell.wetS, inflowEnd = 0;
            for (LaharLayer.Hydrograph hg : inflows) inflowEnd = Math.max(inflowEnd, hg.endS());
            int ref = reference(s);
            double refX = (ref % q.nx + 0.5) * cellM, refZ = (ref / q.nx + 0.5) * cellM;
            LaharLayer.Input in = new LaharLayer.Input(q.nx, q.nz, cellM, q.originX, q.originZ, s.ground, s.water, s.bed, LaharLayer.PACKING, s.spare,
                    s.runoff, wetS, s.lake, 0, inflows, Magma.anhydrousDensity(s.silicaWt), LaharLayer.Rheology.DEFAULT, LaharLayer.Erosion.DEFAULT,
                    refX, refZ, Math.max(wetS, inflowEnd) + MAX_FLOW_S);
            LaharLayer.Result flow = LaharLayer.solve(in);
            float[] dep = flow.depositM(), ero = flow.erodedM(), into = flow.intoWaterM();
            int count = 0;
            float[] arrived = flow.arrivalS();
            for (int c = 0; c < dep.length; c++) if (booked(dep, ero, into, arrived, c)) count++;
            int[] order = new int[count];
            Result shell = new Result(s, flow, order, false);
            long[] keys = new long[count];
            for (int c = 0, i = 0; c < dep.length; c++) {
                if (!booked(dep, ero, into, arrived, c)) continue;
                double t = shell.atS(c) - s.spell.startS;
                keys[i++] = ((long) Float.floatToIntBits((float) t) << 32) | c;
            }
            Arrays.sort(keys);
            for (int i = 0; i < count; i++) order[i] = (int) keys[i];
            return shell;
        } catch (RuntimeException failure) {
            return new Result(s, null, new int[0], true);
        }
    }
}
