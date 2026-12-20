package me.alex4386.typhon.core.deposit;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositGround.Source;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.TubeRoof;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.succession.SuccessionConstants;
import me.alex4386.typhon.core.world.WorldReads;

/**
 * The one deposit ledger of a world ({@code deposit.ground}): every product books here, by column,
 * what it leaves on the ground. Lava books rock it has written itself ({@link #lavaFroze}); every
 * other product books a thickness ({@link #book}), and the ledger raises a block each time the
 * column's deposit thinner than a block passes a block's length. Those blocks are owed until the
 * world's writer makes them ({@link #drain}, in the {@link BlockWriter#DEPOSIT} class); a write the
 * world refuses stays owed and is tried again when its chunk loads or its column changes. Booking
 * never needs the chunk loaded: catch-up on load is the same path. A booking on a column that keeps a drained tube's
 * void loads the void's roof, which falls in where it no longer carries the load (products P18e).
 *
 * <p>Used under the world lock, from one thread at a time.
 */
public final class DepositLedger {
    /** What the ledger needs of its world: the clock, the air, and how deposited rock cools. */
    public interface Context {
        double clockS();

        double ambientC(int x, int z);

        /** Thermal diffusivity of the ground (m²/s). */
        double diffusivity();

        /**
         * The emissivity and convection a deposit's surface radiates and loses heat with: what the
         * hot-column list solves its expiries by (radiant heat, P29). The lava's, where the world has lava.
         */
        default me.alex4386.typhon.core.lava.LavaConfig surface() {
            return DEFAULT_SURFACE;
        }

        /** Whether bomb blocks are written with the rock picks ({@code reward.rockPicks}, a gameplay reward). */
        default boolean rockPicks() {
            return false;
        }
    }

    private static final me.alex4386.typhon.core.lava.LavaConfig DEFAULT_SURFACE = new me.alex4386.typhon.core.lava.LavaConfig();

    /** Told when a column's top moves: the floor block is now {@code topY}. */
    public interface Listener {
        void topMoved(int x, int z, int topY, boolean belowWater);
    }

    /** Told of every thickness booked ({@link #book}), after the column took it: the lahars look for fresh tephra (P26b). */
    public interface Bookings {
        void booked(int x, int z, Column g, Source source, double thicknessM);
    }

    /** Who is told of the bookings; null: nobody. */
    public Bookings bookings;

    /** Says that a lookup met a section whose stored data cannot be used yet. */
    public static final Column UNVERIFIED = new Column();

    private final WorldReads reads;
    private final Context context;
    private final DepositGround layer;
    final LayerStore<DepositGround.Region> ground;
    private final java.util.ArrayList<Listener> listeners = new java.util.ArrayList<>();
    /** The world's block writer; null: booked blocks stay owed (a ledger used on its own). */
    public BlockWriter writer;
    /** The geodes ({@code reward.geodes}): told of lava rock while the option is on, written from {@link #drain}; null: none. */
    public me.alex4386.typhon.core.reward.Geodes geodes;
    /** Sections whose stored ground could not be compared with the blocks while the engines stepped. */
    private final LongOpenHashSet unverified = new LongOpenHashSet();
    /** Columns that owe blocks and wait for a write, in the order they began to wait. */
    private final LongLinkedOpenHashSet owing = new LongLinkedOpenHashSet();
    /** The Y of the entry's floor, of every column that waits ({@link #owing}) or has a write on its way ({@link #inFlight}). */
    private final Long2IntOpenHashMap owingTop = new Long2IntOpenHashMap();
    /** Columns with a write queued and not answered yet: out of {@link #owing} until the answer. */
    private final LongOpenHashSet inFlight = new LongOpenHashSet();
    /** Regions that were active at the last save (they had owed blocks), to be read and their owed columns queued again. */
    private final LongArrayFIFOQueue toResume = new LongArrayFIFOQueue();
    /** Columns whose write was refused, by chunk: tried again when it loads or the column changes. */
    private final Long2ObjectOpenHashMap<LongArrayList> parked = new Long2ObjectOpenHashMap<>();
    /** Deposit blocks written, and writes refused. */
    public long blocksWritten, blocksRefused;
    /** Deposit thickness booked (m, at the booking product's block length) since this object was made. */
    public double bookedM;

    /**
     * @param store null: the ledger lives in memory
     */
    public DepositLedger(WorldReads reads, WorldStore store, Context context) {
        this.reads = reads;
        this.context = context;
        this.layer = new DepositGround();
        this.ground = store == null ? LayerStore.inMemory(layer) : store.layer(layer);
        // owed blocks are not lost to a restart: the regions that had them are read again, off the world's thread
        if (store != null) for (long key : ground.activeStored()) toResume.enqueue(key);
    }

    /** The region changed: written by the next save. */
    private void dirty(long regionKey, DepositGround.Region region) {
        ground.markDirty(regionKey);
    }

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    /** What can hold a deposit up: anything solid that is not itself shown lava. */
    public static boolean solid(BlockKind kind) {
        return switch (kind) {
            case AIR, WATER, LAVA, MOLTEN_CRUST, VEGETATION, OTHER, SULFUR_SPIKE, CHARRED_WOOD -> false;
            case BASALT, ANDESITE, RHYOLITE, SCORIA, ASH, OBSIDIAN, ROCK, DENSE_ROCK, SEDIMENT, SOIL, SAND, GRAVEL,
                    CLAY, ICE, SNOW, GABBRO, DIORITE, GRANITE, ORE, SULFUR, POTENT_SULFUR, CINNABAR, TUFF, HYALOCLASTITE,
                    DACITE, PILLOW, DOLERITE, MICRODIORITE, GRANODIORITE, MICROGRANITE, HORNFELS, QUARTZITE, MAGNETITE_ORE,
                    DEEPSLATE_MAGNETITE_ORE, SULFIDE_ORE, DEEPSLATE_SULFIDE_ORE, CHROMITE_ORE, DEEPSLATE_CHROMITE_ORE, COPPER_ORE,
                    DEEPSLATE_COPPER_ORE, GOLD_ORE, DEEPSLATE_GOLD_ORE, MASSIVE_ORE, ARGILLIC, PUMICE, RED_SCORIA, DEBRIS,
                    BUILT, AMETHYST, QUARTZ, CRYING_OBSIDIAN, QUARTZ_ORE, CALCITE, BUDDING_AMETHYST -> true;
        };
    }

    // ---- temperature ----

    /** The thermal diffusivity the ledger cools its deposits with (m²/s). */
    public double diffusivity() {
        return context.diffusivity();
    }

    /** The air over a column (°C), as the ledger cools its deposits toward it. */
    public double ambientC(int x, int z) {
        return context.ambientC(x, z);
    }

    /** The temperature of a column's top deposit now (°C), with the ledger's diffusivity. */
    public double temperatureC(Column g, double ambientC) {
        return temperatureC(g.frozenC, g.slabM, g.frozenAtS, context.diffusivity(), ambientC);
    }

    /**
     * A deposit {@code slabM} thick that was {@code frozenC} at {@code atS}: the half-space cooled from
     * its surface, ambient + (frozenC − ambient)·erf(z / (2√(κ t))) (Turcotte and Schubert 2002, eq. 4.113),
     * read at the depth z = slabM. That is the temperature at the deposit's base, its warmest part; the
     * ground under it is taken as warm as the deposit, and the cooling into it is left out (flag).
     */
    public double temperatureC(double frozenC, double slabM, double atS, double diffusivity, double ambientC) {
        return slabTemperatureC(frozenC, slabM, context.clockS() - atS, diffusivity, ambientC);
    }

    /** {@link #temperatureC(double, double, double, double, double)} {@code elapsed} seconds after the deposit was {@code frozenC}. */
    public static double slabTemperatureC(double frozenC, double slabM, double elapsed, double diffusivity, double ambientC) {
        if (!(elapsed > 0)) return frozenC;
        return ambientC + (frozenC - ambientC) * erf(slabM / (2 * Math.sqrt(diffusivity * elapsed)));
    }

