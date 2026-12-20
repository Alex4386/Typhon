package me.alex4386.typhon.core.products;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;

/**
 * The fallen tephra as deposits and loads (products plan P7). What lands on the {@link AshGround} raster
 * waits there, per chunk, until the chunk is open; then it is booked into the deposit ledger, column by
 * column, within the budget. A chunk that is closed keeps its share until it loads (the catch-up on load):
 * booking reads the chunk's floors, which only an open chunk has.
 *
 * <ul>
 * <li>Deposits: ash (below 2 mm) as {@code ASH} by silica, lapilli as {@code PUMICE} where the clasts are lighter
 * than water and {@code SCORIA} otherwise, booked with the display thickness {@code scale.ashDisplayThickness} (D5).
 * Thickness is clast volume over the deposit's {@link #PACKING}. Tephra that lands in water settles to the bottom; a class that
 * floats went to the {@link Rafts} before it reached the raster (products P15c).
 * <li>Slumping: loose tephra that would stand steeper than its angle of repose on the ground (the terrain of G5 and
 * what the ledger holds) moves down the steepest descent until it rests (Osman et al. 2023: 35° dry, 42–48° wet).
 * <li>Roofs: on a player's roof the tephra stays, less what slides off its pitch (Osman et al. 2023, Table 4), and
 * the rain its pores take (Macedonio &amp; Costa 2012). A roof whose load reaches the mean collapse load of its class
 * (Spence et al. 2005) collapses ({@link Alteration#COLLAPSE}); what lay on it falls in.
 * <li>Crops: a crop under {@link #CROP_LOSS_M} of tephra is lost ({@link Alteration#CROP_LOSS}).
 * <li>Fluoride: the ash's soluble fluoride goes to the ledger per area where the ash comes to rest (D29).
 * </ul>
 *
 * <p>Used on the world's thread only.
 */
public final class AshDeposits {
    /** What the deposits read of the world. */
    public interface World {
        double clockS();

        /** The floor of a column of an open chunk where the world reads hold it; else asks for it and answers UNKNOWN. */
        int floorY(int x, int z);

        /** The best known floor of any column: the world reads' where they hold it, else the terrain's (G5); UNKNOWN if only estimated. */
        int knownFloorY(int x, int z);

        /** Blocks of water standing on a column's floor, as last read. */
        int waterBlocks(int x, int z);

        /** Real metres per block at a column; NaN where the world has no scale there. */
        double metresPerBlock(int x, int z);

        /** Rain reaching the ground (m/s). */
        double rainMPerS(int x, int z);

        /** Air temperature over a column (°C): what landed tephra has cooled to. */
        double airC(int x, int z);

        /** The roof of a column ({@link BombTargets#roofAt}). */
        long roof(int x, int z);

        /** {@code scale.ashDisplayThickness} (m). */
        double displayM();
    }

    /**
     * Share of a tephra deposit's volume the clasts fill: random loose to close packing of spheres, 0.56–0.64
     * (Onoda &amp; Liniger 1990; estimate, as {@code bombs.packing}). Checked against Osman et al. 2023, Table 1:
     * dry ash of glass about 2400 kg/m³ packs to about 1440 kg/m³ (they measured 1443), pumice lapilli of about
     * 700–800 kg/m³ to 420–480 (they measured 433).
     */
    public static final double PACKING = 0.6;
    /** Water density (kg/m³). */
    static final double WATER_DENSITY = 1000;
    /** Angle of repose of dry tephra: 35° for ash, pumice and scoria alike (Osman et al. 2023, tilt-table tests, mean). */
    public static final double REPOSE_DRY_DEG = 35;
    /** Angle of repose of wet ash, wet scoria and wet pumice (Osman et al. 2023: means 42°, 43°, 48°). */
    public static final double REPOSE_WET_ASH_DEG = 42, REPOSE_WET_SCORIA_DEG = 43, REPOSE_WET_PUMICE_DEG = 48;
    /**
     * Tephra a crop does not survive (m). Craig et al. 2021 give fragility curves of horticulture against
     * thickness (total loss, IS4, for root vegetables and cereals in their 100–500 mm band; leafy vegetables
     * above 80 % at 2 mm), but the curves' values are only in their figures: an estimate (flagged), the lower
     * edge of that band.
     */
    public static final double CROP_LOSS_M = 0.1;
    /** Most columns loose tephra moves over before it stays, and the reach searched for ground beside a roof (work bounds, flagged). */
    static final int MAX_HOPS = 32, SHED_REACH = 8;
    /** Wet ash thinner than this stays on steeper roofs (Osman et al. 2023, Table 4: "wet ash < 20 cm thick"). */
    static final double THIN_WET_ASH_M = 0.2;
    /** {@link World#floorY}'s answer for a column that cannot be booked now (protected, or no floor read): its share waits in the raster. */
    public static final int NO_FLOOR = HostWorld.UNKNOWN + 1;
    /** Columns in a chunk. */
    static final int COLUMNS = 256;

