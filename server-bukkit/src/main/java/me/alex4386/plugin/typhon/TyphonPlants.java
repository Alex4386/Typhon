package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.TreeType;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;

/**
 * The plants vegetation succession grows back on Paper (products plan P25d), with vanilla blocks only: the host side
 * of {@link Alteration#MOSS}, {@link Alteration#SOIL}, {@link Alteration#HERB}, {@link Alteration#SHRUB} and
 * {@link Alteration#TREE}.
 *
 * <ul>
 * <li>Moss, soil and grass follow the core's id rules ({@link AlterationTable#target}, {@link AlterationTable#above}).
 * <li>A tree is {@link World#generateTree} with the tree type of the column's biome ({@link #tree}); a shrub is the
 * biome's bush ({@link #shrub}). A biome without trees grows none. The table of biomes is a mapping of vanilla's
 * world generation onto the API's tree types (presentation, flag).
 * </ul>
 *
 * Nothing grows on a block a player placed, a protected block, or one with a block entity; trees and shrubs only on
 * soil, and only where every chunk within {@link #REACH_CHUNKS} is loaded and owned by this thread (Folia).
 */
final class TyphonPlants {
    /** Chunks around the foot a crown may touch: they must be loaded and this thread's. Presentation (flag). */
    static final int REACH_CHUNKS = 1;

    private TyphonPlants() {}

    /** One succession op on the block, the top of its column. Answers whether it changed a block. */
    static boolean grow(World world, Block block, Alteration op) {
        Material there = block.getType();
        if (there.isAir() || block.isLiquid() || TyphonPlacedBlocks.get(world, block.getX(), block.getY(), block.getZ())
                || block.getState(false) instanceof TileState || !TyphonBlocks.canModifyBlock(block.getLocation())) return false;
        String id = there.getKey().toString();
        return switch (op) {
            case MOSS -> {
                Material mossy = material(AlterationTable.target(Alteration.MOSS, id));
                if (mossy == null) yield cover(world, block, AlterationTable.above(Alteration.MOSS, id), false);
                // a mossy stair or slab keeps its facing and half
                BlockData data = mossy.createBlockData();
                block.getBlockData().copyTo(data);
                yield TyphonBlocks.setBlockDataFromCore(block, mossy, data, false);
            }
            case SOIL -> {
                Material soil = material(AlterationTable.target(Alteration.SOIL, id));
                yield soil != null && soil != there && TyphonBlocks.setBlockTypeFromCore(block, soil, false);
            }
            case HERB -> {
                Material grass = material(AlterationTable.target(Alteration.HERB, id));
                boolean changed = grass != null && TyphonBlocks.setBlockTypeFromCore(block, grass, false);
                // the grasses take the place of the moss carpet the mosses laid
                yield cover(world, block, AlterationTable.above(Alteration.HERB, block.getType().getKey().toString()), true) || changed;
            }
            case SHRUB, TREE -> plant(world, block, op == Alteration.TREE);
            default -> false;
        };
    }

    /** Lays a block of that id on top: into air, or over a moss carpet where {@code overMoss}, if it can stand there. */
    private static boolean cover(World world, Block block, String id, boolean overMoss) {
        Material material = material(id);
        if (material == null || block.getY() + 1 >= world.getMaxHeight()) return false;
        Block above = block.getRelative(0, 1, 0);
        Material over = above.getType();
        if (!over.isAir() && !(overMoss && over == Material.MOSS_CARPET)) return false;
        if (TyphonPlacedBlocks.get(world, above.getX(), above.getY(), above.getZ()) || !TyphonBlocks.canModifyBlock(above.getLocation())) return false;
        BlockData data = material.createBlockData();
        if (!data.isSupported(above)) return false;
        return TyphonBlocks.setBlockDataFromCore(above, material, data, false);
    }

