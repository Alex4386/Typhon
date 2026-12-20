package me.alex4386.typhon.core.reward;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import me.alex4386.typhon.core.StateHash;
import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositGround.Column;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.store.LayerStore;
import me.alex4386.typhon.core.store.RegionLayer;
import me.alex4386.typhon.core.store.WorldStore;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.PriorityQueue;

/**
 * Amethyst geodes, as a reward option ({@code reward.geodes}, products P27d). Gameplay, not physics: real
 * geodes fill from groundwater at 15–60 °C over millions of years (Arduin-Rode et al. 2025), and no clock
 * Typhon runs comes near that. So the fill time is skipped. Only where they sit follows the source: in the
 * upper part of thick basalt and basaltic-andesite flows, once that part has cooled below
 * {@link #FILL_C} (the top of Arduin-Rode's fill temperatures).
 *
 * <p>The ledger tells this class of every lava rock it books ({@link #lavaFroze}). A column of a thick
 * enough mafic or intermediate flow may be a geode's centre, by a {@link StateHash} number per column
 * against {@link #PER_M2}. Its centre, radius and the time its shell has cooled are worked out once,
 * there; the geode then waits, saved in the region layer {@code reward.geodes}, until that time. Then its
 * shell is checked against the ledger (every column it reaches must still be the flow's rock, around the
 * whole shell) and written in the {@link BlockWriter#FEATURE} class within its allowance: a hollow,
 * amethyst with some budding amethyst, calcite around it, in the host rock. A block refused waits for its
 * chunk to load and is tried once more then (the same path catches up an unloaded chunk).
 *
 * <p>No per-tick scan: due geodes wait in a heap by time. Used under the world lock, from one thread.
 */
public final class Geodes {
    /** What the geodes read of their world. */
    public interface Context {
        /** {@code reward.geodes}. */
        boolean enabled();

        /** {@code reward.geodeMinFlowM}: the thinnest flow (m) a geode sits in. */
        double minFlowM();

        double clockS();
    }

    /**
     * The fill temperature's upper bound (°C): Arduin-Rode et al. 2025 (Table 2, one-phase fluid inclusions and
     * triple oxygen isotopes, 15–60 °C). A geode's shell is written once its deepest block has cooled below it.
     */
    public static final double FILL_C = 60;
    /**
     * Geode centres per m² of a qualifying flow. Gameplay value (presentation): Arduin-Rode et al. describe strong
     * lateral variation and give no density (flag).
     */
    public static final double PER_M2 = 1e-3;
    /**
     * Share of the amethyst lining written as budding amethyst: the vanilla amethyst geode's
     * {@code budding_amethyst_chance} (presentation, flag).
     */
    public static final double BUDDING_SHARE = 0.083;
    /** Largest shell radius (blocks): shells of 1 or 2 blocks (owner decision 6 of P27, pending review). Presentation. */
    public static final int MAX_RADIUS = 2;

    /** Seed and hash streams of the geodes: fixed, as the rock picks' ({@link RockPicks#SEED}). */
    public static final long SEED = 0x6E0D_E5A7_27DL;
    static final int STREAM_SITE = 0x27D0, STREAM_RADIUS = 0x27D1, STREAM_DEPTH = 0x27D2, STREAM_BUDDING = 0x27D3;

    // ---- the shells ----

    /** One shell's blocks: offsets from the centre and the part each is; the same table for every geode of a radius. */
    static final class Shell {
        final int radius, n;
        final int[] dx, dy, dz;
        /** {@link #HOLLOW}, {@link #LINING} or {@link #RIM}. */
        final byte[] part;
        /** By the offset's index in the (2r+1)³ cube: the block's index, or −1. */
        final int[] index;
        /** By column (dx, dz) in the (2r+1)² square: lowest and highest dy of the shell there; lo > hi where it has none. */
        final int[] lo, hi;

