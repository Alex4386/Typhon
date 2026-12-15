package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.products.BombTargets;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/**
 * Products step P7's alterations on a real server, in both modes: a roof whose tephra load broke it collapses only
 * where a player built it, and drops what it was; a crop buried past survival goes and its farmland stays. The roofs'
 * pitch and span reach the core as the host records a player's block.
 */
public class AshDepositsGameTest {
    /** Places a block as a player does: marked as built. */
    private static void build(ServerLevel level, BlockPos pos, Block block) {
        FabricPlacedBlocks.placeBegins();
        try {
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        } finally {
            FabricPlacedBlocks.placeEnds();
        }
    }

    private static void alter(WorldRuntime runtime, BlockPos pos, Alteration op) {
        runtime.world.alter(1, new int[] {pos.getX()}, new int[] {pos.getY()}, new int[] {pos.getZ()}, new byte[] {(byte) op.ordinal()});
    }

    @GameTest
    public void aLoadedRoofCollapsesOnlyWhereAPlayerBuiltIt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        // a built roof of planks on a post, over air: it spans; a natural block beside it
        BlockPos post = helper.absolutePos(new BlockPos(1, 1, 1)), roof = post.above(3), stairs = helper.absolutePos(new BlockPos(3, 4, 1));
        BlockPos natural = helper.absolutePos(new BlockPos(5, 4, 1));
        build(level, post, Blocks.OAK_LOG);
        build(level, roof, Blocks.OAK_PLANKS);
        build(level, stairs, Blocks.OAK_STAIRS);
        level.setBlock(natural, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);

        long r = runtime.bombTargets.roofAt(roof.getX(), roof.getZ());
        helper.assertTrue(r != BombTargets.NO_ROOF && BombTargets.roofY(r) == roof.getY(), "the planks are the column's roof");
        helper.assertTrue(BombTargets.spans(r), "with air under them they span");
        helper.assertTrue(BombTargets.pitchDeg(r) == 0, "planks are flat");
        long s = runtime.bombTargets.roofAt(stairs.getX(), stairs.getZ());
        helper.assertTrue(s != BombTargets.NO_ROOF && BombTargets.pitchDeg(s) > 0, "stairs are a pitched roof: " + BombTargets.pitchDeg(s));

        alter(runtime, roof, Alteration.COLLAPSE);
        alter(runtime, natural, Alteration.COLLAPSE);
        helper.assertTrue(level.getBlockState(roof).isAir(), "the built roof broke under its load");
        helper.assertTrue(level.getBlockState(natural).is(Blocks.STONE), "a natural block is no roof: it stays");
        helper.assertTrue(!level.getEntitiesOfClass(ItemEntity.class, new AABB(roof).inflate(2), e -> e.getItem().is(Blocks.OAK_PLANKS.asItem())).isEmpty(),
                "it dropped what it was");
        helper.succeed();
    }

    @GameTest
    public void aBuriedCropIsLostAndItsFarmlandStays(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos farmland = helper.absolutePos(new BlockPos(2, 1, 2)), crop = farmland.above();
        BlockPos stoneFloor = helper.absolutePos(new BlockPos(4, 1, 2)), notCrop = stoneFloor.above();
        level.setBlock(farmland, Blocks.FARMLAND.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(crop, Blocks.WHEAT.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(stoneFloor, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(notCrop, Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_CLIENTS);
        alter(runtime, crop, Alteration.CROP_LOSS);
        alter(runtime, notCrop, Alteration.CROP_LOSS);
        helper.assertTrue(level.getBlockState(crop).isAir(), "the wheat is lost");
        helper.assertTrue(level.getBlockState(farmland).is(Blocks.FARMLAND), "the farmland stays");
        helper.assertTrue(level.getBlockState(notCrop).is(Blocks.OAK_PLANKS), "what is no crop stays");
        helper.succeed();
    }
}
