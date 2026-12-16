package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Standable tops of pumice rafts (products P15d): the blocks the core asks for under a player hold invisible shulkers
 * without AI, which the server's own movement treats as ground; they stay put in water and go when they are no longer
 * asked for. No raft is made here, so nothing outlives the test.
 */
public class RaftGameTest {
    @GameTest
    public void aPlayerStandsOnARaftsTopAndIsOnGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        // a stone basin with 3 × 3 water source blocks at y 2 (relative)
        for (int x = 0; x < 5; x++)
            for (int z = 0; z < 5; z++) {
                level.setBlock(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                boolean rim = x == 0 || z == 0 || x == 4 || z == 4;
                level.setBlock(helper.absolutePos(new BlockPos(x, 2, z)), (rim ? Blocks.STONE : Blocks.WATER).defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        BlockPos middle = helper.absolutePos(new BlockPos(2, 2, 2));
        int waterTop = middle.getY() + 1;
        int[] tops = new int[27];
        int n = 0;
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                tops[n++] = middle.getX() + dx;
                tops[n++] = middle.getY();
                tops[n++] = middle.getZ() + dz;
            }
        ServerPlayer player = DisplayGameTest.player(level, new DisplayGameTest.Capture(), "raft-walker");
        try {
            player.teleportTo(level, middle.getX() + 0.5, waterTop + 0.4, middle.getZ() + 0.5, Set.of(), 0, 0, true);
            FabricDisplays.report(server);
            DisplayViewer v = runtime.displays.find(player.getUUID());
            helper.assertTrue(v != null, "the player is reported");
            helper.assertTrue(Math.abs(v.feetY() - (waterTop + 0.4)) < 1e-9, "with their feet");
            // what the core's raft display asks for: the 3 × 3 blocks of water under the player
            v.tops(tops);
            FabricDisplays.drain(server);
            List<Shulker> held = new ArrayList<>(FabricRaftTops.of(player.getUUID()).values());
            helper.assertTrue(held.size() == 9, "a top in each block: " + held.size());
            for (Shulker s : held) {
                helper.assertTrue(s.isInvisible() && s.isNoAi() && s.isSilent() && s.entityTags().contains(FabricRaftTops.TAG),
                        "invisible, no AI, silent, tagged");
                helper.assertTrue(level.getBlockState(s.blockPosition()).is(Blocks.WATER), "in the water: " + s.blockPosition());
                helper.assertTrue(Math.abs(s.getBoundingBox().maxY - waterTop) < 1e-9, "its top at the water's: " + s.getBoundingBox());
            }

            // the server moves the player down onto it, as it does for a client's move: they land on its top
            player.move(MoverType.SELF, new Vec3(0, -1, 0));
            helper.assertTrue(player.onGround(), "on ground");
            helper.assertTrue(Math.abs(player.getY() - waterTop) < 1e-6, "on the raft's top: " + player.getY());
            // walking across stays on it
            player.move(MoverType.SELF, new Vec3(0.8, -0.1, 0.3));
            helper.assertTrue(player.onGround() && Math.abs(player.getY() - waterTop) < 1e-6, "still on it after a step: " + player.getY());

            // left alone in water with no AI, a shulker neither teleports nor drifts, and takes no harm
            Shulker one = held.getFirst();
            Vec3 at = one.position();
            for (int t = 0; t < 40; t++) one.tick();
            helper.assertTrue(!one.isRemoved() && one.position().equals(at), "it stays: " + one.position() + " against " + at);
            helper.assertTrue(!one.hurtServer(level, level.damageSources().generic(), 10), "it takes no damage");

            // a top an autosave kept goes as it loads again
            Shulker saved = EntityTypes.SHULKER.create(level, EntitySpawnReason.COMMAND);
            saved.addTag(FabricRaftTops.TAG);
            FabricRaftTops.loaded(saved);
            helper.assertTrue(saved.isRemoved(), "a saved top is discarded");

            // the player steps off the raft: the tops go
            v.tops(new int[0]);
            FabricDisplays.drain(server);
            helper.assertTrue(FabricRaftTops.of(player.getUUID()).isEmpty(), "none held");
            for (Shulker s : held) helper.assertTrue(s.isRemoved(), "removed from the level");
        } finally {
            FabricDisplays.quit(player);
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }
}
