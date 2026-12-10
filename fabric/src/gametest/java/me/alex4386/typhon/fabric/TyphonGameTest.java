package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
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
import net.minecraft.world.level.block.Blocks;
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
        FabricVolcano.Loaded loaded = FabricVolcano.load(TyphonMod.saveFile(server)).get("gametest");
        helper.assertTrue(loaded != null && loaded.x() == x && loaded.y() == y && loaded.z() == z && loaded.uid() == volcano.uid,
                "saved and loaded");
        helper.assertTrue(loaded.pins().equals(volcano.settings.pins()) && !loaded.pins().isEmpty()
                && loaded.settings().equals(volcano.settings.overrides()), "its pinned scale and its settings survive the save");
        helper.assertTrue(loaded.driver().system.erupting
                && loaded.driver().system.overpressurePa == volcano.driver.system.overpressurePa
                && loaded.driver().system.magma.equals(volcano.driver.system.magma)
                && loaded.driver().config.supply.equals(volcano.driver.config.supply)
                && loaded.driver().config.chamberVolumeM3 == volcano.driver.config.chamberVolumeM3, "state survives the save");
        // the time scale is the volcano's own setting, live
        server.getCommands().performPrefixedCommand(source, "typhon timescale gametest 0.05");
        helper.assertTrue(volcano.secondsPerTick() == 0.05, "the command sets scale.time on the volcano");
        helper.assertTrue(FabricVolcano.load(TyphonMod.saveFile(server)).get("gametest").settings().get("scale.time") == 0.05,
                "and it is saved as an override");

        server.getCommands().performPrefixedCommand(source, "typhon stop gametest");
        helper.assertTrue(!volcano.enabled, "stop pauses");
        server.getCommands().performPrefixedCommand(source, "typhon delete gametest");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("gametest")
                && !FabricVolcano.load(TyphonMod.saveFile(server)).containsKey("gametest"), "deleted");
        helper.succeed();
    }

    /**
     * A splash of basalt on a real level: shown as lava, held still by the mixins, frozen to rock.
     * The lava is not saved between foundation steps C and D; the saved-lava assertions return with the world store.
     */
    @GameTest
    public void lavaIsPlacedHeldAndFreezes(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        // left by a failed run; not the command, which keeps a volcano whose lava is in chunks that are not loaded
        TyphonMod.volcanoes.remove("lavatest");
        server.getCommands().performPrefixedCommand(source, "typhon create lavatest");
        FabricVolcano volcano = TyphonMod.volcanoes.get("lavatest");
        volcano.enabled = false; // only the lava is under test
        FabricWorld world = new FabricWorld(level);
        int x = volcano.x, y = volcano.y, z = volcano.z;
        int rockBefore = count(world, x, y, z, BlockKind.BASALT);

        // three blocks' worth on the vent; one tick is enough for the column to be read and the lava to stand on it
        volcano.lava.add(x, z, volcano.scale.blocksToCubicMetres(3), new Magma(50, 1150, 0, 0));
        volcano.stepLava(level, 1);
        BlockKind shown = world.kind(x, y + 1, z);
        helper.assertTrue(shown == BlockKind.LAVA || shown == BlockKind.MOLTEN_CRUST, "lava stands on the vent, it is " + shown);
        helper.assertTrue(TyphonMod.holdsLava(level, new BlockPos(x, y + 1, z)), "the field holds its lava");
        helper.assertTrue(!TyphonMod.holdsLava(level, new BlockPos(x + 40, y + 1, z)), "and no other");

        helper.assertTrue(!TyphonMod.holdsLava(level, new BlockPos(x, y - 20, z)), "nor lava of a cave under its own");

        // Vanilla's fluid tick is run on every lava block the field shows. The field only places source
        // blocks, so flowing lava anywhere means vanilla moved it; the edge of the field has air beside it.
        java.util.List<BlockPos> held = new java.util.ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(x - 8, y - 2, z - 8, x + 8, y + 6, z + 8)) {
            if (level.getBlockState(pos).is(Blocks.LAVA) && TyphonMod.holdsLava(level, pos)) held.add(pos.immutable());
        }
        helper.assertTrue(!held.isEmpty(), "the field shows lava blocks");
        BlockPos front = null, beside = null;
        for (BlockPos pos : held) {
            level.getFluidState(pos).tick(level, pos, level.getBlockState(pos));
            for (net.minecraft.core.Direction side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                if (level.getBlockState(pos.relative(side)).isAir() && level.getBlockState(pos.relative(side).below()).isSolid()) {
                    front = pos;
                    beside = pos.relative(side);
                }
            }
        }
        for (BlockPos pos : BlockPos.betweenClosed(x - 10, y - 2, z - 10, x + 10, y + 6, z + 10)) {
            net.minecraft.world.level.material.FluidState fluid = level.getFluidState(pos);
            helper.assertTrue(!fluid.is(net.minecraft.tags.FluidTags.LAVA) || fluid.isSource(), "vanilla lava ran to " + pos);
        }

        // Water beside the field's lava: its neighbour update does not turn the lava to stone, and the
        // water's own tick does not flow into the lava's place.
        helper.assertTrue(front != null, "a lava block at the edge of the field, with air beside it");
        world.place(beside.getX(), beside.getY(), beside.getZ(), BlockKind.WATER);
        level.neighborChanged(front, Blocks.WATER, null);
        helper.assertTrue(level.getBlockState(front).is(Blocks.LAVA), "water turned field lava to " + level.getBlockState(front));
        helper.assertTrue(!level.getFluidState(front).canBeReplacedWith(level, front,
                net.minecraft.world.level.material.Fluids.FLOWING_WATER, net.minecraft.core.Direction.EAST),
                "vanilla would let water take the place of field lava");
        level.getFluidState(beside).tick(level, beside, level.getBlockState(beside));
        helper.assertTrue(level.getBlockState(front).is(Blocks.LAVA), "water took the place of field lava: " + level.getBlockState(front));
        for (BlockPos pos : BlockPos.betweenClosed(beside.offset(-2, -1, -2), beside.offset(2, 1, 2))) {
            if (level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER)) world.place(pos.getX(), pos.getY(), pos.getZ(), BlockKind.AIR);
        }

        for (int i = 0; i < 5; i++) volcano.stepLava(level, TyphonMod.PERIOD_TICKS);
        LavaField.Stats flowing = volcano.lava.stats();
        helper.assertTrue(flowing.cells() > 1, "the lava spreads, over " + flowing.cells() + " columns");
        helper.assertTrue(Math.abs(flowing.eruptedM3() - flowing.pendingM3() - flowing.fieldM3() - flowing.solidifiedM3()
                - flowing.droppedM3()) < 1e-6 * flowing.eruptedM3(), "volume is conserved: " + flowing);
        VolcanoVisual visual = volcano.snapshot(server.getTickCount());
        helper.assertTrue(!visual.vents().get(0).lava().isEmpty(), "the raw field is in the visual state");
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(buf, new VisualPayload(visual));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(buf).data()).equals(visual), "payload round trip");

        // deleting the volcano freezes what is molten: rock by real volume, no lava left behind
        server.getCommands().performPrefixedCommand(source, "typhon delete lavatest");
        LavaField.Stats frozen = volcano.lava.stats();
        helper.assertTrue(frozen.cells() == 0 && frozen.waitingCells() == 0, "nothing is molten or waiting: " + frozen);
        helper.assertTrue(Math.abs(frozen.eruptedM3() - frozen.solidifiedM3() - frozen.droppedM3()) < 1e-6 * frozen.eruptedM3()
                && Math.abs(frozen.solidifiedM3() - volcano.scale.blocksToCubicMetres(frozen.placedBlocks()) - frozen.residualM3())
                        < 1e-6 * frozen.eruptedM3(), "rock = blocks + what is thinner than a block: " + frozen);
        int rock = count(world, x, y, z, BlockKind.BASALT) - rockBefore;
        helper.assertTrue(rock >= Math.max(1, frozen.placedBlocks()),
                "the frozen blocks and the surface the thin lava froze on are basalt: " + rock + " of " + frozen);
        helper.assertTrue(count(world, x, y, z, BlockKind.LAVA) + count(world, x, y, z, BlockKind.MOLTEN_CRUST) == 0,
                "no molten block is left");
        helper.assertTrue(!TyphonMod.holdsLava(level, new BlockPos(x, y + 1, z)), "and the dimension's lava holds nothing of it");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("lavatest"), "deleted");
        helper.succeed();
    }

    /** Blocks of a kind in the top of the columns around a vent (lava lies on the surface, wherever that is), in loaded chunks only. */
    private static int count(FabricWorld world, int x, int y, int z, BlockKind kind) {
        int count = 0;
        for (int dx = -48; dx <= 48; dx++) {
            for (int dz = -48; dz <= 48; dz++) {
                if (!world.open(x + dx, z + dz)) continue;
                int top = world.surfaceY(x + dx, z + dz);
                for (int down = 0; down < 8 && top - down >= world.minY(); down++) {
                    if (world.kind(x + dx, top - down, z + dz) == kind) count++;
                }
            }
        }
        return count;
    }
}
