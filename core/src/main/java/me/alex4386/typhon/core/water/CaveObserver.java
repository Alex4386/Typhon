package me.alex4386.typhon.core.water;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.engine.StepBudget;
import me.alex4386.typhon.core.engine.WorldService;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.Json;
import me.alex4386.typhon.core.world.WorldReads;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * Looks at what lies under the ground: the engine "caves". It asks the world service for bulk reads
 * of the sections under the groundwater's patches, a few per tick ({@code water.scanSectionsPerTick}),
 * and reads from every served section, whoever asked for it,
 *
 * <ul>
 * <li>the highest water under the floor of each block column: a flooded cave, with air over the
 * water (an exact water surface) or rock (the head is at least that high);
 * <li>lava under the floor and above the world's lava level: a pocket of lava in a cave, kept as a
 * candidate site for a volcano.
 * </ul>
 *
 * It never reads the world itself: reads are served by a thread that owns the chunk. Used under the
 * world lock.
 */
public final class CaveObserver implements Engine {
    /** A pocket of lava above the world's lava level: where it is highest, and how many of its blocks one section holds. */
    public record LavaPocket(int x, int y, int z, int blocks) {}

    /** Most pockets kept: the largest. */
    public static final int MAX_POCKETS = 256;
    /** Most sections remembered as changed and waiting to be read again. */
    private static final int MAX_CHANGED = 4096;
    private static final byte WATER = (byte) BlockKind.WATER.ordinal(), LAVA = (byte) BlockKind.LAVA.ordinal(), AIR = (byte) BlockKind.AIR.ordinal();

    private final Groundwater water;
    private final SurfaceModel surface;
    private final WorldService service;
    private final WorldReads reads;
    private final SettingsLayer settings;
    private final WorldReads.Channel aquiferY, lavaPocketY;
    private IntSupplier bottomY = () -> HostWorld.UNKNOWN, ceilingY = () -> HostWorld.UNKNOWN, lavaLevelY = () -> HostWorld.UNKNOWN;
    /** Whether lava of the simulation stands on a column: that is a flow, not a cave. */
    private java.util.function.LongPredicate ownLava = column -> false;

    /** Patches whose sections were all asked for, the patch being walked, and where the walk is. */
    private final LongOpenHashSet walked = new LongOpenHashSet();
    private WaterPatch walking;
    private int chunk, sectionY, sectionTop;
    private final LongArrayFIFOQueue changed = new LongArrayFIFOQueue();
    private final LongOpenHashSet changedSet = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<LavaPocket> pockets = new Long2ObjectOpenHashMap<>();
    private boolean pocketsDirty;

    private final int[] waterY = new int[256];
    private final boolean[] exact = new boolean[256];
    /** Since construction: sections asked for, sections read, flooded columns and lava pockets found. */
    public long asked, observed, flooded, pocketsFound;

    /** @param reads the world's cached reads: the channels {@code aquiferY} and {@code lavaPocketY} are written into it; null: none */
    public CaveObserver(Groundwater water, SurfaceModel surface, WorldService service, WorldReads reads, SettingsLayer settings) {
        this.water = water;
        this.surface = surface;
        this.service = service;
        this.reads = reads;
        this.settings = settings;
        aquiferY = reads == null ? null : reads.channel("aquiferY");
        lavaPocketY = reads == null ? null : reads.channel("lavaPocketY");
    }

    /** The world's vertical range and its observed lava level, each {@link HostWorld#UNKNOWN} where there is none. */
    public void range(IntSupplier bottomY, IntSupplier ceilingY, IntSupplier lavaLevelY) {
        this.bottomY = bottomY;
        this.ceilingY = ceilingY;
        this.lavaLevelY = lavaLevelY;
    }

    public void ownLava(java.util.function.LongPredicate ownLava) {
        this.ownLava = ownLava;
    }

    @Override
    public String id() {
        return "caves";
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        if (service == null) return;
        int left = (int) settings.get(Settings.WATER_SCAN_SECTIONS_PER_TICK);
        // sections whose blocks changed come first: what was read there is stale
        while (left > 0 && !changed.isEmpty()) {
            long key = changed.dequeueLong();
            changedSet.remove(key);
            service.requestSection(key, 1);
            asked++;
            left--;
        }
        while (left > 0 && !budget.spent()) {
            if (walking == null && !next()) return;
            int sx = (walking.px << 4) + (chunk & 15), sz = (walking.pz << 4) + (chunk >> 4);
            if (sectionY > sectionTop) {
                if (!column(sx, sz)) {
                    advance();
                    continue;
                }
            }
            service.requestSection(Keys.section(sx, sectionY, sz), 0);
            asked++;
            left--;
            budget.work(1);
            if (--sectionY < sectionBottom) advance();
        }
    }

