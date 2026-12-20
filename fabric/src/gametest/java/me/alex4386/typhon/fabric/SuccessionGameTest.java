package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.succession.SuccessionConstants;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Products step P25d on a real server, in both modes: the succession ops grow moss, soil and grass with vanilla blocks
 * only and leave what a player built; and a column of lava rock booked a century ago greens once its chunk is gone over
 * by the succession engine.
 */
public class SuccessionGameTest {
    private static void alter(WorldRuntime runtime, BlockPos pos, Alteration op) {
        runtime.world.alter(1, new int[] {pos.getX()}, new int[] {pos.getY()}, new int[] {pos.getZ()}, new byte[] {(byte) op.ordinal()});
    }

    private static void build(ServerLevel level, BlockPos pos, BlockState state) {
        FabricPlacedBlocks.placeBegins();
        try {
            level.setBlock(pos, state, Block.UPDATE_ALL);
        } finally {
            FabricPlacedBlocks.placeEnds();
        }
    }

    @GameTest
    public void mossSoilAndGrassGrowWithVanillaBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos basalt = helper.absolutePos(new BlockPos(1, 1, 1)), stairs = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos scoria = helper.absolutePos(new BlockPos(5, 1, 1)), built = helper.absolutePos(new BlockPos(7, 1, 1));
        level.setBlock(basalt, Blocks.BASALT.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(stairs, Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST), Block.UPDATE_CLIENTS);
        // the palette's scoria: the mod's own block, or its vanilla stand-in in the mode
        new FabricWorld(level).place(scoria.getX(), scoria.getY(), scoria.getZ(), BlockKind.SCORIA);
        build(level, built, Blocks.BASALT.defaultBlockState());

        // mosses: a carpet on rock without a mossy variant, the mossy variant where there is one, its facing kept
        alter(runtime, basalt, Alteration.MOSS);
        alter(runtime, stairs, Alteration.MOSS);
        alter(runtime, built, Alteration.MOSS);
        helper.assertTrue(level.getBlockState(basalt.above()).is(Blocks.MOSS_CARPET), "a moss carpet on the basalt: " + level.getBlockState(basalt.above()));
        BlockState mossy = level.getBlockState(stairs);
        helper.assertTrue(mossy.is(Blocks.MOSSY_COBBLESTONE_STAIRS) && mossy.getValue(StairBlock.FACING) == Direction.EAST,
                "the stairs turn mossy and keep their facing: " + mossy);
        helper.assertTrue(level.getBlockState(built.above()).isAir(), "nothing grows on a block a player placed");

        // soil, then grasses in the place of the moss carpet
        alter(runtime, basalt, Alteration.SOIL);
        alter(runtime, scoria, Alteration.SOIL);
        alter(runtime, built, Alteration.SOIL);
        helper.assertTrue(level.getBlockState(basalt).is(Blocks.COARSE_DIRT), "the basalt weathers to coarse dirt");
        helper.assertTrue(level.getBlockState(scoria).is(Blocks.COARSE_DIRT), "so does scoria, in either mode: " + level.getBlockState(scoria));
        helper.assertTrue(level.getBlockState(built).is(Blocks.BASALT), "a player's basalt stays");
        alter(runtime, basalt, Alteration.HERB);
        helper.assertTrue(level.getBlockState(basalt).is(Blocks.GRASS_BLOCK), "herbs: a grass block");
        helper.assertTrue(level.getBlockState(basalt.above()).is(Blocks.SHORT_GRASS), "short grass over it: " + level.getBlockState(basalt.above()));

        // trees and shrubs need soil: nothing grows on bare rock
        BlockPos rock = helper.absolutePos(new BlockPos(1, 1, 4));
        level.setBlock(rock, Blocks.BASALT.defaultBlockState(), Block.UPDATE_CLIENTS);
        alter(runtime, rock, Alteration.TREE);
        alter(runtime, rock, Alteration.SHRUB);
        helper.assertTrue(level.getBlockState(rock.above()).isAir(), "no tree or shrub on bare rock");
        helper.succeed();
    }

    @GameTest(maxTicks = 400)
    public void oldLavaRockGreensWhenItsChunkIsGoneOver(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos floor = helper.absolutePos(new BlockPos(2, 1, 2)), rock = floor.above();
        level.setBlock(floor, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(rock, Blocks.BASALT.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(rock.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        // lava froze here a century ago: a block of cold rock over the floor, everything that grew on it killed then
        double frozenAtS = runtime.clockS() - 100 * SuccessionConstants.YEAR_S;
        runtime.lava.deposits.lavaFroze(rock.getX(), rock.getZ(), floor.getY(), 1, 0, 0, 1, 1100, 1, frozenAtS, 0, 50, BlockKind.BASALT, false);
        DepositGround.Column booked = runtime.lava.deposits.storedIfLoaded(rock.getX(), rock.getY(), rock.getZ());
        helper.assertTrue(booked != null && booked.shownStage == SuccessionConstants.SHOWN_NONE && booked.survivors() == 0,
                "the ledger holds the rock, bare");
        // as when the chunk loads: its columns are gone over first
        runtime.succession.chunkLoaded(rock.getX() >> 4, rock.getZ() >> 4);
        helper.succeedWhen(() -> {
            DepositGround.Column g = runtime.lava.deposits.storedIfLoaded(rock.getX(), rock.getY(), rock.getZ());
            helper.assertTrue(g != null, "the column stays in the ledger");
            helper.assertTrue(g.shownStage >= SuccessionConstants.CRYPTOGAM, "a stage is shown on the old rock: " + g.shownStage);
            BlockState top = level.getBlockState(rock), over = level.getBlockState(rock.above());
            helper.assertTrue(!top.is(Blocks.BASALT) || over.is(Blocks.MOSS_CARPET), "the rock greens: " + top + " under " + over);
        });
    }
}