    /**
     * Mean collapse load of a roof (Pa) by its cladding: the classes of Spence et al. 2005, Table 5, whose means
     * are 2.0 (WE), 3.0 (MW), 4.5 (MS) and 7.0 kPa (ST); each class is a lognormal curve with a coefficient of
     * variation of 20 %, and a block takes its class's mean. The classes by cladding are a judgement (flagged):
     * glass and masonry vaulting WE; sheet, tile and timber roofs on timber, average, MW; concrete slabs MS (ST asks
     * for a recent slab designed for access).
     */
    public static double collapsePa(BombImpact.Cladding cladding) {
        return switch (cladding) {
            case GLASS, MASONRY -> 2000;
            case TILE, SHEET, TIMBER -> 3000;
            case CONCRETE -> 4500;
        };
    }

    /**
     * Share of the tephra on the ground that stays on a simply pitched roof (Osman et al. 2023, Table 4, eqs. 1–3):
     * coarse tephra (pumice, scoria) all up to 15°, none from 35°, linear between; ash up to 20° and from 35°; thin
     * wet ash (under 20 cm) up to 30° and from 35°.
     */
    public static double staysOnRoof(double pitchDeg, boolean coarse, boolean thinWetAsh) {
        double low = coarse ? 15 : thinWetAsh ? 30 : 20;
        if (pitchDeg <= low) return 1;
        if (pitchDeg >= 35) return 0;
        return (35 - pitchDeg) / (35 - low);
    }

    private final AshGround ground;
    private final DepositLedger ledger;
    private final BlockWriter writer;
    private final World world;
    /** Chunks open now, chunks to book, and chunks loaded since and not looked at yet. */
    private final LongOpenHashSet open = new LongOpenHashSet();
    private final LongLinkedOpenHashSet due = new LongLinkedOpenHashSet(), loadedSince = new LongLinkedOpenHashSet();
    /** Roofs carrying tephra, by column: the floor their load is kept on; and when the rain was last added (s). */
    private final LongLinkedOpenHashSet loaded = new LongLinkedOpenHashSet();
    private final Long2IntOpenHashMap loadFloor = new Long2IntOpenHashMap();
    private final Long2DoubleOpenHashMap rainedAtS = new Long2DoubleOpenHashMap();
    /** Roofs whose collapse is queued: the floor their load is on. */
    private final Long2IntOpenHashMap collapsing = new Long2IntOpenHashMap();
    /** What lay on collapsed roofs, waiting for the floor under them to be read. */
    private final Long2ObjectOpenHashMap<Fallen> fallen = new Long2ObjectOpenHashMap<>();
    private long rainCursor = Long.MIN_VALUE;
    /** The chunk being booked: its taking and the next column. */
    private Job job;
    /** Chunks that closed while being booked: their taking and next column, until they open again. */
    private final Long2ObjectOpenHashMap<Job> paused = new Long2ObjectOpenHashMap<>();

    /**
     * Books (kg): booked on the ground (what slid off roofs and fell in with them included), now on roofs, falling in with a
     * roof (waiting for the floor under it), slid off roofs, fallen in; crops lost; roofs collapsed. Landed = booked + on roofs
     * + falling + what waits in the raster.
     */
    public double bookedKg, roofKg, fallingKg, shedKg, fallenKg;
    public long cropsLost, collapses, chunksBooked;
    /** The edifice's lava booked (kg, and its dense volume, m³), and the tephra booked on the ground (bulk m³), since this was made. */
    public double lavaKg, lavaM3, bookedM3;
    /** The Pele's hair and tears booked into the ledger (kg), on the ground and on roofs, since this was made. */
    public double glassBookedKg;

    private record Fallen(int roofY, double ashM, double lapilliM, double kg, double fluorideKg, double silica, double metresPerBlock,
                          BlockKind lapilliKind) {}

    private static final class Job {
        final int cx, cz;
        final double[] v = new double[AshGround.BOOKS];
        int next;

        Job(int cx, int cz) {
            this.cx = cx;
            this.cz = cz;
        }
    }

    public AshDeposits(AshGround ground, DepositLedger ledger, BlockWriter writer, World world) {
        this.ground = ground;
        this.ledger = ledger;
        this.writer = writer;
        this.world = world;
    }

    // ---- what the world tells ----

    /** A chunk loaded: looked at in the next step (nothing is read now). */
    public void chunkLoaded(int cx, int cz) {
        long key = Keys.column(cx, cz);
        open.add(key);
        loadedSince.add(key);
    }

    public void chunkUnloaded(int cx, int cz) {
        long key = Keys.column(cx, cz);
        open.remove(key);
        loadedSince.remove(key);
    }