    /** A shrub or a tree of the biome over the block, rooted in it: only on soil, with the chunks around loaded and owned. */
    private static boolean plant(World world, Block block, boolean tree) {
        if (!Tag.DIRT.isTagged(block.getType())) return false;
        int cx = block.getX() >> 4, cz = block.getZ() >> 4;
        for (int dz = -REACH_CHUNKS; dz <= REACH_CHUNKS; dz++)
            for (int dx = -REACH_CHUNKS; dx <= REACH_CHUNKS; dx++)
                if (!world.isChunkLoaded(cx + dx, cz + dz)) return false;
        Location foot = block.getLocation().add(0, 1, 0);
        if (TyphonMultithreading.isPaperMultithread && !Bukkit.isOwnedByCurrentRegion(foot, REACH_CHUNKS)) return false;
        String biome = foot.getBlock().getBiome().getKey().getKey();
        int pick = Math.floorMod(block.getX() * 31 + block.getZ() * 17, 3);
        if (tree) {
            TreeType type = tree(biome, pick);
            return type != null && world.generateTree(foot, type);
        }
        Object shrub = shrub(biome);
        if (shrub instanceof TreeType type) return world.generateTree(foot, type);
        if (shrub instanceof Material bush) return cover(world, block, bush.getKey().toString(), true);
        return false;
    }

    /**
     * The tree a biome grows, by its key's path ("dark_forest"), or null where it grows none. {@code pick} (0..2) chooses
     * among the kinds of a mixed forest, from the position.
     */
    static TreeType tree(String biome, int pick) {
        return switch (biome) {
            case "cherry_grove" -> TreeType.CHERRY;
            case "pale_garden" -> TreeType.PALE_OAK;
            case "dark_forest" -> pick == 0 ? TreeType.TREE : TreeType.DARK_OAK;
            case "birch_forest" -> TreeType.BIRCH;
            case "old_growth_birch_forest" -> TreeType.TALL_BIRCH;
            case "forest", "flower_forest" -> pick == 0 ? TreeType.BIRCH : pick == 1 ? TreeType.BIG_TREE : TreeType.TREE;
            case "plains", "sunflower_plains", "meadow", "windswept_hills", "windswept_gravelly_hills", "wooded_badlands", "river" -> TreeType.TREE;
            case "windswept_forest" -> pick == 0 ? TreeType.TREE : TreeType.REDWOOD;
            case "taiga", "snowy_taiga", "grove", "snowy_plains" -> pick == 0 ? TreeType.TALL_REDWOOD : TreeType.REDWOOD;
            case "old_growth_pine_taiga" -> pick == 0 ? TreeType.REDWOOD : TreeType.MEGA_PINE;
            case "old_growth_spruce_taiga" -> pick == 0 ? TreeType.REDWOOD : TreeType.MEGA_REDWOOD;
            case "jungle" -> pick == 0 ? TreeType.TREE : pick == 1 ? TreeType.COCOA_TREE : TreeType.JUNGLE;
            case "sparse_jungle", "bamboo_jungle" -> pick == 0 ? TreeType.TREE : TreeType.SMALL_JUNGLE;
            case "swamp" -> TreeType.SWAMP;
            case "mangrove_swamp" -> pick == 0 ? TreeType.TALL_MANGROVE : TreeType.MANGROVE;
            case "savanna", "savanna_plateau", "windswept_savanna" -> pick == 0 ? TreeType.TREE : TreeType.ACACIA;
            case "mushroom_fields" -> pick == 0 ? TreeType.RED_MUSHROOM : TreeType.BROWN_MUSHROOM;
            case "dappled_forest" -> pick == 0 ? TreeType.RED_POPLAR : pick == 1 ? TreeType.ORANGE_POPLAR : TreeType.YELLOW_POPLAR;
            case "lush_caves" -> TreeType.AZALEA;
            default -> null;
        };
    }

    /** The shrub a biome grows: a {@link TreeType} (the jungle bush) or a bush {@link Material}; null for none. */
    static Object shrub(String biome) {
        return switch (biome) {
            case "jungle", "sparse_jungle", "bamboo_jungle" -> TreeType.JUNGLE_BUSH;
            case "taiga", "snowy_taiga", "old_growth_pine_taiga", "old_growth_spruce_taiga", "grove" -> Material.SWEET_BERRY_BUSH;
            case "desert", "badlands", "eroded_badlands", "wooded_badlands", "savanna", "savanna_plateau", "windswept_savanna" -> Material.DEAD_BUSH;
            case "lush_caves" -> TreeType.AZALEA;
            case "plains", "sunflower_plains", "meadow", "forest", "flower_forest", "birch_forest", "old_growth_birch_forest", "dark_forest",
                    "windswept_hills", "windswept_gravelly_hills", "windswept_forest", "river", "swamp", "cherry_grove", "dappled_forest" -> Material.BUSH;
            default -> null;
        };
    }

    private static Material material(String id) {
        return id == null ? null : Material.matchMaterial(id);
    }
}
