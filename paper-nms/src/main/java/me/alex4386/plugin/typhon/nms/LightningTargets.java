package me.alex4386.plugin.typhon.nms;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;

/**
 * Where a lightning strike that falls on a block column lands, by vanilla's own rules: a lightning rod
 * near it first, then a mob under open sky, else the highest block (the rules of a thunderstorm's
 * strike, {@code ServerLevel.findLightningTargetAround}). Paper's API has no call for this. Call on the
 * thread that owns the column.
 */
public final class LightningTargets {
    private LightningTargets() {}

    public static Location target(World world, int x, int z) {
        ServerLevel level = ((CraftWorld) world).getHandle();
        BlockPos at = level.findLightningTargetAround(new BlockPos(x, world.getMinHeight(), z), false);
        return new Location(world, at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
    }
}