    /** A tile of the raster landed: its open chunks book what they took. */
    public void landed(int tx, int tz) {
        int shift = AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
        for (int j = 0; j < AshRaster.SIDE; j++) {
            for (int i = 0; i < AshRaster.SIDE; i++) {
                long key = Keys.column((tx << shift) + i, (tz << shift) + j);
                if (open.contains(key)) due.add(key);
            }
        }
    }

    /** The receipt of the {@link BlockWriter#ALTER} class: a collapse queued is applied, or was refused. */
    public void receipt(int x, int y, int z, int op, byte mode, boolean done) {
        if (mode != BlockWriter.MODE_ALTER || op != Alteration.COLLAPSE.ordinal()) return;
        long col = Keys.column(x, z);
        if (!collapsing.containsKey(col)) return;
        int floor = collapsing.remove(col);
        if (!done) return; // closed or protected: the load stays, and is looked at again
        if (!ledger.ready(x, floor, z)) {
            collapsed.put(col, new int[] {y, floor}); // its region is being read: taken in a step
            return;
        }
        collapsed(x, y, z, floor);
    }

    /** Collapses applied whose deposit region was not in memory: the roof's y and the floor, by column. */
    private final Long2ObjectOpenHashMap<int[]> collapsed = new Long2ObjectOpenHashMap<>();

    /** A collapse applied: what lay on the roof falls in, to be booked on the floor under it. */
    private void collapsed(int x, int y, int z, int floor) {
        long col = Keys.column(x, z);
        DepositGround.Column e = ledger.stored(x, floor, z);
        if (e == null || e.topY != floor) return;
        double mpb = world.metresPerBlock(x, z);
        double kg = e.roofKgPerM2 * area(mpb);
        Fallen f = new Fallen(y, e.roofAshM, e.roofLapilliM, kg, e.roofFKgPerM2 * area(mpb), e.silica, mpb, e.roofLapilliM > 0
                ? lapilliKindOf(e) : BlockKind.SCORIA);
        clearRoof(e);
        ledger.markDirty(Keys.regionOf(x, floor, z));
        loaded.remove(col);
        loadFloor.remove(col);
        rainedAtS.remove(col);
        roofKg -= kg;
        fallingKg += kg;
        collapses++;
        fallen.put(col, f);
    }

    private static BlockKind lapilliKindOf(DepositGround.Column e) {
        // the roof keeps no clast density: the kind of the top lapilli layer of the ground, else scoria
        for (int i = 0; i < e.layers(); i++) {
            BlockKind k = e.kind(i);
            if (k == BlockKind.PUMICE || k == BlockKind.SCORIA) return k;
        }
        return BlockKind.SCORIA;
    }

    private static void clearRoof(DepositGround.Column e) {
        e.roofAshM = e.roofLapilliM = e.roofKgPerM2 = e.roofWaterKgPerM2 = e.roofFKgPerM2 = 0;
    }

    private static double area(double mpb) {
        return mpb * mpb;
    }

    // ---- the step ----

    /** Books what is due within the budget: chunks loaded since, the chunk under way, the roofs in the rain, what fell in. */
    public void step(StepBudget budget) {
        // chunks loaded since: those with tephra waiting are due; those with tephra at all are visited for their roofs
        for (LongIterator it = loadedSince.iterator(); it.hasNext() && !budget.spent(); ) {
            long key = it.nextLong();
            int cx = Keys.columnX(key), cz = Keys.columnZ(key);
            double waiting = ground.toBook(cx, cz);
            budget.work(1);
            if (waiting < 0) continue; // its region is being read
            it.remove();
            if (waiting > 0 || paused.containsKey(key) || ground.massOfChunk(cx, cz) > 0) due.add(key);
        }
        while (!budget.spent()) {
            if (job == null) {
                if (due.isEmpty()) break;
                long key = due.removeFirstLong();
                int cx = Keys.columnX(key), cz = Keys.columnZ(key);
                if (!open.contains(key)) continue;
                Job resumed = paused.remove(key);
                if (resumed != null) {
                    job = resumed;
                    due.add(key); // what landed meanwhile is taken after it
                    continue;
                }
                double waiting = ground.toBook(cx, cz);
                if (waiting < 0) {
                    due.add(key);
                    break;
                }
                if (!(world.metresPerBlock(cx << 4, cz << 4) > 0)) continue; // no scale: it waits in the raster
                job = new Job(cx, cz);
                ground.takeBooking(cx, cz, job.v);
                budget.work(4);
            }
            if (!book(job, budget)) break;
            if (!paused.containsKey(Keys.column(job.cx, job.cz))) chunksBooked++;
            job = null;
        }
        rain(budget);
        fall(budget);
    }