    private int sectionBottom;

    /** Starts the walk down one chunk column: from the section of its highest floor to the bottom of the world. False if there is nothing to read. */
    private boolean column(int sx, int sz) {
        int floor = bottomY.getAsInt(), ceiling = ceilingY.getAsInt(), datum = walking.domain.scale.datumY();
        int top = Integer.MIN_VALUE;
        for (int dz = SurfaceModel.CELL >> 1; dz < 16; dz += SurfaceModel.CELL) {
            for (int dx = SurfaceModel.CELL >> 1; dx < 16; dx += SurfaceModel.CELL) {
                int x = (sx << 4) + dx, z = (sz << 4) + dz;
                top = Math.max(top, surface.topY(x, z, datum));
            }
        }
        // the floors, their kinds and the water standing on them are told (again) to whoever listens: the
        // groundwater learns the level of a lake only while its patch exists. Cached columns cost no read.
        service.requestSurface(sx, sz);
        if (ceiling != HostWorld.UNKNOWN) top = Math.min(top, ceiling - 1);
        sectionTop = top >> 4;
        // a world without a bottom is read sixteen sections down from its surface
        sectionBottom = floor != HostWorld.UNKNOWN ? floor >> 4 : sectionTop - 15;
        sectionY = sectionTop;
        return sectionBottom <= sectionTop;
    }

    private void advance() {
        sectionY = Integer.MAX_VALUE;
        sectionTop = Integer.MIN_VALUE;
        if (++chunk < 256) return;
        walked.add(walking.key);
        walking = null;
    }

    /** The next patch of the groundwater that was not walked yet. */
    private boolean next() {
        // every patch in memory was walked as of this change count: nothing to look for until a patch comes or goes
        // (the walked set also holds patches that left memory, so its size says nothing)
        if (allWalkedAt == water.patchesChanged()) return false;
        for (WaterPatch p : water.patches()) {
            if (walked.contains(p.key)) continue;
            walking = p;
            chunk = 0;
            sectionY = Integer.MAX_VALUE;
            sectionTop = Integer.MIN_VALUE;
            return true;
        }
        allWalkedAt = water.patchesChanged();
        return false;
    }

    /** {@link Groundwater#patchesChanged} when every patch in memory was found walked; -1: not since the last change. */
    private long allWalkedAt = -1;

