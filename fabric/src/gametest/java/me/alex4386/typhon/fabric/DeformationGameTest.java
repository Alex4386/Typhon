package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.HostWorld;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;

/**
 * Products step P20d on a real server, in both modes: a column with natural grass, a player's wall, a player's chest with
 * items and a pig standing on it rises one block and sinks back through {@code HostWorld.shiftColumn}. The blocks move
 * with their built marks, the chest keeps its items and nothing is spilled, and the pig moves with its block and takes no
 * damage.
 */
public class DeformationGameTest {
    private static void build(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
        FabricPlacedBlocks.placeBegins();
        try {
            level.setBlock(pos, state, Block.UPDATE_ALL);
        } finally {
            FabricPlacedBlocks.placeEnds();
        }
    }

    private static boolean built(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkAt(pos);
        return FabricPlacedBlocks.get(chunk, pos.getX(), pos.getY(), pos.getZ());
    }

    private static void column(GameTestHelper helper, ServerLevel level, BlockPos grass, int dy, String when) {
        BlockPos at = grass.above(dy);
        helper.assertTrue(level.getBlockState(at).is(Blocks.GRASS_BLOCK) && !built(level, at), when + ": the grass, natural: " + level.getBlockState(at));
        for (int i = 1; i <= 2; i++)
            helper.assertTrue(level.getBlockState(at.above(i)).is(Blocks.STONE_BRICKS) && built(level, at.above(i)),
                    when + ": the wall, built, at +" + i + ": " + level.getBlockState(at.above(i)));
        BlockPos chest = at.above(3);
        helper.assertTrue(level.getBlockState(chest).is(Blocks.CHEST) && built(level, chest), when + ": the chest, built: " + level.getBlockState(chest));
        helper.assertTrue(level.getBlockEntity(chest) instanceof ChestBlockEntity c && c.getItem(0).is(Items.DIAMOND) && c.getItem(0).getCount() == 5,
                when + ": the chest keeps its five diamonds");
        helper.assertTrue(level.getBlockState(chest.above()).isAir() && !built(level, chest.above()), when + ": air over the chest");
        helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class, new AABB(grass).inflate(4)).isEmpty(), when + ": nothing spilled");
    }

    @GameTest(maxTicks = 100)
    public void aColumnRisesAndSinksWithItsBuildsAndAMob(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // a stone floor, natural grass on it, a player's wall of two stone bricks, a player's chest with five diamonds, and a pig on the chest
        for (int x = 0; x < 5; x++)
            for (int z = 0; z < 5; z++) level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        BlockPos grass = helper.absolutePos(new BlockPos(2, 2, 2));
        level.setBlock(grass, Blocks.GRASS_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
        build(level, grass.above(1), Blocks.STONE_BRICKS.defaultBlockState());
        build(level, grass.above(2), Blocks.STONE_BRICKS.defaultBlockState());
        build(level, grass.above(3), Blocks.CHEST.defaultBlockState());
        if (level.getBlockEntity(grass.above(3)) instanceof ChestBlockEntity chest) chest.setItem(0, new ItemStack(Items.DIAMOND, 5));
        Pig pig = helper.spawnWithNoFreeWill(EntityTypes.PIG, new BlockPos(2, 6, 2));
        helper.runAfterDelay(5, () -> {
            HostWorld world = TyphonMod.dimension(level).runtime().world;
            column(helper, level, grass, 0, "before");
            double feet = pig.getY();
            float health = pig.getHealth();
            helper.assertTrue(Math.floor(feet) == grass.getY() + 3, "the pig stands on the chest: " + feet);

            int top = world.shiftColumn(grass.getX(), grass.getZ(), grass.getY(), 1);
            helper.assertTrue(top == grass.getY() + 3, "the move answers the top before it, the chest: " + top);
            helper.assertTrue(level.getBlockState(grass).is(Blocks.GRASS_BLOCK), "the grass fills the block the rise left");
            column(helper, level, grass, 1, "risen");
            helper.assertTrue(Math.abs(pig.getY() - (feet + 1)) < 1e-6, "the pig rose with its block: " + pig.getY());
            helper.runAfterDelay(5, () -> {
                helper.assertTrue(pig.isAlive() && pig.getHealth() == health, "the pig took no damage: " + pig.getHealth());
                int was = world.shiftColumn(grass.getX(), grass.getZ(), grass.getY(), -1);
                helper.assertTrue(was == grass.getY() + 4, "the sink answers the risen top: " + was);
                column(helper, level, grass, 0, "sunk back");
                helper.assertTrue(level.getBlockState(grass.above(4)).isAir() && level.getBlockState(grass.above(5)).isAir(), "air over the column again");
                helper.assertTrue(Math.abs(pig.getY() - feet) < 1e-6, "the pig sank with its block: " + pig.getY());
                helper.runAfterDelay(5, () -> {
                    helper.assertTrue(pig.isAlive() && pig.getHealth() == health && pig.fallDistance == 0,
                            "the pig took no damage from the sink: " + pig.getHealth() + ", fell " + pig.fallDistance);
                    helper.succeed();
                });
            });
        });
    }

    /**
     * Products step P20e: a crack opens as the deformation writer writes it, air in natural ground through the core's
     * {@code MOVE} class, under a pig standing on the grass. The pig falls in; the player's wall beside it is not cut.
     */
    @GameTest(maxTicks = 100)
    public void aMobOverAnOpeningCrackFallsIn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int x = 0; x < 5; x++)
            for (int z = 0; z < 5; z++) {
                level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(helper.absolutePos(new BlockPos(x, 2, z)), Blocks.DIRT.defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(helper.absolutePos(new BlockPos(x, 3, z)), Blocks.GRASS_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
            }
        BlockPos grass = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos wall = helper.absolutePos(new BlockPos(2, 4, 3));
        build(level, wall, Blocks.STONE_BRICKS.defaultBlockState());
        Pig pig = helper.spawnWithNoFreeWill(EntityTypes.PIG, new BlockPos(2, 4, 2));
        helper.runAfterDelay(5, () -> {
            HostWorld world = TyphonMod.dimension(level).runtime().world;
            double feet = pig.getY();
            helper.assertTrue(Math.floor(feet) == grass.getY() + 1, "the pig stands on the grass: " + feet);
            me.alex4386.typhon.core.engine.BlockWriter writer = new me.alex4386.typhon.core.engine.BlockWriter();
            // two blocks deep under the pig, and the wall's block, as a crack would ask: only natural ground opens
            for (int y = grass.getY() - 1; y <= grass.getY(); y++)
                writer.place(me.alex4386.typhon.core.engine.BlockWriter.MOVE, grass.getX(), y, grass.getZ(), me.alex4386.typhon.core.platform.BlockKind.AIR,
                        me.alex4386.typhon.core.engine.BlockWriter.MODE_NATURAL);
            writer.place(me.alex4386.typhon.core.engine.BlockWriter.MOVE, wall.getX(), wall.getY(), wall.getZ(), me.alex4386.typhon.core.platform.BlockKind.AIR,
                    me.alex4386.typhon.core.engine.BlockWriter.MODE_NATURAL);
            writer.flushAll(world);
            helper.assertTrue(level.getBlockState(grass).isAir() && level.getBlockState(grass.below()).isAir(), "the crack is open");
            helper.assertTrue(level.getBlockState(wall).is(Blocks.STONE_BRICKS) && built(level, wall), "the player's wall is not cut");
            helper.runAfterDelay(20, () -> {
                helper.assertTrue(pig.getY() < feet - 1.5, "the pig fell into the crack: " + pig.getY() + " from " + feet);
                helper.succeed();
            });
        });
    }
}