    /** Books a chunk's columns within the budget; true when done (or given back), false while it waits. */
    private boolean book(Job j, StepBudget budget) {
        long key = Keys.column(j.cx, j.cz);
        while (j.next < COLUMNS) {
            if (budget.spent()) return false;
            if (!open.contains(key)) {
                // closed meanwhile: the rest of its columns wait with the job until it opens again
                paused.put(key, j);
                return true;
            }
            int x = (j.cx << 4) + (j.next & 15), z = (j.cz << 4) + (j.next >> 4);
            int floor = world.floorY(x, z);
            if (floor == HostWorld.UNKNOWN) {
                // asked for: the job goes on when the reads hold the column; meanwhile other work may run
                budget.work(1);
                return false;
            }
            if (floor == NO_FLOOR) {
                if (!ground.ready(j.cx >> TILE_CHUNKS, j.cz >> TILE_CHUNKS)) return false; // the raster's region went idle: read again first
                ground.giveBack(j.cx, j.cz, j.v, 1.0 / COLUMNS);
                j.next++;
                continue;
            }
            if (!near(x, z, floor)) {
                // the deposit regions it may book into are being read off the thread: the job goes on when they are in
                budget.work(1);
                return false;
            }
            column(j, x, z, floor, budget);
            j.next++;
        }
        return true;
    }

    /** Chunks per raster tile side, as a shift. */
    private static final int TILE_CHUNKS = AshRaster.TILE_SHIFT - AshRaster.CELL_SHIFT;
    /** How far from its column a column's tephra may book: its hops, then the reach for ground beside a roof and its hops. */
    static final int REACH = MAX_HOPS + 1 + SHED_REACH + MAX_HOPS;

    /**
     * Whether the deposit regions a column's tephra may book into are in memory: the column's, and those within
     * {@link #REACH} of it at its floor's height and {@code REACH} below (asked for if not; read off the world's thread).
     * Beyond that a hop treats a column whose region is not in memory as unknown ground ({@link #heightM}).
     */
    private boolean near(int x, int z, int floor) {
        boolean ready = ledger.ready(x, floor, z);
        for (int y : new int[] {floor, floor - REACH}) {
            for (int dz = -REACH; dz <= REACH; dz += REACH) {
                for (int dx = -REACH; dx <= REACH; dx += REACH) ready &= ledger.ready(x + dx, y, z + dz);
            }
        }
        return ready;
    }

    /** One column's share of a chunk's taking: on its roof, or on the ground (moving down while it stands too steep). */
    private void column(Job j, int x, int z, int floor, StepBudget budget) {
        double[] v = j.v;
        budget.work(2);
        // the edifice's lava first (P8): it lies under what fell on it
        double lavaKg = v[AshGround.BOOK_LAVA_MASS - AshGround.BOOK_MASS] / COLUMNS;
        if (lavaKg > 0) lava(j, x, z, floor, lavaKg);
        double mass = v[AshGround.BOOK_MASS - AshGround.BOOK_MASS] / COLUMNS;
        long roof = world.roof(x, z);
        boolean onRoof = roof != BombTargets.NO_ROOF
                && (BombTargets.roofY(roof) > floor || BombTargets.roofY(roof) == floor && BombTargets.spans(roof));
        if (!(mass > 0)) {
            // a visit: a roof that carries tephra from before is followed in the rain
            if (onRoof) follow(x, z, floor);
            return;
        }
        double mpb = world.metresPerBlock(x, z);
        if (!(mpb > 0)) mpb = world.metresPerBlock(j.cx << 4, j.cz << 4);
        double a = area(mpb);
        double lapMass = v[AshGround.BOOK_LAPILLI_MASS - AshGround.BOOK_MASS] / COLUMNS;
        double ashM = v[AshGround.BOOK_ASH_VOLUME - AshGround.BOOK_MASS] / COLUMNS / a / PACKING;
        double lapM = v[AshGround.BOOK_LAPILLI_VOLUME - AshGround.BOOK_MASS] / COLUMNS / a / PACKING;
        double wet = Math.clamp(v[AshGround.BOOK_WET - AshGround.BOOK_MASS] / COLUMNS / mass, 0, 1);
        double fluorideKg = v[AshGround.BOOK_FLUORIDE - AshGround.BOOK_MASS] / COLUMNS;
        double glassKg = v[AshGround.BOOK_GLASS - AshGround.BOOK_MASS] / COLUMNS, hairKg = v[AshGround.BOOK_HAIR - AshGround.BOOK_MASS] / COLUMNS;
        double silica = v[AshGround.BOOK_SILICA - AshGround.BOOK_MASS] / COLUMNS / mass;
        double lapVolume = v[AshGround.BOOK_LAPILLI_VOLUME - AshGround.BOOK_MASS];
        double lapDensity = lapVolume > 0 ? v[AshGround.BOOK_LAPILLI_MASS - AshGround.BOOK_MASS] / lapVolume : 0;
        BlockKind lapKind = lapDensity > 0 && lapDensity < WATER_DENSITY ? BlockKind.PUMICE : BlockKind.SCORIA;
        if (onRoof) {
            roof(x, z, floor, roof, mpb, ashM, lapM, mass, lapMass, wet, fluorideKg, glassKg, hairKg, silica, lapKind, budget);
            return;
        }
        double lapTan = Math.tan(Math.toRadians(lapKind == BlockKind.PUMICE ? REPOSE_WET_PUMICE_DEG : REPOSE_WET_SCORIA_DEG));
        loose(x, z, floor, mpb, ashM, lapM, mass, wet, fluorideKg, glassKg, hairKg, silica, lapKind, lapTan, budget);
    }