    /** Abramowitz and Stegun 7.1.26, good to 1.5e-7. */
    public static double erf(double x) {
        if (x < 0) return -erf(-x);
        if (x > 6) return 1;
        double t = 1 / (1 + 0.3275911 * x);
        double poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))));
        return 1 - poly * Math.exp(-x * x);
    }

    // ---- lookups ----

    /**
     * The entry of the column whose floor is at {@code floorY}: null if there is none,
     * {@link #UNVERIFIED} if the stored data of that section cannot be used yet. An entry left from
     * another floor height is dropped.
     */
    public Column at(int x, int floorY, int z) {
        long regionKey = Keys.regionOf(x, floorY, z);
        long section = Keys.sectionOf(x, floorY, z);
        if (reads.deferred()) {
            // the simulation step: the blocks are compared when the world is next served
            if (!ground.verified(section)) {
                unverified.add(section);
                return UNVERIFIED;
            }
        } else if (!ground.verify(section, reads.world())) {
            return UNVERIFIED;
        }
        DepositGround.Region region = ground.region(regionKey);
        if (region.columns.isEmpty()) return null;
        int local = DepositGround.local(x, z);
        Column g = region.columns.get(local);
        if (g == null) return null;
        if (g.topY != floorY) {
            region.remove(local);
            dirty(regionKey, region);
            forget(x, z, g);
            return null;
        }
        return g;
    }

    /** The entry of a column as it is stored, whatever its floor and whether it is verified; null if none. Never reads the world. */
    public Column stored(int x, int floorY, int z) {
        DepositGround.Region region = ground.ifLoaded(Keys.regionOf(x, floorY, z));
        if (region == null) region = ground.region(Keys.regionOf(x, floorY, z));
        return region.columns.get(DepositGround.local(x, z));
    }

    /**
     * Whether the region holding a block can be taken now without waiting for the disk (a region read already is parsed
     * when it is taken); if not, its read is started off
     * the world's thread ({@link LayerStore#request}) and {@link #drain} takes it up within its budget. Engines that book
     * into regions nobody preloaded ask this first.
     */
    public boolean ready(int x, int y, int z) {
        long key = Keys.regionOf(x, y, z);
        // in memory, surely without a file, or read off the thread already: taken without waiting for the disk
        if (ground.inMemoryOrEmpty(key) || ground.request(key)) return true;
        // taken up by {@link #drain} once read, parsed within its budget: a read asked for is never left holding its slot
        if (wantedKeys.add(key)) wanted.enqueue(key);
        return false;
    }

    /** Regions {@link #ready} asked for, to be taken up when read; the same as a set. */
    private final LongArrayFIFOQueue wanted = new LongArrayFIFOQueue();
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet wantedKeys = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    private void takeWanted(StepBudget budget) {
        ground.takeRead(wanted, key -> {
            boolean held = ground.ifLoaded(key) != null;
            if (held) wantedKeys.remove(key);
            return held;
        }, key -> {
            ground.region(key);
            wantedKeys.remove(key);
        }, budget);
    }

    /** {@link #stored}, but null where the region is not in memory: reads nothing. */
    public Column storedIfLoaded(int x, int floorY, int z) {
        DepositGround.Region region = ground.ifLoaded(Keys.regionOf(x, floorY, z));
        return region == null ? null : region.columns.get(DepositGround.local(x, z));
    }

    /** An entry leaves the ledger: counted, and its owed blocks forgotten. */
    private void forget(int x, int z, Column g) {
        layer.drop(g);
        long col = Keys.column(x, z);
        HotColumn h = hot.get(col);
        if (h != null && h.column == g) unlistHot(col);
        owing.remove(col);
        owingTop.remove(col);
        waiting.remove(col);
        unpark(col);
        if (falling.get(col) == g) {
            falling.remove(col);
            fallQueue.remove(col);
            fallRefused.remove(col);
        }
    }

    /** Entries dropped and the thickness they listed (m), by reconciliation and by floors that moved. */
    public double droppedM() {
        return layer.droppedM;
    }

    public long droppedEntries() {
        return layer.dropped;
    }

    // ---- verification ----

    /** Compares stored sections that waited with the world, within the budget; {@code all} false: only those of {@code chunk}. */
    public void verify(HostWorld world, boolean all, long chunk, StepBudget budget) {
        if (unverified.isEmpty()) return;
        for (LongIterator it = unverified.iterator(); it.hasNext() && !budget.spent(); ) {
            long section = it.nextLong();
            if (!all && Keys.column(Keys.sectionX(section), Keys.sectionZ(section)) != chunk) continue;
            if (ground.verify(section, world)) it.remove();
            budget.work(4);
        }
    }

    public boolean hasUnverified() {
        return !unverified.isEmpty();
    }

    /** Chunks where stored ground waits to be compared with the world. */
    public void pendingChunks(java.util.function.LongConsumer chunkKeys) {
        for (long section : unverified) chunkKeys.accept(Keys.column(Keys.sectionX(section), Keys.sectionZ(section)));
    }

    // ---- booking ----

    /**
     * Lava froze and its rock is in the world: {@code rock} blocks over the floor at {@code base}, and
     * {@code residualM} more no block shows. An entry the floor block had carries on under it.
     *
     * @param veneerM what the column held over its floor block before the lava came (m at {@code blockM})
     */
    public void lavaFroze(int x, int z, int base, int rock, double residualM, double veneerM, double blockM, double frozenC, double slabM,
            double frozenAtS, double heatedS, double silica, BlockKind kind, boolean belowWater) {
        lavaFroze(x, z, base, rock, residualM, veneerM, blockM, frozenC, slabM, frozenAtS, heatedS, silica, kind, belowWater,
                DepositGround.NO_Y, DepositGround.NO_Y, 0, 0);
    }

    /**
     * {@link #lavaFroze(int, int, int, int, double, double, double, double, double, double, double, double, BlockKind, boolean)}
     * of a drained lava tube (products P18c): its rock stands over a void {@code voidM} high under a roof {@code roofM} thick,
     * whose top is the top of this rock. The void is no deposit: the layer the lava leaves is its rock only. {@code voidBaseY}
     * to {@code voidTopY} are the blocks the void is drawn as ({@link DepositGround#NO_Y}: none, it is thinner than a block
     * and not drawn as a passage). A column keeps one void: a later tube over it takes its place, a flow without one leaves it.
     */
    public void lavaFroze(int x, int z, int base, int rock, double residualM, double veneerM, double blockM, double frozenC, double slabM,
            double frozenAtS, double heatedS, double silica, BlockKind kind, boolean belowWater, int voidBaseY, int voidTopY,
            double voidM, double roofM) {
        int topY = base + rock;
        long oldKey = Keys.regionOf(x, base, z), newKey = Keys.regionOf(x, topY, z);
        int local = DepositGround.local(x, z);
        DepositGround.Region oldRegion = ground.region(oldKey);
        Column under = oldRegion.columns.get(local);
        boolean continues = under != null && under.topY == base;
        if (under != null) {
            oldRegion.remove(local);
            dirty(oldKey, oldRegion);
            if (!continues) forget(x, z, under);
        }
        Column g;
        if (continues) {
            // Blocks booked and not written yet stay owed: the lava's rock lies on the floor the world shows, and the
            // deposit under it is still owed thickness. It is written on top, where the column's surface now is, so
            // the blocks hold every booked metre; the layers keep the order things fell in.
            g = under;
            g.rescale(blockM);
        } else {
            g = fresh(x, z, base, blockM);
        }
        DepositGround.Region region = ground.region(newKey);
        Column there = region.put(local, g);
        if (there != null && there != g) forget(x, z, there);
        g.topY = topY;
        g.residualM = (float) residualM;
        g.blockM = (float) blockM;
        g.frozenC = (float) frozenC;
        g.slabM = (float) slabM;
        g.frozenAtS = frozenAtS;
        g.heatedS = (float) heatedS;
        g.silica = (float) silica;
        g.lastAtS = frozenAtS;
        g.belowWater = belowWater;
        boolean hollow = voidM > 0;
        if (hollow) {
            g.voidBaseY = voidBaseY;
            g.voidTopY = voidTopY;
            g.voidM = (float) voidM;
            g.tubeRoofM = (float) roofM;
            g.voidOverM = 0;
        }
        double thickness = Math.max(0, rock * blockM + residualM - veneerM - (hollow ? voidM : 0));
        // rock over a void the column kept loads its roof (P18e)
        if (!hollow && g.roofedVoid()) g.voidOverM += (float) thickness;
        g.push((float) thickness, kind, Source.LAVA, (float) silica, (float) frozenC, frozenAtS);
        // nothing that grew on the column lives under lava rock: its succession begins on the rock (P25)
        g.kill(SuccessionConstants.ALL, frozenAtS);
        bookedM += thickness;
        dirty(newKey, region);
        // a gameplay reward: off, it is not asked, and the ledger runs as without it
        if (geodes != null && geodes.enabled()) geodes.lavaFroze(x, z, g, context.ambientC(x, z), context.diffusivity());
        hot(x, z, g, kind);
        if (g.owed > 0) queue(Keys.column(x, z), topY);
        moved(x, z, topY, belowWater);
        if (!hollow) loaded(x, z, g);
    }

    private Column fresh(int x, int z, int floorY, double blockM) {
        Column g = new Column();
        g.topY = g.baseY = floorY;
        g.blockM = (float) blockM;
        BlockKind substrate = reads.cached(x, z) && reads.floorY(x, z, floorY) == floorY ? reads.surfaceKind(x, z) : null;
        g.substrate = (byte) (substrate == null ? BlockKind.OTHER : substrate).ordinal();
        return g;
    }

    /**
     * A product left {@code thicknessM} of {@code kind} on the column whose floor is at {@code floorY}:
     * listed at once, its blocks raised whenever the deposit no block shows passes a block's length.
     * The chunk need not be loaded; the blocks are written when it is.
     *
     * @param blockM the depositing product's block length (m)
     * @param tempC its temperature as it came to rest (°C)
     * @param atS when, on the world's clock
     * @param belowWater it settled through standing water to the floor
     * @return blocks it raised
     */
    public int book(int x, int z, int floorY, double thicknessM, double blockM, BlockKind kind, Source source, double silicaWt,
            double tempC, double atS, boolean belowWater) {
        return book(x, z, floorY, thicknessM, blockM, kind, source, silicaWt, tempC, atS, belowWater, 0);
    }

    /**
     * {@link #book}, with a display thickness ({@code scale.ashDisplayThickness}, D5): a block is raised
     * as soon as the deposit no block shows reaches {@code displayM}, not a block's length. The block then
     * stands ahead of the deposit, and the residual is negative by what the deposit still lacks of it, so
     * the next block comes when the true thickness passes the next block's length plus {@code displayM}.
     * Block n of a column therefore shows at a thickness of (n − 1) blocks + {@code displayM}: at most one
     * block more than the deposit holds. The layers keep the true thickness.
     *
     * @param displayM true metres; 0, or a block's length or more, raises blocks at a block's length
     */
    public int book(int x, int z, int floorY, double thicknessM, double blockM, BlockKind kind, Source source, double silicaWt,
            double tempC, double atS, boolean belowWater, double displayM) {
        if (!(thicknessM > 0) || !(blockM > 0) || floorY == HostWorld.UNKNOWN) return 0;
        long regionKey = Keys.regionOf(x, floorY, z);
        int local = DepositGround.local(x, z);
        DepositGround.Region region = ground.region(regionKey);
        Column g = region.columns.get(local);
        if (g != null && g.topY != floorY) {
            region.remove(local);
            forget(x, z, g);
            g = null;
        }
        if (g == null) region.put(local, g = fresh(x, z, floorY, blockM));
        bookedM += thicknessM;
        // the column's own block length: what comes at another scale is the same share of a block
        float th = (float) (thicknessM / blockM * g.blockM);
        double ambient = context.ambientC(x, z);
        double nowC = g.slabM > 0 ? temperatureC(g, ambient) : ambient;
        warmSlab(g, th, volumetricHeat(kind), tempC, slabHeat(g), nowC, ambient);
        g.frozenAtS = atS;
        g.heatedS = 0;
        g.silica = (float) silicaWt;
        g.lastAtS = Math.max(g.lastAtS, atS);
        g.belowWater = belowWater;
        g.push(th, kind, source, (float) silicaWt, (float) tempC, atS);
        if (g.roofedVoid()) g.voidOverM += th;
        plants(g, thicknessM, source, tempC, atS);
        g.residualM += th;
        // the thickness at which the next block shows, in the column's lengths
        float first = displayM > 0 ? (float) Math.min(g.blockM, displayM / blockM * g.blockM) : g.blockM;
        // a column coming down (a fallen roof, erosion: P26b) keeps the blocks this deposit fills, unless their writes are on their way
        if (g.fallTo != DepositGround.NO_Y && !fallFlight.containsKey(Keys.column(x, z))) {
            boolean before = DepositGround.Region.owing(g);
            while (g.fallTo != DepositGround.NO_Y && g.residualM + (g.topY - g.fallTo) * g.blockM >= first) {
                g.fallTo++;
                if (g.fallTo >= g.topY) g.fallTo = DepositGround.NO_Y;
            }
            region.changed(g, before);
        }
        int raised = 0;
        while (g.residualM >= first) {
            g.residualM -= g.blockM;
            raised++;
        }
        // rounding; a column coming down is below its top block by the blocks still to go (P26b)
        float ahead = g.fallTo != DepositGround.NO_Y ? (g.topY - g.fallTo) * g.blockM : 0;
        if (first >= g.blockM && g.residualM + ahead < 0) g.residualM = -ahead;
        hot(x, z, g, kind);
        if (raised > 0) {
            region.owe(g, raised);
            queue(Keys.column(x, z), g.topY);
        }
        dirty(regionKey, region);
        loaded(x, z, g);
        if (bookings != null) bookings.booked(x, z, g, source, thicknessM);
        return raised;
    }

    /** Thickness taken off deposits by {@link #erode} (m, at the eroding product's block length) since this object was made. */
    public double erodedM;

    /** Whether a block write of a column is on its way: its deposit or a block it is losing. {@link #erode} waits for the answer. */
    public boolean writing(int x, int z) {
        long col = Keys.column(x, z);
        return inFlight.contains(col) || fallFlight.containsKey(col);
    }

    /**
     * Takes {@code thicknessM} off the top of the deposit of the column whose floor is at {@code floorY} (products P26b,
     * shared with the scars of P23): the top layers lose it in order, and no more than they list. Blocks owed and not
     * written yet go first; then the deposit's own blocks are taken away a block at a time by {@link #drain}, as a fallen
     * roof's top (air, or water under water; never a player's block, G6), and the column's top comes down as each goes. A
     * block goes once the deposit under its top lacks a whole block, as {@link #book} raises one.
     *
     * @param blockM the eroding product's block length (m)
     * @return the thickness taken (true metres at {@code blockM}); 0 where nothing is listed on that floor; NaN where a
     *     write of the column is on its way ({@link #writing}): nothing was taken, ask again once it is answered
     */
    public double erode(int x, int z, int floorY, double thicknessM, double blockM) {
        if (!(thicknessM > 0) || !(blockM > 0) || floorY == HostWorld.UNKNOWN) return 0;
        long regionKey = Keys.regionOf(x, floorY, z), col = Keys.column(x, z);
        DepositGround.Region region = ground.region(regionKey);
        Column g = region.columns.get(DepositGround.local(x, z));
        if (g == null || g.topY != floorY || g.layers() == 0) return 0;
        if (writing(x, z)) return Double.NaN;
        boolean before = DepositGround.Region.owing(g);
        float th = g.take((float) (thicknessM / blockM * g.blockM));
        if (!(th > 0)) return 0;
        double block = g.blockM;
        // the top the column is coming down to, and the deposit over it
        int top = g.fallTo != DepositGround.NO_Y ? g.fallTo : g.topY;
        double residual = g.residualM + (g.topY - top) * block - th;
        while (residual <= -block && g.owed > 0) {
            g.owed--;
            residual += block;
        }
        while (residual <= -block && top > g.baseY) {
            top--;
            residual += block;
        }
        // nothing left to take away: what the layers no longer list was never shown (rounding)
        if (residual < 0 && g.owed == 0 && top == g.baseY) residual = 0;
        g.fallTo = top < g.topY ? top : DepositGround.NO_Y;
        g.residualM = (float) (residual - (g.topY - top) * block);
        g.slabM = Math.max(0, g.slabM - th);
        if (g.voidOverM > 0) g.voidOverM = Math.max(0, g.voidOverM - th);
        region.changed(g, before);
        dirty(regionKey, region);
        double taken = th / block * blockM;
        erodedM += taken;
        if (g.owed == 0 && !g.falling()) {
            owing.remove(col);
            owingTop.remove(col);
            unpark(col);
        }
        if (g.falling() && falling.get(col) != g) {
            falling.put(col, g);
            owing.remove(col); // its deposit blocks wait for its top to come down ({@link #queue})
            fallQueue.add(col);
        }
        return taken;
    }

    /**
     * What a booking does to the plants of its column (P25): every deposit buries them by its true thickness
     * ({@code thicknessM}, never the display thickness), and each life form buried past what it survives dies
     * ({@link Column#bury}). Lava and a debris avalanche leave nothing standing (del Moral and Grishin 1999), nor does a
     * deposit that came to rest hotter than roots live in ({@link EffectRules#PLANT_C}): a density current's, a hot bomb's.
     */
    private static void plants(Column g, double thicknessM, Source source, double tempC, double atS) {
        g.bury(thicknessM, atS);
        if (source == Source.LAVA || source == Source.AVALANCHE || tempC > EffectRules.PLANT_C) g.kill(SuccessionConstants.ALL, atS);
    }

    /**
     * Something other than a deposit killed the plants of the column whose floor is at {@code floorY} (P25): heat or acid
     * gas from the ground, a density current that passed without leaving anything. The life forms in {@code killed}
     * (a mask of {@link SuccessionConstants}) die at {@code atS}, on the column's entry, made if there is none and
     * carrying no layers, so the succession after it has a clock. An entry of another floor is left as it is: the
     * disturbance is not booked. The caller makes sure the region is in memory ({@link #ready}).
     */
    public void disturbed(int x, int z, int floorY, int killed, double atS, double blockM) {
        if ((killed & SuccessionConstants.ALL) == 0 || floorY == HostWorld.UNKNOWN || !(blockM > 0)) return;
        long regionKey = Keys.regionOf(x, floorY, z);
        int local = DepositGround.local(x, z);
        DepositGround.Region region = ground.region(regionKey);
        Column g = region.columns.get(local);
        if (g != null && g.topY != floorY) return;
        if (g == null) region.put(local, g = fresh(x, z, floorY, blockM));
        g.kill(killed, atS);
        dirty(regionKey, region);
        disturbances++;
    }

    /** Disturbances booked on columns by {@link #disturbed}, since this object was made. */
    public long disturbances;

    /**
     * Soluble fluoride on the surface of the column whose floor is at {@code floorY} (D29, products plan P7):
     * {@code kgPerM2} more, on its entry (made if there is none).
     */
    public void fluoride(int x, int z, int floorY, double kgPerM2, double blockM) {
        if (!(kgPerM2 > 0) || floorY == HostWorld.UNKNOWN) return;
        Column g = entryAt(x, z, floorY, blockM);
        g.solubleFKgPerM2 += (float) kgPerM2;
    }

    /** Pele's hair and tears (and of it the hair) that came to rest on the column whose floor is at {@code floorY} (kg/m²). */
    public void glass(int x, int z, int floorY, double glassKgPerM2, double hairKgPerM2, double blockM) {
        if (!(glassKgPerM2 > 0) || floorY == HostWorld.UNKNOWN) return;
        Column g = entryAt(x, z, floorY, blockM);
        g.glassKgPerM2 += (float) glassKgPerM2;
        g.hairKgPerM2 += (float) Math.clamp(hairKgPerM2, 0, glassKgPerM2);
    }

    /**
     * The entry of the column whose floor is at {@code floorY}, made if there is none (an entry left from another
     * floor is forgotten), and marked changed: for the fields a product keeps on it, such as the load on a roof
     * over that floor. Never reads the world but for the substrate of a new entry where it is cached.
     */
    public Column entryAt(int x, int z, int floorY, double blockM) {
        long regionKey = Keys.regionOf(x, floorY, z);
        int local = DepositGround.local(x, z);
        DepositGround.Region region = ground.region(regionKey);
        Column g = region.columns.get(local);
        if (g != null && g.topY != floorY) {
            region.remove(local);
            forget(x, z, g);
            g = null;
        }
        if (g == null) region.put(local, g = fresh(x, z, floorY, blockM));
        dirty(regionKey, region);
        return g;
    }

    // ---- tube roofs under loads (products P18e) ----

    /** Roofs of voids that fell in under a load since this object was made, and their rock that became rubble (m, at each column's length). */
    public long roofsFallen;
    public double fallenRoofM;

    /** Columns whose fallen roof has blocks left to write, by column, and those of them waiting for their writes. */
    private final Long2ObjectOpenHashMap<Column> falling = new Long2ObjectOpenHashMap<>();
    private final LongLinkedOpenHashSet fallQueue = new LongLinkedOpenHashSet();
    /** Writes of a fallen roof on their way, by column, and the columns one of whose writes was refused meanwhile. */
    private final Long2IntOpenHashMap fallFlight = new Long2IntOpenHashMap();
    private final LongOpenHashSet fallRefused = new LongOpenHashSet();
    /** Columns whose fallen roof had a write refused, by chunk: tried again when it loads. */
    private final Long2ObjectOpenHashMap<LongArrayList> fallParked = new Long2ObjectOpenHashMap<>();

    /**
     * The load on the roof of a column's void (Pa): the weight of what was laid on it since it formed ({@code voidOverM},
     * the top of the layers, each at its kind's density), and of the tephra and water a player's roof over the column
     * carries (P7), which its walls bring down onto it.
     */
    public double voidRoofLoadPa(Column g) {
        double kg = g.roofKgPerM2 + g.roofWaterKgPerM2, left = g.voidOverM;
        for (int i = 0; i < g.layers() && left > 0; i++) {
            double t = Math.min(left, g.thicknessM(i));
            kg += t * me.alex4386.typhon.core.field.RockTable.density(g.kind(i));
            left -= t;
        }
        return kg * me.alex4386.typhon.core.physics.Magma.GRAVITY;
    }

    /**
     * The load (Pa) the roof of a column's void carries beyond what lies on it: its {@link TubeRoof#capacityPa} as a beam of
     * the lava's crust strength and density, less {@link #voidRoofLoadPa}. Below 0 where it no longer stands; +∞ where the
     * column has no roofed void. The span is the run of neighbouring columns with a roofed void across the narrower axis
     * ({@link TubeRoof#MAX_SPAN_CELLS} on each side), times the block; a lone one holds a tube of {@code tubeWidthM}, as a
     * molten roof does ({@link TubeRoof#spanM}). Neighbours in a region not in memory end the run. Reads nothing from the world.
     */
    public double roofSparePa(int x, int z, Column g) {
        if (g == null || !g.roofedVoid() || g.falling()) return Double.POSITIVE_INFINITY;
        LavaConfig rock = context.surface();
        int across = Math.min(voidRun(x, z, g, 1, 0) + voidRun(x, z, g, -1, 0), voidRun(x, z, g, 0, 1) + voidRun(x, z, g, 0, -1)) + 1;
        double span = across == 1 ? Math.min(rock.tubeWidthM, g.blockM) : across * (double) g.blockM;
        return TubeRoof.capacityPa(g.tubeRoofM, span, rock.densityKgPerM3, rock.crustTensileStrengthPa) - voidRoofLoadPa(g);
    }

    /** {@link #roofSparePa(int, int, Column)} of the column whose floor is at {@code floorY}, as far as its region is in memory. */
    public double roofSparePa(int x, int z, int floorY) {
        Column g = storedIfLoaded(x, floorY, z);
        return g == null || g.topY != floorY ? Double.POSITIVE_INFINITY : roofSparePa(x, z, g);
    }

    /** Columns with a roofed void beyond {@code x, z} in the direction {@code dx, dz}, up to {@link TubeRoof#MAX_SPAN_CELLS}. */
    private int voidRun(int x, int z, Column g, int dx, int dz) {
        int n = 0;
        while (n < TubeRoof.MAX_SPAN_CELLS) {
            int ax = x + dx * (n + 1), az = z + dz * (n + 1);
            DepositGround.Region region = ground.ifLoaded(Keys.regionOf(ax, g.topY, az));
            Column c = region == null ? null : region.columns.get(DepositGround.local(ax, az));
            if (c == null || !c.roofedVoid() || c.falling()) break;
            n++;
        }
        return n;
    }

    /** A load came on a column: the roof of its void falls in where it no longer stands. Answers whether it fell. */
    private boolean loaded(int x, int z, Column g) {
        if (!g.roofedVoid() || roofSparePa(x, z, g) >= 0) return false;
        fall(x, z, g, false);
        return true;
    }

    /**
     * The load on a player's roof over the column whose floor is at {@code floorY} changed (P7): the roof of a void under
     * it is checked. Answers whether it fell in.
     */
    public boolean roofLoaded(int x, int z, int floorY) {
        Column g = storedIfLoaded(x, floorY, z);
        return g != null && g.topY == floorY && loaded(x, z, g);
    }

    /**
     * Molten lava {@code loadPa} heavy stands on the column whose floor is at {@code floorY} ({@code LavaField}). Where the
     * roof of a void under it no longer stands, it falls in: its rock becomes rubble in the void, the column's blocks
     * stay (the top block then stands ahead of the rock), and the lava takes the room the void left. Answers the void's
     * height as a share of a block, by which the lava's floor drops; 0 where the roof stands or there is none; NaN where
     * the room is not the lava's to take within its floor block (a void drawn two blocks or more, the rock under the lava
     * then shown more than a block ahead of itself, or the floor dropping {@code roomShare} of a block or more): then the
     * roof is checked again when the lava's rock is booked on it.
     */
    public double roofUnderLava(int x, int z, int floorY, double loadPa, double roomShare) {
        Column g = storedIfLoaded(x, floorY, z);
        if (g == null || g.topY != floorY || !g.roofedVoid() || g.falling() || roofSparePa(x, z, g) >= loadPa) return 0;
        double share = g.voidM / g.blockM;
        if (g.voidTopY != g.voidBaseY || !(g.residualM - g.voidM > -g.blockM) || !(share < roomShare)) return Double.NaN;
        fall(x, z, g, true);
        return share;
    }

    /**
     * The roof of a column's void falls in: a skylight (products P18e). Its rock becomes rubble ({@link BlockKind#DEBRIS},
     * G3) where it lay in the layers, so every thickness stays; the rubble fills the void from its floor by the roof's
     * volume and the column comes down by the void's height, with what lay on the roof. In blocks: the void's blocks are
     * filled from the lowest by as many as the roof had, and as many blocks as the void had are taken off the top (over
     * the residual, which keeps the metres), so the blocks are conserved too. The column has no void left: what the rubble
     * does not fill is open to the sky, the column's air over its new top. Under molten lava ({@code underLava}) the
     * blocks stay and the lava takes that room instead ({@link #roofUnderLava}). The blocks are written by {@link #drain}
     * before any deposit block, and the top comes down a block at a time as each is taken away.
     */
    private void fall(int x, int z, Column g, boolean underLava) {
        long regionKey = Keys.regionOf(x, g.topY, z);
        DepositGround.Region region = ground.region(regionKey);
        boolean before = DepositGround.Region.owing(g);
        double block = g.blockM, voidM = g.voidM;
        boolean drawn = g.voidBaseY != DepositGround.NO_Y;
        g.relabel(g.voidOverM, g.voidOverM + g.tubeRoofM, BlockKind.DEBRIS);
        roofsFallen++;
        fallenRoofM += g.tubeRoofM;
        if (underLava) {
            g.residualM -= (float) voidM;
            if (drawn) {
                g.debrisLo = g.voidBaseY;
                g.debrisHi = g.voidTopY;
            }
        } else {
            int voidBlocks = drawn ? g.voidTopY - g.voidBaseY + 1 : 0;
            int top = g.topY - voidBlocks;
            double residual = g.residualM + voidBlocks * block - voidM;
            while (residual <= -block) {
                top--;
                residual += block;
            }
            while (residual >= block && top < g.topY) {
                top++;
                residual -= block;
            }
            int filled = Math.min(g.voidTopY, top);
            if (drawn && g.voidBaseY <= filled) {
                g.debrisLo = g.voidBaseY;
                g.debrisHi = filled;
            }
            if (top < g.topY) g.fallTo = top;
            g.residualM = (float) (residual - (g.topY - top) * block);
        }
        g.voidBaseY = g.voidTopY = DepositGround.NO_Y;
        g.voidM = g.tubeRoofM = g.voidOverM = 0;
        region.changed(g, before);
        dirty(regionKey, region);
        if (!g.falling()) return;
        long col = Keys.column(x, z);
        falling.put(col, g);
        owing.remove(col); // its deposit blocks wait for the fall ({@link #queue})
        fallQueue.add(col);
    }

    /**
     * Queues the blocks of fallen roofs, a column at a time, within the allowance: the rubble into the void, lowest first,
     * then the top taken down (air, or water under water). Only air is filled and only natural ground or air is taken away:
     * never a player's block (G6). A column with writes on their way waits for their answers.
     */
    private int drainFalls(int allowance, StepBudget budget) {
        while (allowance > 0 && !fallQueue.isEmpty()) {
            long col = fallQueue.removeFirstLong();
            budget.work(1);
            Column g = falling.get(col);
            if (g == null || !g.falling()) {
                endFall(col);
                continue;
            }
            int x = Keys.columnX(col), z = Keys.columnZ(col), sent = 0;
            Palette.SilicaClass silica = Palette.SilicaClass.of(g.silica);
            if (g.debrisLo != DepositGround.NO_Y) {
                for (int y = g.debrisLo; y <= g.debrisHi && allowance > 0; y++, allowance--, sent++)
                    writer.place(BlockWriter.DEPOSIT, x, y, z, BlockKind.DEBRIS, BlockWriter.MODE_FILL, HostWorld.AXIS_Y, silica);
            }
            if (g.fallTo != DepositGround.NO_Y) {
                BlockKind open = g.belowWater ? BlockKind.WATER : BlockKind.AIR;
                for (int y = g.topY; y > g.fallTo && allowance > 0; y--, allowance--, sent++)
                    writer.place(BlockWriter.DEPOSIT, x, y, z, open, BlockWriter.MODE_POOL, HostWorld.AXIS_Y, silica);
            }
            fallFlight.put(col, sent);
        }
        return allowance;
    }

    /** The receipt of a fallen roof's block: the rubble's lowest block is in, or the top came down by one. */
    private void fallReceipt(int x, int y, int z, byte mode, boolean done) {
        long col = Keys.column(x, z);
        Column g = falling.get(col);
        if (g != null) {
            if (!done) fallRefused.add(col);
            else if (mode == BlockWriter.MODE_FILL) {
                if (y == g.debrisLo) filled(x, z, g);
            } else if (y == g.topY && g.fallTo != DepositGround.NO_Y) {
                taken(x, z, g);
            }
        }
        if (fallFlight.addTo(col, -1) > 1) return;
        fallFlight.remove(col);
        Column now = falling.get(col);
        if (now == null) {
            fallRefused.remove(col);
            return;
        }
        if (!now.falling()) {
            endFall(col);
            return;
        }
        if (fallRefused.remove(col)) {
            long chunk = Keys.column(x >> 4, z >> 4);
            LongArrayList list = fallParked.get(chunk);
            if (list == null) fallParked.put(chunk, list = new LongArrayList());
            if (!list.contains(col)) list.add(col);
        } else {
            fallQueue.add(col);
        }
    }

    /** The rubble's lowest block left to write is in. */
    private void filled(int x, int z, Column g) {
        long regionKey = Keys.regionOf(x, g.topY, z);
        DepositGround.Region region = ground.region(regionKey);
        boolean before = DepositGround.Region.owing(g);
        if (g.debrisLo < g.debrisHi) {
            g.debrisLo++;
        } else {
            g.debrisLo = g.debrisHi = DepositGround.NO_Y;
        }
        region.changed(g, before);
        dirty(regionKey, region);
    }

    /** The top block of a fallen roof's column was taken away: the column's top is the block under it. */
    private void taken(int x, int z, Column g) {
        int y = g.topY, local = DepositGround.local(x, z);
        long oldKey = Keys.regionOf(x, y, z), newKey = Keys.regionOf(x, y - 1, z);
        DepositGround.Region region = ground.region(oldKey);
        boolean before = DepositGround.Region.owing(g);
        if (oldKey != newKey) {
            region.remove(local);
            dirty(oldKey, region);
        }
        g.topY = y - 1;
        g.residualM += g.blockM;
        if (g.baseY > g.topY) g.baseY = g.topY;
        if (g.topY == g.fallTo) g.fallTo = DepositGround.NO_Y;
        if (oldKey != newKey) {
            region = ground.region(newKey);
            Column there = region.put(local, g);
            if (there != null && there != g) forget(x, z, there);
        } else {
            region.changed(g, before);
        }
        dirty(newKey, region);
        long col = Keys.column(x, z);
        if (owingTop.containsKey(col)) owingTop.put(col, g.topY);
        if (parkedTop.containsKey(col)) parkedTop.put(col, g.topY);
        reads.invalidate(x, z);
        moved(x, z, g.topY, g.belowWater);
    }

    /** A fallen roof's blocks are all written: its column's deposit blocks go on. */
    private void endFall(long col) {
        Column g = falling.remove(col);
        fallRefused.remove(col);
        if (g != null && g.owed > 0 && owingTop.containsKey(col) && !inFlight.contains(col) && !waiting.contains(col)) owing.add(col);
    }

    /** Columns whose fallen roof has blocks left to write. */
    public int fallingColumns() {
        return falling.size();
    }

    /**
     * The warm top after {@code th} of a deposit at {@code tempC} came on a column whose warm top was
     * {@code g.slabM} at {@code nowC}: the heat over the air both hold is kept, in the thickness of the
     * hotter one at its temperature. Each holds ρ c × thickness × (T − ambient) per area; the other's
     * heat counts as the thickness of the hotter that holds as much. A cold pile under a hot layer then
     * adds nothing to the slab, and a cold layer on a warm slab adds nothing to its heat (the
     * insulation it gives is left out; flag).
     *
     * @param newHeat ρ c of the new deposit (J/m³/K); {@code oldHeat} that of the warm top
     */
    static void warmSlab(Column g, float th, double newHeat, double tempC, double oldHeat, double nowC, double ambientC) {
        double newExcess = newHeat * th * Math.max(0, tempC - ambientC);
        double oldExcess = oldHeat * g.slabM * Math.max(0, nowC - ambientC);
        boolean newHotter = tempC >= nowC;
        double refC = newHotter ? tempC : nowC, refHeat = newHotter ? newHeat : oldHeat;
        if (!(refC > ambientC) || !(refHeat > 0)) {
            // neither is warmer than the air: the new deposit is the top
            g.frozenC = (float) tempC;
            g.slabM = th;
            return;
        }
        g.frozenC = (float) refC;
        g.slabM = (float) ((newExcess + oldExcess) / (refHeat * (refC - ambientC)));
    }

    /** ρ c of a deposit's kind (J/m³/K), from the rock table. */
    static double volumetricHeat(BlockKind kind) {
        return me.alex4386.typhon.core.field.RockTable.density(kind) * me.alex4386.typhon.core.field.RockTable.specificHeat(kind);
    }

    /** ρ c of a column's warm top: the listed layers it reaches into, by thickness. */
    private static double slabHeat(Column g) {
        double left = g.slabM, sum = 0, weight = 0;
        for (int i = 0; i < g.layers() && left > 0; i++) {
            double t = Math.min(left, g.thicknessM(i));
            sum += t * volumetricHeat(g.kind(i));
            weight += t;
            left -= t;
        }
        return weight > 0 ? sum / weight : 0;
    }

    /**
     * The column owes blocks over the floor at {@code topY}: it waits for a write, unless one is on its
     * way (the answer queues it again) or it is parked (its chunk or column has to change first).
     */
    private void queue(long col, int topY) {
        if (isParked(col)) {
            parkedTop.put(col, topY);
            return;
        }
        owingTop.put(col, topY);
        // the blocks of a roof that fell in go first: the column waits until they are written
        if (!falling.isEmpty() && falling.containsKey(col)) return;
        if (!inFlight.contains(col) && !waiting.contains(col)) owing.add(col);
    }

    // ---- hot columns (radiant heat, P29) ----

    /**
     * A column whose top deposit still radiates at least {@link me.alex4386.typhon.core.radiant.Radiance#Q_FLOOR}:
     * its entry, the ρc of the kind booked last, and the clock time it falls under that floor. Kept for the column while
     * it stays listed (a booking again updates it), and where it sits in its expiry bucket.
     */
    private static final class HotColumn {
        Column column;
        final int x, z;
        double volumetricHeat, expiryS;
        /** Its bucket and its place there, or null while unlisted. */
        HotBucket bucket;
        int slot;

        HotColumn(int x, int z) {
            this.x = x;
            this.z = z;
        }
    }

    /**
     * The hot columns whose expiry falls in one span of {@link #HOT_BUCKET_S} on the clock, unordered: an entry leaves by
     * moving the last into its place.
     */
    private static final class HotBucket {
        long key;
        HotColumn[] entries = new HotColumn[4];
        int size;

        void add(HotColumn h) {
            if (size == entries.length) entries = java.util.Arrays.copyOf(entries, 2 * size);
            h.bucket = this;
            h.slot = size;
            entries[size++] = h;
        }

        void remove(HotColumn h) {
            HotColumn last = entries[--size];
            entries[h.slot] = last;
            last.slot = h.slot;
            entries[size] = null;
            h.bucket = null;
        }
    }

    /** A hot column as {@link #readHot} found it. */
    public static final class HotRead {
        public int x, z, topY;
        public double frozenC, slabM, frozenAtS, volumetricHeat, expiryS;
    }

    /**
     * Span of the clock one expiry bucket holds (s). Not physics: the expiries are kept exact and each is checked against the
     * clock, so it only sets how many entries {@link #pruneHot} looks at in the bucket the clock is in (flag).
     */
    static final double HOT_BUCKET_S = 1;

    /**
     * Hot columns by column key, and the same entries in expiry buckets: the buckets by key ({@link #HOT_BUCKET_S} spans
     * of the clock), and their keys in a heap, earliest first. An entry replaced or forgotten leaves its bucket in place,
     * so they hold one entry per hot column. A bucket emptied that way is dropped; its key stays in the heap until the clock
     * reaches it or the heap is rebuilt. Memory only: never saved.
     */
    private final Long2ObjectOpenHashMap<HotColumn> hot = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<HotBucket> hotBuckets = new Long2ObjectOpenHashMap<>();
    private final it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue hotBucketKeys = new it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue();
    /** Buckets emptied, kept for the next bucket made: the hot list makes and drops them all the time. */
    private final java.util.ArrayDeque<HotBucket> spareBuckets = new java.util.ArrayDeque<>();

    /** Takes a column off the hot list, from both the map and its bucket. */
    private void unlistHot(long col) {
        HotColumn h = hot.remove(col);
        if (h != null) unbucket(h);
    }

    private void unbucket(HotColumn h) {
        HotBucket b = h.bucket;
        if (b == null) return;
        b.remove(h);
        if (b.size == 0) {
            hotBuckets.remove(b.key);
            spare(b);
        }
    }

    private void spare(HotBucket b) {
        if (spareBuckets.size() < 64) spareBuckets.addLast(b);
    }

    /** The bucket an expiry falls in. */
    private static long hotKey(double expiryS) {
        return (long) Math.floor(expiryS / HOT_BUCKET_S);
    }

    private void bucket(HotColumn h) {
        long key = hotKey(h.expiryS);
        HotBucket b = hotBuckets.get(key);
        if (b == null) {
            b = spareBuckets.pollLast();
            if (b == null) b = new HotBucket();
            b.key = key;
            hotBuckets.put(key, b);
            // keys of emptied buckets wait in the heap: rebuilt from the buckets when they outnumber them
            if (hotBucketKeys.size() > 2 * hotBuckets.size() + 256) {
                hotBucketKeys.clear();
                for (it.unimi.dsi.fastutil.longs.LongIterator it = hotBuckets.keySet().iterator(); it.hasNext(); ) hotBucketKeys.enqueue(it.nextLong());
            } else {
                hotBucketKeys.enqueue(key);
            }
        }
        b.add(h);
    }

    /**
     * A deposit was booked on a column: if it is hotter than the air it is listed until its exitance
     * falls under the floor, a time solved once here ({@link me.alex4386.typhon.core.radiant.Radiance#depositExpiryS}).
     */
    private void hot(int x, int z, Column g, BlockKind kind) {
        long col = Keys.column(x, z);
        double ambient = context.ambientC(x, z);
        if (!(g.frozenC > ambient) || !(g.slabM > 0)) {
            unlistHot(col);
            return;
        }
        me.alex4386.typhon.core.lava.LavaConfig surface = context.surface();
        double rhoC = volumetricHeat(kind);
        double expiry = g.frozenAtS + me.alex4386.typhon.core.radiant.Radiance.depositExpiryS(g.frozenC, g.slabM, context.diffusivity(), rhoC,
                ambient, surface.emissivity, surface.convectionWPerM2K, me.alex4386.typhon.core.radiant.Radiance.Q_FLOOR);
        if (!(expiry > context.clockS())) {
            unlistHot(col);
            return;
        }
        // taken off and put back, as a new entry would be: the map's order (read by {@link #hotKeys}) stays the one it was
        HotColumn h = hot.remove(col);
        if (h == null) h = new HotColumn(x, z);
        h.column = g;
        h.volumetricHeat = rhoC;
        h.expiryS = expiry;
        if (h.bucket != null && h.bucket.key != hotKey(expiry)) unbucket(h);
        if (h.bucket == null) bucket(h);
        hot.put(col, h);
    }

    /** Drops the hot columns whose time is past: called by {@link #drain}, whether anything reads them or not. */
    public void pruneHot() {
        if (hotBucketKeys.isEmpty()) return;
        double now = context.clockS();
        while (!hotBucketKeys.isEmpty()) {
            long key = hotBucketKeys.firstLong();
            // a bucket wholly after now: so are all after it
            if (key * HOT_BUCKET_S > now) return;
            HotBucket b = hotBuckets.get(key);
            if (b != null) {
                for (int i = b.size - 1; i >= 0; i--) {
                    HotColumn h = b.entries[i];
                    if (!(h.expiryS <= now)) continue;
                    b.remove(h);
                    hot.remove(Keys.column(h.x, h.z));
                }
                // the bucket the clock is in: its later entries stay, and so does its key
                if (b.size > 0) return;
                hotBuckets.remove(key);
                spare(b);
            }
            hotBucketKeys.dequeueLong();
        }
    }

    /** Columns listed hot now. */
    public int hotColumns() {
        return hot.size();
    }

    /** Entries in the expiry buckets: always {@link #hotColumns()}. For tests. */
    int hotExpiryEntries() {
        int n = 0;
        for (HotBucket b : hotBuckets.values()) n += b.size;
        return n;
    }

    /** The keys of the hot columns now: a copy, for a cursor over several ticks; {@link #readHot} skips those gone since. */
    public long[] hotKeys() {
        return hot.keySet().toLongArray();
    }

    /** {@link #hotKeys()} into a list of the caller's, emptied first, in the same order. */
    public void hotKeys(it.unimi.dsi.fastutil.longs.LongArrayList into) {
        into.clear();
        for (it.unimi.dsi.fastutil.longs.LongIterator it = hot.keySet().iterator(); it.hasNext(); ) into.add(it.nextLong());
    }

    /** A hot column's state, without changing anything; false if it is no longer listed. */
    public boolean readHot(long col, HotRead out) {
        HotColumn h = hot.get(col);
        if (h == null) return false;
        Column g = h.column;
        out.x = h.x;
        out.z = h.z;
        out.topY = g.topY;
        out.frozenC = g.frozenC;
        out.slabM = g.slabM;
        out.frozenAtS = g.frozenAtS;
        out.volumetricHeat = h.volumetricHeat;
        out.expiryS = h.expiryS;
        return true;
    }

    // ---- writing the owed blocks ----

    /** Columns that owe blocks, waiting or parked. */
    public int owingColumns() {
        return owingTop.size() + parkedTop.size();
    }

    /** Blocks owed in all columns. */
    public long owedBlocks() {
        long n = 0;
        for (Long2IntMap.Entry e : owingTop.long2IntEntrySet()) {
            Column g = entry(e.getLongKey(), e.getIntValue());
            if (g != null) n += g.owed;
        }
        for (LongArrayList list : parked.values()) {
            for (int i = 0; i < list.size(); i++) {
                Column g = entry(list.getLong(i), parkedTop.get(list.getLong(i)));
                if (g != null) n += g.owed;
            }
        }
        return n;
    }

    private final Long2IntOpenHashMap parkedTop = new Long2IntOpenHashMap();

    private Column entry(long col, int topY) {
        int x = Keys.columnX(col), z = Keys.columnZ(col);
        DepositGround.Region region = ground.region(Keys.regionOf(x, topY, z));
        Column g = region.columns.get(DepositGround.local(x, z));
        return g != null && g.topY == topY ? g : null;
    }

    /**
     * Queues the next owed block of as many columns as the writer's {@link BlockWriter#DEPOSIT}
     * allowance and the budget let: one block per column at a time, lowest first, so a column's
     * blocks go up in order. A column with a write on its way is out of the queue until the answer,
     * which puts it at the back: the work is the columns served, never the whole queue, and at least
     * one is served in every call. Those not reached are told to the writer as unmet. First takes up, within the budget, regions read back
     * after a restart whose owed columns wait again.
     */
    public void drain(StepBudget budget) {
        pruneHot();
        if (geodes != null) geodes.drain(writer, budget);
        if (!toResume.isEmpty()) ground.takeRead(toResume, key -> false, this::resume, budget);
        if (!wanted.isEmpty()) takeWanted(budget);
        if (writer == null) return;
        double now = holds.isEmpty() && waiting.isEmpty() ? 0 : context.clockS();
        if (holds.size() > holdsPruneAt) {
            holds.long2DoubleEntrySet().removeIf(e -> e.getDoubleValue() <= now && !waiting.contains(e.getLongKey()));
            holdsPruneAt = 2 * holds.size() + 256;
        }
        release(now, budget);
        int allowance = writer.allowance(BlockWriter.DEPOSIT);
        if (!fallQueue.isEmpty()) {
            allowance = drainFalls(allowance, budget);
            // a fallen roof's blocks go out before any deposit block: those of its column wait behind them
            if (!fallQueue.isEmpty()) {
                writer.unmet(BlockWriter.DEPOSIT, fallQueue.size() + owing.size());
                return;
            }
        }
        if (owing.isEmpty()) return;
        // the rock picks: read once a call; off, no pick is asked for
        boolean picks = context.rockPicks();
        // one column is served in every call, even with a budget the engines before took: owed blocks always get on. A held
        // column met on the way leaves the queue until its time: it is looked at once per hold, not on every call
        boolean served = false;
        while (allowance > 0 && !owing.isEmpty() && (!served || !budget.spent())) {
            long col = owing.removeFirstLong();
            budget.work(1);
            if (!holds.isEmpty() && holds.containsKey(col)) {
                double until = holds.get(col);
                if (now < until) {
                    waitFor(col, until);
                    continue;
                }
                holds.remove(col);
            }
            served = true;
            Column g = entry(col, owingTop.get(col));
            if (g == null || g.owed <= 0) {
                owingTop.remove(col);
                continue;
            }
            int x = Keys.columnX(col), z = Keys.columnZ(col);
            // the lowest owed block: its middle lies this deep under the top of the deposit
            // (a block shown ahead of its deposit has its middle above the top: the top layer)
            int i = g.layerAt(Math.max(0, g.residualM + (g.owed - 0.5) * g.blockM));
            BlockKind kind = i < 0 ? BlockKind.DEBRIS : g.kind(i);
            // a bomb's block may be written as a rock pick; the layer keeps its kind
            if (picks && i >= 0 && g.source(i) == DepositGround.Source.BALLISTIC)
                kind = me.alex4386.typhon.core.reward.RockPicks.pick(kind, g.silica(i), DepositGround.Source.BALLISTIC, x, g.topY + 1, z,
                        me.alex4386.typhon.core.reward.RockPicks.SEED);
            Palette.SilicaClass silica = Palette.SilicaClass.of(i < 0 ? g.silica : g.silica(i));
            writer.place(BlockWriter.DEPOSIT, x, g.topY + 1, z, kind, BlockWriter.MODE_COVER, HostWorld.AXIS_Y, silica);
            inFlight.add(col);
            allowance--;
            budget.work(1);
        }
        if (!owing.isEmpty()) writer.unmet(BlockWriter.DEPOSIT, owing.size());
    }

    /** A held column out of the queue until its time. */
    private record Waiting(double untilS, long col) {}

    /** Held columns out of the queue, by when they may be written; and which columns those are (a stale entry is skipped). */
    private final java.util.PriorityQueue<Waiting> waitQueue = new java.util.PriorityQueue<>(java.util.Comparator.comparingDouble(Waiting::untilS));
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet waiting = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    private void waitFor(long col, double untilS) {
        waiting.add(col);
        if (untilS < Double.POSITIVE_INFINITY) waitQueue.add(new Waiting(untilS, col)); // a hold without end waits for unhold
    }

    /** Ends the hold of a column (one without end, or not): its owed block is written in turn. */
    public void unhold(long col) {
        holds.remove(col);
        if (waiting.remove(col) && owingTop.containsKey(col) && !inFlight.contains(col)) owing.add(col);
    }

    /** Held columns whose time came go back to the queue, as far as the budget lets (the rest on the next call). */
    private void release(double now, StepBudget budget) {
        while (!waitQueue.isEmpty() && waitQueue.peek().untilS() <= now && !budget.spent()) {
            long col = waitQueue.poll().col();
            budget.work(1);
            if (!waiting.remove(col)) continue; // forgotten meanwhile
            double until = holds.get(col);
            if (until > now) {
                waitFor(col, until); // held again meanwhile
                continue;
            }
            holds.remove(col);
            if (owingTop.containsKey(col) && !inFlight.contains(col)) owing.add(col);
        }
    }

    /** Columns whose next block write waits until a time on the world's clock (s): a drawn bomb is still on its way there. */
    private final it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap holds = new it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap();
    private int holdsPruneAt = 256;

    /**
     * The block a column owes waits until {@code untilS} on the world's clock: a presentation aid
     * ({@code display.bombLandingWait}), so the deposit appears when a drawn bomb is seen landing; or
     * without end until {@link #unhold} (a crater still being written). The deposit is booked at once;
     * only its block write waits.
     */
    public void hold(int x, int z, double untilS) {
        long col = Keys.column(x, z);
        holds.put(col, Math.max(holds.get(col), untilS));
    }

    /** Columns held now (some may be past their time and not pruned yet). */
    public int holds() {
        return holds.size();
    }

    /** A region read back after a restart: its columns with owed blocks wait for their writes again. */
    private void resume(long regionKey) {
        DepositGround.Region region = ground.region(regionKey);
        int x0 = Keys.regionX(regionKey) << Keys.REGION_SHIFT, z0 = Keys.regionZ(regionKey) << Keys.REGION_SHIFT;
        for (Int2ObjectMap.Entry<Column> e : region.columns.int2ObjectEntrySet()) {
            Column g = e.getValue();
            if (g.owed <= 0 && !g.falling()) continue;
            long col = Keys.column(x0 + (e.getIntKey() & 255), z0 + (e.getIntKey() >> 8));
            if (g.falling() && !falling.containsKey(col)) {
                falling.put(col, g);
                fallQueue.add(col);
            }
            if (g.owed > 0 && !owingTop.containsKey(col) && !isParked(col)) queue(col, g.topY);
        }
    }

    /** The receipt of the {@link BlockWriter#DEPOSIT} class. */
    public void receipt(int x, int y, int z, int kind, byte mode, boolean done) {
        if (mode != BlockWriter.MODE_COVER) {
            fallReceipt(x, y, z, mode, done);
            return;
        }
        long col = Keys.column(x, z);
        inFlight.remove(col);
        if (done) blocksWritten++;
        else blocksRefused++;
        Column g = entry(col, y - 1);
        if (g == null || g.owed <= 0) {
            // the entry moved or went while the block was on its way (a written block is then the world's):
            // the column waits again if it still owes blocks where it is now
            if (owingTop.containsKey(col)) {
                Column now = entry(col, owingTop.get(col));
                if (now != null && now.owed > 0) owing.add(col);
                else owingTop.remove(col);
            }
            return;
        }
        if (!done) {
            // booked on a floor that is not the column's (the ground was only estimated, or changed under the entry since):
            // the deposit lies on the real floor, and waits for its write there
            int floor = reads.floorY(x, z, y - 1);
            if (floor != HostWorld.UNKNOWN && floor != g.topY) {
                refloor(x, z, g, floor);
                queue(col, floor);
                return;
            }
            // still owed in the ledger: tried again when the chunk loads or the column changes
            owingTop.remove(col);
            long chunk = Keys.column(x >> 4, z >> 4);
            LongArrayList list = parked.get(chunk);
            if (list == null) parked.put(chunk, list = new LongArrayList());
            if (!parkedTop.containsKey(col)) list.add(col);
            parkedTop.put(col, g.topY);
            return;
        }
        long oldKey = Keys.regionOf(x, y - 1, z), newKey = Keys.regionOf(x, y, z);
        DepositGround.Region region = ground.region(newKey);
        if (oldKey != newKey) {
            int local = DepositGround.local(x, z);
            DepositGround.Region old = ground.region(oldKey);
            old.remove(local);
            dirty(oldKey, old);
            Column there = region.put(local, g);
            if (there != null && there != g) forget(x, z, there);
        }
        g.topY = y;
        region.owe(g, -1);
        dirty(newKey, region);
        if (g.owed > 0) queue(col, y);
        else owingTop.remove(col);
        if (reads.cached(x, z)) reads.update(x, z, y, Math.max(0, reads.water(x, z) - 1), BlockKind.of(kind));
        moved(x, z, y, g.belowWater);
    }

    /** Moves an entry to the floor at {@code floorY}: its region's map and the store follow; an entry there before is forgotten. */
    private void refloor(int x, int z, Column g, int floorY) {
        long oldKey = Keys.regionOf(x, g.topY, z), newKey = Keys.regionOf(x, floorY, z);
        DepositGround.Region region = ground.region(newKey);
        if (oldKey != newKey) {
            int local = DepositGround.local(x, z);
            DepositGround.Region old = ground.region(oldKey);
            old.remove(local);
            dirty(oldKey, old);
            Column there = region.put(local, g);
            if (there != null && there != g) forget(x, z, there);
        }
        g.topY = floorY;
        // a floor below the deposits' base (a crater dug through them): none of their blocks stands, they lie on that floor
        if (g.baseY > floorY) g.baseY = floorY;
        dirty(newKey, region);
        refloored++;
    }

    /** Entries moved to the real floor after a write on the floor they were booked on was refused. */
    public long refloored;

    /** The regions {@link #moved} looks in, and the entries it found there: kept for the next call. */
    private final long[] movedKeys = new long[3];
    private final Column[] movedFound = new Column[3];

    /**
     * The ground's deformation moved a column from {@code fromY} by {@code dy}
     * ({@link HostWorld#shiftColumn}): its entries follow, each Y from fromY up shifted as its block
     * was ({@link HostWorld#shifted}: the top, the base, the void's), so the layers keep their
     * thickness and kind. The region's map and the store follow. The entries are looked for at the
     * floor the world reads hold and in the regions of fromY and the one over it, in memory only; one
     * left elsewhere is dropped when its floor is next compared. The listeners are not told: the
     * mover tells the reads.
     */
    public void moved(int x, int z, int fromY, int dy) {
        if (dy == 0) return;
        int local = DepositGround.local(x, z);
        int floor = reads.cached(x, z) ? reads.floorY(x, z, HostWorld.UNKNOWN) : HostWorld.UNKNOWN;
        long[] keys = movedKeys;
        Column[] found = movedFound;
        keys[0] = floor == HostWorld.UNKNOWN ? Long.MIN_VALUE : Keys.regionOf(x, floor, z);
        keys[1] = Keys.regionOf(x, fromY, z);
        keys[2] = Keys.regionOf(x, fromY + (1 << Keys.REGION_SHIFT), z);
        for (int k = 0; k < keys.length; k++) {
            found[k] = null;
            if (keys[k] == Long.MIN_VALUE || k > 0 && keys[k] == keys[0] || k > 1 && keys[k] == keys[1]) continue;
            DepositGround.Region region = ground.ifLoaded(keys[k]);
            Column g = region == null ? null : region.columns.get(local);
            if (g != null && g.topY >= fromY) found[k] = g;
        }
        long col = Keys.column(x, z);
        for (int k = 0; k < keys.length; k++) {
            Column g = found[k];
            if (g == null) continue;
            g.topY = HostWorld.shifted(g.topY, fromY, dy);
            g.baseY = HostWorld.shifted(g.baseY, fromY, dy);
            g.voidBaseY = HostWorld.shifted(g.voidBaseY, fromY, dy);
            g.voidTopY = HostWorld.shifted(g.voidTopY, fromY, dy);
            g.fallTo = HostWorld.shifted(g.fallTo, fromY, dy);
            g.debrisLo = HostWorld.shifted(g.debrisLo, fromY, dy);
            g.debrisHi = HostWorld.shifted(g.debrisHi, fromY, dy);
            long newKey = Keys.regionOf(x, g.topY, z);
            DepositGround.Region region = ground.region(newKey);
            if (newKey != keys[k]) {
                DepositGround.Region old = ground.region(keys[k]);
                old.remove(local);
                dirty(keys[k], old);
                Column there = region.put(local, g);
                if (there != null && there != g) forget(x, z, there);
            }
            dirty(newKey, region);
            if (owingTop.containsKey(col)) owingTop.put(col, g.topY);
            if (parkedTop.containsKey(col)) parkedTop.put(col, g.topY);
        }
    }

    private boolean isParked(long col) {
        return parkedTop.containsKey(col);
    }

    private void unpark(long col) {
        if (!parkedTop.containsKey(col)) return;
        parkedTop.remove(col);
        long chunk = Keys.column(Keys.columnX(col) >> 4, Keys.columnZ(col) >> 4);
        LongArrayList list = parked.get(chunk);
        if (list == null) return;
        list.rem(col);
        if (list.isEmpty()) parked.remove(chunk);
    }

    /** A chunk loaded: its parked columns are tried again. */
    public void columnLoaded(int cx, int cz) {
        if (geodes != null) geodes.chunkLoaded(cx, cz);
        LongArrayList fell = fallParked.isEmpty() ? null : fallParked.remove(Keys.column(cx, cz));
        if (fell != null) {
            for (int i = 0; i < fell.size(); i++) if (falling.containsKey(fell.getLong(i))) fallQueue.add(fell.getLong(i));
        }
        LongArrayList list = parked.remove(Keys.column(cx, cz));
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) {
            long col = list.getLong(i);
            queue(col, parkedTop.remove(col));
        }
    }

    /** A block changed by something else: a parked column there is tried again. */
    public void blockChanged(int x, int y, int z) {
        long col = Keys.column(x, z);
        if (!parkedTop.containsKey(col)) return;
        int top = parkedTop.get(col);
        unpark(col);
        queue(col, top);
    }

    private void moved(int x, int z, int topY, boolean belowWater) {
        for (int i = 0; i < listeners.size(); i++) listeners.get(i).topMoved(x, z, topY, belowWater);
    }

    /** Marks a region of the store dirty. */
    public void markDirty(long regionKey) {
        ground.markDirty(regionKey);
    }

    /** The region store, for tests and tools. */
    public LayerStore<DepositGround.Region> store() {
        return ground;
    }

    /** The layer, for tests and tools. */
    public DepositGround layer() {
        return layer;
    }
}
