package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.express.AlterationTable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The plants vegetation succession grows back (products plan P25d), with vanilla blocks only: the host side of
 * {@link Alteration#MOSS}, {@link Alteration#SOIL}, {@link Alteration#HERB}, {@link Alteration#SHRUB} and
 * {@link Alteration#TREE}.
 *
 * <ul>
 * <li>Moss, soil and grass follow the core's id rules ({@link AlterationTable#target}, {@link AlterationTable#above});
 * the mod's own rock and tephra blocks weather to soil by kind ({@link AlterationTable#weathers}).
 * <li>Trees and shrubs are the column biome's own: the vegetation features its world generation places. A tree is a
 * top-level vegetation feature that grows a tree (its selector keeps the biome's mix of species); a shrub is a tree
 * feature with a trunk of at most {@link #SHRUB_TRUNK} blocks (the jungle bush) or a single bush block the biome
 * scatters. A biome with none grows none.
 * </ul>
 *
 * Nothing grows on a block a player placed, one with a block entity, or one that cannot be broken; trees and shrubs
 * only on soil, and only where every chunk within {@link #REACH} blocks is loaded, so a crown never loads a chunk.
 * Server thread only.
 */
final class FabricPlants {
    /** Blocks a tree's crown may reach from its foot: the chunks it may touch must be loaded. Presentation (flag). */
    static final int REACH = 16;
    /** The tallest trunk (blocks, its base height) a tree feature has and still counts as a shrub: the jungle bush's 1. A choice (flag). */
    static final int SHRUB_TRUNK = 1;
    /** The bush blocks a biome's scattered single-block features place. */
    private static final Set<Block> BUSHES = Set.of(Blocks.BUSH, Blocks.SWEET_BERRY_BUSH, Blocks.DEAD_BUSH, Blocks.FIREFLY_BUSH);

    /** A biome's trees and shrubs, found once. */
    private record Kinds(List<Feature> trees, List<Feature> shrubs) {}

    private static final Map<Biome, Kinds> BY_BIOME = new java.util.WeakHashMap<>();
    private static final Map<String, Block> BLOCKS = new java.util.HashMap<>();

    private FabricPlants() {}

    /** One succession op on the block at {@code pos}, the top of its column. */
    static void grow(FabricWorld world, BlockPos pos, BlockState there, Alteration op) {
        ServerLevel level = world.level();
        if (there.isAir() || !there.getFluidState().isEmpty() || there.hasBlockEntity() || there.getDestroySpeed(level, pos) < 0
                || world.built(pos.getX(), pos.getY(), pos.getZ())) return;
        String id = BuiltInRegistries.BLOCK.getKey(there.getBlock()).toString();
        switch (op) {
            case MOSS -> {
                Block mossy = block(AlterationTable.target(Alteration.MOSS, id));
                if (mossy != null) level.setBlock(pos, mossy.withPropertiesOf(there), Block.UPDATE_CLIENTS);
                else cover(world, pos, AlterationTable.above(Alteration.MOSS, id), false);
            }
            case SOIL -> {
                String to = AlterationTable.target(Alteration.SOIL, id);
                // the mod's own rock and tephra have no id rule: they weather by kind
                if (to == null && !id.startsWith("minecraft:") && AlterationTable.weathers(FabricWorld.kind(there))) to = "minecraft:coarse_dirt";
                Block soil = block(to);
                if (soil != null && soil != there.getBlock()) level.setBlock(pos, soil.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            case HERB -> {
                Block grass = block(AlterationTable.target(Alteration.HERB, id));
                if (grass != null) {
                    level.setBlock(pos, grass.defaultBlockState(), Block.UPDATE_CLIENTS);
                    id = BuiltInRegistries.BLOCK.getKey(grass).toString();
                }
                // the grasses take the place of the moss carpet the mosses laid
                cover(world, pos, AlterationTable.above(Alteration.HERB, id), true);
            }
            case SHRUB, TREE -> plant(world, pos, there, op == Alteration.TREE);
            default -> {}
        }
    }

    /** Lays a block of that id on top of {@code pos}: into air, or over a moss carpet where {@code overMoss}, if it can stand there. */
    private static void cover(FabricWorld world, BlockPos pos, String id, boolean overMoss) {
        Block block = block(id);
        if (block == null) return;
        ServerLevel level = world.level();
        BlockPos above = pos.above();
        if (above.getY() >= world.maxY() || world.built(above.getX(), above.getY(), above.getZ())) return;
        BlockState over = level.getBlockState(above);
        if (!over.isAir() && !(overMoss && over.is(Blocks.MOSS_CARPET))) return;
        BlockState state = block.defaultBlockState();
        if (state.canSurvive(level, above)) level.setBlock(above, state, Block.UPDATE_CLIENTS);
    }

    /** A shrub or a tree of the biome over {@code pos}, rooted in it: only on soil, with the chunks around loaded. */
    private static void plant(FabricWorld world, BlockPos pos, BlockState there, boolean tree) {
        ServerLevel level = world.level();
        if (!there.is(BlockTags.DIRT)) return;
        for (int dz = -REACH; dz <= REACH; dz += REACH)
            for (int dx = -REACH; dx <= REACH; dx += REACH)
                if (level.getChunkSource().getChunkNow((pos.getX() + dx) >> 4, (pos.getZ() + dz) >> 4) == null) return;
        BlockPos foot = pos.above();
        Kinds kinds = kinds(level.getBiome(foot).value());
        List<Feature> list = tree ? kinds.trees() : kinds.shrubs();
        if (list.isEmpty()) return;
        // which of the biome's kinds grows here, and its shape, from the position: the same column grows the same plant
        long seed = (long) pos.getX() * 3129871L ^ (long) pos.getZ() * 116129781L ^ (tree ? 0x7EE5L : 0x5B1L);
        RandomSource random = RandomSource.create(seed);
        Feature feature = list.get(random.nextInt(list.size()));
        feature.place(level, level.getChunkSource().getGenerator(), random, foot);
    }

    /** The trees and shrubs of a biome's vegetation features. */
    private static Kinds kinds(Biome biome) {
        Kinds kinds = BY_BIOME.get(biome);
        if (kinds != null) return kinds;
        List<Feature> trees = new ArrayList<>(), shrubs = new ArrayList<>();
        List<HolderSet<PlacedFeature>> steps = biome.getGenerationSettings().features();
        int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (step < steps.size()) {
            for (Holder<PlacedFeature> placed : steps.get(step)) {
                boolean[] grows = {false};
                placed.value().getFeatures().forEach(f -> {
                    Feature v = f.value();
                    if (v instanceof TreeFeature t) {
                        if (t.trunkPlacer().getBaseHeight() <= SHRUB_TRUNK) {
                            if (!shrubs.contains(t)) shrubs.add(t);
                        } else {
                            grows[0] = true;
                        }
                    } else if (v instanceof SimpleBlockFeature s && s.toPlace().value() instanceof SimpleStateProvider p
                            && BUSHES.contains(p.state().getBlock()) && !shrubs.contains(s)) {
                        shrubs.add(s);
                    }
                });
                if (grows[0]) trees.add(placed.value().feature().value());
            }
        }
        kinds = new Kinds(List.copyOf(trees), List.copyOf(shrubs));
        BY_BIOME.put(biome, kinds);
        return kinds;
    }

    /** The block of an id, or null for none or one the game does not know. */
    private static Block block(String id) {
        if (id == null) return null;
        return BLOCKS.computeIfAbsent(id, name -> BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(name)).orElse(null));
    }
}