    /**
     * Lava of the edifice built from eruptions that ran inside sprints (products plan P8) on a column: its share of the
     * chunk's dense volume as rock of its silica (pillow lava under water, {@link me.alex4386.typhon.core.lava.LavaRheology#rock}),
     * cold: it froze long ago. Lava is no loose deposit: it does not slump, and a roof does not hold it (flag).
     */
    private void lava(Job j, int x, int z, int floor, double kg) {
        double[] v = j.v;
        double mpb = world.metresPerBlock(x, z);
        if (!(mpb > 0)) mpb = world.metresPerBlock(j.cx << 4, j.cz << 4);
        double m3 = v[AshGround.BOOK_LAVA_VOLUME - AshGround.BOOK_MASS] / COLUMNS;
        double silica = v[AshGround.BOOK_LAVA_SILICA - AshGround.BOOK_MASS] / COLUMNS / kg;
        boolean water = world.waterBlocks(x, z) > 0;
        BlockKind kind = me.alex4386.typhon.core.lava.LavaRheology.rock(silica, water, 0, 0);
        ledger.book(x, z, floor, m3 / area(mpb), mpb, kind, DepositGround.Source.LAVA, silica, world.airC(x, z), world.clockS(), water);
        lavaKg += kg;
        lavaM3 += m3;
    }

