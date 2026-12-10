package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.Host;
import me.alex4386.typhon.core.platform.HostWorld;

import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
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
        return new BukkitWorld(world);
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

    private record BukkitWorld(World world) implements HostWorld {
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
            // shortcut: set directly; the rebuilt engines will want the block queue and CoreProtect logging
            world.getBlockAt(x, y, z).setType(material);
        }
    }
}
