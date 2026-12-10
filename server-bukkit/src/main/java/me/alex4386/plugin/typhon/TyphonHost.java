package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.Host;
import me.alex4386.typhon.core.platform.HostWorld;

import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.logging.Level;

/** The Paper server as the simulation core sees it. */
public final class TyphonHost implements Host {
    public static final TyphonHost INSTANCE = new TyphonHost();

    /** The block each kind is placed as, and read back as. */
    private static final Map<BlockKind, Material> PLACED = new EnumMap<>(Map.of(
            BlockKind.AIR, Material.AIR,
            BlockKind.WATER, Material.WATER,
            BlockKind.LAVA, Material.LAVA,
            BlockKind.MOLTEN_CRUST, Material.MAGMA_BLOCK,
            BlockKind.BASALT, Material.BASALT,
            BlockKind.ANDESITE, Material.ANDESITE,
            BlockKind.RHYOLITE, Material.GRANITE,
            BlockKind.SCORIA, Material.BLACKSTONE,
            BlockKind.ASH, Material.TUFF,
            BlockKind.OBSIDIAN, Material.OBSIDIAN));

    private TyphonHost() {}

    @Override
    public HostWorld world(String name) {
        World world = Bukkit.getWorld(name);
        return world == null ? null : world(world);
    }

    public static HostWorld world(World world) {
        return new BukkitWorld(world, null, saveDirectory(world));
    }

    /** The world for an engine that picks its own blocks and wants to hear of each one it wrote. */
    public static HostWorld world(World world, Writes writes) {
        return new BukkitWorld(world, writes, saveDirectory(world));
    }

    /** What an engine adds to its block writes. Both are called on the thread that writes. */
    public interface Writes {
        /** The block to place for {@code kind} at {@code block}, or null for the host's own choice. */
        Material material(Block block, BlockKind kind);

        /** Called after {@code block} was set. */
        void written(Block block, BlockKind kind);
    }

    @Override
    public Runnable repeat(Runnable task, long periodTicks) {
        int id = TyphonScheduler.registerGlobalTask(task, periodTicks);
        return () -> TyphonScheduler.unregisterTask(id);
    }

    /** config.yml: the global overrides are its {@code settings:} section. */
    @Override
    public Path globalSettingsFile() {
        return TyphonPlugin.plugin.getDataFolder().toPath().resolve("config.yml");
    }

    /**
     * The folder that holds a world's {@code region} folder: the world's own folder, or the
     * dimension folder inside it where the server keeps one ({@code DIM-1}, {@code DIM1},
     * {@code dimensions/<namespace>/<path>}). Found by looking, so that it is right whichever layout
     * the server version uses; a world with no chunks saved yet gets the world folder itself.
     */
    public static Path saveDirectory(World world) {
        // found once per world: the engines make a HostWorld per step
        return SAVE_DIRECTORIES.computeIfAbsent(world.getUID(), id -> findSaveDirectory(world));
    }

    private static final Map<java.util.UUID, Path> SAVE_DIRECTORIES = new java.util.concurrent.ConcurrentHashMap<>();

    /** A world unloaded: its folder is looked for again if it comes back. */
    static void forget(World world) {
        SAVE_DIRECTORIES.remove(world.getUID());
    }

    private static Path findSaveDirectory(World world) {
        Path root = world.getWorldPath();
        if (Files.isDirectory(root.resolve("region"))) return root;
        Path keyed = root.resolve("dimensions").resolve(world.getKey().getNamespace()).resolve(world.getKey().getKey());
        Path legacy = switch (world.getEnvironment()) {
            case NETHER -> root.resolve("DIM-1");
            case THE_END -> root.resolve("DIM1");
            default -> null;
        };
        if (Files.isDirectory(keyed.resolve("region"))) return keyed;
        if (legacy != null && Files.isDirectory(legacy.resolve("region"))) return legacy;
        if (Files.isDirectory(keyed)) return keyed;
        if (legacy != null && Files.isDirectory(legacy)) return legacy;
        return root;
    }

    @Override
    public void log(System.Logger.Level level, String message) {
        Level julLevel = switch (level) {
            case ERROR -> Level.SEVERE;
            case WARNING -> Level.WARNING;
            case INFO -> Level.INFO;
            default -> Level.FINE;
        };
        TyphonPlugin.plugin.getLogger().log(julLevel, message);
    }