    /**
     * Loose tephra at a column: where it would stand steeper than its angle of repose against a neighbour,
     * what can stay at that angle above every neighbour stays and the rest moves on down the steepest descent.
     * The angle is the dry one's and the wet one's, by tangent, weighted by the wet share; ash and lapilli by thickness.
     */
    private void loose(int x, int z, int floor, double mpb, double ashM, double lapM, double kg, double wet, double fluorideKg, double glassKg,
            double hairKg, double silica, BlockKind lapKind, double lapWetTan, StepBudget budget) {
        double th = ashM + lapM;
        if (!(th > 0)) return;
        double dryTan = Math.tan(Math.toRadians(REPOSE_DRY_DEG)), ashWetTan = Math.tan(Math.toRadians(REPOSE_WET_ASH_DEG));
        double wetTan = (ashM * ashWetTan + lapM * lapWetTan) / th;
        double tan = (1 - wet) * dryTan + wet * wetTan;
        double lapShare = lapM / th;
        double total = th;
        for (int hop = 0; hop < MAX_HOPS; hop++) {
            double here = heightM(x, z, floor, mpb);
            if (here != here) break;
            int bx = 0, bz = 0;
            double best = 0, room = Double.POSITIVE_INFINITY;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dz == 0) continue;
                    if (world.roof(x + dx, z + dz) != BombTargets.NO_ROOF) continue; // a building is no slope
                    int f = world.knownFloorY(x + dx, z + dz);
                    if (f == HostWorld.UNKNOWN) continue;
                    double h = heightM(x + dx, z + dz, f, mpb);
                    if (h != h) continue;
                    double run = (dx != 0 && dz != 0 ? Math.sqrt(2) : 1) * mpb;
                    double slope = (here + th - h) / run;
                    // what may stay here stands at the angle of repose above every neighbour
                    room = Math.min(room, h + tan * run - here);
                    if (slope > best) {
                        best = slope;
                        bx = dx;
                        bz = dz;
                    }
                }
            }
            budget.work(8);
            if (best <= tan) break;
            double keep = Math.clamp(room, 0, th);
            if (keep > 0) put(x, z, floor, mpb, keep * (1 - lapShare), keep * lapShare, kg * keep / total, wet, fluorideKg * keep / total,
                    glassKg * keep / total, hairKg * keep / total, silica, lapKind);
            th -= keep;
            x += bx;
            z += bz;
            floor = world.knownFloorY(x, z);
        }
        put(x, z, floor, mpb, th * (1 - lapShare), th * lapShare, kg * th / total, wet, fluorideKg * th / total, glassKg * th / total,
                hairKg * th / total, silica, lapKind);
    }

    /** Height of a column's top (m): its floor, the blocks the ledger owes there and what no block shows. */
    private double heightM(int x, int z, int floor, double mpb) {
        if (floor == HostWorld.UNKNOWN || !ledger.ready(x, floor, z)) return Double.NaN; // unknown, or its region is being read
        DepositGround.Column g = ledger.stored(x, floor, z);
        double extra = g != null && g.topY == floor ? g.owed * mpb + g.residualM / g.blockM * mpb : 0;
        return (floor + 1) * mpb + extra;
    }

    /** Books tephra that came to rest at a column: lapilli, then ash; its fluoride and Pele's hair and tears; a crop that it buries past survival. */
    private void put(int x, int z, int floor, double mpb, double ashM, double lapM, double kg, double wet, double fluorideKg, double glassKg,
            double hairKg, double silica, BlockKind lapKind) {
        if (!(ashM + lapM > 0) || floor == HostWorld.UNKNOWN) return;
        boolean water = world.waterBlocks(x, z) > 0;
        double now = world.clockS(), air = world.airC(x, z), display = world.displayM();
        double before = looseTephraM(x, z, floor, mpb);
        if (lapM > 0) ledger.book(x, z, floor, lapM, mpb, lapKind, DepositGround.Source.TEPHRA, silica, air, now, water, display);
        if (ashM > 0) ledger.book(x, z, floor, ashM, mpb, BlockKind.ASH, DepositGround.Source.TEPHRA, silica, air, now, water, display);
        ledger.fluoride(x, z, floor, fluorideKg / area(mpb), mpb);
        glass(x, z, floor, mpb, glassKg, hairKg);
        bookedKg += kg;
        bookedM3 += (ashM + lapM) * area(mpb);
        double after = before + ashM + lapM;
        if (!water && before < CROP_LOSS_M && after >= CROP_LOSS_M) {
            writer.alter(BlockWriter.ALTER, x, floor + 1, z, Alteration.CROP_LOSS.ordinal());
            cropsLost++;
        }
    }

    /** Books Pele's hair and tears on a column's entry (kg). */
    private void glass(int x, int z, int floor, double mpb, double glassKg, double hairKg) {
        if (!(glassKg > 0)) return;
        ledger.glass(x, z, floor, glassKg / area(mpb), Math.max(0, hairKg) / area(mpb), mpb);
        glassBookedKg += glassKg;
    }

    /** The tephra on top of a column, down to the first deposit of another product (true metres). */
    private double looseTephraM(int x, int z, int floor, double mpb) {
        DepositGround.Column g = ledger.stored(x, floor, z);
        if (g == null || g.topY != floor) return 0;
        double sum = 0;
        for (int i = 0; i < g.layers() && g.source(i) == DepositGround.Source.TEPHRA; i++) sum += g.thicknessM(i);
        return sum / g.blockM * mpb;
    }

    // ---- roofs ----

    /**
     * Tephra on a roof: what its pitch holds stays (Osman et al. 2023), the rest slides off to the ground beside the
     * building; what stays is kept with the floor under the roof, with the water of a wet fall in its pores.
     */
    private void roof(int x, int z, int floor, long roof, double mpb, double ashM, double lapM, double kg, double lapKg, double wet,
            double fluorideKg, double glassKg, double hairKg, double silica, BlockKind lapKind, StepBudget budget) {
        DepositGround.Column e = ledger.entryAt(x, z, floor, mpb);
        double pitch = BombTargets.pitchDeg(roof);
        // ash: the dry curve, and the thin wet one (under 20 cm) by the wet share
        boolean thin = e.roofAshM + ashM < THIN_WET_ASH_M;
        double keepLap = staysOnRoof(pitch, true, false), keepAsh = (1 - wet) * staysOnRoof(pitch, false, false) + wet * staysOnRoof(pitch, false, thin);
        double ashKg = kg - lapKg;
        double keptKg = lapKg * keepLap + ashKg * keepAsh, th = ashM + lapM;
        double keptFluoride = th > 0 ? fluorideKg * (ashM * keepAsh + lapM * keepLap) / th : 0;
        double a = area(mpb);
        e.roofAshM += (float) (ashM * keepAsh);
        e.roofLapilliM += (float) (lapM * keepLap);
        e.roofKgPerM2 += (float) (keptKg / a);
        e.roofFKgPerM2 += (float) (keptFluoride / a);
        // the glass is fine ash: it stays as the ash does, and is booked on the floor under the roof at once (flag)
        double keptGlass = glassKg * keepAsh, keptHair = hairKg * keepAsh;
        glass(x, z, floor, mpb, keptGlass, keptHair);
        // a fall in rain or of wet aggregates comes saturated (Macedonio & Costa 2012's upper limit)
        e.roofWaterKgPerM2 += (float) (wet * (ashM * keepAsh + lapM * keepLap) * (1 - PACKING) * WATER_DENSITY);
        if (keptKg > 0) roofKg += keptKg;
        // what slides off lands on the nearest ground without a roof
        double shedAsh = ashM * (1 - keepAsh), shedLap = lapM * (1 - keepLap);
        if (shedAsh + shedLap > 0) {
            double shedKgHere = kg - keptKg;
            long beside = beside(x, z, budget);
            if (beside == Long.MIN_VALUE) {
                // nowhere within reach: it stays on the roof
                e.roofAshM += (float) shedAsh;
                e.roofLapilliM += (float) shedLap;
                e.roofKgPerM2 += (float) (shedKgHere / a);
                e.roofFKgPerM2 += (float) ((fluorideKg - keptFluoride) / a);
                glass(x, z, floor, mpb, glassKg - keptGlass, hairKg - keptHair);
                roofKg += shedKgHere;
            } else {
                int bx = Keys.columnX(beside), bz = Keys.columnZ(beside);
                shedKg += shedKgHere;
                double lapTan = Math.tan(Math.toRadians(lapKind == BlockKind.PUMICE ? REPOSE_WET_PUMICE_DEG : REPOSE_WET_SCORIA_DEG));
                loose(bx, bz, world.knownFloorY(bx, bz), mpb, shedAsh, shedLap, shedKgHere, wet, fluorideKg - keptFluoride, glassKg - keptGlass,
                        hairKg - keptHair, silica, lapKind, lapTan, budget);
            }
        }
        ledger.markDirty(Keys.regionOf(x, floor, z));
        follow(x, z, floor);
        check(x, z, floor, roof, e, mpb);
        // the building stands on the column: a void's roof under it carries this too (P18e)
        ledger.roofLoaded(x, z, floor);
    }

    /** The nearest column without a roof within {@link #SHED_REACH}, ring by ring, in a fixed order; MIN_VALUE if none. */
    private long beside(int x, int z, StepBudget budget) {
        for (int r = 1; r <= SHED_REACH; r++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dx = -r; dx <= r; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    budget.work(1);
                    if (world.roof(x + dx, z + dz) != BombTargets.NO_ROOF) continue;
                    int f = world.knownFloorY(x + dx, z + dz);
                    if (f != HostWorld.UNKNOWN && ledger.ready(x + dx, f, z + dz)) return Keys.column(x + dx, z + dz);
                }
            }
        }
        return Long.MIN_VALUE;
    }

    /** A roof carrying tephra is followed: the rain its deposit takes, and its load against its strength. */
    private void follow(int x, int z, int floor) {
        long col = Keys.column(x, z);
        DepositGround.Column e = ledger.stored(x, floor, z);
        if (e == null || e.topY != floor || !(e.roofKgPerM2 > 0)) return;
        if (loaded.add(col)) rainedAtS.put(col, world.clockS());
        loadFloor.put(col, floor);
    }

    /** The load on a roof (Pa): its tephra and the water in it. */
    public static double loadPa(DepositGround.Column e) {
        return (e.roofKgPerM2 + e.roofWaterKgPerM2) * TephraFall.G;
    }

    /** A roof whose load reached the mean collapse load of its class collapses: queued once, applied by the host. */
    private void check(int x, int z, int floor, long roof, DepositGround.Column e, double mpb) {
        long col = Keys.column(x, z);
        if (collapsing.containsKey(col) || loadPa(e) < collapsePa(BombTargets.cladding(roof))) return;
        collapsing.put(col, floor);
        writer.alter(BlockWriter.ALTER, x, BombTargets.roofY(roof), z, Alteration.COLLAPSE.ordinal());
    }

    /**
     * The roofs carrying tephra, a few per step: the rain since each was last looked at fills its pores, up to
     * saturation (Macedonio &amp; Costa 2012, eq. 6; it never drains: their upper limit, flagged). A roof that is
     * gone (broken, not unloaded) lets its load fall to the floor.
     */
    private void rain(StepBudget budget) {
        if (loaded.isEmpty()) return;
        int n = loaded.size();
        for (int i = 0; i < n && !budget.spent(); i++) {
            long col = rainCursor == Long.MIN_VALUE || !loaded.contains(rainCursor) ? loaded.firstLong() : next(rainCursor);
            rainCursor = col;
            budget.work(4);
            int x = Keys.columnX(col), z = Keys.columnZ(col), floor = loadFloor.get(col);
            if (!open.contains(Keys.column(x >> 4, z >> 4))) {
                // unloaded: followed again once its chunk is visited
                drop(col);
                continue;
            }
            if (!ledger.ready(x, floor, z)) continue; // its region went idle and is being read: looked at next time
            DepositGround.Column e = ledger.stored(x, floor, z);
            if (e == null || e.topY != floor || !(e.roofKgPerM2 > 0)) {
                drop(col);
                continue;
            }
            double now = world.clockS(), dt = now - rainedAtS.get(col);
            rainedAtS.put(col, now);
            double mpb = world.metresPerBlock(x, z);
            double capacity = (e.roofAshM + e.roofLapilliM) * (1 - PACKING) * WATER_DENSITY;
            double rain = world.rainMPerS(x, z);
            if (rain > 0 && dt > 0 && e.roofWaterKgPerM2 < capacity) {
                e.roofWaterKgPerM2 = (float) Math.min(capacity, e.roofWaterKgPerM2 + rain * dt * WATER_DENSITY);
                ledger.markDirty(Keys.regionOf(x, floor, z));
            }
            long roof = world.roof(x, z);
            if (roof == BombTargets.NO_ROOF || BombTargets.roofY(roof) < floor || BombTargets.roofY(roof) == floor && !BombTargets.spans(roof)) {
                // the roof went (a player broke it): what lay on it falls to the floor
                double kg = e.roofKgPerM2 * area(mpb);
                fallen.put(col, new Fallen(Integer.MAX_VALUE, e.roofAshM, e.roofLapilliM, kg, e.roofFKgPerM2 * area(mpb), e.silica, mpb,
                        lapilliKindOf(e)));
                roofKg -= kg;
                fallingKg += kg;
                clearRoof(e);
                ledger.markDirty(Keys.regionOf(x, floor, z));
                drop(col);
                continue;
            }
            check(x, z, floor, roof, e, mpb);
        }
    }

    private long next(long col) {
        // the set's order after col, wrapping
        LongIterator it = loaded.iterator(col);
        return it.hasNext() ? it.nextLong() : loaded.firstLong();
    }

    private void drop(long col) {
        if (rainCursor == col) {
            LongIterator it = loaded.iterator(col);
            rainCursor = it.hasNext() ? it.nextLong() : Long.MIN_VALUE;
        }
        loaded.remove(col);
        loadFloor.remove(col);
        rainedAtS.remove(col);
    }

    /** What fell in with a roof is booked on the floor under it once the reads hold that floor. */
    private void fall(StepBudget budget) {
        for (var it = collapsed.long2ObjectEntrySet().fastIterator(); it.hasNext() && !budget.spent(); ) {
            var entry = it.next();
            int x = Keys.columnX(entry.getLongKey()), z = Keys.columnZ(entry.getLongKey()), y = entry.getValue()[0], floor = entry.getValue()[1];
            budget.work(1);
            if (!ledger.ready(x, floor, z)) continue;
            it.remove();
            collapsed(x, y, z, floor);
        }
        if (fallen.isEmpty()) return;
        for (var it = fallen.long2ObjectEntrySet().fastIterator(); it.hasNext() && !budget.spent(); ) {
            var entry = it.next();
            long col = entry.getLongKey();
            int x = Keys.columnX(col), z = Keys.columnZ(col);
            budget.work(4);
            Fallen f = entry.getValue();
            int floor = world.knownFloorY(x, z);
            if (floor == HostWorld.UNKNOWN || floor >= f.roofY || !ledger.ready(x, floor, z)) continue;
            it.remove();
            fallingKg -= f.kg;
            fallenKg += f.kg;
            // its glass was booked on this floor when it landed on the roof
            put(x, z, floor, f.metresPerBlock, f.ashM, f.lapilliM, f.kg, 1, f.fluorideKg, 0, 0, f.silica, f.lapilliKind);
        }
    }

    /** The load on a followed roof at a column (Pa), or NaN where none is followed. */
    public double roofLoadPa(int x, int z) {
        long col = Keys.column(x, z);
        if (!loadFloor.containsKey(col)) return Double.NaN;
        int floor = loadFloor.get(col);
        DepositGround.Column e = ledger.storedIfLoaded(x, floor, z);
        return e == null || e.topY != floor ? Double.NaN : loadPa(e);
    }

    /**
     * The world closes: what chunks being booked have not booked yet goes back to the raster, spread evenly over
     * their chunk again (the columns already booked take a share of it too; mass is kept, not where in the chunk).
     */
    public void close() {
        if (job != null) {
            paused.put(Keys.column(job.cx, job.cz), job);
            job = null;
        }
        for (Job j : paused.values()) ground.giveBack(j.cx, j.cz, j.v, (COLUMNS - j.next) / (double) COLUMNS);
        paused.clear();
    }

    /** Chunks waiting to be booked, and whether a chunk is being booked now. */
    public int due() {
        return due.size() + paused.size() + (job == null ? 0 : 1);
    }

    /** Roofs carrying tephra that are followed now. */
    public int roofs() {
        return loaded.size();
    }

    /** Collapsed roofs whose load waits for the floor under them. */
    public int fallenWaiting() {
        return fallen.size();
    }
}
