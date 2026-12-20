package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Set;

/**
 * Products step P26f on a real server: a lahar's passage published over a player and a pig pushes the pig along the flow
 * and drowns the player under the mud once their breath is gone; a slab floor is a raised floor.
 */
public class LaharGameTest {
    @GameTest
    public void aLaharPushesAPigAndDrownsAPlayerUnderTheMud(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "lahar-harm");
        BlockPos origin = helper.absolutePos(new BlockPos(2, 0, 2));
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ());
        Pig pig = helper.spawnWithNoFreeWill(EntityTypes.PIG, new BlockPos(2, top - helper.absolutePos(BlockPos.ZERO).getY(), 2));
        try {
            player.teleportTo(level, origin.getX() + 0.5, top, origin.getZ() + 0.5, Set.of(), 0, 0, true);
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
            float health = player.getHealth();
            // mud 40 m deep over the cell from now on, flowing toward +x at 2 m/s: over the player's head at any body scale
            double clock = runtime.clockS();
            FieldView.Mudflow mud = new FieldView.Mudflow(clock, clock + 1e5, 40, 2, 2, 0, 1800, 0.45f);
            synchronized (runtime) {
                runtime.view().mudflow(origin.getX(), origin.getZ(), mud);
                runtime.view().mudflow(pig.getBlockX(), pig.getBlockZ(), mud);
                runtime.view().publish();
            }
            boolean pushed = false;
            // looks a second apart: the first starts the dose, the next push and, once the breath is gone, drown
            for (int s = 0; s < 40 && !(pushed && player.getHealth() < health); s++) {
                pig.setDeltaMovement(0, 0, 0);
                FabricEffects.second(server);
                pushed |= pig.getDeltaMovement().x > 0;
                for (int i = 0; i < 20; i++) runtime.tick(1, Long.MAX_VALUE);
            }
            helper.assertTrue(pushed, "the pig was pushed along the flow");
            helper.assertTrue(player.getHealth() < health, "the player drowned under the mud: " + player.getHealth() + " of " + health + ", last "
                    + player.getLastDamageSource());
            helper.assertTrue(FabricEffects.raisedFloor(Blocks.OAK_SLAB.defaultBlockState()), "a bottom slab is a raised floor");
            helper.assertTrue(!FabricEffects.raisedFloor(Blocks.STONE.defaultBlockState()), "a full block is not");
        } finally {
            synchronized (runtime) {
                runtime.view().mudflow(origin.getX(), origin.getZ(), null);
                runtime.view().mudflow(pig.getBlockX(), pig.getBlockZ(), null);
                runtime.view().publish();
            }
            FabricEffects.quit(player);
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }
}
