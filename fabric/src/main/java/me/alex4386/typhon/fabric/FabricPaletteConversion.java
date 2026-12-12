package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code /typhon palette vanilla}: writes every block of the mod in a world as its vanilla stand-in,
 * so the world keeps its rock when the mod is removed. Booked in the store of stand-ins, so the
 * simulation still reads each block as what it is.
 *
 * <p>Found through the section palettes, as the game keeps them: a section whose palette names no
 * {@code typhon:} block is skipped. Loaded chunks are written at once; chunks on disk are read in
 * the background, and only those whose saved palettes name a {@code typhon:} block are loaded.
 */
public final class FabricPaletteConversion {
    private FabricPaletteConversion() {}

    /** The stand-in state of each mod block, and the entry it is booked as. */
    private record Target(BlockState state, Palette.Entry entry) {}

    private static Map<Block, Target> targets;

    private static Map<Block, Target> targets() {
        if (targets == null) {
            targets = new IdentityHashMap<>();
            for (Map.Entry<String, Block> e : TyphonBlocks.blocks().entrySet()) {
                Palette.Entry entry = Palette.vanillaOf(e.getKey());
                Block vanilla = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(entry.vanillaId())).orElseThrow();
                targets.put(e.getValue(), new Target(vanilla.defaultBlockState(), entry));
            }
        }
        return targets;
    }

    /** Chunks loaded now, per level: from the chunk events, as a chunk can be loaded and not yet saved. */
    private static final Map<ServerLevel, LongOpenHashSet> LOADED = new IdentityHashMap<>();

    static void loaded(ServerLevel level, ChunkPos pos) {
        LOADED.computeIfAbsent(level, l -> new LongOpenHashSet()).add(ChunkPos.pack(pos.x(), pos.z()));
    }

    static void unloaded(ServerLevel level, ChunkPos pos) {
        LongOpenHashSet set = LOADED.get(level);
        if (set != null) set.remove(ChunkPos.pack(pos.x(), pos.z()));
    }

    static void levelClosed(ServerLevel level) {
        LOADED.remove(level);
        var job = JOBS.remove(level);
        if (job != null) job.cancel();
    }

    /**
     * Writes the mod's blocks of one loaded chunk as their stand-ins and books them, all at once:
     * for tests. The conversion itself goes a budget's worth of cells at a time ({@link ChunkCursor}).
     *
     * @return the blocks written
     */
    public static int convert(ServerLevel level, LevelChunk chunk, PaletteCells cells) {
        ChunkCursor c = new ChunkCursor(level, chunk);
        c.step(me.alex4386.typhon.core.job.StepBudget.unlimited(), cells);
        return c.written;
    }

    /** Where the conversion of one chunk stands: a section, then a cell of it. */
    private static final class ChunkCursor {
        final ServerLevel level;
        final LevelChunk chunk;
        final LevelChunkSection[] sections;
        int section = -1, cell, written;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        ChunkCursor(ServerLevel level, LevelChunk chunk) {
            this.level = level;
            this.chunk = chunk;
            this.sections = chunk.getSections();
        }

        /** @return true when the chunk is done */
        boolean step(me.alex4386.typhon.core.job.StepBudget budget, PaletteCells cells) {
            Map<Block, Target> targets = targets();
            if (targets.isEmpty()) return true;
            int baseX = chunk.getPos().getMinBlockX(), baseZ = chunk.getPos().getMinBlockZ();
            while (true) {
                if (section < 0 || cell >= 4096) {
                    // the next section whose palette may hold a block of the mod
                    do {
                        section++;
                        cell = 0;
                        if (section >= sections.length) return true;
                        budget.work(1);
                    } while (sections[section].hasOnlyAir() || !sections[section].maybeHas(state -> targets.containsKey(state.getBlock())));
                }
                if (budget.spent()) return false;
                LevelChunkSection sec = sections[section];
                int baseY = chunk.getSectionYFromSectionIndex(section) << 4;
                // a row of 256 cells between looks at the budget
                int end = Math.min(4096, cell + 256);
                for (; cell < end; cell++) {
                    int x = cell & 15, z = (cell >> 4) & 15, y = cell >> 8;
                    Target target = targets.get(sec.getBlockState(x, y, z).getBlock());
                    if (target == null) continue;
                    pos.set(baseX + x, baseY + y, baseZ + z);
                    // as core writes: no neighbour or shape updates, clients told; the store keeps what it is
                    level.setBlock(pos, target.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
                    if (cells != null) cells.book(pos.getX(), pos.getY(), pos.getZ(), target.entry().kind(), target.entry().silica(), target.entry().vanillaId());
                    written++;
                    budget.work(4);
                }
                budget.work(16);
            }
        }
    }

    /**
     * One conversion of a level, as a job of {@link FabricWork}: its loaded chunks, then the chunks
     * on disk. The region folder is listed on a worker; saved chunks are read by the game's own
     * background reader, and only those whose saved palettes name a {@code typhon:} block are loaded,
     * through the game's chunk futures (never waited for); each chunk is converted a budget's worth
     * of cells at a time, under the world's lock for that piece only.
     */
    private static final class Conversion implements me.alex4386.typhon.core.job.ResumableJob<Void> {
        final ServerLevel level;
        final Consumer<String> report;
        final ArrayDeque<Long> loadedNow = new ArrayDeque<>();
        final LongOpenHashSet loadedAtStart;
        CompletableFuture<LongArrayList> listing;
        final ArrayDeque<Long> stored = new ArrayDeque<>();
        final List<Pending> reading = new ArrayList<>();
        final ArrayDeque<Long> toLoad = new ArrayDeque<>();
        final List<Loading> loading = new ArrayList<>();
        ChunkCursor current;
        boolean currentStored;
        int blocksNow, chunksNow, blocks, chunks, checked;
        boolean toldNow, listed;

        Conversion(ServerLevel level, Consumer<String> report, LongOpenHashSet loaded) {
            this.level = level;
            this.report = report;
            this.loadedAtStart = loaded;
            for (long p : loaded.toLongArray()) loadedNow.add(p);
        }

        @Override
        public boolean ready() {
            if (current != null || !loadedNow.isEmpty() || !toLoad.isEmpty()) return true;
            if (listing != null && !listing.isDone()) return false;
            if (listing != null && !listed) return true;
            if (listing != null && stored.isEmpty() && reading.isEmpty() && loading.isEmpty()) return true;
            for (Pending p : reading) if (p.data().isDone()) return true;
            for (Loading l : loading) if (l.future().isDone()) return true;
            return !stored.isEmpty() && reading.size() < READS_IN_FLIGHT;
        }

        @Override
        public boolean step(me.alex4386.typhon.core.job.StepBudget budget) {
            WorldRuntime runtime = TyphonMod.dimension(level).runtime();
            while (!budget.spent()) {
                if (current != null) {
                    boolean done;
                    synchronized (runtime) {
                        done = current.step(budget, runtime.cells);
                    }
                    if (!done) return false;
                    if (currentStored) {
                        blocks += current.written;
                        if (current.written > 0) chunks++;
                    } else {
                        blocksNow += current.written;
                        if (current.written > 0) chunksNow++;
                    }
                    current = null;
                    continue;
                }
                if (!loadedNow.isEmpty()) {
                    long p = loadedNow.poll();
                    LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(p), ChunkPos.getZ(p));
                    budget.work(1);
                    if (chunk != null) {
                        current = new ChunkCursor(level, chunk);
                        currentStored = false;
                    }
                    continue;
                }
                if (!toldNow) {
                    toldNow = true;
                    report.accept(String.format("Typhon palette: wrote %d blocks in %d loaded chunks of %s as their vanilla stand-ins.", blocksNow, chunksNow,
                            level.dimension().identifier()));
                }
                if (listing == null) {
                    Path folder = new FabricWorld(level).saveDirectory().resolve("region");
                    listing = new CompletableFuture<>();
                    CompletableFuture<LongArrayList> f = listing;
                    FabricWork.WORKERS.execute(() -> {
                        try {
                            f.complete(storedChunks(folder));
                        } catch (Throwable e) {
                            f.completeExceptionally(e);
                        }
                    });
                    return false;
                }
                if (!listing.isDone()) return false;
                if (!listed) {
                    listed = true;
                    for (long p : listing.join()) if (!loadedAtStart.contains(p)) stored.add(p);
                    if (stored.isEmpty()) return finish();
                }
                // keep the game's background reader busy
                while (reading.size() < READS_IN_FLIGHT && !stored.isEmpty()) {
                    long p = stored.poll();
                    reading.add(new Pending(p, level.getChunkSource().chunkMap.read(new ChunkPos(ChunkPos.getX(p), ChunkPos.getZ(p)))));
                    budget.work(1);
                }
                boolean any = false;
                for (Iterator<Pending> r = reading.iterator(); r.hasNext() && !budget.spent(); ) {
                    Pending pending = r.next();
                    if (!pending.data().isDone()) continue;
                    r.remove();
                    any = true;
                    checked++;
                    CompoundTag data = pending.data().getNow(Optional.empty()).orElse(null);
                    budget.work(16);
                    if (data != null && namesModBlock(data)) toLoad.add(pending.pos());
                }
                while (!toLoad.isEmpty() && loading.size() < LOADS_IN_FLIGHT) {
                    long p = toLoad.poll();
                    // a future of the game's chunk system: asked for here, never waited on
                    loading.add(new Loading(p, level.getChunkSource().getChunkFuture(ChunkPos.getX(p), ChunkPos.getZ(p), ChunkStatus.FULL, true)));
                    any = true;
                }
                for (Iterator<Loading> l = loading.iterator(); l.hasNext(); ) {
                    Loading load = l.next();
                    if (!load.future().isDone()) continue;
                    l.remove();
                    any = true;
                    LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(load.pos()), ChunkPos.getZ(load.pos()));
                    if (chunk == null) {
                        toLoad.add(load.pos()); // let go of again before its turn: asked for again
                        continue;
                    }
                    current = new ChunkCursor(level, chunk);
                    currentStored = true;
                    break;
                }
                if (current != null) continue;
                if (stored.isEmpty() && reading.isEmpty() && loading.isEmpty() && toLoad.isEmpty()) return finish();
                if (!any) return false;
            }
            return false;
        }

        private boolean finish() {
            report.accept(String.format("Typhon palette: %s is converted: %d more blocks in %d saved chunks (%d checked).",
                    level.dimension().identifier(), blocks, chunks, checked));
            return true;
        }

        @Override
        public Void result() {
            return null;
        }

        @Override
        public String name() {
            return "palette conversion";
        }
    }

    private record Pending(long pos, CompletableFuture<Optional<CompoundTag>> data) {}

    private record Loading(long pos, CompletableFuture<?> future) {}

    /** The conversions running, by level. */
    private static final Map<ServerLevel, me.alex4386.typhon.core.job.JobHandle<Void>> JOBS = new IdentityHashMap<>();
    /** Reads of stored chunks in flight per conversion: the region files are read off the server thread meanwhile. */
    private static final int READS_IN_FLIGHT = 64;
    /** Chunk loads asked of the game at once per conversion. */
    private static final int LOADS_IN_FLIGHT = 8;

    /** Whether a conversion of this level runs. */
    public static boolean running(ServerLevel level) {
        var h = JOBS.get(level);
        return h != null && !h.isDone();
    }

    /**
     * Starts the conversion of a level as a job: its loaded chunks first, then its stored chunks,
     * all within the server's tick budget. What it wrote is reported as it goes.
     *
     * @return the line for the command
     */
    public static String start(ServerLevel level, Consumer<String> report) throws IOException {
        if (!TyphonBlocks.registered()) return "This installation writes no typhon: blocks (vanilla-compatibility mode): there is nothing to convert.";
        if (running(level)) return "A conversion of this world is running already.";
        LongOpenHashSet loaded = new LongOpenHashSet(LOADED.getOrDefault(level, new LongOpenHashSet()));
        JOBS.put(level, FabricWork.QUEUE.submit(new Conversion(level, report, loaded)));
        return String.format("Converting the %d loaded chunks, then the saved ones, in the background; the result goes to the log.", loaded.size());
    }

    /** Whether a saved full chunk's section palettes name a block of the mod. A chunk that is not full was never written by Typhon. */
    static boolean namesModBlock(CompoundTag chunk) {
        if (!chunk.getStringOr("Status", "").endsWith("full")) return false;
        ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            ListTag palette = sections.getCompoundOrEmpty(i).getCompoundOrEmpty("block_states").getListOrEmpty("palette");
            for (int j = 0; j < palette.size(); j++) if (blockId(palette, j).startsWith(TyphonMod.MOD_ID + ":")) return true;
        }
        return false;
    }

    /** The block id of a saved section palette's entry: a state without properties is saved as its id alone, one with them as a compound with its Name. */
    static String blockId(ListTag palette, int index) {
        String id = palette.getStringOr(index, null);
        return id != null ? id : palette.getCompoundOrEmpty(index).getStringOr("Name", "");
    }

    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    /**
     * The chunks a dimension's region folder holds, from each file's header: 1024 four-byte
     * locations, zero for a chunk that was never saved (the game's region format).
     */
    static LongArrayList storedChunks(Path regionFolder) throws IOException {
        LongArrayList out = new LongArrayList();
        if (!Files.isDirectory(regionFolder)) return out;
        try (var files = Files.list(regionFolder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Matcher m = REGION.matcher(file.getFileName().toString());
                if (!m.matches()) continue;
                int rx = Integer.parseInt(m.group(1)), rz = Integer.parseInt(m.group(2));
                try (InputStream in = Files.newInputStream(file); DataInputStream data = new DataInputStream(in)) {
                    for (int i = 0; i < 1024; i++) {
                        int location;
                        try {
                            location = data.readInt();
                        } catch (java.io.EOFException e) {
                            break; // an empty or cut file holds no more chunks
                        }
                        if (location != 0) out.add(ChunkPos.pack(rx * 32 + (i & 31), rz * 32 + (i >> 5)));
                    }
                }
            }
        }
        return out;
    }
}
