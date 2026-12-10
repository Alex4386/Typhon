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
import org.bukkit.block.BlockFace;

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
        return new BukkitWorld(world, null);
    }

    /** The world for an engine that picks its own blocks and wants to hear of each one it wrote. */
    public static HostWorld world(World world, Writes writes) {
        return new BukkitWorld(world, writes);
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

    @Override
    public Path dataDirectory() {
        return TyphonPlugin.plugin.getDataFolder().toPath();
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

    private record BukkitWorld(World world, Writes writes) implements HostWorld {
        @Override
        public int minY() {
            return world.getMinHeight();
        }

        @Override
        public int maxY() {
            return world.getMaxHeight();
        }

        @Override
        public int surfaceY(int x, int z) {
            return world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE); // the default heightmap skips plants and snow layers
        }

        @Override
        public BlockKind kind(int x, int y, int z) {
            Block block = world.getBlockAt(x, y, z);
            return TyphonUtils.containsLiquidWater(block) ? BlockKind.WATER : TyphonHost.kind(block.getType());
        }

        @Override
        public int waterDepth(BlockPos floor) {
            Block rock = world.getBlockAt(floor.x(), floor.y(), floor.z());
            if (!TyphonUtils.containsLiquidWater(rock.getRelative(BlockFace.UP))) return 0;
            return Math.max(0, surfaceY(floor.x(), floor.z()) - floor.y());
        }

        @Override
        public void place(int x, int y, int z, BlockKind kind) {
            Material material = PLACED.get(kind);
            if (material == null) throw new IllegalArgumentException(kind + " is read only");
            Block block = world.getBlockAt(x, y, z);
            Material chosen = writes == null ? null : writes.material(block, kind);
            // Set on the calling thread, which open() has made sure owns the chunk, and not through the block
            // queue: the engines read the world back and must find what they wrote. Without block physics, so
            // a lava block placed here is not picked up by the vanilla fluid tick. WorldGuard is checked and
            // CoreProtect told inside setBlockType.
            if (TyphonBlocks.setBlockType(block, chosen == null ? material : chosen, false) && writes != null) {
                writes.written(block, kind);
            }
        }

        /** Loaded, owned by this thread (Folia), and not protected at its surface. Loads nothing. */
        @Override
        public boolean open(int x, int z) {
            int chunkX = x >> 4, chunkZ = z >> 4;
            if (!world.isChunkLoaded(chunkX, chunkZ)) return false;
            if (TyphonMultithreading.isPaperMultithread && !Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ)) return false;
            // shortcut: one WorldGuard check per column, at its surface; a region that covers only part of
            // the column's height is missed (setBlockType still refuses the block, the engine does not hear of it).
            return TyphonBlocks.canModifyBlock(new Location(world, x, surfaceY(x, z), z));
        }
    }
}
