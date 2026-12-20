package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.products.BlastHarm;
import me.alex4386.typhon.core.products.BlastWave;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.Set;

/**
 * Products step P17d on a real server, in both modes: an air blast throws a mob away from the burst by the push
 * {@link BlastHarm} gives, hurts it by its overpressure, and breaks a player's pane that faces it.
 */
public class BlastGameTest {
    /** Places a block as a player does: marked as built. */
    private static void build(ServerLevel level, BlockPos pos, Block block) {
        FabricPlacedBlocks.placeBegins();
        try {
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        } finally {
            FabricPlacedBlocks.placeEnds();
        }
    }

    // In a dimension of its own (a copy of the flat overworld in the gametest data's flat_all_dimensions preset): the
    // blast reaches past the test's structure.
    @GameTest(maxTicks = 200, dimension = "typhon-test:blast")
    public void aBlastThrowsAMobAwayAndBreaksAPaneFacingIt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 7; z++) level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        // the burst at x 1, a pig 6 blocks east of it, a pane along z 11 blocks east (it shows its x sides, one toward the burst)
        BlockPos burst = helper.absolutePos(new BlockPos(1, 2, 3)), pane = helper.absolutePos(new BlockPos(12, 2, 3));
        build(level, pane.north(), Blocks.GLASS_PANE);
        build(level, pane, Blocks.GLASS_PANE);
        build(level, pane.south(), Blocks.GLASS_PANE);
        Pig pig = EntityTypes.PIG.spawn(level, burst.east(6), EntitySpawnReason.COMMAND);
        helper.assertTrue(pig != null, "the pig is spawned");
        pig.setNoAi(true);
        pig.setPersistenceRequired();
        // bodies are looked at around players: a spectator to look, out of harm's way
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "blast-watch");
        player.teleportTo(level, pig.getX(), pig.getY() + 4, pig.getZ() + 3, Set.of(), 0, 0, true);
        player.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);

        // the host tells the panes at the tick's end
        helper.runAfterDelay(1, () -> {
            WorldRuntime runtime = TyphonMod.dimension(level).runtime();
            // 27 kg of TNT at a metre a block: the pig at Z 2 (about 280 kPa side-on), the pane at Z 3.7
            double energy = 27 * BlastWave.TNT_J_PER_KG;
            GeoScale scale = new GeoScale(1, 1, level.getSeaLevel(), 1);
            Vec3 before = pig.getDeltaMovement();
            float health = pig.getHealth();
            double mx = pig.getX() - (burst.getX() + 0.5), my = pig.getY() + pig.getBbHeight() / 2 - (burst.getY() + 0.5), mz = pig.getZ() - (burst.getZ() + 0.5);
            synchronized (runtime) {
                runtime.products.blasts.blast(burst.getX(), burst.getY(), burst.getZ(), energy, 0, scale, runtime.clockS(), true, true);
                FabricBlasts.drain(level, runtime);
            }
            BlastWave.Wave w = BlastWave.at(Math.sqrt(mx * mx + my * my + mz * mz), 27);
            double len = Math.sqrt(mx * mx + my * my + mz * mz);
            double v = PdcHarm.blocksPerTick(BlastHarm.pushMPerS(w), 1, me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1));
            Vec3 dv = pig.getDeltaMovement().subtract(before);
            helper.assertTrue(dv.x > 0, "thrown away from the burst, east: " + dv);
            helper.assertTrue(Math.abs(dv.x - v * mx / len) <= 1e-6 * v && Math.abs(dv.z - v * mz / len) <= 1e-6 * v,
                    "by the wind's push, " + v + " blocks a tick along the line from the burst: " + dv);
            double harm = BlastHarm.body(w, false).harm();
            helper.assertTrue(harm > 0 && Math.abs(health - pig.getHealth() - pig.getMaxHealth() * harm) < 0.01 + 1e-3 * pig.getMaxHealth(),
                    "hurt by " + harm + " of its health: " + health + " -> " + pig.getHealth());
            // the pane's face toward the burst takes the reflected pressure: the products step breaks it within a few ticks
            helper.runAfterDelay(40, () -> {
                helper.assertTrue(level.getBlockState(pane).isAir(), "the facing pane broke: " + level.getBlockState(pane));
                pig.discard();
                FabricEffects.quit(player);
                server(level).getPlayerList().remove(player);
                helper.succeed();
            });
        });
    }

    private static net.minecraft.server.MinecraftServer server(ServerLevel level) {
        return level.getServer();
    }
}
