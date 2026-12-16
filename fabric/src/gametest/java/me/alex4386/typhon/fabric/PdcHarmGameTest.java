package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.express.Alteration;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.products.pdc.Glass;
import me.alex4386.typhon.core.products.pdc.Impact;
import me.alex4386.typhon.core.products.pdc.Walls;
import me.alex4386.typhon.core.products.pdc.Windows;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Set;

/**
 * Products step P13c on a real server, in both modes: a player's glass pane is reported with the faces it shows, and a
 * pane facing the flow breaks under WRECK where a natural one stays; a player's door and tuff block are reported with their
 * class and break under WRECK; a player standing in a density current's passage
 * takes damage from it.
 */
public class PdcHarmGameTest {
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
    public void aPaneFacingTheFlowBreaks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // a stone floor; on it three built panes in a row along z, and a natural pane apart
        for (int x = 0; x < 6; x++)
            for (int z = 0; z < 6; z++) level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        BlockPos pane = helper.absolutePos(new BlockPos(2, 2, 2)), natural = helper.absolutePos(new BlockPos(4, 2, 2));
        build(level, pane.north(), Blocks.GLASS_PANE);
        build(level, pane, Blocks.GLASS_PANE);
        build(level, pane.south(), Blocks.GLASS_PANE);
        level.setBlock(natural, Blocks.GLASS_PANE.defaultBlockState(), Block.UPDATE_ALL);

        // the host tells a pane's faces at the tick's end, once the game has joined it to its neighbours (5625ece1)
        helper.runAfterDelay(1, () -> {
            // the dimension's runtime as it is now: a test of the same batch may have closed and opened it again meanwhile
            WorldRuntime runtime = TyphonMod.dimension(level).runtime();
            // the core knows the pane, with its broad sides toward ±x
            int[] glass = runtime.windows.at(pane.getX(), pane.getZ());
            helper.assertTrue(glass != null && glass.length == 1, "the pane's column is reported: " + java.util.Arrays.toString(glass));
            helper.assertTrue(Windows.y(glass[0]) == pane.getY() && Windows.pane(glass[0]), "at its y, as a pane");
            helper.assertTrue(Windows.faces(glass[0]) == (Windows.EAST | Windows.WEST), "a pane along z shows its x sides: " + Windows.faces(glass[0]));
            helper.assertTrue(runtime.windows.at(natural.getX(), natural.getZ()) == null, "a natural pane is no one's window");
            // a dense layer toward +x at 5 m/s loads its west face with 12.5 kPa: past what it carries
            helper.assertTrue(Glass.breaks(Impact.dense(1000, 5, 5).loadPa(0, 1), 400), "the rule breaks it");

            alter(runtime, pane, Alteration.WRECK);
            alter(runtime, natural, Alteration.WRECK);
            helper.assertTrue(level.getBlockState(pane).isAir(), "the built pane broke: " + level.getBlockState(pane));
            helper.assertTrue(level.getBlockState(natural).is(Blocks.GLASS_PANE), "a natural pane stays");
            helper.assertTrue(runtime.windows.at(pane.getX(), pane.getZ()) == null, "and the core no longer lists it");
            helper.succeed();
        });
    }

    @GameTest
    public void aDoorAndATuffWallAreReportedAndBreak(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int x = 0; x < 6; x++)
            for (int z = 0; z < 6; z++) level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        // a closed oak door facing north (both halves, as a player's placement sets them), a tuff block and a stone block
        BlockPos door = helper.absolutePos(new BlockPos(1, 2, 2)), tuff = helper.absolutePos(new BlockPos(3, 2, 2)),
                stone = helper.absolutePos(new BlockPos(5, 2, 2));
        FabricPlacedBlocks.placeBegins();
        try {
            level.setBlock(door, Blocks.OAK_DOOR.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(door.above(), Blocks.OAK_DOOR.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), Block.UPDATE_ALL);
            level.setBlock(tuff, Blocks.TUFF.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        } finally {
            FabricPlacedBlocks.placeEnds();
        }
        helper.runAfterDelay(1, () -> {
            WorldRuntime runtime = TyphonMod.dimension(level).runtime();
            int[] doors = runtime.windows.at(door.getX(), door.getZ());
            helper.assertTrue(doors != null && doors.length == 2, "both halves of the door are reported: " + java.util.Arrays.toString(doors));
            for (int e : doors) {
                helper.assertTrue(Windows.kind(e) == Walls.DOOR, "as a door: " + Windows.kind(e));
                helper.assertTrue(Windows.faces(e) == (Windows.SOUTH | Windows.NORTH), "a closed door facing north shows its z sides: " + Windows.faces(e));
            }
            int[] walls = runtime.windows.at(tuff.getX(), tuff.getZ());
            helper.assertTrue(walls != null && walls.length == 1 && Windows.kind(walls[0]) == Walls.TUFF && Windows.faces(walls[0]) == Windows.ALL,
                    "the tuff block is reported as tuff masonry, every side: " + java.util.Arrays.toString(walls));
            helper.assertTrue(runtime.windows.at(stone.getX(), stone.getZ()) == null, "stone has no class in Table 7: not reported");

            alter(runtime, door, Alteration.WRECK);
            alter(runtime, tuff, Alteration.WRECK);
            helper.assertTrue(level.getBlockState(door).isAir() && level.getBlockState(door.above()).isAir(), "the door broke: "
                    + level.getBlockState(door) + ", " + level.getBlockState(door.above()));
            helper.assertTrue(level.getBlockState(tuff).isAir(), "the tuff broke: " + level.getBlockState(tuff));
            helper.assertTrue(runtime.windows.at(tuff.getX(), tuff.getZ()) == null, "and the core no longer lists it");
            helper.succeed();
        });
    }

    @GameTest
    public void aPlayerInADensityCurrentTakesDamage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        // a real player in survival: the game test's mock player counts as creative, and creative players are left out
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "pdc-harm");
        BlockPos origin = helper.absolutePos(new BlockPos(2, 0, 2));
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ());
        try {
            player.teleportTo(level, origin.getX() + 0.5, top, origin.getZ() + 0.5, Set.of(), 0, 0, true);
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket()); // a loaded client can be hurt
            float health = player.getHealth();
            // a dense layer at 600 °C over the player's cell from now on, 5 m deep, flowing toward +x: they are buried in it
            double clock = runtime.clockS();
            FieldView.Current surge = new FieldView.Current(clock, clock + 1e5, 1, 5, 1000, 1, 0, 600, Double.NaN, Double.NaN, 0, 0, 0, 0, 0, 0, 0, 2200,
                    0, 0);
            synchronized (runtime) {
                runtime.view().passage(origin.getX(), origin.getZ(), surge);
                runtime.view().publish();
            }
            // looks a second apart: the first starts the dose, the next ones take it
            for (int s = 0; s < 10 && !(player.getHealth() < health); s++) {
                FabricEffects.second(server);
                for (int i = 0; i < 20; i++) runtime.tick(1, Long.MAX_VALUE);
            }
            helper.assertTrue(player.getHealth() < health, "the player was hurt: " + player.getHealth() + " of " + health + ", last "
                    + player.getLastDamageSource());
        } finally {
            synchronized (runtime) {
                runtime.view().passage(origin.getX(), origin.getZ(), null);
                runtime.view().publish();
            }
            FabricEffects.quit(player);
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }
}
