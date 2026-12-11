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
        JOBS.removeIf(job -> job.level == level);
    }

    /**
     * Writes the mod's blocks of one loaded chunk as their stand-ins and books them.
     *
     * @return the blocks written
     */
    public static int convert(ServerLevel level, LevelChunk chunk, PaletteCells cells) {
        Map<Block, Target> targets = targets();
        if (targets.isEmpty()) return 0;
        LevelChunkSection[] sections = chunk.getSections();
        int written = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int baseX = chunk.getPos().getMinBlockX(), baseZ = chunk.getPos().getMinBlockZ();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section.hasOnlyAir() || !section.maybeHas(state -> targets.containsKey(state.getBlock()))) continue;
            int baseY = chunk.getSectionYFromSectionIndex(i) << 4;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                Target target = targets.get(section.getBlockState(x, y, z).getBlock());
                if (target == null) continue;
                pos.set(baseX + x, baseY + y, baseZ + z);
                // as core writes: no neighbour or shape updates, clients told; the store keeps what it is
                level.setBlock(pos, target.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
                if (cells != null) cells.book(pos.getX(), pos.getY(), pos.getZ(), target.entry().kind(), target.entry().silica(), target.entry().vanillaId());
                written++;
            }
        }
        return written;
    }

    /** One conversion of a level's chunks on disk, done a little each tick. */
    private static final class Job {
        final ServerLevel level;
        final Consumer<String> report;
        final ArrayDeque<Long> stored = new ArrayDeque<>();
        final List<Pending> reading = new ArrayList<>();
        int blocks, chunks, checked;

        Job(ServerLevel level, Consumer<String> report) {
            this.level = level;
            this.report = report;
        }
    }

    private record Pending(long pos, CompletableFuture<Optional<CompoundTag>> data) {}

    private static final List<Job> JOBS = new ArrayList<>();
    /** Reads of stored chunks in flight per job: the region files are read off the server thread meanwhile. */
    private static final int READS_IN_FLIGHT = 64;

    /** Whether a conversion of this level runs. */
    public static boolean running(ServerLevel level) {
        for (Job job : JOBS) if (job.level == level) return true;
        return false;
    }

    /**
     * Converts a level: its loaded chunks now, its stored chunks in the background.
     *
     * @return the line for the command: what was written now and what follows
     */
    public static String start(ServerLevel level, Consumer<String> report) throws IOException {
        if (!TyphonBlocks.registered()) return "This installation writes no typhon: blocks (vanilla-compatibility mode): there is nothing to convert.";
        if (running(level)) return "A conversion of this world is running already.";
        PaletteCells cells = TyphonMod.dimension(level).runtime().cells;
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        int blocks = 0, chunks = 0;
        LongOpenHashSet loaded = LOADED.getOrDefault(level, new LongOpenHashSet());
        synchronized (runtime) {
            for (long p : loaded.toLongArray()) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(p), ChunkPos.getZ(p));
                if (chunk == null) continue;
                int n = convert(level, chunk, cells);
                blocks += n;
                if (n > 0) chunks++;
            }
        }
        Job job = new Job(level, report);
        for (long p : storedChunks(new FabricWorld(level).saveDirectory().resolve("region"))) if (!loaded.contains(p)) job.stored.add(p);
        String now = String.format("Wrote %d blocks in %d loaded chunks as their vanilla stand-ins.", blocks, chunks);
        if (job.stored.isEmpty()) return now + " No other chunk is saved.";
        JOBS.add(job);
        return now + String.format(" %d saved chunks are checked in the background; the result goes to the log.", job.stored.size());
    }

    /** Works on the running conversions within the server's tick budget. */
    static void tick(MinecraftServer server) {
        if (JOBS.isEmpty()) return;
        long end = System.nanoTime() + (long) (TyphonMod.SETTINGS.get(Settings.BUDGET_TICK_MILLIS) * 1e6);
        for (Iterator<Job> it = JOBS.iterator(); it.hasNext(); ) {
            Job job = it.next();
            while (job.reading.size() < READS_IN_FLIGHT && !job.stored.isEmpty()) {
                long p = job.stored.poll();
                job.reading.add(new Pending(p, job.level.getChunkSource().chunkMap.read(new ChunkPos(ChunkPos.getX(p), ChunkPos.getZ(p)))));
            }
            WorldRuntime runtime = TyphonMod.dimension(job.level).runtime();
            for (Iterator<Pending> r = job.reading.iterator(); r.hasNext() && System.nanoTime() < end; ) {
                Pending pending = r.next();
                if (!pending.data().isDone()) continue;
                r.remove();
                job.checked++;
                CompoundTag data = pending.data().getNow(Optional.empty()).orElse(null);
                if (data == null || !namesModBlock(data)) continue;
                LevelChunk chunk = (LevelChunk) job.level.getChunkSource().getChunk(ChunkPos.getX(pending.pos()), ChunkPos.getZ(pending.pos()), ChunkStatus.FULL, true);
                int n;
                synchronized (runtime) {
                    n = convert(job.level, chunk, runtime.cells);
                }
                job.blocks += n;
                if (n > 0) job.chunks++;
            }
            if (job.stored.isEmpty() && job.reading.isEmpty()) {
                it.remove();
                job.report.accept(String.format("Typhon palette: %s is converted: %d more blocks in %d saved chunks (%d checked).",
                        job.level.dimension().identifier(), job.blocks, job.chunks, job.checked));
            }
        }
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