    static BlockKind kind(Material material) {
        if (material.isAir()) return BlockKind.AIR;
        for (Map.Entry<BlockKind, Material> entry : PLACED.entrySet()) {
            if (entry.getValue() == material) return entry.getKey();
        }
        if (Tag.LEAVES.isTagged(material) || Tag.LOGS.isTagged(material) || material.isBurnable()) return BlockKind.VEGETATION;
        return material.isSolid() ? BlockKind.ROCK : BlockKind.OTHER;
    }

    private record BukkitWorld(World world, Writes writes, Path saveDirectory) implements HostWorld {
        @Override
        public int minY() {
            return world.getMinHeight();
        }

        @Override
        public int maxY() {
            return world.getMaxHeight();
        }

        @Override
        public int seaLevel() {
            return world.getSeaLevel();
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return BlockKind.AIR; // asking would load it
            Block block = world.getBlockAt(x, y, z);
            return TyphonUtils.containsLiquidWater(block) ? BlockKind.WATER : TyphonHost.kind(block.getType());
        }

        /** Loaded and owned by this thread (Folia). Loads nothing. */
        private boolean chunkOpen(int chunkX, int chunkZ) {
            return world.isChunkLoaded(chunkX, chunkZ)
                    && (!TyphonMultithreading.isPaperMultithread || Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ));
        }

        @Override
        public boolean loaded(int sectionX, int sectionY, int sectionZ) {
            int y = sectionY << 4;
            return y + 15 >= world.getMinHeight() && y < world.getMaxHeight() && chunkOpen(sectionX, sectionZ);
        }

        /** Loaded, owned by this thread, and not protected at this block. */
        @Override
        public boolean open(int x, int y, int z) {
            return y >= world.getMinHeight() && y < world.getMaxHeight() && chunkOpen(x >> 4, z >> 4)
                    && TyphonBlocks.canModifyBlock(new Location(world, x, y, z));
        }

        @Override
        public void probe(int n, int[] xs, int[] zs, int[] hintY, int reach, int[] floorY, int[] water, byte[] state) {
            int min = world.getMinHeight(), max = world.getMaxHeight();
            for (int i = 0; i < n; i++) {
                int x = xs[i], z = zs[i];
                if (!chunkOpen(x >> 4, z >> 4)) {
                    state[i] = STATE_CLOSED;
                    continue;
                }
                // the whole column is loaded, so what is over the floor is always known: from the heightmap
                // (the highest block that is not air), or from the hint where an engine looks under a roof
                int top = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE), bottom = min;
                int hint = hintY == null ? UNKNOWN : hintY[i];
                if (hint != UNKNOWN) {
                    top = Math.min(top, Math.min(max - 1, hint + reach));
                    bottom = Math.max(min, hint - reach);
                }
                int y = top;
                while (y >= bottom && !HostWorld.ground(kind(x, y, z))) y--;
                if (y < bottom) {
                    state[i] = STATE_UNKNOWN;
                    continue;
                }
                // protection is asked where the lava would stand
                if (!TyphonBlocks.canModifyBlock(new Location(world, x, Math.min(y + 1, max - 1), z))) {
                    state[i] = STATE_CLOSED;
                    continue;
                }
                int depth = 0;
                while (y + depth + 1 < max && TyphonUtils.containsLiquidWater(world.getBlockAt(x, y + depth + 1, z))) depth++;
                floorY[i] = y;
                water[i] = depth;
                state[i] = STATE_OPEN;
            }
        }

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
            for (int i = 0; i < n; i++) {
                BlockKind kind = kinds[i];
                Material material = PLACED.get(kind);
                if (material == null) throw new IllegalArgumentException(kind + " is read only");
                Block block = world.getBlockAt(xs[i], ys[i], zs[i]);
                Material chosen = writes == null ? null : writes.material(block, kind);
                if (chosen == null) chosen = material;
                if (modes[i] == MODE_CONVERT) {
                    // natural ground only: nothing a player would miss (containers, signs), nothing unbreakable
                    Material there = block.getType();
                    if (there == chosen || !HostWorld.ground(TyphonHost.kind(there)) || there.getHardness() < 0
                            || block.getState(false) instanceof TileState) continue;
                }
                // Set on the calling thread, which open() has made sure owns the chunk, and not through the block
                // queue: the engines read the world back and must find what they wrote. Without block physics, so
                // a lava block placed here is not picked up by the vanilla fluid tick. WorldGuard is checked and
                // CoreProtect told inside setBlockType.
                if (TyphonBlocks.setBlockType(block, chosen, false) && writes != null) {
                    writes.written(block, kind);
                }
            }
        }
    }
}