        Shell(int r) {
            radius = r;
            int side = 2 * r + 1;
            index = new int[side * side * side];
            lo = new int[side * side];
            hi = new int[side * side];
            java.util.Arrays.fill(index, -1);
            java.util.Arrays.fill(lo, Integer.MAX_VALUE);
            java.util.Arrays.fill(hi, Integer.MIN_VALUE);
            int[] x = new int[side * side * side], y = new int[x.length], z = new int[x.length];
            byte[] p = new byte[x.length];
            int k = 0;
            // bottom up, so that a shell's lower blocks go first
            for (int oy = -r; oy <= r; oy++)
                for (int oz = -r; oz <= r; oz++)
                    for (int ox = -r; ox <= r; ox++) {
                        int d2 = ox * ox + oy * oy + oz * oz;
                        byte part = d2 <= (r - 1) * (r - 1) ? HOLLOW : d2 <= r * r ? LINING : d2 <= r * r + 2 ? RIM : -1;
                        if (part < 0) continue;
                        x[k] = ox;
                        y[k] = oy;
                        z[k] = oz;
                        p[k] = part;
                        index[((oy + r) * side + oz + r) * side + ox + r] = k;
                        int c = (oz + r) * side + ox + r;
                        lo[c] = Math.min(lo[c], oy);
                        hi[c] = Math.max(hi[c], oy);
                        k++;
                    }
            n = k;
            dx = java.util.Arrays.copyOf(x, k);
            dy = java.util.Arrays.copyOf(y, k);
            dz = java.util.Arrays.copyOf(z, k);
            part = java.util.Arrays.copyOf(p, k);
        }

        /** The block at an offset from the centre, or −1. */
        int at(int ox, int oy, int oz) {
            int r = radius, side = 2 * r + 1;
            if (Math.abs(ox) > r || Math.abs(oy) > r || Math.abs(oz) > r) return -1;
            return index[((oy + r) * side + oz + r) * side + ox + r];
        }
    }

    static final byte HOLLOW = 0, LINING = 1, RIM = 2;
    static final Shell[] SHELLS = {null, new Shell(1), new Shell(2)};

    /** The kind a shell's block is written as: air in the hollow, amethyst (some budding) in the lining, calcite in the rim. */
    static BlockKind kind(Shell s, int i, int x, int y, int z) {
        return switch (s.part[i]) {
            case HOLLOW -> BlockKind.AIR;
            case LINING -> StateHash.unit(SEED, x, y, z, STREAM_BUDDING) < BUDDING_SHARE ? BlockKind.BUDDING_AMETHYST : BlockKind.AMETHYST;
            default -> BlockKind.CALCITE;
        };
    }

    // ---- one geode ----

    /** Block states, in memory only: a geode read back writes every block again (each write is the same block). */
    static final byte TODO = 0, SENT = 1, DONE = 2, REFUSED = 3, RETRY = 4, SENT_RETRY = 5;

    /** A geode that waits to be written, or is being written. */
    public static final class Geode {
        /** The centre block, the shell's radius, when its shell has cooled, and when the flow froze (clock s). Saved. */
        public final int x, y, z, radius;
        public double dueS, frozenAtS;
        /** Memory only. */
        byte[] state;
        int inFlight;
        boolean gone, queued, writing, parked, counted;

        Geode(int x, int y, int z, int radius, double dueS, double frozenAtS) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.dueS = dueS;
            this.frozenAtS = frozenAtS;
        }

