package me.alex4386.plugin.typhon;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

public class TyphonBlocks {
    /**
     * Sets the type of a block with WorldGuard region protection check
     *
     * @param block The block to modify
     * @param material The material to set
     * @return true if the block was modified, false if blocked by WorldGuard
     */
    public static boolean setBlockType(Block block, Material material) {
        return TyphonBlocks.setBlockType(block, material, null, true);
    }

    /**
     * Sets the type of a block with WorldGuard region protection check
     *
     * @param block The block to modify
     * @param material The material to set
     * @param applyPhysics Whether to apply physics after setting the block type
     * @return true if the block was modified, false if blocked by WorldGuard
     */
    public static boolean setBlockType(Block block, Material material, boolean applyPhysics) {
        return TyphonBlocks.setBlockType(block, material, null, applyPhysics);
    }

    /**
     * Sets the type of a block with WorldGuard region protection check and player context
     *
     * @param block The block to modify
     * @param material The material to set
     * @param player The player context for permission checking
     * @return true if the block was modified, false if blocked by WorldGuard
     */
    public static boolean setBlockType(Block block, Material material, Player player) {
        return TyphonBlocks.setBlockType(block, material, player, true);
    }

    /**
     * Sets the type of a block with WorldGuard region protection check and player context
     *
     * @param block The block to modify
     * @param material The material to set
     * @param player The player context for permission checking
     * @param applyPhysics Whether to apply physics after setting the block type
     * @return true if the block was modified, false if blocked by WorldGuard
     */
    public static boolean setBlockType(Block block, Material material, Player player, boolean applyPhysics) {
        if (!set(block, material, player, applyPhysics)) return false;
        // Bukkit fires no event for a block set through the API: the world's cached reads hear of it here
        TyphonWorlds.changed(block);
        return true;
    }

    /**
     * {@link #setBlockType(Block, Material, boolean)} for the blocks the simulation core writes
     * ({@code HostWorld.place}): the core keeps its cached reads up to date for those itself.
     */
    static boolean setBlockTypeFromCore(Block block, Material material, boolean applyPhysics) {
        return set(block, material, null, null, applyPhysics);
    }

    /** {@link #setBlockTypeFromCore} with a block state (a pillar's axis): {@code data} is of {@code material}. */
    static boolean setBlockDataFromCore(Block block, Material material, org.bukkit.block.data.BlockData data, boolean applyPhysics) {
        return set(block, material, data, null, applyPhysics);
    }

    /** {@link #setBlockType(Block, Material, boolean)} with a block state (a log's axis): protection checked, the world's reads told. */
    public static boolean setBlockData(Block block, org.bukkit.block.data.BlockData data, boolean applyPhysics) {
        if (!set(block, data.getMaterial(), data, null, applyPhysics)) return false;
        TyphonWorlds.changed(block);
        return true;
    }

    private static boolean set(Block block, Material material, Player player, boolean applyPhysics) {
        return set(block, material, null, player, applyPhysics);
    }

    private static boolean set(Block block, Material material, org.bukkit.block.data.BlockData data, Player player, boolean applyPhysics) {
        if (TyphonPlugin.worldGuard != null) {
            if (player == null) {
                if (!TyphonPlugin.worldGuard.isAllowedAt(block.getLocation())) {
                    return false;
                }
            } else {
                if (!TyphonPlugin.worldGuard.isAllowedAt(player, block.getLocation())) {
                    return false;
                }
            }
        }
        if (data != null) block.setBlockData(data, applyPhysics);
        else block.setType(material, applyPhysics);
        if (TyphonPlugin.coreProtect != null) {
            TyphonCoreProtectUtils coreProtect = TyphonPlugin.coreProtect;
            if (coreProtect.isCoreProtectEnabled()) {
                if (material.isAir()) {
                    coreProtect.logTyphonBlockBreak(block);
                } else {
                    coreProtect.logTyphonBlockPlace(block);
                }
            }
        }

        return true;
    }

    /**
     * Checks if a block can be modified at the given location
     * 
     * @param location The location to check
     * @return true if the block can be modified, false if blocked by WorldGuard
     */
    public static boolean canModifyBlock(Location location) {
        if (TyphonPlugin.worldGuard != null) {
            return TyphonPlugin.worldGuard.isAllowedAt(location);
        }
        return true;
    }

    /**
     * Checks if a block can be modified at the given location with player context
     * 
     * @param location The location to check
     * @param player The player context for permission checking
     * @return true if the block can be modified, false if blocked by WorldGuard
     */
    public static boolean canModifyBlock(Location location, Player player) {
        if (TyphonPlugin.worldGuard != null) {
            return TyphonPlugin.worldGuard.isAllowedAt(player, location);
        }
        return true;
    }
}