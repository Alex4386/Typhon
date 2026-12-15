package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * Products step P13b on a real server, in both modes: a tree in a density current's cell is felled along the flow where
 * the published passage's load passes what its trunk carries, and stands where it does not; a log buried by a hot deposit
 * chars to the palette's charred wood.
 */
public class PdcTreeGameTest {
    private static void alter(WorldRuntime runtime, BlockPos pos, Alteration op) {
        runtime.world.alter(1, new int[] {pos.getX()}, new int[] {pos.getY()}, new int[] {pos.getZ()}, new byte[] {(byte) op.ordinal()});
    }

    /** A dense layer passing a cell: its speed (m/s), 30 m deep, 1000 kg/m³, flowing toward +x, at 400 °C. */
    private static FieldView.Current dense(double speed) {
        return new FieldView.Current(0, 10, (float) speed, 30, 1000, (float) speed, 0, 400, Double.NaN, Double.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static void publish(WorldRuntime runtime, BlockPos at, FieldView.Current c) {
        runtime.view().passage(at.getX(), at.getZ(), c);
        runtime.view().publish();
    }

    private static boolean logAlong(BlockState state, Direction.Axis axis) {
        return state.is(Blocks.OAK_LOG) && state.getValue(BlockStateProperties.AXIS) == axis;
    }

    @GameTest
    public void aTreeInADensityCurrentFallsAlongTheFlow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        // stone ground, an oak of four logs on it with leaves around its top
        for (int x = 0; x < 8; x++)
            for (int z = 2; z < 5; z++) level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        BlockPos foot = helper.absolutePos(new BlockPos(1, 2, 3));
        for (int y = 0; y < 4; y++) level.setBlock(foot.above(y), Blocks.OAK_LOG.defaultBlockState(), Block.UPDATE_CLIENTS);
        BlockPos leaf = foot.above(3).north();
        level.setBlock(leaf, Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true), Block.UPDATE_CLIENTS);
        level.setBlock(foot.above(4), Blocks.OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true), Block.UPDATE_CLIENTS);
        BlockPos plank = helper.absolutePos(new BlockPos(6, 2, 4));
        level.setBlock(plank, Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_CLIENTS);
        try {
            // 1 m/s: 500 Pa, far below what a real oak (25 m, 0.88 m thick) carries. It stands
            publish(runtime, foot, dense(1));
            alter(runtime, foot, Alteration.TOPPLE);
            for (int y = 0; y < 4; y++) helper.assertTrue(logAlong(level.getBlockState(foot.above(y)), Direction.Axis.Y), "standing at " + y);
            helper.assertTrue(level.getBlockState(leaf).is(Blocks.OAK_LEAVES), "its leaves stay");

            // 50 m/s: 1.25 MPa. It falls toward +x: its four logs lie along x from its foot, its leaves are gone
            publish(runtime, foot, dense(50));
            alter(runtime, foot.above(2), Alteration.TOPPLE); // asked at any block of its trunk
            for (int i = 0; i < 4; i++)
                helper.assertTrue(logAlong(level.getBlockState(foot.east(i)), Direction.Axis.X), "a log along x at " + i + ": " + level.getBlockState(foot.east(i)));
            for (int y = 1; y < 4; y++) helper.assertTrue(level.getBlockState(foot.above(y)).isAir(), "the trunk is down at " + y);
            helper.assertTrue(level.getBlockState(leaf).isAir() && level.getBlockState(foot.above(4)).isAir(), "its leaves are gone");
            helper.assertTrue(level.getBlockState(foot.east(4)).isAir(), "no more logs than it had");
            // the felled trunk is no tree to kill again
            alter(runtime, foot, Alteration.KILL_TREE);
            helper.assertTrue(logAlong(level.getBlockState(foot), Direction.Axis.X), "a lying log stays");

            // wood buried in a hot deposit chars through
            alter(runtime, plank, Alteration.CHAR);
            Block charred = FabricWorld.placed(BlockKind.CHARRED_WOOD, 0);
            helper.assertTrue(level.getBlockState(plank).is(charred), "the plank chars to " + charred + ": " + level.getBlockState(plank));
        } finally {
            publish(runtime, foot, null);
        }
        helper.succeed();
    }
}