        Shell shell() {
            return SHELLS[radius];
        }
    }

    // ---- the region layer ----

    /** The geodes of one region, by the local key of their centre column (one per column). */
    public static final class Region {
        final long key;
        public final Int2ObjectOpenHashMap<Geode> geodes = new Int2ObjectOpenHashMap<>();

        Region(long key) {
            this.key = key;
        }
    }

    /** The layer {@code reward.geodes}: the geodes not written yet. */
    static final class Layer implements RegionLayer<Region> {
        @Override
        public String id() {
            return "reward.geodes";
        }

        @Override
        public int version() {
            return 1;
        }

        @Override
        public Region empty(long regionKey) {
            return new Region(regionKey);
        }

        @Override
        public void write(Region region, DataOutput out) throws IOException {
            out.writeInt(region.geodes.size());
            for (Int2ObjectMap.Entry<Geode> e : region.geodes.int2ObjectEntrySet()) {
                Geode g = e.getValue();
                out.writeShort(e.getIntKey());
                out.writeInt(g.y);
                out.writeByte(g.radius);
                out.writeDouble(g.dueS);
                out.writeDouble(g.frozenAtS);
            }
        }

        @Override
        public Region read(long regionKey, DataInput in) throws IOException {
            Region region = new Region(regionKey);
            int n = in.readInt();
            if (n < 0 || n > 1 << 16) throw new IOException(n + " geodes in a region");
            int x0 = Keys.regionX(regionKey) << Keys.REGION_SHIFT, z0 = Keys.regionZ(regionKey) << Keys.REGION_SHIFT;
            for (int i = 0; i < n; i++) {
                int local = in.readUnsignedShort();
                int y = in.readInt(), radius = in.readUnsignedByte();
                double due = in.readDouble(), frozen = in.readDouble();
                if (radius < 1 || radius > MAX_RADIUS || !Double.isFinite(due) || !Double.isFinite(frozen) || y >> Keys.REGION_SHIFT != Keys.regionY(regionKey))
                    throw new IOException("a geode that is not one");
                region.geodes.put(local, new Geode(x0 + (local & 255), y, z0 + (local >> 8), radius, due, frozen));
            }
            return region;
        }

        @Override
        public boolean isEmpty(Region region) {
            return region.geodes.isEmpty();
        }

        /** A region with geodes stays in memory and is listed active: its geodes are queued again when the world opens. */
        @Override
        public boolean keep(Region region) {
            return !region.geodes.isEmpty();
        }

        /** The ledger is checked when a geode is due; nothing here is compared with the blocks. */
        @Override
        public boolean reconcile(Region region, long sectionKey, HostWorld world) {
            return false;
        }
    }

    private final DepositLedger ledger;
    private final Context context;
    private final LayerStore<Region> store;
    /** Geodes by due time, earliest first. Geodes are few: one object each is kept. */
    private final PriorityQueue<Geode> due = new PriorityQueue<>((a, b) -> Double.compare(a.dueS, b.dueS));
    /** Geodes whose blocks are being queued. */
    private final java.util.ArrayDeque<Geode> writing = new java.util.ArrayDeque<>();
    /** The geode of each block with a write on its way, by block key. */
    private final Long2ObjectOpenHashMap<Geode> inFlight = new Long2ObjectOpenHashMap<>();
    /** Geodes with refused blocks, by the chunks those blocks are in: tried again when one loads. */
    private final Long2ObjectOpenHashMap<ArrayList<Geode>> parked = new Long2ObjectOpenHashMap<>();
    /** Regions active at the last save, to be read and their geodes queued again. */
    private final LongArrayFIFOQueue toResume = new LongArrayFIFOQueue();

    /** Since this object was made: geodes booked, written whole or in part, and dropped at their check. */
    public long booked, written, dropped;

    /**
     * @param store null: the geodes live in memory
     */
    public Geodes(DepositLedger ledger, WorldStore store, Context context) {
        this.ledger = ledger;
        this.context = context;
        Layer layer = new Layer();
        this.store = store == null ? LayerStore.inMemory(layer) : store.layer(layer);
        if (store != null) for (long key : this.store.activeStored()) toResume.enqueue(key);
    }

    /** Whether the option is on: the ledger asks before it tells of lava rock. */
    public boolean enabled() {
        return context.enabled();
    }

    /** Geodes that wait or are being written, of the regions in memory. */
    public int pending() {
        return live;
    }

    private int live;

    /** A geode the layer holds is counted once. */
    private void count(Geode g) {
        if (g.counted) return;
        g.counted = true;
        live++;
    }

    /** The store, for tests and tools. */
    public LayerStore<Region> store() {
        return store;
    }

    // ---- booking ----

    /**
     * The ledger booked lava rock on a column ({@link DepositLedger#lavaFroze}); its entry is {@code g}. If the
     * column is a geode's centre, the geode is booked (one booked there before is replaced).
     *
     * @param ambientC the air over the column; {@code diffusivity} the ledger's (m²/s)
     */
    public void lavaFroze(int x, int z, Column g, double ambientC, double diffusivity) {
        if (g.layers() == 0 || g.source(0) != DepositGround.Source.LAVA) return;
        // basalt to andesite: the hosts of Arduin-Rode's geodes are basalt and basaltic andesite
        if (Palette.SilicaClass.of(g.silica(0)) == Palette.SilicaClass.FELSIC) return;
        double thickM = g.thicknessM(0), blockM = g.blockM;
        if (!(thickM >= context.minFlowM()) || !(blockM > 0)) return;
        // the site: one number per column, so a column that froze in several pieces is one site or none
        if (!(StateHash.unit(SEED, x, z, STREAM_SITE) < PER_M2 * blockM * blockM)) return;
        // the flow's blocks: those the layer fills, and never below the entry's base
        int n = Math.min((int) Math.floor(thickM / blockM + 1e-9), g.topY - g.baseY);
        // the centre in the upper half of the layer, with a block of rock over the shell: n ≥ 2r + 3
        int maxR = Math.min(MAX_RADIUS, (n - 3) / 2);
        if (maxR < 1) return;
        int r = maxR == 1 ? 1 : 1 + (int) (StateHash.unit(SEED, x, z, STREAM_RADIUS) * maxR);
        // depth of the centre under the top block (blocks): from r + 1, while the centre stays in the upper half
        int dLo = r + 1, dHi = (n - 1) / 2;
        int d = dLo + (int) (StateHash.unit(SEED, x, z, STREAM_DEPTH) * (dHi - dLo + 1));
        int cy = g.topY - d;
        // the shell's deepest block, its middle in metres under the layer's top (the top block's upper face)
        double deepM = (d + r + 0.5) * blockM, layerM = n * blockM;
        double coolS = coolingS(layerM, deepM, g.depositedC(0), ambientC, FILL_C, diffusivity);
        if (!(coolS < Double.POSITIVE_INFINITY)) return;
        double frozenAtS = g.depositedAtS(0);
        long key = Keys.regionOf(x, cy, z);
        Region region = store.region(key);
        int local = DepositGround.local(x, z);
        Geode old = region.geodes.get(local);
        // a geode being written stands: its blocks are on their way
        if (old != null && (old.writing || old.parked || old.inFlight > 0)) return;
        Geode geode = new Geode(x, cy, z, r, frozenAtS + coolS, frozenAtS);
        region.geodes.put(local, geode);
        if (old != null) uncount(old);
        store.markDirty(key);
        booked++;
        count(geode);
        queue(geode);
    }

    /**
     * Seconds until the point {@code depthM} under the top of a layer {@code layerM} thick, all at {@code fromC} when it
     * froze, has cooled to {@code toC}, with its top held at {@code airC}: conduction in a slab whose base passes no
     * heat (the ground under it taken as warm as the flow, as the ledger takes it; flag). The series is the slab's
     * separation-of-variables solution, θ = Σ (4/π) (−1)^k/(2k+1) cos((2k+1)π ζ/2) exp(−(2k+1)² π² κ t/(4H²)), ζ the
     * height over the base in layer thicknesses (our derivation of the conduction equation of Turcotte and Schubert
     * 2002, ch. 4; verify against Carslaw and Jaeger 1959, §3.3). Infinite where the air is not colder than {@code toC};
     * 0 where the layer froze no warmer.
     */
    public static double coolingS(double layerM, double depthM, double fromC, double airC, double toC, double diffusivity) {
        if (!(airC < toC) || !(layerM > 0) || !(diffusivity > 0)) return Double.POSITIVE_INFINITY;
        if (!(fromC > toC)) return 0;
        double target = (toC - airC) / (fromC - airC);
        double zeta = Math.clamp(1 - depthM / layerM, 0, 1);
        // in τ = κ t / H²: bracketed, then halved
        double lo = 0, hi = 1;
        while (theta(zeta, hi) > target) {
            lo = hi;
            hi *= 2;
            if (hi > 1e6) return Double.POSITIVE_INFINITY;
        }
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (theta(zeta, mid) > target) lo = mid;
            else hi = mid;
        }
        return hi * layerM * layerM / diffusivity;
    }

    /** The slab's excess temperature over the air, as a share of the initial, at height ζ over its base and time τ. */
    static double theta(double zeta, double tau) {
        if (tau <= 0) return zeta < 1 ? 1 : 0;
        double sum = 0;
        for (int k = 0; k < 400; k++) {
            int m = 2 * k + 1;
            double decay = m * m * Math.PI * Math.PI * tau / 4;
            if (decay > 60) break;
            sum += (k % 2 == 0 ? 1 : -1) * 4 / (Math.PI * m) * Math.cos(m * Math.PI * zeta / 2) * Math.exp(-decay);
        }
        return sum;
    }

    private void queue(Geode g) {
        if (g.queued || g.gone) return;
        g.queued = true;
        due.add(g);
    }

    // ---- writing ----

    /**
     * Takes up the regions read back after a restart, checks the geodes that are due, and queues the blocks of those
     * being written within the {@link BlockWriter#FEATURE} allowance. Called by the ledger's drain. Off, nothing is done.
     */
    public void drain(BlockWriter writer, StepBudget budget) {
        if (!toResume.isEmpty()) store.takeRead(toResume, key -> false, this::resume, budget);
        if (writer == null || !context.enabled()) return;
        double now = context.clockS();
        while (!due.isEmpty() && !budget.spent()) {
            Geode g = due.peek();
            if (g.gone) {
                due.poll();
                g.queued = false;
                continue;
            }
            if (!(g.dueS <= now)) break;
            int check = check(g);
            budget.work(8);
            if (check == WAIT) break; // the ledger's regions are being read: the same geode next time
            due.poll();
            g.queued = false;
            if (check == LATER) {
                queue(g);
                continue;
            }
            if (check == DROP) {
                remove(g);
                dropped++;
                continue;
            }
            Shell s = g.shell();
            if (g.state == null) g.state = new byte[s.n];
            g.writing = true;
            writing.add(g);
        }
        if (writing.isEmpty()) return;
        int allowance = writer.allowance(BlockWriter.FEATURE);
        int unmet = 0;
        for (int w = writing.size(); w > 0; w--) {
            Geode g = writing.poll();
            if (g.gone) {
                g.writing = false;
                continue;
            }
            Shell s = g.shell();
            boolean left = false;
            for (int i = 0; i < s.n; i++) {
                byte st = g.state[i];
                if (st != TODO && st != RETRY) continue;
                if (allowance <= 0 || budget.spent()) {
                    left = true;
                    unmet++;
                    continue;
                }
                int x = g.x + s.dx[i], y = g.y + s.dy[i], z = g.z + s.dz[i];
                BlockKind kind = kind(s, i, x, y, z);
                // the hollow takes air or the rock; the rest only the rock (or what a write before put there)
                writer.place(BlockWriter.FEATURE, x, y, z, kind, s.part[i] == HOLLOW ? BlockWriter.MODE_POOL : BlockWriter.MODE_NATURAL);
                inFlight.put(Keys.section(x, y, z), g);
                g.state[i] = st == RETRY ? SENT_RETRY : SENT;
                g.inFlight++;
                allowance--;
                budget.work(1);
            }
            if (left) writing.add(g);
            else g.writing = false;
        }
        if (unmet > 0) writer.unmet(BlockWriter.FEATURE, unmet);
    }

    static final int WRITE = 0, WAIT = 1, LATER = 2, DROP = 3;

    /**
     * Whether a due geode's shell lies wholly in its flow's rock: every column it reaches holds a ledger entry with lava
     * rock on top, of a mafic or intermediate flow, whose layer reaches below the shell there and has a block of rock
     * over it. A column of that flow that froze after the centre's pushes the geode back by the same cooling time.
     */
    private int check(Geode g) {
        Shell s = g.shell();
        int r = s.radius, side = 2 * r + 1;
        double latest = g.frozenAtS;
        for (int dz = -r; dz <= r; dz++)
            for (int dx = -r; dx <= r; dx++) {
                int c = (dz + r) * side + dx + r;
                if (s.lo[c] > s.hi[c]) continue;
                int x = g.x + dx, z = g.z + dz;
                // the entry is kept in the region of its top: a block or more over the shell
                int topGuess = g.y + s.hi[c] + 1;
                // its region read off the thread first; then taken without waiting for the disk
                if (!ledger.ready(x, topGuess, z)) return WAIT;
                Column e = ledger.stored(x, topGuess, z);
                if (e == null || e.layers() == 0 || e.source(0) != DepositGround.Source.LAVA) return DROP;
                if (Palette.SilicaClass.of(e.silica(0)) == Palette.SilicaClass.FELSIC) return DROP;
                int n = Math.min((int) Math.floor(e.thicknessM(0) / e.blockM + 1e-9), e.topY - e.baseY);
                int bottom = e.topY - n + 1;
                if (g.y + s.lo[c] < bottom || g.y + s.hi[c] > e.topY - 1) return DROP;
                latest = Math.max(latest, e.depositedAtS(0));
            }
        if (latest > g.frozenAtS) {
            g.dueS += latest - g.frozenAtS;
            g.frozenAtS = latest;
            store.markDirty(Keys.regionOf(g.x, g.y, g.z));
            return LATER;
        }
        return WRITE;
    }

    private void uncount(Geode g) {
        g.gone = true;
        if (g.counted) live--;
        g.counted = false;
    }

    /** A geode leaves the layer: written, or no longer in its flow. */
    private void remove(Geode g) {
        uncount(g);
        long key = Keys.regionOf(g.x, g.y, g.z);
        Region region = store.ifLoaded(key);
        if (region == null) return;
        int local = DepositGround.local(g.x, g.z);
        if (region.geodes.get(local) == g) {
            region.geodes.remove(local);
            store.markDirty(key);
        }
    }

    /**
     * The receipt of a {@link BlockWriter#FEATURE} write: true if it was a geode's block (the caller then passes it to
     * no one else). A block refused for the second time, after its chunk loaded, is given up.
     */
    public boolean receipt(int x, int y, int z, int kind, byte mode, boolean done) {
        if (inFlight.isEmpty()) return false;
        Geode g = inFlight.remove(Keys.section(x, y, z));
        if (g == null) return false;
        g.inFlight--;
        if (g.gone) return true;
        Shell s = g.shell();
        int i = s.at(x - g.x, y - g.y, z - g.z);
        if (i < 0) return true;
        byte st = g.state[i];
        g.state[i] = done ? DONE : st == SENT_RETRY ? DONE : REFUSED;
        if (g.inFlight > 0 || g.writing) return true;
        // every block answered: written, or the refused ones wait for their chunks
        boolean refused = false;
        for (int b = 0; b < s.n; b++) {
            if (g.state[b] != REFUSED) continue;
            refused = true;
            long chunk = Keys.column(g.x + s.dx[b] >> 4, g.z + s.dz[b] >> 4);
            ArrayList<Geode> list = parked.get(chunk);
            if (list == null) parked.put(chunk, list = new ArrayList<>(2));
            if (!list.contains(g)) list.add(g);
        }
        if (refused) {
            g.parked = true;
            return true;
        }
        remove(g);
        written++;
        return true;
    }

    /** A chunk loaded: the refused blocks of geodes there are tried once more. */
    public void chunkLoaded(int cx, int cz) {
        if (parked.isEmpty()) return;
        ArrayList<Geode> list = parked.remove(Keys.column(cx, cz));
        if (list == null) return;
        for (Geode g : list) {
            // listed under this chunk: its blocks here that were refused go again, whatever else of the geode waits
            if (g.gone || g.state == null) continue;
            Shell s = g.shell();
            boolean any = false;
            for (int b = 0; b < s.n; b++) {
                if (g.state[b] != REFUSED || (g.x + s.dx[b] >> 4) != cx || (g.z + s.dz[b] >> 4) != cz) continue;
                g.state[b] = RETRY;
                any = true;
            }
            if (!any || g.writing) continue;
            g.parked = false;
            g.writing = true;
            writing.add(g);
        }
    }

    /** A region read back after a restart: its geodes wait again. */
    private void resume(long regionKey) {
        Region region = store.region(regionKey);
        for (Geode g : region.geodes.values()) {
            count(g);
            queue(g);
        }
    }
}
