package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.visual.VolcanoVisual;

import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;

/** Runs on a real headless server ({@code ./gradlew :fabric:runGameTest}): the mod loads and its server half works. */
public class TyphonGameTest {
    @GameTest
    public void volcanoIsCreatedEruptsIsSentAndSaved(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();

        server.getCommands().performPrefixedCommand(source, "typhon delete gametest"); // left by a failed run
        server.getCommands().performPrefixedCommand(source, "typhon create gametest");
        FabricVolcano volcano = TyphonMod.volcanoes.get("gametest");
        helper.assertTrue(volcano != null, "the command creates the volcano");
        helper.assertTrue(volcano.dimension.equals(level.dimension().identifier().toString()), "in the source's dimension");

        // the world as the core sees it
        FabricWorld world = new FabricWorld(level);
        int x = volcano.x, y = volcano.y, z = volcano.z;
        helper.assertTrue(world.maxY() - world.minY() == level.getHeight(), "build limits");
        BlockKind floor = world.kind(x, y, z);
        helper.assertTrue(floor != BlockKind.AIR && floor != BlockKind.WATER, "the vent floor is solid, it is " + floor);
        me.alex4386.typhon.core.platform.BlockPos vent = new me.alex4386.typhon.core.platform.BlockPos(x, y, z);
        helper.assertTrue(world.waterDepth(vent) == 0, "dry vent");
        world.place(x, y + 1, z, BlockKind.WATER);
        world.place(x, y + 2, z, BlockKind.WATER);
        helper.assertTrue(world.kind(x, y + 2, z) == BlockKind.WATER, "placed water reads as water");
        helper.assertTrue(world.surfaceY(x, z) == y + 2, "surface follows placed blocks");
        helper.assertTrue(world.waterDepth(vent) == 2, "water depth over the vent");
        helper.assertTrue(FabricWorld.floor(level, x, z).y() == y, "the floor is under the water");
        world.place(x, y + 2, z, BlockKind.AIR);
        world.place(x, y + 1, z, BlockKind.BASALT);
        helper.assertTrue(world.kind(x, y + 1, z) == BlockKind.BASALT, "placed basalt reads as basalt");
        world.place(x, y + 1, z, BlockKind.AIR);

        // the wall fails: the driver erupts on a real level, and the state reaches the wire unchanged
        volcano.driver.system.overpressurePa = volcano.driver.system.wallStrengthPa;
        EruptionDriver.Tick tick = volcano.step(level, TyphonMod.PERIOD_TICKS);
        helper.assertTrue(tick.started(), "the eruption starts");
        VolcanoVisual visual = volcano.snapshot(server.getTickCount());
        VentVisual main = visual.vents().get(0);
        helper.assertTrue(main.erupting() && (main.plume() != null || main.fountain() != null), "erupting with a plume or a fountain");
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(buf, new VisualPayload(visual));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(buf).data()).equals(visual), "payload round trip");

        // the world save
        TyphonMod.save(server);
        FabricVolcano loaded = FabricVolcano.load(TyphonMod.saveFile(server)).get("gametest");
        helper.assertTrue(loaded != null && loaded.x == x && loaded.y == y && loaded.z == z, "saved and loaded");
        helper.assertTrue(loaded.scale.equals(volcano.scale) && loaded.driver.system.erupting
                && loaded.driver.system.overpressurePa == volcano.driver.system.overpressurePa
                && loaded.driver.system.magma.equals(volcano.driver.system.magma)
                && loaded.driver.config.supply.equals(volcano.driver.config.supply)
                && loaded.driver.config.chamberVolumeM3 == volcano.driver.config.chamberVolumeM3, "state survives the save");

        server.getCommands().performPrefixedCommand(source, "typhon stop gametest");
        helper.assertTrue(!volcano.enabled, "stop pauses");
        server.getCommands().performPrefixedCommand(source, "typhon delete gametest");
        helper.assertTrue(TyphonMod.volcanoes.isEmpty() && FabricVolcano.load(TyphonMod.saveFile(server)).isEmpty(), "deleted");
        helper.succeed();
    }
}