    @Override
    public void blockChanged(int x, int y, int z) {
        if (water.patchCount() == 0 || changedSet.size() >= MAX_CHANGED) return;
        long key = Keys.sectionOf(x, y, z);
        if (!walked.contains(Keys.region(x >> 8, 0, z >> 8)) || !changedSet.add(key)) return;
        changed.enqueue(key);
    }

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds) {
        observed++;
        int sx = Keys.sectionX(sectionKey), sy = Keys.sectionY(sectionKey), sz = Keys.sectionZ(sectionKey);
        WaterPatch patch = water.patch(sx << 4, sz << 4);
        int lavaLevel = lavaLevelY.getAsInt(), y0 = sy << 4;
        int lavaBlocks = 0, lavaX = 0, lavaTopY = Integer.MIN_VALUE, lavaZ = 0;
        int datum = patch != null && patch.allocated() ? patch.domain.scale.datumY() : HostWorld.UNKNOWN;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int column = lz << 4 | lx, x = (sx << 4) + lx, z = (sz << 4) + lz;
                waterY[column] = HostWorld.UNKNOWN;
                exact[column] = false;
                if (!surface.observed(x, z)) continue; // what is under an unknown floor cannot be told from what is on it
                int floor = surface.topY(x, z, datum);
                int from = Math.min(15, floor - 1 - y0);
                int columnLava = HostWorld.UNKNOWN;
                for (int ly = from; ly >= 0; ly--) {
                    byte kind = kinds[ly << 8 | column];
                    if (kind == WATER) {
                        if (waterY[column] == HostWorld.UNKNOWN) {
                            waterY[column] = y0 + ly;
                            // air right over the water: its surface; at the top of the section what is over it is not known here
                            exact[column] = ly < 15 && kinds[(ly + 1) << 8 | column] == AIR;
                            flooded++;
                        }
                    } else if (kind == LAVA && lavaLevel != HostWorld.UNKNOWN && y0 + ly > lavaLevel) {
                        if (columnLava == HostWorld.UNKNOWN) columnLava = y0 + ly;
                        lavaBlocks++;
                    }
                }
                if (columnLava != HostWorld.UNKNOWN && ownLava.test(Keys.column(x, z))) {
                    columnLava = HostWorld.UNKNOWN; // lava of a flow that found a hole
                } else if (columnLava > lavaTopY) {
                    lavaTopY = columnLava;
                    lavaX = x;
                    lavaZ = z;
                }
                channel(aquiferY, x, z, waterY[column] == HostWorld.UNKNOWN ? Float.NaN : waterY[column] + (exact[column] ? 0.5f : 0f), y0);
                channel(lavaPocketY, x, z, columnLava == HostWorld.UNKNOWN ? Float.NaN : columnLava, y0);
            }
        }
        if (patch != null && patch.allocated()) water.aquifers(sectionKey, waterY, exact);
        LavaPocket had = pockets.get(sectionKey);
        if (lavaTopY == Integer.MIN_VALUE) {
            if (had != null) {
                pockets.remove(sectionKey);
                pocketsDirty = true;
            }
            return;
        }
        LavaPocket now = new LavaPocket(lavaX, lavaTopY, lavaZ, lavaBlocks);
        if (now.equals(had)) return;
        if (had == null) pocketsFound++;
        pockets.put(sectionKey, now);
        pocketsDirty = true;
        if (pockets.size() > MAX_POCKETS) {
            // the smallest goes
            long least = 0;
            int blocks = Integer.MAX_VALUE;
            for (var entry : pockets.long2ObjectEntrySet()) {
                if (entry.getValue().blocks < blocks) {
                    blocks = entry.getValue().blocks;
                    least = entry.getLongKey();
                }
            }
            pockets.remove(least);
        }
    }

    /** Sets a channel value of a column, or takes back the one this section set before. */
    private void channel(WorldReads.Channel channel, int x, int z, float value, int y0) {
        if (channel == null) return;
        float held = channel.get(x, z);
        if (value == value) {
            if (held != held || value >= held || (int) Math.floor(held) >> 4 == y0 >> 4) channel.set(x, z, value);
        } else if (held == held && (int) Math.floor(held) >> 4 == y0 >> 4) {
            channel.set(x, z, Float.NaN);
        }
    }

    @Override
    public void sectionUnloaded(long sectionKey) {
        // nothing: what was seen stays what is known
    }

    @Override
    public void beforeSave() {}

    @Override
    public EngineStats stats() {
        int waiting = changed.size();
        if (walking != null) waiting += 256 - chunk;
        return new EngineStats(0, 0, pockets.size(), 0, 0, 0, 0, waiting);
    }

    // ---- lava pockets: candidates for volcano sites ----

    /** The pockets of lava found above the world's lava level, largest first. */
    public List<LavaPocket> lavaPockets() {
        List<LavaPocket> list = new ArrayList<>(pockets.values());
        list.sort((a, b) -> a.blocks != b.blocks ? Integer.compare(b.blocks, a.blocks)
                : a.x != b.x ? Integer.compare(a.x, b.x) : a.z != b.z ? Integer.compare(a.z, b.z) : Integer.compare(a.y, b.y));
        return list;
    }

    /** Whether the list changed since the last {@link #toJson}. */
    public boolean dirty() {
        return pocketsDirty;
    }

    public JsonArray toJson() {
        pocketsDirty = false;
        JsonArray array = new JsonArray();
        for (LavaPocket pocket : lavaPockets()) {
            JsonObject o = new JsonObject();
            o.addProperty("x", pocket.x);
            o.addProperty("y", pocket.y);
            o.addProperty("z", pocket.z);
            o.addProperty("blocks", pocket.blocks);
            array.add(o);
        }
        return array;
    }

    public void load(JsonArray array) throws IOException {
        if (array.size() > MAX_POCKETS) throw new IOException("more than " + MAX_POCKETS + " lava pockets");
        for (JsonElement e : array) {
            if (!e.isJsonObject()) throw new IOException("a lava pocket is not an object");
            JsonObject o = e.getAsJsonObject();
            Json.keys(o, "lava pocket", "x", "y", "z", "blocks");
            LavaPocket pocket = new LavaPocket(Json.int32(o, "x"), Json.int32(o, "y"), Json.int32(o, "z"), Json.int32(o, "blocks"));
            if (pocket.blocks <= 0) throw new IOException("a lava pocket without lava");
            pockets.put(Keys.sectionOf(pocket.x, pocket.y, pocket.z), pocket);
        }
        pocketsDirty = false;
    }
}
