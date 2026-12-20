package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.products.BombHit;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.Resolved;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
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
import java.nio.file.Files;
import java.nio.file.Path;

/** Runs on a real headless server ({@code ./gradlew :fabric:runGameTest}): the mod loads and its server half works. */
public class TyphonGameTest {
    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: its eruption's products outlive it, and its reopen of the
    // dimension would drop what the other tests of the batch left waiting.
    @GameTest(dimension = "typhon-test:eruption")
    public void volcanoIsCreatedEruptsIsSentAndSaved(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();

        FabricVolcano left = TyphonMod.volcanoes.get("gametest"); // by a failed run
        if (left != null) {
            left.lava().freezeAll(left.in.world());
            TyphonMod.remove(left);
        }
        // the flat test world has one block under its sea level: too thin to derive the underground scale from
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create gametest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("gametest");
        helper.assertTrue(volcano != null, "the command creates the volcano");
        helper.assertTrue(volcano.dimension.equals(level.dimension().identifier().toString()), "in the source's dimension");
        server.getCommands().performPrefixedCommand(source, "typhon create GameTest manual" + at(helper));
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("GameTest"),
                "a name that differs only in case is the same folder on some systems: refused");

        // the world as the core sees it
        FabricWorld world = new FabricWorld(level);
        int x = volcano.x, y = volcano.y, z = volcano.z;
        helper.assertTrue(world.maxY() - world.minY() == level.getHeight(), "build limits");
        helper.assertTrue(world.seaLevel() == level.getSeaLevel(), "sea level");
        helper.assertTrue(world.loaded(x >> 4, y >> 4, z >> 4) && !world.loaded(x >> 4, (world.maxY() >> 4) + 1, z >> 4)
                && !world.loaded((x >> 4) + 4000, y >> 4, z >> 4), "sections: loaded here, not above the world, not far away");
        // a fresh test world (after `clean`) has no region folder before its first save, so the path is checked too
        helper.assertTrue(Files.isDirectory(world.saveDirectory().resolve("region"))
                        || world.saveDirectory().normalize().endsWith(Path.of("dimensions", level.dimension().identifier().getNamespace(),
                                level.dimension().identifier().getPath())),
                "the save directory is the one holding the dimension's region folder: " + world.saveDirectory());
        BlockKind floor = world.kind(x, y, z);
        helper.assertTrue(floor != BlockKind.AIR && floor != BlockKind.WATER, "the vent floor is solid, it is " + floor);
        helper.assertTrue(HostWorld.waterOn(world, x, y, z) == 0, "dry vent");
        world.place(x, y + 1, z, BlockKind.WATER);
        world.place(x, y + 2, z, BlockKind.WATER);
        helper.assertTrue(world.kind(x, y + 2, z) == BlockKind.WATER, "placed water reads as water");
        int[] probedFloor = new int[2], probedWater = new int[2];
        byte[] state = new byte[2];
        world.probe(2, new int[] {x, x + 64000}, new int[] {z, z}, null, 0, probedFloor, probedWater, state);
        helper.assertTrue(state[0] == HostWorld.STATE_OPEN && probedFloor[0] == y && probedWater[0] == 2,
                "the probe finds the floor under the water, and the water on it");
        helper.assertTrue(state[1] == HostWorld.STATE_CLOSED, "a column that is not loaded is closed, and is not loaded for the answer");
        helper.assertTrue(FabricWorld.floor(level, x, z).y() == y, "the floor is under the water");
        // every block change reaches the cached reads, through the mixin
        TyphonMod.Dimension in = TyphonMod.dimension(level);
        helper.assertTrue(in.runtime().reads.water(x, z) == 2, "the reads see the water");
        world.place(x, y + 2, z, BlockKind.AIR);
        helper.assertTrue(in.runtime().reads.water(x, z) == 1, "a block change is seen at once");
        world.place(x, y + 1, z, BlockKind.BASALT);
        helper.assertTrue(world.kind(x, y + 1, z) == BlockKind.BASALT, "placed basalt reads as basalt");
        helper.assertTrue(in.runtime().reads.floorY(x, z, HostWorld.UNKNOWN) == y + 1, "and is the floor now");
        // a block with an axis takes the one it is placed with; one without ignores it
        world.place(2, new int[] {x, x}, new int[] {y + 1, y + 2}, new int[] {z, z}, new BlockKind[] {BlockKind.BASALT, BlockKind.WATER},
                new byte[] {HostWorld.MODE_PLACE, HostWorld.MODE_PLACE}, new byte[] {HostWorld.AXIS_X, HostWorld.AXIS_Z});
        var lying = level.getBlockState(new BlockPos(x, y + 1, z));
        helper.assertTrue(lying.is(Blocks.BASALT) && lying.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS)
                == net.minecraft.core.Direction.Axis.X, "basalt placed along x lies along x: " + lying);
        helper.assertTrue(world.kind(x, y + 1, z) == BlockKind.BASALT && world.kind(x, y + 2, z) == BlockKind.WATER, "and both read back by kind");
        world.place(x, y + 2, z, BlockKind.AIR);
        // converting touches natural ground only
        world.place(1, new int[] {x}, new int[] {y + 2}, new int[] {z}, new BlockKind[] {BlockKind.BASALT},
                new byte[] {HostWorld.MODE_CONVERT});
        helper.assertTrue(world.kind(x, y + 2, z) == BlockKind.AIR, "nothing to convert in the air");
        world.place(x, y + 1, z, BlockKind.AIR);

        // a new volcano is in manual mode and holds no magma: nothing erupts until a conduit is opened
        in.runtime().tick(TyphonMod.PERIOD_TICKS);
        helper.assertTrue(volcano.core.mode() == me.alex4386.typhon.core.plumbing.ControlMode.MANUAL && !volcano.erupting()
                && volcano.core.plumbing.reservoirs().isEmpty() && !volcano.step(TyphonMod.PERIOD_TICKS).started(), "quiet until opened");
        // start holds the deep source (no reservoir yet) erupting: the plumbing engine erupts it on a real level, and the state reaches the wire unchanged
        server.getCommands().performPrefixedCommand(source, "volcano gametest start");
        helper.assertTrue(volcano.conduit() != null, "start opens a conduit");
        // a new volcano reads its first stress field within the budget before its live model runs: a few periods
        EruptionDriver.Tick tick = null;
        for (int i = 0; i < 200 && (tick == null || !tick.started()); i++) {
            pump(in, (int) TyphonMod.PERIOD_TICKS);
            tick = volcano.step(TyphonMod.PERIOD_TICKS);
        }
        helper.assertTrue(tick.started() && volcano.erupting() && tick.vent().massRateKgPerS > 0, "the eruption starts");
        me.alex4386.typhon.core.plumbing.MagmaBudget books = volcano.core.plumbing.budget();
        double manualIn = books.get(me.alex4386.typhon.core.plumbing.MagmaBudget.MANUAL_IN, me.alex4386.typhon.core.plumbing.MagmaBudget.VOLUME);
        helper.assertTrue(manualIn > 0 && Math.abs(manualIn - books.get(me.alex4386.typhon.core.plumbing.MagmaBudget.ERUPTED, me.alex4386.typhon.core.plumbing.MagmaBudget.VOLUME)) < 1e-6 * manualIn,
                "as much comes in from below as a manual eruption erupts");
        VolcanoVisual visual = in.runtime().feed.state(volcano.core, x, z, server.getTickCount());
        VentVisual main = visual.vents().get(0);
        helper.assertTrue(main.erupting() && (main.plume() != null || main.fountain() != null), "erupting with a plume or a fountain");
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(buf, new VisualPayload(visual));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(buf).data()).equals(visual), "payload round trip");
        // a fissure's curtain of fire carries its segments (protocol 10)
        VentVisual rift = new VentVisual("rift", main.x(), main.y(), main.z(), 1, true, null, main.unrest(), null,
                new VentVisual.Fountain(40, 3e6f, 1150, java.util.List.of(new VentVisual.CurtainSegment(-8, -6, 0.25f, 5, 0.6435f),
                        new VentVisual.CurtainSegment(0, 0, 0.5f, 5, 0.6435f), new VentVisual.CurtainSegment(8, 6, 0.25f, 5, 0.6435f))),
                java.util.List.of());
        VolcanoVisual curtain = new VolcanoVisual(visual.volcano(), visual.tick(), java.util.List.of(rift));
        FriendlyByteBuf curtainBuf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(curtainBuf, new VisualPayload(curtain));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(curtainBuf).data()).equals(curtain), "fissure fountain round trip");
        me.alex4386.typhon.core.visual.BombsState bombs = new me.alex4386.typhon.core.visual.BombsState(
                java.util.List.of(new me.alex4386.typhon.core.visual.BombsState.Air(10, new float[] {1.2f, 2, -1, 1.1f, 3, -1.5f})),
                java.util.List.of(new me.alex4386.typhon.core.visual.BombsState.Launch(x, 70, z, 2, 0.3f, 1500, 1, 60, 0.2f, 1.5f, 8, -3, 1100, 4,
                        0.3f, 0.5f, 1, 0)));
        FriendlyByteBuf bombBuf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(bombBuf, new VisualPayload(bombs));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(bombBuf).data()).equals(bombs), "bomb launch round trip");
        // density currents near a player and a co-PDC plume (protocol 11, products P13d)
        me.alex4386.typhon.core.visual.PdcState pdc = new me.alex4386.typhon.core.visual.PdcState(4, java.util.List.of(
                new me.alex4386.typhon.core.visual.PdcState.Cell(x, z, 70, 2.5f, 30, 12, 4.5f), new me.alex4386.typhon.core.visual.PdcState.Cell(x + 4, z, 70, 0, 0, 8, 1)),
                main.plume() == null ? java.util.List.of() : java.util.List.of(new me.alex4386.typhon.core.visual.PdcState.CoPlume(x + 40.5, 72, z + 0.5, main.plume())));
        FriendlyByteBuf pdcBuf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(pdcBuf, new VisualPayload(pdc));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(pdcBuf).data()).equals(pdc), "density current round trip");
        // the inspect tool's lahar and ice layers and their slots (protocol 12, products P26f)
        me.alex4386.typhon.core.inspect.InspectSample iceSample = new me.alex4386.typhon.core.inspect.InspectSample();
        iceSample.laharDepthM = 1.5;
        iceSample.iceM = 300;
        iceSample.sealPa = 2e5;
        me.alex4386.typhon.core.visual.InspectState iceState = new me.alex4386.typhon.core.visual.InspectState(
                me.alex4386.typhon.core.inspect.InspectLayer.ICE.ordinal(), true, false, x, 70, z, 3, 0, iceSample.slots(), "gametest", 0, java.util.List.of());
        FriendlyByteBuf iceBuf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(iceBuf, new VisualPayload(iceState));
        me.alex4386.typhon.core.visual.InspectState iceBack = (me.alex4386.typhon.core.visual.InspectState) VisualProtocol.decode(
                VisualPayload.CODEC.decode(iceBuf).data());
        helper.assertTrue(iceBack.layer() == me.alex4386.typhon.core.inspect.InspectLayer.ICE.ordinal()
                && iceBack.values().length == me.alex4386.typhon.core.inspect.InspectSample.SLOTS
                && iceBack.values()[me.alex4386.typhon.core.inspect.InspectSample.ICE_M] == 300f
                && iceBack.values()[me.alex4386.typhon.core.inspect.InspectSample.LAHAR_DEPTH] == 1.5f, "inspect lahar and ice round trip");
        // the inspect tool's flank layer and its slots (protocol 13, products P22e)
        me.alex4386.typhon.core.inspect.InspectSample flankSample = new me.alex4386.typhon.core.inspect.InspectSample();
        flankSample.flankF = 1.25;
        flankSample.flankVolumeM3 = 4e7;
        me.alex4386.typhon.core.visual.InspectState flankState = new me.alex4386.typhon.core.visual.InspectState(
                me.alex4386.typhon.core.inspect.InspectLayer.FLANK.ordinal(), true, false, x, 70, z, 3, 0, flankSample.slots(), "gametest", 0,
                java.util.List.of());
        FriendlyByteBuf flankBuf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(flankBuf, new VisualPayload(flankState));
        me.alex4386.typhon.core.visual.InspectState flankBack = (me.alex4386.typhon.core.visual.InspectState) VisualProtocol.decode(
                VisualPayload.CODEC.decode(flankBuf).data());
        me.alex4386.typhon.core.inspect.InspectSample flankGot = new me.alex4386.typhon.core.inspect.InspectSample().slots(flankBack.values(),
                flankBack.x(), flankBack.y(), flankBack.z(), flankBack.kind(), flankBack.probeDepth(), flankBack.volcano(), flankBack.reservoirId());
        helper.assertTrue(VisualProtocol.VERSION == 13 && flankBack.layer() == me.alex4386.typhon.core.inspect.InspectLayer.FLANK.ordinal()
                && flankBack.values()[me.alex4386.typhon.core.inspect.InspectSample.FLANK_F] == 1.25f
                && me.alex4386.typhon.core.inspect.Inspector.line(me.alex4386.typhon.core.inspect.InspectLayer.FLANK, flankGot).startsWith("Flank F 1.25"),
                "inspect flank round trip and its line");

        // the settings command: the time scale is the volcano's own setting, live, and says where it comes from
        helper.assertTrue(volcano.settings.resolve(Settings.SCALE_TIME).inherited(), "inherited until it is set");
        server.getCommands().performPrefixedCommand(source, "typhon settings volcano gametest scale.time 0.05");
        helper.assertTrue(volcano.secondsPerTick() == 0.05, "the command sets scale.time on the volcano");
        Resolved time = volcano.settings.resolve(Settings.SCALE_TIME);
        helper.assertTrue(time.source() == SettingsLayer.Level.VOLCANO && !time.inherited()
                && time.describe().contains("set on this volcano"), "and reports the source: " + time.describe());
        server.getCommands().performPrefixedCommand(source, "typhon settings world speed.succession 20");
        helper.assertTrue(volcano.settings.get(Settings.SPEED_SUCCESSION) == 20
                && volcano.settings.resolve(Settings.SPEED_SUCCESSION).source() == SettingsLayer.Level.WORLD,
                "a world setting reaches its volcanoes live");
        server.getCommands().performPrefixedCommand(source, "typhon settings volcano gametest world.biomeChanges 1");
        helper.assertTrue(!volcano.settings.enabled(Settings.WORLD_BIOME_CHANGES), "a world-scoped setting is refused on a volcano");

        // The world save: written by the server's save hook, read back by a runtime that knows nothing
        // but the folder, as the Paper plugin would after the world was copied to it.
        long uid = volcano.core.uid();
        double radius = volcano.conduit().radiusM;
        TyphonMod.save(true);
        Path file = world.saveDirectory().resolve("typhon").resolve("volcanoes").resolve("gametest").resolve("volcano.json");
        in.runtime().store.volcanoes().names(); // waits for the writer
        helper.assertTrue(Files.isRegularFile(file), "volcano.json is in the dimension's typhon folder: " + file);
        TyphonMod.reopen(level);
        FabricVolcano loaded = TyphonMod.volcanoes.get("gametest");
        helper.assertTrue(loaded != null && loaded != volcano && loaded.x == x && loaded.y == y && loaded.z == z
                && loaded.core.uid() == uid, "saved and loaded");
        helper.assertTrue(loaded.settings.pins().equals(volcano.settings.pins()) && !loaded.settings.pins().isEmpty()
                && loaded.secondsPerTick() == 0.05, "its pinned scale and its settings survive the save");
        helper.assertTrue(loaded.settings.get(Settings.SPEED_SUCCESSION) == 20, "and so do the world's");
        helper.assertTrue(loaded.erupting() && loaded.conduit().radiusM == radius
                && loaded.magma().equals(volcano.magma())
                && loaded.core.plumbing.site().supply.equals(volcano.core.plumbing.site().supply)
                && loaded.core.mode() == volcano.core.mode()
                && loaded.core.ventMagma("main").equals(volcano.core.ventMagma("main")), "state survives the save");
        server.getCommands().performPrefixedCommand(source, "typhon settings world speed.succession inherit");
        helper.assertTrue(loaded.settings.get(Settings.SPEED_SUCCESSION) == 10, "-1 follows the parent again");

        server.getCommands().performPrefixedCommand(source, "volcano gametest stop");
        helper.assertTrue(loaded.conduit() == null && !loaded.erupting(), "stop closes the conduit");
        server.getCommands().performPrefixedCommand(source, "volcano gametest delete");
        TyphonMod.save(true);
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("gametest")
                && !TyphonMod.dimension(level).runtime().store.volcanoes().names().contains("gametest"), "deleted, with its folder");
        helper.succeed();
    }

    /**
     * A vent's shape, fissure length and angle are set on Fabric as on Paper: in the core's vent record, along which the
     * core lays a fissure's conduit (products P10). The main vent stays a crater.
     */
    @GameTest
    public void aVentsFissureLineIsSetInTheCoreRecord(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("ventlinetest"); // by a failed run
        if (left != null) TyphonMod.remove(left);
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create ventlinetest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("ventlinetest");
        helper.assertTrue(volcano != null, "the command creates the volcano");
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest vent add rift fissure 30" + at(helper));
        me.alex4386.typhon.core.world.WorldVolcano.Vent rift = volcano.core.vent("rift");
        helper.assertTrue(rift != null && rift.shape().equals("fissure") && rift.length() == 10, "a fissure of the default length: " + rift);
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest vent rift set vent.fissure.length 200");
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest vent rift set vent.fissure.angle 45");
        rift = volcano.core.vent("rift");
        helper.assertTrue(rift.length() == 200, "the length is set in the record: " + rift);
        helper.assertTrue(Math.abs(Math.toDegrees(rift.angleRad()) - 45) < 1e-9, "the angle is set in the record: " + rift);
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest vent rift set vent.shape crater");
        helper.assertTrue(volcano.core.vent("rift").shape().equals("crater"), "the shape is set in the record");
        String main = volcano.core.mainVent().name();
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest vent " + main + " set vent.shape fissure");
        helper.assertTrue(volcano.core.mainVent().shape().equals("crater"), "the main vent stays a crater");
        server.getCommands().performPrefixedCommand(source, "volcano ventlinetest delete");
        helper.succeed();
    }

    /** Where a test's command acts: the test's origin, as the console gives it ({@code at <x> <y> <z> <world>}). */
    private static String at(GameTestHelper helper) {
        BlockPos p = helper.absolutePos(BlockPos.ZERO);
        return " at " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + helper.getLevel().dimension().identifier();
    }

    /** Ticks of a dimension as the server runs them: the simulation, then its reads and writes of the level. */
    private static void pump(TyphonMod.Dimension in, int ticks) {
        for (int i = 0; i < ticks; i++) {
            in.runtime().tick(1);
            in.runtime().serveAll();
        }
    }

    /**
     * {@link #pump} a tick at a time until {@code done}, or until {@code millis} of wall time passed:
     * for work that is budgeted over ticks, or solved on a worker. Whether it was done.
     */
    private static boolean pumpUntil(TyphonMod.Dimension in, java.util.function.BooleanSupplier done, long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) return false;
            pump(in, 1);
            Thread.onSpinWait();
        }
        return true;
    }

    /**
     * A splash of basalt on a real level: shown as lava, held still by the mixins, frozen to rock.
     * It is kept in the world's store: it survives the dimension closing, and reconciles with the blocks.
     */
    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: its lava, its stored cells and the heat they leave outlive
    // it, and it closes and reopens the dimension.
    @GameTest(dimension = "typhon-test:lava")
    public void lavaIsPlacedHeldAndFreezes(GameTestHelper helper) throws IOException {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("lavatest"); // by a failed run
        if (left != null) {
            left.lava().freezeAll(left.in.world());
            TyphonMod.remove(left);
        }
        // the flat test world has one block under its sea level: too thin to derive the underground scale from
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create lavatest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("lavatest");
        volcano.enabled(false); // only the lava is under test
        FabricWorld world = new FabricWorld(level);
        int x = volcano.x, y = volcano.y, z = volcano.z;
        int rockBefore = count(world, x, y, z, BlockKind.BASALT);

        // three blocks' worth on the vent: the column is read, and the lava stands on it
        volcano.lava().add(x, z, volcano.scale().blocksToCubicMetres(3), new Magma(50, 1150, 0, 0));
        // read the column, flow, write: each within the budget of its tick
        for (int i = 0; i < 200 && world.kind(x, y + 1, z) != BlockKind.LAVA && world.kind(x, y + 1, z) != BlockKind.MOLTEN_CRUST; i++)
            pump(volcano.in, 1);
        BlockKind shown = world.kind(x, y + 1, z);
        helper.assertTrue(shown == BlockKind.LAVA || shown == BlockKind.MOLTEN_CRUST, "lava stands on the vent, it is " + shown);
        helper.assertTrue(TyphonMod.holdsLava(level, new BlockPos(x, y + 1, z)), "the field holds its lava");
        helper.assertTrue(!TyphonMod.holdsLava(level, new BlockPos(x + 40, y + 1, z)), "and no other");

        helper.assertTrue(!TyphonMod.holdsLava(level, new BlockPos(x, y - 20, z)), "nor lava of a cave under its own");

        // The columns around the vent are read when the world is served, a tick after the lava asked for
        // them: it spreads over them in the ticks that follow.
        for (int i = 0; i < 200 && volcano.lava().stats().cells() < 3; i++) pump(volcano.in, 1);
        pump(volcano.in, 2);
        helper.assertTrue(volcano.lava().stats().cells() >= 3, "the lava spreads from the vent: " + volcano.lava().stats());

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

        // The lava is in the world save: after a restart (here: the dimension closed and opened again)
        // the field holds the same lava, and a block that was removed meanwhile is not put back.
        helper.assertTrue(TyphonMod.holdsLava(level, front), "the edge block is the field's");
        LavaField.Stats saved = volcano.lava().stats();
        TyphonMod.close(level);
        helper.assertTrue(!TyphonMod.holdsLava(level, front), "closed: nothing is held");
        TyphonMod.drainStore(); // closing does not wait for the store's writer; the files are looked at here
        helper.assertTrue(Files.isDirectory(world.saveDirectory().resolve("typhon").resolve("regions").resolve("lava.cells")),
                "the cells are in region files");
        level.setBlock(front, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS
                | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE); // an edit while the mod was away
        TyphonMod.Dimension reopened = TyphonMod.dimension(level);
        FabricVolcano restored = TyphonMod.volcanoes.get("lavatest");
        helper.assertTrue(restored != null && restored != volcano && restored.core.uid() == volcano.core.uid(), "the volcano is back");
        pump(reopened, 2); // takes up the stored cells of loaded sections, and publishes what is held
        LavaField.Stats resumed = restored.lava().stats();
        helper.assertTrue(reopened.runtime().lava.cellsDropped == 1 && reopened.runtime().lava.orphansDropped == 0,
                "the block world wins: one cell dropped, " + reopened.runtime().lava.cellsDropped);
        helper.assertTrue(!TyphonMod.holdsLava(level, front) && level.getBlockState(front).isAir(), "the removed block stays removed");
        int heldAgain = 0;
        for (BlockPos pos : held) if (TyphonMod.holdsLava(level, pos)) heldAgain++;
        StringBuilder seen = new StringBuilder();
        for (BlockPos pos : held) seen.append(' ').append(level.getBlockState(pos).getBlock()).append(reopened.runtime().lava.holds(pos.getX(), pos.getY(), pos.getZ()) ? "+" : "-");
        helper.assertTrue(heldAgain == held.size() - 1, "the rest is held again: " + heldAgain + " of " + held.size() + ":" + seen + ", " + resumed
                + " after " + saved + ", clock " + reopened.runtime().clockS());
        helper.assertTrue(resumed.cells() >= 1 && resumed.droppedM3() > 0
                && Math.abs(resumed.eruptedM3() - saved.eruptedM3()) < 1e-6 * saved.eruptedM3(),
                "the field goes on where it was: " + resumed + " after " + saved);
        volcano = restored;

        pump(volcano.in, (int) (5 * TyphonMod.PERIOD_TICKS));
        LavaField.Stats flowing = volcano.lava().stats();
        helper.assertTrue(flowing.cells() > 1, "the lava spreads, over " + flowing.cells() + " columns");
        helper.assertTrue(Math.abs(flowing.eruptedM3() - flowing.pendingM3() - flowing.fieldM3() - flowing.solidifiedM3()
                - flowing.droppedM3()) < 1e-6 * flowing.eruptedM3(), "volume is conserved: " + flowing);
        VolcanoVisual visual = volcano.in.runtime().feed.state(volcano.core, volcano.x, volcano.z, server.getTickCount());
        helper.assertTrue(!visual.vents().get(0).lava().isEmpty(), "the raw field is in the visual state");
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        VisualPayload.CODEC.encode(buf, new VisualPayload(visual));
        helper.assertTrue(VisualProtocol.decode(VisualPayload.CODEC.decode(buf).data()).equals(visual), "payload round trip");

        // deleting the volcano freezes what is molten: rock by real volume, no lava left behind. The rock
        // is written a budget's worth each tick, so the volcano is kept until it is; deleted then.
        LavaField field = volcano.lava();
        server.getCommands().performPrefixedCommand(source, "volcano lavatest delete");
        helper.assertTrue(field.stats().cells() == 0, "the delete froze every cell: " + field.stats());
        for (int i = 0; i < 400 && (field.stats().waitingCells() > 0 || volcano.in.runtime().writes.pending() > 0); i++) pump(volcano.in, 1);
        server.getCommands().performPrefixedCommand(source, "volcano lavatest delete");
        LavaField.Stats frozen = field.stats();
        helper.assertTrue(frozen.cells() == 0 && frozen.waitingCells() == 0, "nothing is molten or waiting: " + frozen);
        helper.assertTrue(Math.abs(frozen.eruptedM3() - frozen.solidifiedM3() - frozen.droppedM3()) < 1e-6 * frozen.eruptedM3()
                && Math.abs(frozen.solidifiedM3() - volcano.scale().blocksToCubicMetres(frozen.placedBlocks()) - frozen.residualM3())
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

    /**
     * A fountaining fissure's clots coalesce into lava along its segments (products P10): the share that piles up
     * faster than it freezes through flows from each segment's columns, by each one's share of the flow. The
     * fountain is thrown whole (P10a), so this is the lava a fissure feeds. The segments are put on a manual
     * conduit here (by reflection: the core lays them out from a dike or a fissure vent's record).
     */
    // In a dimension of its own (a copy of the test world's flat overworld, added in the gametest data's
    // flat_all_dimensions preset): what the fountain leaves outlives the test. Its tephra is still being
    // booked over the next thousands of ticks (bombs reach about 2 km), its ash is in the air, and its
    // magma stays in the world's cells, where the nearest volcano takes it as its own, however far away.
    @GameTest(dimension = "typhon-test:fissure")
    public void aFissureFeedsLavaAtEachSegment(GameTestHelper helper) throws ReflectiveOperationException {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("fissuretest"); // by a failed run
        if (left != null) {
            left.lava().freezeAll(left.in.world());
            TyphonMod.remove(left);
        }
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create fissuretest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("fissuretest");
        int x = volcano.x, y = volcano.y, z = volcano.z;
        try {
            server.getCommands().performPrefixedCommand(source, "volcano fissuretest start");
            me.alex4386.typhon.core.plumbing.ConduitState c = volcano.conduit();
            helper.assertTrue(c != null, "start opens a conduit");
            var make = me.alex4386.typhon.core.plumbing.Segment.class.getDeclaredConstructor(double.class, double.class, double.class, double.class, double.class);
            make.setAccessible(true);
            var field = me.alex4386.typhon.core.plumbing.ConduitState.class.getDeclaredField("segments");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.List<me.alex4386.typhon.core.plumbing.Segment> segments = (java.util.List<me.alex4386.typhon.core.plumbing.Segment>) field.get(c);
            double block = volcano.scale().horizontalMetresPerBlock();
            segments.add(make.newInstance(x + 5.5, z + 0.5, block, 20.0, 1.0));
            segments.add(make.newInstance(x - 4.5, z + 0.5, block, 20.0, 2.0));
            var columns = c.sources(block);
            helper.assertTrue(columns.size() == 2 && Math.abs(columns.get(0).share() - 1.0 / 9) < 1e-9 && Math.abs(columns.get(1).share() - 8.0 / 9) < 1e-9,
                    "one column a segment, the flow split as width cubed: " + columns);

            // the launcher works out the fountain's landing pattern and its pile-up table within its budget, then pours
            // what coalesces as the fountain throws it
            me.alex4386.typhon.core.products.BombField bombs = volcano.in.runtime().products.bombs();
            BlockPos east = new BlockPos(x + 5, y + 1, z), west = new BlockPos(x - 5, y + 1, z);
            long end = System.nanoTime() + 240_000_000_000L;
            while (!(TyphonMod.holdsLava(level, east) && TyphonMod.holdsLava(level, west)) && System.nanoTime() < end) {
                volcano.in.runtime().tick(TyphonMod.PERIOD_TICKS);
                volcano.step(TyphonMod.PERIOD_TICKS);
                volcano.stepLava(TyphonMod.PERIOD_TICKS);
                pump(volcano.in, 2);
            }
            helper.assertTrue(volcano.erupting(), "it erupts");
            helper.assertTrue(bombs.launchedKg > 0 && bombs.splashedKg > 0, "the fountain's clots coalesced: " + bombs.splashedKg + " of "
                    + bombs.launchedKg + " kg thrown, " + bombs.weldedKg + " kg welded");
            helper.assertTrue(TyphonMod.holdsLava(level, east) && TyphonMod.holdsLava(level, west),
                    "lava comes out at both segments: " + volcano.lava().stats());
        } catch (RuntimeException e) {
            // a failed run must not leave its eruption to the tests that run beside it: its bombs and fountain reach them
            server.getCommands().performPrefixedCommand(source, "volcano fissuretest stop");
            volcano.lava().freezeAll(volcano.in.world());
            TyphonMod.remove(volcano);
            throw e;
        }

        server.getCommands().performPrefixedCommand(source, "volcano fissuretest stop");
        volcano.lava().freezeAll(volcano.in.world());
        // the rock is written a budget's worth each tick: the volcano is kept until it is
        LavaField frozen = volcano.lava();
        for (int i = 0; i < 400 && (frozen.stats().waitingCells() > 0 || volcano.in.runtime().writes.pending() > 0); i++) pump(volcano.in, 1);
        server.getCommands().performPrefixedCommand(source, "volcano fissuretest delete");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("fissuretest"), "deleted: " + frozen.stats());
        helper.succeed();
    }

    /** The subsurface step: bulk reads and climate as the engines get them, the new ground kinds, heat under a volcano, the debug reports. */
    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: the heat it puts in the ground outlives its volcano, with
    // the groundwater patch and the gas it brings.
    @GameTest(dimension = "typhon-test:heat")
    public void theGroundIsReadInBulkAndHeated(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(origin)).withSuppressedOutput();
        FabricWorld world = new FabricWorld(level);

        // the kinds the fields tell apart, in a row over the test's place
        Object[][] row = {
                {Blocks.STONE, BlockKind.ROCK}, {Blocks.DEEPSLATE, BlockKind.DENSE_ROCK}, {Blocks.SANDSTONE, BlockKind.SEDIMENT},
                {Blocks.DIRT, BlockKind.SOIL}, {Blocks.SAND, BlockKind.SAND}, {Blocks.GRAVEL, BlockKind.GRAVEL},
                {Blocks.CLAY, BlockKind.CLAY}, {Blocks.PACKED_ICE, BlockKind.ICE}, {Blocks.SNOW_BLOCK, BlockKind.SNOW},
                {Blocks.BASALT, BlockKind.BASALT}, {Blocks.COBBLESTONE, BlockKind.ROCK},
        };
        BlockPos start = origin.offset(8, 6, 8); // away from the column the volcano below stands on
        for (int i = 0; i < row.length; i++) {
            // sand and gravel would fall: each block stands on a stone one
            level.setBlockAndUpdate(start.offset(i, 0, 0), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(start.offset(i, 1, 0), ((net.minecraft.world.level.block.Block) row[i][0]).defaultBlockState());
        }
        for (int i = 0; i < row.length; i++) {
            BlockPos at = start.offset(i, 1, 0);
            BlockKind kind = world.kind(at.getX(), at.getY(), at.getZ());
            helper.assertTrue(kind == row[i][1], row[i][0] + " is " + kind + ", not " + row[i][1]);
            HostWorld.ground(kind); // every kind a host answers is in the core's switches
        }

        // a bulk read is what the per-block read says, for every section of the columns around
        byte[] kinds = new byte[4096];
        BlockKind[] all = BlockKind.values();
        int sections = 0;
        for (int sx = (origin.getX() >> 4) - 1; sx <= (origin.getX() >> 4) + 1; sx++) {
            for (int sz = (origin.getZ() >> 4) - 1; sz <= (origin.getZ() >> 4) + 1; sz++) {
                for (int sy = world.minY() >> 4; sy <= (start.getY() + 16) >> 4; sy++) {
                    if (!world.readSection(sx, sy, sz, kinds)) continue;
                    sections++;
                    for (int i = 0; i < 4096; i++) {
                        int x = (sx << 4) + (i & 15), y = (sy << 4) + (i >> 8), z = (sz << 4) + (i >> 4 & 15);
                        if (y < world.minY() || y >= world.maxY()) continue;
                        BlockKind single = world.kind(x, y, z);
                        if (all[kinds[i]] != single)
                            helper.assertTrue(false, "bulk read " + all[kinds[i]] + " at " + x + " " + y + " " + z + ", the block is " + single);
                    }
                }
            }
        }
        helper.assertTrue(sections >= 2, "sections were read: " + sections);
        helper.assertTrue(!world.readSection(origin.getX() >> 4, (world.minY() >> 4) - 2, origin.getZ() >> 4, kinds), "nothing under the world");
        helper.assertTrue(!world.readSection((origin.getX() >> 4) + 4000, start.getY() >> 4, origin.getZ() >> 4, kinds),
                "an unloaded chunk is not loaded to answer");
        int osx = origin.getX() >> 4, osy = start.getY() >> 4, osz = origin.getZ() >> 4;
        long begin = System.nanoTime();
        for (int i = 0; i < 2000; i++) world.readSection(osx, osy, osz, kinds);
        System.out.println("[Typhon gametest] readSection: " + (System.nanoTime() - begin) / 2000 + " ns per section");

        float[] climate = new float[2];
        helper.assertTrue(world.climate(origin.getX(), origin.getZ(), climate), "the climate of a loaded chunk is known");
        helper.assertTrue(climate[0] > -40 && climate[0] < 60 && climate[1] >= 0 && climate[1] <= 1,
                "a temperature in °C and a downfall: " + climate[0] + ", " + climate[1]);
        helper.assertTrue(!world.climate(origin.getX() + 64000, origin.getZ(), climate), "not of an unloaded one");

        // heat under a volcano: asked for by the field, read by the server tick's service, booked to the joule
        FabricVolcano left = TyphonMod.volcanoes.get("heattest"); // by a failed run
        if (left != null) TyphonMod.remove(left);
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create heattest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("heattest");
        helper.assertTrue(volcano != null, "created");
        volcano.enabled(false);
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        int x = volcano.x, y = volcano.y, z = volcano.z;
        // ground of its own under the vent: the test world's is one block thick, and a heat cell is rock
        // only where most of its 4 × 1 × 4 blocks are
        int deep = y - 2;
        long sectionKey = me.alex4386.typhon.core.platform.Keys.sectionOf(x, deep, z);
        long read = runtime.service.sectionsRead;
        int x0 = (x & ~3) - 4, z0 = (z & ~3) - 4;
        for (int dx = 0; dx < 12; dx++)
            for (int dz = 0; dz < 12; dz++)
                for (int dy = 0; dy <= 3; dy++) level.setBlockAndUpdate(new BlockPos(x0 + dx, y - dy, z0 + dz), Blocks.STONE.defaultBlockState());
        // The surface is seen first, as it is wherever a section was allocated before: until then it is an estimate.
        // Lava of another test may have warmed this ground already: that section knew it as air under one block
        // and has been told to read again. Reads are served within the tick budget, in the order asked: ticks pass
        runtime.service.requestSurface(x >> 4, z >> 4);
        for (int i = 0; i < 1000 && !(runtime.surface.observed(x, z) && runtime.surface.climateKnown(x, z)
                && (runtime.heat.section(sectionKey) == null || runtime.heat.section(sectionKey).materialVerified())); i++) {
            runtime.tick(1);
            runtime.serveAll();
        }
        helper.assertTrue(runtime.surface.observed(x, z), "the surface of a loaded chunk is observed");
        helper.assertTrue(runtime.heat.section(sectionKey) == null || runtime.heat.section(sectionKey).materialVerified(),
                "a changed section is read again");
        double background = runtime.heat.backgroundC(x, deep, z);
        double rejected = runtime.heat.budget.rejectedJ;
        runtime.heat.addJ(x, deep, z, 5e12);
        helper.assertTrue(runtime.heat.budget.rejectedJ == rejected && runtime.heat.section(sectionKey) != null,
                "the ground took the heat: rejected " + (runtime.heat.budget.rejectedJ - rejected) + " J at " + x + " " + deep + " " + z
                        + ", surface " + runtime.surface.topY(x, z, -9999) + ", world from " + world.minY());
        for (int i = 0; i < 1000 && !runtime.heat.section(sectionKey).materialVerified(); i++) {
            runtime.tick(1);
            runtime.serveAll();
        }
        helper.assertTrue(runtime.service.sectionsRead > read, "the field's sections were read in bulk");
        helper.assertTrue(runtime.surface.observed(x, z) && runtime.surface.climateKnown(x, z), "surface and climate of the chunk are known");
        helper.assertTrue(runtime.surface.topY(x, z, 0) == y, "the surface is where the vent stands: " + runtime.surface.topY(x, z, 0) + " against " + y);
        me.alex4386.typhon.core.heat.HeatSection section = runtime.heat.section(sectionKey);
        helper.assertTrue(section != null && section.materialVerified(), "the section has its materials from the world");
        helper.assertTrue(runtime.heat.temperatureC(x, deep, z) > background + 1, "the ground under the vent is warm: "
                + runtime.heat.temperatureC(x, deep, z) + " °C against " + background);
        me.alex4386.typhon.core.heat.HeatBudget budget = runtime.heat.budget;
        helper.assertTrue(Math.abs(runtime.heat.energyJ() - budget.expectedJ()) < 1e-6 * budget.sourceJ, "every joule is booked: holds "
                + runtime.heat.energyJ() + ", booked " + budget.expectedJ());
        helper.assertTrue(runtime.diagnostics.cell(x, deep, z).stream().anyMatch(line -> line.contains("heat cell")), "the cell report");
        helper.assertTrue(runtime.diagnostics.engines().stream().anyMatch(line -> line.startsWith("heat ")), "the engines report");
        server.getCommands().performPrefixedCommand(source, "typhon debug engines");
        server.getCommands().performPrefixedCommand(source, "typhon debug cell");
        server.getCommands().performPrefixedCommand(source, "typhon debug cell at " + x + " " + y + " " + z);

        // groundwater and gas: a patch over the heat, fed by the cave observer's reads; simulated only
        // the patch is claimed and derived within the groundwater's budget, a part each tick: waited for in wall time.
        // (In the shared overworld another test's patch was often there already.)
        pumpUntil(volcano.in, () -> runtime.water.patchCount() > 0, 20_000);
        helper.assertTrue(runtime.water.patchCount() > 0, "the heat brought a groundwater patch");
        // the walk may be over already: it began when the heat brought the patch
        runtime.gas.injectSurface(x, z, me.alex4386.typhon.core.gas.GasSpecies.CO2, 5000, volcano.core.uid());
        // the patch is derived and the floor read a budget's worth each tick
        for (int i = 0; i < 40; i++) {
            runtime.tick(1);
            runtime.serveAll();
        }
        // the cave observer's reads are served within the world's budget, which the other tests' engines share: waited for in wall time
        pumpUntil(volcano.in, () -> runtime.caves.observed > 0
                && runtime.water.flags(x, z) != me.alex4386.typhon.core.water.WaterPatch.ASSUMED, 20_000);
        helper.assertTrue(runtime.caves.asked > 0 && runtime.caves.observed > 0, "the cave observer walks the sections under the patch: asked "
                + runtime.caves.asked + ", seen " + runtime.caves.observed);
        double table = runtime.fields.waterTableDepthM(x, z);
        helper.assertTrue(table >= 0 && table < 1e5, "the water table has a depth here: " + table + " m");
        helper.assertTrue(runtime.water.flags(x, z) != me.alex4386.typhon.core.water.WaterPatch.ASSUMED, "the floor over the vent was seen");
        double[] balance = runtime.water.balanceKg();
        helper.assertTrue(Math.abs(balance[0] - balance[1]) <= 1e-9 * Math.max(1, balance[2]), "every kilogram of groundwater is booked: holds "
                + balance[0] + ", booked " + balance[1] + " of " + balance[2] + " moved" + budgetOf(runtime.water.totalBudget()) + ", patches " + runtime.water.patchCount());
        double ppm = runtime.fields.ppm(me.alex4386.typhon.core.gas.GasSpecies.CO2, x, y + 1, z);
        helper.assertTrue(ppm > 0, "CO2 lies on the ground at the vent: " + ppm + " ppm");
        // rounding grows with what passed through, as in the core's gas test: other tests' volcanoes outgas into the same field
        me.alex4386.typhon.core.gas.GasBudget gasBooked = runtime.gas.totalBudget();
        int co2 = me.alex4386.typhon.core.gas.GasSpecies.CO2.ordinal();
        double co2In = gasBooked.injectedSubsurfaceKg[co2] + gasBooked.injectedSurfaceKg[co2] + Math.abs(gasBooked.convertedKg[co2]);
        double co2Held = runtime.gas.heldKg(me.alex4386.typhon.core.gas.GasSpecies.CO2);
        double co2Booked = gasBooked.expectedHeldKg(me.alex4386.typhon.core.gas.GasSpecies.CO2);
        helper.assertTrue(Math.abs(co2Held - co2Booked) <= 1e-9 * Math.max(1, co2In), "and every kilogram of it is booked: holds "
                + co2Held + ", booked " + co2Booked + " of " + co2In + " put in");
        for (String prefix : new String[] {"water budget", "gas budget", "caves:"})
            helper.assertTrue(runtime.diagnostics.engines().stream().anyMatch(line -> line.startsWith(prefix)), "the engines report has " + prefix);
        helper.assertTrue(runtime.diagnostics.cell(x, deep, z).stream().anyMatch(line -> line.contains("water: head")), "the cell report has the water");
        me.alex4386.typhon.core.inspect.InspectSample sample = runtime.inspect.sample(x, y, z);
        for (me.alex4386.typhon.core.inspect.InspectLayer layer : me.alex4386.typhon.core.inspect.InspectLayer.values())
            helper.assertTrue(runtime.inspect.line(layer, x, y, z).equals(me.alex4386.typhon.core.inspect.Inspector.line(layer, sample)),
                    "the inspect line is the fields': " + runtime.inspect.line(layer, x, y, z));
        // the toggle needs a player: from the test's command source it says so and changes nothing
        server.getCommands().performPrefixedCommand(source, "typhon inspect layer water");
        helper.assertTrue(runtime.inspect.sessions() == 0, "no session without a player");

        server.getCommands().performPrefixedCommand(source, "volcano heattest delete");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("heattest"), "deleted");
        helper.assertTrue(runtime.heat.section(sectionKey) != null, "the warm ground outlives its volcano");
        for (int i = 0; i < row.length; i++) {
            level.setBlockAndUpdate(start.offset(i, 1, 0), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(start.offset(i, 0, 0), Blocks.AIR.defaultBlockState());
        }
        helper.succeed();
    }

    /**
     * Magma under rock on a real level: drawn as lava that vanilla neither moves nor lets burn, a
     * pressurised body that flows into a hole dug beside it, and a world that still holds it after
     * a restart, with what the magma and the players did meanwhile.
     */
    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: its magma is in the world's cells, it closes and reopens
    // the dimension, and it leaves effects.breach set for the world.
    @GameTest(dimension = "typhon-test:magma")
    public void magmaIsDrawnHeldBreachesAndSurvivesAReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(origin)).withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("magmatest"); // by a failed run
        if (left != null) TyphonMod.remove(left);
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create magmatest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("magmatest");
        helper.assertTrue(volcano != null, "created");
        TyphonMod.Dimension in = volcano.in;
        me.alex4386.typhon.core.world.WorldRuntime runtime = in.runtime();
        me.alex4386.typhon.core.field.CellGrid grid = volcano.core.domain().grid;
        int size = 1 << grid.shift;
        helper.assertTrue(size == 4, "cells of 4 x 4 blocks at the default scale: " + size);

        // The test world's ground is a few blocks thick: the magma gets rock of its own, a block of stone
        // over the plot, with the body in its middle. Cells are aligned to the grid.
        int x0 = origin.getX() & -size, z0 = origin.getZ() & -size, y0 = volcano.y + 6;
        int bx = x0 + 8, bz = z0 + 8, by = y0 + 4; // the body: 8 x 4 x 8 blocks from here
        for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x0 + 23, y0 + 11, z0 + 23))
            level.setBlock(pos, Blocks.STONE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        level.setBlock(new BlockPos(bx + 1, by + 1, bz + 1), Blocks.IRON_ORE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        for (int cx = x0 >> 4; cx <= x0 + 23 >> 4; cx++) for (int cz = z0 >> 4; cz <= z0 + 23 >> 4; cz++) runtime.service.requestSurface(cx, cz);
        runtime.settings.set(Settings.EFFECTS_BREACH, 0); // first what stays where it is
        // until the surface is read the plot is the estimate's air, and a cell of air takes no magma: the read is served
        // by the world service within its budget, waited for in wall time
        me.alex4386.typhon.core.field.SurfaceModel surface = runtime.surface;
        pumpUntil(in, () -> {
            for (int x = bx; x < bx + 8; x += size)
                for (int z = bz; z < bz + 8; z += size) if (surface.topY(x, z, Integer.MIN_VALUE) < y0 + 11) return false;
            return true;
        }, 20_000);
        pump(in, 2);

        Magma basalt = new Magma(50, 1200, 0.5, 0);
        for (int y = by; y < by + 4; y++)
            for (int z = bz; z < bz + 8; z += size)
                for (int x = bx; x < bx + 8; x += size) runtime.plumbing.cells.intrude(x, y, z, grid.volumeM3(y), basalt, y);
        // drawn within the world's block budget, which the other tests' engines share: waited for in wall time, not in ticks
        java.util.function.IntSupplier lavaInBody = () -> {
            int n = 0;
            for (BlockPos pos : BlockPos.betweenClosed(bx, by, bz, bx + 7, by + 3, bz + 7)) if (level.getBlockState(pos).is(Blocks.LAVA)) n++;
            return n;
        };
        pumpUntil(in, () -> lavaInBody.getAsInt() == 256, 20_000);
        int lava = lavaInBody.getAsInt();
        // the cells are labelled into a body within the budget, over as many ticks as that takes (a
        // labelling begun while the body was still drawn sees part of it). The volcano may hold other
        // bodies (magma the other tests' heat made is its, as the nearest volcano's): this one is at the plot
        int cx = bx + 4, cz = bz + 4;
        java.util.function.Supplier<me.alex4386.typhon.core.plumbing.Reservoir> ours = () -> {
            for (me.alex4386.typhon.core.plumbing.Reservoir r : volcano.core.plumbing.reservoirs())
                if (Math.abs(r.centreX - cx) <= 8 && Math.abs(r.centreZ - cz) <= 8) return r;
            return null;
        };
        pumpUntil(in, () -> ours.get() != null && ours.get().cells() == 16, 20_000);
        pump(in, 2);
        helper.assertTrue(lava == 256, "the body is drawn as lava, the ore in it too: " + lava + " of 256 blocks; magma "
                + runtime.plumbing.cells.volumeM3() + " m3, " + runtime.express.stats() + ", open " + runtime.express.openSections()
                + " of " + runtime.express.trackedSections());
        helper.assertTrue(level.getBlockState(new BlockPos(bx + 1, by + 1, bz + 1)).is(Blocks.LAVA), "ore melts with its rock");
        helper.assertTrue(ours.get() != null && ours.get().cells() == 16, "the cells are one reservoir: " + volcano.core.plumbing.reservoirs().stream()
                .map(r -> "#" + r.id + " " + r.cells() + " cells at " + r.centreX + " " + r.centreM + " " + r.centreZ).toList()
                + ", the body's centre at " + cx + " " + cz);
        int outside = 0, held = 0;
        for (BlockPos pos : BlockPos.betweenClosed(x0 - 1, y0 - 1, z0 - 1, x0 + 24, y0 + 12, z0 + 24)) {
            boolean body = pos.getX() >= bx && pos.getX() < bx + 8 && pos.getY() >= by && pos.getY() < by + 4 && pos.getZ() >= bz && pos.getZ() < bz + 8;
            boolean isLava = level.getBlockState(pos).is(Blocks.LAVA);
            if (isLava && !body) outside++;
            if (TyphonMod.holdsLava(level, pos)) {
                held++;
                helper.assertTrue(isLava, "only lava is held: " + pos + " is " + level.getBlockState(pos));
            }
        }
        helper.assertTrue(outside == 0 && held == 256, "exactly the body is lava, and all of it is held: " + outside + " outside, " + held + " held");

        // A hole beside the body, with wood in it. Vanilla's fluid tick is run on every block of the body,
        // and its random tick (the fire) many times: nothing flows and nothing burns.
        BlockPos hole = new BlockPos(bx + 8, by + 1, bz + 4), wood = hole.east(), face = hole.west();
        level.setBlock(hole, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        level.setBlock(hole.above(), Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        level.setBlock(wood, Blocks.OAK_PLANKS.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        pump(in, 6);
        helper.assertTrue(level.getBlockState(face).is(Blocks.LAVA) && TyphonMod.holdsLava(level, face), "lava beside the hole");
        for (BlockPos pos : BlockPos.betweenClosed(bx, by, bz, bx + 7, by + 3, bz + 7)) {
            if (!level.getBlockState(pos).is(Blocks.LAVA)) continue;
            level.getFluidState(pos).tick(level, pos, level.getBlockState(pos));
        }
        for (int i = 0; i < 400; i++) level.getFluidState(face).randomTick(level, face, level.getRandom());
        pump(in, 4);
        helper.assertTrue(level.getBlockState(hole).isAir() && level.getBlockState(hole.above()).isAir(), "chamber lava ran into the hole: "
                + level.getBlockState(hole));
        helper.assertTrue(level.getBlockState(wood).is(Blocks.OAK_PLANKS), "the wood is " + level.getBlockState(wood));
        for (BlockPos pos : BlockPos.betweenClosed(x0 - 1, y0 - 1, z0 - 1, x0 + 24, y0 + 13, z0 + 24)) {
            helper.assertTrue(!level.getBlockState(pos).is(net.minecraft.tags.BlockTags.FIRE), "chamber lava lit a fire at " + pos);
            net.minecraft.world.level.material.FluidState fluid = level.getFluidState(pos);
            helper.assertTrue(!fluid.is(net.minecraft.tags.FluidTags.LAVA) || fluid.isSource(), "vanilla lava ran to " + pos);
        }
        // the same random tick on lava that is nobody's does light the wood beside it: the test would see a fire
        level.setBlock(wood, Blocks.STONE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);

        // The body under pressure, and the hole dug again: the magma comes out into it, and the body gives what it takes.
        int reservoir = ours.get().id;
        helper.assertTrue(volcano.core.plumbing.holdPressure(reservoir, 5e6), "the body is held at 5 MPa");
        runtime.settings.set(Settings.EFFECTS_BREACH, 1);
        level.setBlock(hole, Blocks.STONE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        level.setBlock(hole.above(), Blocks.STONE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        pump(in, 4);
        level.setBlock(hole, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS); // a player digs
        pumpUntil(in, () -> level.getBlockState(hole).is(Blocks.LAVA), 20_000);
        pump(in, 2);
        double[] feed = new double[8];
        boolean fed = volcano.core.plumbing.feedState(me.alex4386.typhon.core.plumbing.CavityFlow.RESERVOIR, reservoir, feed);
        helper.assertTrue(level.getBlockState(hole).is(Blocks.LAVA), "a dug breach extrudes: the hole is " + level.getBlockState(hole)
                + "; reservoirs " + volcano.core.plumbing.reservoirs().size() + ", fed " + fed + " " + java.util.Arrays.toString(feed)
                + ", breaches " + runtime.express.breaches().size() + ", " + runtime.express.stats()
                + ", wall checks " + runtime.express.wallChecks + ", open " + runtime.express.openSections() + " of " + runtime.express.trackedSections());
        helper.assertTrue(TyphonMod.holdsLava(level, hole), "and what came out is held like the body");
        helper.assertTrue(volcano.core.plumbing.flows().size() == 1 && volcano.core.plumbing.flows().get(0).blocks.size() == 1,
                "one block of one outflow: " + volcano.core.plumbing.flows().size() + " " + volcano.core.plumbing.flows().stream()
                        .map(TyphonGameTest::describe).toList()
                        + "; our body #" + reservoir + ", the hole at " + hole + "; bodies " + volcano.core.plumbing.reservoirs().stream()
                        .map(r -> "#" + r.id + " " + r.cells() + " cells at " + r.centreX + " " + r.centreM + " " + r.centreZ).toList());
        helper.assertTrue(level.getBlockState(hole.east()).is(Blocks.STONE) && level.getBlockState(hole.above()).is(Blocks.STONE),
                "it fills the hole and takes no rock: " + level.getBlockState(hole.east()));

        // A restart. Before it the magma grows by a layer that is not drawn yet; while the mod is away a
        // block of the body is taken. Afterwards the layer is drawn and the taken block's magma is gone.
        runtime.settings.set(Settings.EFFECTS_BREACH, 0);
        volcano.core.plumbing.clearHolds();
        for (int z = bz; z < bz + 8; z += size)
            for (int x = bx; x < bx + 8; x += size) runtime.plumbing.cells.intrude(x, by + 4, z, grid.volumeM3(by + 4), basalt, by + 4);
        double volume = runtime.plumbing.cells.volumeM3();
        TyphonMod.close(level);
        helper.assertTrue(!TyphonMod.holdsLava(level, face), "closed: nothing is held");
        BlockPos taken = new BlockPos(bx + 5, by + 2, bz + 5);
        level.setBlock(taken, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS
                | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
        TyphonMod.Dimension reopened = TyphonMod.dimension(level);
        FabricVolcano restored = TyphonMod.volcanoes.get("magmatest");
        helper.assertTrue(restored != null && restored != volcano, "the volcano is back");
        runtime = reopened.runtime();
        helper.assertTrue(Math.abs(runtime.plumbing.cells.volumeM3() - volume) < 1e-6 * volume, "the magma is in the save: "
                + runtime.plumbing.cells.volumeM3() + " of " + volume + " m³");
        pump(reopened, 1);
        helper.assertTrue(TyphonMod.holdsLava(level, face), "held from the first tick");
        int layer = 0;
        for (int i = 0; i < 400 && (layer < 64 || runtime.express.blocksGone == 0); i++) {
            pump(reopened, 1);
            layer = 0;
            for (BlockPos pos : BlockPos.betweenClosed(bx, by + 4, bz, bx + 7, by + 4, bz + 7)) if (level.getBlockState(pos).is(Blocks.LAVA)) layer++;
        }
        pump(reopened, 4);
        helper.assertTrue(layer == 64, "what the magma did before the restart is drawn after it: " + layer + " of 64 blocks");
        helper.assertTrue(runtime.express.blocksGone == 1 && level.getBlockState(taken).isAir() && !TyphonMod.holdsLava(level, taken),
                "the taken block stays taken, and its magma went with it: " + runtime.express.blocksGone);
        helper.assertTrue(Math.abs(runtime.plumbing.cells.m(taken.getX(), taken.getY(), taken.getZ()) - 15f / 16) < 1e-4, "the cell holds fifteen sixteenths: "
                + runtime.plumbing.cells.m(taken.getX(), taken.getY(), taken.getZ()));
        helper.assertTrue(TyphonMod.holdsLava(level, face) && TyphonMod.holdsLava(level, hole), "the rest is held again");

        // What a thousand lava blocks cost the level: the writes themselves, and the light that follows them.
        FabricWorld world = reopened.world();
        int n = 1000, k = 0;
        int[] xs = new int[n], ys = new int[n], zs = new int[n];
        BlockKind[] kinds = new BlockKind[n];
        byte[] modes = new byte[n];
        for (int y = 0; y < 10; y++) for (int z = 0; z < 10; z++) for (int x = 0; x < 10; x++, k++) {
            xs[k] = x0 + 2 * x;
            ys[k] = y0 + 16 + 2 * y;
            zs[k] = z0 + 2 * z;
            kinds[k] = BlockKind.LAVA;
        }
        net.minecraft.server.level.ThreadedLevelLightEngine light = level.getChunkSource().getLightEngine();
        long start = System.nanoTime();
        world.place(n, xs, ys, zs, kinds, modes);
        long placed = System.nanoTime();
        light.tryScheduleUpdate();
        while (light.hasLightWork() && System.nanoTime() - placed < 20_000_000_000L) {
            light.tryScheduleUpdate();
            Thread.onSpinWait();
        }
        long lit = System.nanoTime();
        TyphonMod.LOGGER.info(String.format("Typhon game test: 1000 lava blocks written in %.2f ms, their light updated in %.2f ms (off the server thread)",
                (placed - start) / 1e6, (lit - placed) / 1e6));
        java.util.Arrays.fill(kinds, BlockKind.AIR);
        world.place(n, xs, ys, zs, kinds, modes);

        // leave the plot as it was
        server.getCommands().performPrefixedCommand(source, "volcano magmatest delete");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("magmatest"), "deleted");
        // the magma froze with its volcano: its blocks are written as rock, a budget's worth each tick
        pump(reopened, 40);
        for (int i = 0; i < 400; i++) {
            boolean any = false;
            for (BlockPos pos : BlockPos.betweenClosed(x0 - 1, y0 - 1, z0 - 1, x0 + 24, y0 + 12, z0 + 24)) {
                if (TyphonMod.holdsLava(level, pos)) {
                    any = true;
                    break;
                }
            }
            if (!any && reopened.runtime().writes.pending() == 0) break;
            pump(reopened, 1);
        }
        int molten = 0;
        for (BlockPos pos : BlockPos.betweenClosed(x0 - 1, y0 - 1, z0 - 1, x0 + 24, y0 + 12, z0 + 24)) {
            if (level.getBlockState(pos).is(Blocks.LAVA) || level.getBlockState(pos).is(Blocks.MAGMA_BLOCK)) molten++;
            helper.assertTrue(!TyphonMod.holdsLava(level, pos), "nothing is held after the volcano is deleted: " + pos);
        }
        helper.assertTrue(molten == 0, "a deleted volcano leaves rock, not lava: " + molten + " molten blocks");
        // the body is 80 m broad and 50 m high (above the datum, at 10 m a block): it froze fine-grained, as basalt
        helper.assertTrue(level.getBlockState(face).is(Blocks.BASALT), "a 50 m body of basalt magma froze to " + level.getBlockState(face));
        for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x0 + 23, y0 + 11, z0 + 23))
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        pump(reopened, 4);
        helper.succeed();
    }

    /** A cavity flow for a failure message: the body that feeds it and the blocks it filled. */
    private static String describe(me.alex4386.typhon.core.plumbing.CavityFlow flow) {
        StringBuilder s = new StringBuilder("feed " + flow.feedKind + "#" + flow.feedId + " blocks");
        for (int i = 0; i < flow.blocks.size(); i++) {
            long b = flow.blocks.getLong(i);
            s.append(' ').append(me.alex4386.typhon.core.plumbing.CavityFlow.x(b)).append(',')
                    .append(me.alex4386.typhon.core.plumbing.CavityFlow.y(b)).append(',').append(me.alex4386.typhon.core.plumbing.CavityFlow.z(b));
        }
        return s.toString();
    }

    /** One block placed the way Geothermal writes its features (BlockWriter class FEATURE): with block updates. */
    private static void feature(FabricWorld world, BlockPos at, BlockKind kind) {
        world.place(1, new int[] {at.getX()}, new int[] {at.getY()}, new int[] {at.getZ()}, new BlockKind[] {kind},
                new byte[] {HostWorld.MODE_UPDATE});
    }

    private static net.minecraft.world.level.block.state.properties.PotentSulfurState sulfurState(ServerLevel level, BlockPos at) {
        return level.getBlockState(at).getValue(net.minecraft.world.level.block.PotentSulfurBlock.STATE);
    }

    /**
     * The states of potent sulfur are the game's own: the core places the block with updates and the
     * game derives dry, wet, a periodic geyser over magma blocks and a continuous one over lava, and
     * keeps the state as the neighbours change. A spike standing on sulfur does not grow by itself
     * (only one hanging under a sulfur block does), so the core places both segments of a spike.
     */
    @GameTest(maxTicks = 1000)
    public void sulfurStatesAndSpikesAreTheGames(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        FabricWorld world = new FabricWorld(level);
        // a stone slab to stand everything on, and a stone ring around each column so no fluid spreads
        for (int dx = 0; dx < 8; dx++) for (int dz = 0; dz < 8; dz++) for (int dy = 0; dy < 5; dy++) helper.setBlock(dx, dy, dz, Blocks.STONE);
        BlockPos dry = new BlockPos(1, 2, 1), wet = new BlockPos(3, 2, 1), periodic = new BlockPos(5, 2, 1), continuous = new BlockPos(1, 2, 4);
        for (BlockPos at : new BlockPos[] {dry, wet, periodic, continuous}) {
            helper.setBlock(at, Blocks.AIR);
            helper.setBlock(at.above(), Blocks.AIR);
            for (int up = 2; up < 4; up++) helper.setBlock(at.above(up), Blocks.AIR);
        }
        helper.setBlock(wet.above(), Blocks.WATER);
        helper.setBlock(periodic.above(), Blocks.WATER);
        helper.setBlock(periodic.below(), Blocks.MAGMA_BLOCK);
        helper.setBlock(continuous.above(), Blocks.WATER);
        helper.setBlock(continuous.below(), Blocks.LAVA);
        for (BlockPos at : new BlockPos[] {dry, wet, periodic, continuous}) feature(world, helper.absolutePos(at), BlockKind.POTENT_SULFUR);
        helper.assertTrue(sulfurState(level, helper.absolutePos(dry)).name().equals("DRY"), "no water over it: dry");
        helper.assertTrue(sulfurState(level, helper.absolutePos(wet)).name().equals("WET"), "under water: wet, " + sulfurState(level, helper.absolutePos(wet)));
        helper.assertTrue(sulfurState(level, helper.absolutePos(periodic)).name().equals("DORMANT"),
                "under water over a magma block: a periodic geyser, waiting, " + sulfurState(level, helper.absolutePos(periodic)));
        helper.assertTrue(sulfurState(level, helper.absolutePos(continuous)).name().equals("CONTINUOUS"),
                "under water over lava: a continuous geyser, " + sulfurState(level, helper.absolutePos(continuous)));
        // the game keeps the state: water poured on the dry block later makes it wet
        helper.setBlock(dry.above(), Blocks.WATER);
        helper.assertTrue(sulfurState(level, helper.absolutePos(dry)).name().equals("WET"), "water added later: the game updates it");

        // a spike of two segments standing on sulfur: the game shapes it, and it does not grow
        BlockPos base = new BlockPos(5, 2, 4), spike = base.above();
        helper.setBlock(base, Blocks.SULFUR);
        for (int up = 1; up < 4; up++) helper.setBlock(base.above(up), Blocks.AIR);
        feature(world, helper.absolutePos(spike), BlockKind.SULFUR_SPIKE);
        feature(world, helper.absolutePos(spike.above()), BlockKind.SULFUR_SPIKE);
        var thickness = net.minecraft.world.level.block.SpeleothemBlock.THICKNESS;
        helper.assertTrue(level.getBlockState(helper.absolutePos(spike)).getValue(thickness).getSerializedName().equals("frustum")
                && level.getBlockState(helper.absolutePos(spike.above())).getValue(thickness).getSerializedName().equals("tip"),
                "the game shapes the two segments: " + level.getBlockState(helper.absolutePos(spike)) + ", " + level.getBlockState(helper.absolutePos(spike.above())));
        for (int i = 0; i < 4000; i++) {
            helper.randomTick(spike);
            helper.randomTick(spike.above());
        }
        helper.assertTrue(level.getBlockState(helper.absolutePos(spike.above(2))).isAir(), "a standing spike never grows by itself");
        // one hanging under a sulfur block does: the game's own growth, which the core leaves to it
        BlockPos roof = new BlockPos(3, 4, 4), hanging = roof.below();
        helper.setBlock(roof, Blocks.SULFUR);
        for (int down = 1; down < 3; down++) helper.setBlock(roof.below(down), Blocks.AIR);
        helper.setBlock(hanging, Blocks.SULFUR_SPIKE.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SpeleothemBlock.TIP_DIRECTION, net.minecraft.core.Direction.DOWN));
        for (int i = 0; i < 4000 && level.getBlockState(helper.absolutePos(hanging.below())).isAir(); i++) helper.randomTick(hanging);
        helper.assertTrue(level.getBlockState(helper.absolutePos(hanging.below())).is(Blocks.SULFUR_SPIKE), "a hanging spike under sulfur grows down");

        // the countdown of a periodic geyser is counted in seconds: one step every 20 ticks. With one
        // block of water the wait is 15 to 30 steps; it erupts after 15 to 30 seconds, not ticks
        long start = helper.getTick();
        long[] erupted = {-1};
        helper.onEachTick(() -> {
            if (erupted[0] < 0 && sulfurState(level, helper.absolutePos(periodic)).name().equals("ERUPTING")) erupted[0] = helper.getTick() - start;
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(erupted[0] >= 0, "waiting");
            helper.assertTrue(erupted[0] >= 14 * 20 && erupted[0] <= 32 * 20, "erupted after " + erupted[0] + " ticks: the countdown is not in seconds");
        });
    }

    /**
     * The inspect tool on a real server, with two players: one whose client said hello is sent
     * {@code INSPECT} messages and no action bar, one with a vanilla client is shown the view (action
     * bar, boss bar, dust). Both get the tool, both switch layers and pin through the commands, and a
     * control from a client without the permission is refused.
     */
    @GameTest
    public void inspectReachesAModClientAndAVanillaClientGetsTheView(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, "volcano inspecttest delete");
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create inspecttest manual" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("inspecttest");
        helper.assertTrue(volcano != null, "created");
        TyphonMod.Dimension in = TyphonMod.dimension(level);
        me.alex4386.typhon.core.world.WorldRuntime runtime = in.runtime();

        net.minecraft.server.level.ServerPlayer mod = helper.makeMockServerPlayerInLevel(), plain = helper.makeMockServerPlayerInLevel();
        try {
            for (net.minecraft.server.level.ServerPlayer p : new net.minecraft.server.level.ServerPlayer[] {mod, plain}) {
                p.teleportTo(level, volcano.x + 0.5, volcano.y + 3, volcano.z + 0.5, java.util.Set.of(), 0, 90, true);
                p.setXRot(90); // straight down, at the vent's floor
            }
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            for (net.minecraft.server.level.ServerPlayer p : new net.minecraft.server.level.ServerPlayer[] {mod, plain}) {
                CommandSourceStack as = p.createCommandSourceStack().withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS)
                        .withSuppressedOutput();
                server.getCommands().performPrefixedCommand(as, "typhon inspect on");
                helper.assertTrue(runtime.inspect.find(p.getUUID()) != null && runtime.inspect.find(p.getUUID()).on, "inspect is on");
                boolean tool = false;
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) tool |= FabricInspect.isTool(p.getInventory().getItem(i));
                helper.assertTrue(tool, "the tool is in the inventory");
                server.getCommands().performPrefixedCommand(as, "typhon inspect layer heat");
                helper.assertTrue(runtime.inspect.find(p.getUUID()).layer == me.alex4386.typhon.core.inspect.InspectLayer.HEAT, "layer by command");
            }
            long sentBefore = FabricInspect.sent;
            int every = runtime.inspect.updateTicks();
            for (int t = 0; t < 2 * every; t++) {
                FabricInspect.report(server);
                runtime.tick(1);
                runtime.serveAll();
                FabricInspect.drain(server);
            }
            me.alex4386.typhon.core.visual.Viewer m = runtime.feed.find(mod.getUUID()), v = runtime.feed.find(plain.getUUID());
            helper.assertTrue(m != null && v != null, "both players are reported to the feed");
            helper.assertTrue(m.hasTarget() && m.targetY() <= volcano.y, "the look goes down to the floor: " + m.targetY());
            helper.assertTrue(m.bytes(VisualProtocol.INSPECT) > 0 && FabricInspect.sent > sentBefore, "the mod client is sent INSPECT");
            helper.assertTrue(!FabricInspect.barShown(mod.getUUID()), "and no boss bar");
            helper.assertTrue(v.bytes() == 0, "the vanilla client gets no bytes");
            helper.assertTrue(FabricInspect.barShown(plain.getUUID()), "but the boss bar");
            me.alex4386.typhon.core.inspect.InspectSession session = runtime.inspect.find(mod.getUUID());
            helper.assertTrue(session.hadTarget && session.last.volcano.equals("inspecttest"), "the sample is of the volcano's ground");

            CommandSourceStack asMod = mod.createCommandSourceStack().withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS)
                    .withSuppressedOutput();
            server.getCommands().performPrefixedCommand(asMod, "typhon inspect pin rim");
            helper.assertTrue(session.pinCount() == 1 && session.pins[0].label.equals("rim"), "pinned by command at the looked-at block");
            server.getCommands().performPrefixedCommand(asMod, "typhon inspect depth 20");
            helper.assertTrue(session.probeDepth == 20, "probe depth by command");
            // a mock player is no operator: its client's control is refused
            FabricInspect.onMessage(mod, new VisualPayload(new me.alex4386.typhon.core.visual.InspectControl(
                    me.alex4386.typhon.core.visual.InspectControl.LAYER_NEXT, 0)));
            helper.assertTrue(session.layer == me.alex4386.typhon.core.inspect.InspectLayer.HEAT, "a control without the permission is refused");

            server.getCommands().performPrefixedCommand(plain.createCommandSourceStack()
                    .withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS).withSuppressedOutput(), "typhon inspect off");
            for (int t = 0; t < every; t++) {
                FabricInspect.report(server);
                runtime.tick(1);
                FabricInspect.drain(server);
            }
            helper.assertTrue(!FabricInspect.barShown(plain.getUUID()), "off takes the boss bar away");
        } finally {
            for (net.minecraft.server.level.ServerPlayer p : new net.minecraft.server.level.ServerPlayer[] {mod, plain}) {
                FabricInspect.quit(p);
                server.getPlayerList().remove(p);
            }
            // a failed run must not leave its volcano to the tests that share this world next time
            server.getCommands().performPrefixedCommand(source, "volcano inspecttest delete");
        }
        helper.assertTrue(runtime.inspect.find(mod.getUUID()) == null && runtime.feed.find(mod.getUUID()) == null, "a player who leaves is forgotten");
        helper.succeed();
    }

    /**
     * Volcanic lightning on the host: a strike under a plume is a vanilla bolt that lands by vanilla's
     * rules (here on a lightning rod), and an in-plume flash is a bolt high in the air. Every client,
     * with the mod or without, gets vanilla bolts.
     */
    @GameTest
    public void volcanicLightningLandsByVanillasRules(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        // a rod draws a strike only as the top block of its column (vanilla's rule)
        BlockPos base = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos rod = new BlockPos(base.getX(), level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, base.getX(), base.getZ()), base.getZ());
        level.setBlock(rod, Blocks.LIGHTNING_ROD.asList().getFirst().defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
        // other tests' eruptions flash nearby: only bolts in the rod's own column count
        java.util.function.Supplier<java.util.List<net.minecraft.world.entity.LightningBolt>> ours = () -> level.getEntitiesOfClass(
                net.minecraft.world.entity.LightningBolt.class, new net.minecraft.world.phys.AABB(rod).inflate(0.5, 400, 0.5),
                b -> b.tickCount == 0);
        double was = runtime.settings.get(Settings.EFFECTS_LIGHTNING_STRIKES);
        try {
            runtime.settings.set(Settings.EFFECTS_LIGHTNING_STRIKES, 1);
            FabricEffects.show(level, me.alex4386.typhon.core.geo.WorldEffect.STRIKE, rod.getX() + 3, rod.getY(), rod.getZ() + 2, 1);
            java.util.List<net.minecraft.world.entity.LightningBolt> bolts = ours.get();
            helper.assertTrue(bolts.size() == 1 && bolts.getFirst().getY() < rod.getY() + 3,
                    "the strike 3 blocks off lands on the rod at " + rod + ": " + bolts.stream().map(b -> b.blockPosition()).toList());
            bolts.forEach(net.minecraft.world.entity.Entity::discard);
            FabricEffects.show(level, me.alex4386.typhon.core.geo.WorldEffect.FLASH, rod.getX(), rod.getY() + 120, rod.getZ(), 1);
            bolts = ours.get();
            helper.assertTrue(bolts.size() == 1 && bolts.getFirst().getY() > rod.getY() + 100, "a flash is a bolt high in the plume: " + bolts);
            bolts.forEach(net.minecraft.world.entity.Entity::discard);
            // off: a strike is only shown, a bolt that sets nothing alight and hurts no one
            runtime.settings.set(Settings.EFFECTS_LIGHTNING_STRIKES, 0);
            FabricEffects.show(level, me.alex4386.typhon.core.geo.WorldEffect.STRIKE, rod.getX() + 3, rod.getY(), rod.getZ() + 2, 1);
            bolts = ours.get();
            helper.assertTrue(bolts.size() == 1 && visualOnly(bolts.getFirst()), "off: the strike is only shown: " + bolts);
            bolts.forEach(net.minecraft.world.entity.Entity::discard);
        } finally {
            runtime.settings.set(Settings.EFFECTS_LIGHTNING_STRIKES, was);
            level.setBlock(rod, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
        }
        helper.succeed();
    }

    /** Whether a bolt is only shown (vanilla keeps the flag private, with no getter; the dev run has Mojang's names). */
    private static boolean visualOnly(net.minecraft.world.entity.LightningBolt bolt) {
        try {
            java.lang.reflect.Field f = net.minecraft.world.entity.LightningBolt.class.getDeclaredField("visualOnly");
            f.setAccessible(true);
            return f.getBoolean(bolt);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every block id of the core's palette is a block of this game, and each placed entry reads back as the palette says. */
    @GameTest
    public void thePalettesBlocksExist(GameTestHelper helper) {
        for (me.alex4386.typhon.core.platform.Palette.Entry e : me.alex4386.typhon.core.platform.Palette.entries()) {
            helper.assertTrue(net.minecraft.core.registries.BuiltInRegistries.BLOCK.containsKey(net.minecraft.resources.Identifier.parse(e.vanillaId())),
                    e + " is a block");
        }
        for (String id : me.alex4386.typhon.core.platform.Palette.naturalIds().keySet()) {
            helper.assertTrue(net.minecraft.core.registries.BuiltInRegistries.BLOCK.containsKey(net.minecraft.resources.Identifier.parse(id)), id + " is a block");
        }
        FabricWorld world = new FabricWorld(helper.getLevel());
        BlockPos at = helper.absolutePos(new BlockPos(1, 1, 1));
        for (BlockKind kind : BlockKind.values()) {
            if (me.alex4386.typhon.core.platform.Palette.placed(kind) == null || !HostWorld.ground(kind)) continue;
            world.place(at.getX(), at.getY(), at.getZ(), kind);
            BlockKind back = world.kind(at.getX(), at.getY(), at.getZ());
            // the mod's own block reads back as its kind; a vanilla block as its id's natural kind
            BlockKind expected = !TyphonBlocks.placeStandIns() && me.alex4386.typhon.core.platform.Palette.modPlaced(kind) != null ? kind
                    : me.alex4386.typhon.core.platform.Palette.natural(me.alex4386.typhon.core.platform.Palette.placed(kind));
            helper.assertTrue(back == expected, kind + " reads back as " + expected + ", not " + back);
        }
        world.place(at.getX(), at.getY(), at.getZ(), BlockKind.AIR);
        helper.succeed();
    }

    /**
     * The kinds the mod has a block of, placed by kind alone; with {@code standIns} only those whose
     * stand-in the kind alone decides too (not ash, whose stand-in follows its silica class).
     */
    private static java.util.List<BlockKind> modKinds(boolean standIns) {
        java.util.List<BlockKind> kinds = new java.util.ArrayList<>();
        for (BlockKind kind : BlockKind.values())
            if (me.alex4386.typhon.core.platform.Palette.modPlaced(kind) != null && (!standIns || me.alex4386.typhon.core.platform.Palette.placed(kind) != null))
                kinds.add(kind);
        return kinds;
    }

    /** Places each kind of the mod at its own block of the test area through the world the engines use, one row of five per z. */
    private static java.util.List<BlockPos> placeModKinds(GameTestHelper helper, java.util.List<BlockKind> kinds) {
        HostWorld world = TyphonMod.dimension(helper.getLevel()).runtime().world;
        java.util.List<BlockPos> at = new java.util.ArrayList<>();
        for (int i = 0; i < kinds.size(); i++) {
            BlockPos pos = helper.absolutePos(new BlockPos(1 + i % 5, 1, 1 + i / 5));
            at.add(pos);
            world.place(1, new int[] {pos.getX()}, new int[] {pos.getY()}, new int[] {pos.getZ()}, new BlockKind[] {kinds.get(i)},
                    new byte[] {HostWorld.MODE_PLACE});
        }
        return at;
    }

    /** Blocks of the test area whose id is in the mod's namespace. */
    private static java.util.List<String> modIds(GameTestHelper helper) {
        java.util.List<String> found = new java.util.ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(BlockPos.ZERO), helper.absolutePos(new BlockPos(7, 7, 7)))) {
            net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(helper.getLevel().getBlockState(pos).getBlock());
            if (id.getNamespace().equals(TyphonMod.MOD_ID)) found.add(id + " at " + pos.toShortString());
        }
        return found;
    }

    /**
     * Every mod block of the palette is registered with its item, its loot table and a tool tag,
     * unless the installation is in vanilla-compatibility mode, where none is.
     */
    @GameTest
    public void theModsBlocksAreRegisteredOutsideTheMode(GameTestHelper helper) {
        java.util.List<String> registered = new java.util.ArrayList<>();
        for (net.minecraft.resources.Identifier id : net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet())
            if (id.getNamespace().equals(TyphonMod.MOD_ID)) registered.add(id.toString());
        if (TyphonBlocks.VANILLA_COMPATIBILITY) {
            helper.assertTrue(registered.isEmpty() && !TyphonBlocks.registered(), "in the mode no typhon: block exists: " + registered);
            helper.succeed();
            return;
        }
        helper.assertTrue(registered.size() == me.alex4386.typhon.core.platform.Palette.modBlocks().size()
                && registered.containsAll(me.alex4386.typhon.core.platform.Palette.modBlocks().keySet()), "one block per mod id: " + registered);
        var loot = helper.getLevel().getServer().reloadableRegistries();
        for (net.minecraft.world.level.block.Block block : TyphonBlocks.blocks().values()) {
            helper.assertTrue(net.minecraft.world.item.Item.byBlock(block) != net.minecraft.world.item.Items.AIR, block + " has an item");
            var table = block.getLootTable().orElseThrow();
            helper.assertTrue(loot.getLootTable(table) != net.minecraft.world.level.storage.loot.LootTable.EMPTY, block + " has a loot table");
            var state = block.defaultBlockState();
            helper.assertTrue(state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE) || state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL)
                    || state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_AXE), block + " has a tool");
        }
        helper.succeed();
    }

    /**
     * Outside the mode core writes the mod's blocks, which read back as their kind with no entry in
     * the store. In the mode (here: what it writes) the world holds only vanilla blocks, and the store
     * tells each one's kind.
     */
    @GameTest
    public void theModeWritesNoModBlock(GameTestHelper helper) {
        WorldRuntimeOf in = new WorldRuntimeOf(helper);
        java.util.List<BlockKind> kinds = modKinds(true);
        boolean before = TyphonBlocks.placeStandIns();
        try {
            if (TyphonBlocks.registered()) {
                TyphonBlocks.placeStandIns(false);
                java.util.List<BlockPos> at = placeModKinds(helper, kinds);
                for (int i = 0; i < at.size(); i++) {
                    BlockPos pos = at.get(i);
                    String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(helper.getLevel().getBlockState(pos).getBlock()).toString();
                    helper.assertTrue(id.equals(me.alex4386.typhon.core.platform.Palette.modPlaced(kinds.get(i))), kinds.get(i) + " is its mod block, not " + id);
                    helper.assertTrue(in.kind(pos) == kinds.get(i), kinds.get(i) + " reads back as itself");
                    helper.assertTrue(in.runtime.cells.get(pos.getX(), pos.getY(), pos.getZ()) == null, kinds.get(i) + " needs no entry in the store");
                }
            }
            TyphonBlocks.placeStandIns(true);
            java.util.List<BlockPos> at = placeModKinds(helper, kinds);
            helper.assertTrue(modIds(helper).isEmpty(), "in the mode no typhon: block is written: " + modIds(helper));
            for (int i = 0; i < at.size(); i++)
                helper.assertTrue(in.kind(at.get(i)) == kinds.get(i), kinds.get(i) + " reads back exactly through the store, not as " + in.kind(at.get(i)));
            // what the mode writes through a contact (an alteration) is vanilla too
            BlockPos stone = helper.absolutePos(new BlockPos(6, 1, 6));
            helper.getLevel().setBlock(stone, Blocks.STONE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            in.runtime.world.alter(1, new int[] {stone.getX()}, new int[] {stone.getY()}, new int[] {stone.getZ()},
                    new byte[] {(byte) me.alex4386.typhon.core.express.Alteration.CONTACT_AUREOLE.ordinal()});
            helper.assertTrue(helper.getLevel().getBlockState(stone).is(Blocks.DEEPSLATE) && in.kind(stone) == BlockKind.HORNFELS,
                    "hornfels by contact is deepslate in the mode, read as hornfels: " + helper.getLevel().getBlockState(stone));
            for (BlockPos pos : at) helper.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            helper.getLevel().setBlock(stone, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        } finally {
            TyphonBlocks.placeStandIns(before);
        }
        helper.succeed();
    }

    /**
     * Ash is placed by its composition: in the mode each silica class is its own powder and the store
     * keeps the class; outside it the mod's ash block reads back as ash.
     */
    @GameTest
    public void ashIsPlacedByItsSilicaClass(GameTestHelper helper) {
        WorldRuntimeOf in = new WorldRuntimeOf(helper);
        HostWorld world = in.runtime.world;
        me.alex4386.typhon.core.platform.Palette.SilicaClass[] classes = {me.alex4386.typhon.core.platform.Palette.SilicaClass.MAFIC,
                me.alex4386.typhon.core.platform.Palette.SilicaClass.INTERMEDIATE, me.alex4386.typhon.core.platform.Palette.SilicaClass.FELSIC};
        boolean before = TyphonBlocks.placeStandIns();
        try {
            for (boolean standIns : new boolean[] {true, false}) {
                if (!standIns && !TyphonBlocks.registered()) continue;
                TyphonBlocks.placeStandIns(standIns);
                for (int i = 0; i < classes.length; i++) {
                    BlockPos pos = helper.absolutePos(new BlockPos(1 + i, 1, standIns ? 1 : 3));
                    world.place(1, new int[] {pos.getX()}, new int[] {pos.getY()}, new int[] {pos.getZ()}, new BlockKind[] {BlockKind.ASH},
                            new byte[] {HostWorld.MODE_PLACE}, null, new byte[] {(byte) classes[i].ordinal()});
                    String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(helper.getLevel().getBlockState(pos).getBlock()).toString();
                    String expected = standIns ? me.alex4386.typhon.core.platform.Palette.placedId(BlockKind.ASH, classes[i])
                            : me.alex4386.typhon.core.platform.Palette.modPlaced(BlockKind.ASH);
                    helper.assertTrue(id.equals(expected), classes[i] + " ash is " + expected + ", not " + id);
                    helper.assertTrue(in.kind(pos) == BlockKind.ASH, classes[i] + " ash reads back as ash, not " + in.kind(pos));
                    var cell = in.runtime.cells.get(pos.getX(), pos.getY(), pos.getZ());
                    if (standIns) helper.assertTrue(cell != null && cell.silica == classes[i], classes[i] + " ash keeps its class: " + cell);
                    helper.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
                }
            }
        } finally {
            TyphonBlocks.placeStandIns(before);
        }
        helper.succeed();
    }

    /** {@code /typhon palette vanilla} leaves no mod block in the world, and each block still reads back as what it was. */
    @GameTest
    public void theConversionLeavesNoModBlock(GameTestHelper helper) {
        if (!TyphonBlocks.registered()) {
            helper.succeed(); // in the mode there is nothing to convert
            return;
        }
        WorldRuntimeOf in = new WorldRuntimeOf(helper);
        java.util.List<BlockKind> kinds = modKinds(false);
        boolean before = TyphonBlocks.placeStandIns();
        try {
            TyphonBlocks.placeStandIns(false);
            java.util.List<BlockPos> at = placeModKinds(helper, kinds);
            helper.assertTrue(modIds(helper).size() == kinds.size(), "the mod's blocks stand there: " + modIds(helper));
            ServerLevel level = helper.getLevel();
            CommandSourceStack source = level.getServer().createCommandSourceStack().withLevel(level)
                    .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
            level.getServer().getCommands().performPrefixedCommand(source, "typhon palette vanilla");
            // the conversion is a job: the loaded chunks go first, here in one unlimited run
            FabricWork.QUEUE.run(me.alex4386.typhon.core.job.StepBudget.unlimited());
            helper.assertTrue(modIds(helper).isEmpty(), "no typhon: block is left: " + modIds(helper));
            for (int i = 0; i < at.size(); i++) {
                BlockPos pos = at.get(i);
                String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
                String standIn = me.alex4386.typhon.core.platform.Palette.vanillaOf(me.alex4386.typhon.core.platform.Palette.modPlaced(kinds.get(i))).vanillaId();
                helper.assertTrue(id.equals(standIn), kinds.get(i) + " is its stand-in " + standIn + ", not " + id);
                helper.assertTrue(in.kind(pos) == kinds.get(i), kinds.get(i) + " still reads back as itself, not " + in.kind(pos));
            }
            for (BlockPos pos : at) level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        } finally {
            TyphonBlocks.placeStandIns(before);
        }
        helper.succeed();
    }

    /**
     * What a world holds where the mod is gone (owner question 7): a chunk saved with a block whose
     * id the game does not know is read back. The id is renamed in the saved chunk, which is what
     * the game meets when the mod that registered it is not installed.
     */
    @GameTest
    public void aBlockOfAnAbsentModLoadsAsAir(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(3, 2, 3));
        level.setBlock(pos, Blocks.ANDESITE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkAt(pos);
        net.minecraft.nbt.CompoundTag saved = net.minecraft.world.level.chunk.storage.SerializableChunkData.copyOf(level, chunk).write();
        int renamed = 0;
        net.minecraft.nbt.ListTag sections = saved.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            net.minecraft.nbt.ListTag palette = sections.getCompoundOrEmpty(i).getCompoundOrEmpty("block_states").getListOrEmpty("palette");
            for (int j = 0; j < palette.size(); j++) {
                // a state without properties is saved as its id alone, one with them as a compound with its Name
                if (FabricPaletteConversion.blockId(palette, j).equals("minecraft:andesite")) {
                    palette.set(j, net.minecraft.nbt.StringTag.valueOf("typhon:not_installed"));
                    renamed++;
                }
            }
        }
        helper.assertTrue(renamed > 0, "the saved chunk names the block");
        helper.assertTrue(FabricPaletteConversion.namesModBlock(saved), "the conversion finds a typhon: id in a saved chunk's palettes");
        net.minecraft.world.level.chunk.ProtoChunk read = net.minecraft.world.level.chunk.storage.SerializableChunkData
                .parse(level, level.palettedContainerFactory(), saved)
                .read(level, level.getPoiManager(), level.getChunkSource().chunkMap.storageInfo(), chunk.getPos());
        var state = read.getBlockState(pos);
        TyphonMod.LOGGER.info("A block of an absent mod loads as {}", state);
        helper.assertTrue(state.isAir(), "a block whose id is unknown loads as air, not " + state);
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        helper.succeed();
    }

    /** Books a store entry at a block, as core does when it places a stand-in, and publishes it. */
    private static void book(me.alex4386.typhon.core.world.WorldRuntime runtime, BlockPos pos, BlockKind kind,
            me.alex4386.typhon.core.platform.Palette.SilicaClass silica, String vanillaId) {
        synchronized (runtime) {
            runtime.cells.book(pos.getX(), pos.getY(), pos.getZ(), kind, silica, vanillaId);
            runtime.cells.publish();
        }
    }

    /** A stand-in near a player whose client said hello goes to them on the channel, per section; a vanilla client gets nothing. */
    @GameTest
    public void standInsGoToAModClientOnTheChannel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        BlockPos pos = helper.absolutePos(new BlockPos(2, 2, 2));
        level.setBlock(pos, Blocks.GRANITE.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        book(runtime, pos, BlockKind.RHYOLITE, me.alex4386.typhon.core.platform.Palette.SilicaClass.NONE, "minecraft:granite");
        net.minecraft.server.level.ServerPlayer mod = helper.makeMockServerPlayerInLevel(), plain = helper.makeMockServerPlayerInLevel();
        try {
            for (net.minecraft.server.level.ServerPlayer p : new net.minecraft.server.level.ServerPlayer[] {mod, plain})
                p.teleportTo(level, pos.getX() + 0.5, pos.getY() + 3, pos.getZ() + 0.5, java.util.Set.of(), 0, 0, true);
            FabricInspect.hello(mod, VisualProtocol.VERSION);
            for (int t = 0; t < 2 * me.alex4386.typhon.core.visual.VisualFeed.PALETTE_TICKS; t++) {
                FabricInspect.report(server);
                runtime.tick(1);
                runtime.serveAll();
                FabricInspect.drain(server);
            }
            me.alex4386.typhon.core.visual.Viewer m = runtime.feed.find(mod.getUUID());
            helper.assertTrue(m != null && m.bytes(VisualProtocol.PALETTE) > 0, "the mod client is sent the section");
            me.alex4386.typhon.core.visual.PaletteSection section = runtime.cells.clientSection(
                    me.alex4386.typhon.core.platform.Keys.sectionOf(pos.getX(), pos.getY(), pos.getZ()));
            helper.assertTrue(new me.alex4386.typhon.core.visual.PaletteSection.Entry("minecraft:granite", "typhon:rhyolite")
                    .equals(section.entry(me.alex4386.typhon.core.platform.Keys.local(pos.getX(), pos.getY(), pos.getZ()))), "as granite shown as rhyolite");
            me.alex4386.typhon.core.visual.Viewer v = runtime.feed.find(plain.getUUID());
            helper.assertTrue(v == null || v.bytes() == 0, "a vanilla client gets nothing");
        } finally {
            for (net.minecraft.server.level.ServerPlayer p : new net.minecraft.server.level.ServerPlayer[] {mod, plain}) {
                FabricInspect.quit(p);
                server.getPlayerList().remove(p);
            }
            synchronized (runtime) {
                runtime.cells.drop(pos.getX(), pos.getY(), pos.getZ());
                runtime.cells.publish();
            }
        }
        helper.succeed();
    }

    /**
     * Ash Typhon placed as concrete powder stays powder in water (owner decision 7): when water comes
     * next to it, and when it falls into water, where it sinks to the bottom and keeps its entry.
     * Powder that is not ours sets to concrete as always.
     */
    @GameTest(maxTicks = 200)
    public void ourAshStaysPowderInWater(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        var powder = Blocks.CONCRETE_POWDER.gray().defaultBlockState();
        // two shafts walled in glass: water at y 1 to 3 over stone, the powder dropped from y 5
        int[] shafts = {1, 5};
        for (int x : shafts) {
            for (int y = 0; y <= 6; y++)
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++) helper.setBlock(x + dx, y, 1 + dz, y == 0 ? Blocks.STONE : Blocks.GLASS);
            for (int y = 1; y <= 5; y++) helper.setBlock(x, y, 1, y <= 3 ? Blocks.WATER : Blocks.AIR);
        }
        // and two blocks of powder on stone that water comes next to
        for (int x : new int[] {1, 5}) {
            helper.setBlock(x, 0, 5, Blocks.STONE);
            helper.setBlock(x, 1, 5, powder);
        }
        BlockPos oursStill = helper.absolutePos(new BlockPos(1, 1, 5)), oursFalls = helper.absolutePos(new BlockPos(1, 5, 1));
        book(runtime, oursStill, BlockKind.ASH, me.alex4386.typhon.core.platform.Palette.SilicaClass.INTERMEDIATE, "minecraft:gray_concrete_powder");
        helper.setBlock(1, 2, 5, Blocks.WATER);
        helper.setBlock(5, 2, 5, Blocks.WATER);
        helper.assertBlockPresent(Blocks.CONCRETE_POWDER.gray(), new BlockPos(1, 1, 5));
        helper.assertBlockPresent(Blocks.CONCRETE.gray(), new BlockPos(5, 1, 5));

        // booked after the block is set, as core does: a set that is not core's drops the entry there
        helper.setBlock(1, 5, 1, powder);
        helper.setBlock(5, 5, 1, powder);
        book(runtime, oursFalls, BlockKind.ASH, me.alex4386.typhon.core.platform.Palette.SilicaClass.INTERMEDIATE, "minecraft:gray_concrete_powder");
        BlockPos bottom = helper.absolutePos(new BlockPos(1, 1, 1));
        helper.succeedWhen(() -> {
            helper.assertBlockPresent(Blocks.CONCRETE.gray(), new BlockPos(5, 3, 1)); // stopped at the surface and set
            helper.assertBlockPresent(Blocks.CONCRETE_POWDER.gray(), new BlockPos(1, 1, 1)); // sank and stayed powder
            // the dimension's runtime as it is now: a test of the same batch may have closed and opened it again meanwhile
            me.alex4386.typhon.core.world.WorldRuntime now = TyphonMod.dimension(level).runtime();
            me.alex4386.typhon.core.palette.PaletteCells.Cell cell = now.cells.get(bottom.getX(), bottom.getY(), bottom.getZ());
            helper.assertTrue(cell != null && cell.kind == BlockKind.ASH
                    && cell.silica == me.alex4386.typhon.core.platform.Palette.SilicaClass.INTERMEDIATE, "the entry landed with it: " + cell);
            helper.assertTrue(now.cells.get(oursFalls.getX(), oursFalls.getY(), oursFalls.getZ()) == null, "and left where it fell from");
            synchronized (now) {
                now.cells.drop(bottom.getX(), bottom.getY(), bottom.getZ());
                now.cells.drop(oursStill.getX(), oursStill.getY(), oursStill.getZ());
                now.cells.publish();
            }
        });
    }

    /**
     * Pumice placed as white concrete powder (products G3) stays powder when water comes next to it,
     * through the same guard as ash; white powder that is not ours sets to concrete.
     */
    @GameTest
    public void ourPumiceStaysPowderInWater(GameTestHelper helper) {
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(helper.getLevel()).runtime();
        var powder = Blocks.CONCRETE_POWDER.white().defaultBlockState();
        for (int x : new int[] {1, 5}) {
            helper.setBlock(x, 0, 1, Blocks.STONE);
            helper.setBlock(x, 1, 1, powder);
        }
        BlockPos ours = helper.absolutePos(new BlockPos(1, 1, 1));
        String id = me.alex4386.typhon.core.platform.Palette.placed(BlockKind.PUMICE);
        helper.assertTrue("minecraft:white_concrete_powder".equals(id), "pumice stands on white powder, not " + id);
        book(runtime, ours, BlockKind.PUMICE, me.alex4386.typhon.core.platform.Palette.SilicaClass.NONE, id);
        helper.setBlock(1, 2, 1, Blocks.WATER);
        helper.setBlock(5, 2, 1, Blocks.WATER);
        helper.assertBlockPresent(Blocks.CONCRETE_POWDER.white(), new BlockPos(1, 1, 1));
        helper.assertBlockPresent(Blocks.CONCRETE.white(), new BlockPos(5, 1, 1));
        helper.assertTrue(new WorldRuntimeOf(runtime).kind(ours) == BlockKind.PUMICE, "and reads back as pumice");
        synchronized (runtime) {
            runtime.cells.drop(ours.getX(), ours.getY(), ours.getZ());
            runtime.cells.publish();
        }
        helper.succeed();
    }

    /** Our ash dug out and powder placed by hand in its place: a new block without an entry, which hardens as always. */
    @GameTest
    public void powderPlacedWhereOurAshWasHardens(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        var powder = Blocks.CONCRETE_POWDER.gray().defaultBlockState();
        helper.setBlock(1, 0, 1, Blocks.STONE);
        helper.setBlock(1, 1, 1, powder);
        BlockPos at = helper.absolutePos(new BlockPos(1, 1, 1));
        book(runtime, at, BlockKind.ASH, me.alex4386.typhon.core.platform.Palette.SilicaClass.INTERMEDIATE, "minecraft:gray_concrete_powder");
        helper.setBlock(1, 1, 1, Blocks.AIR);
        helper.setBlock(1, 1, 1, powder);
        synchronized (runtime) {
            runtime.cells.publish();
        }
        helper.assertTrue(runtime.cells.get(at.getX(), at.getY(), at.getZ()) == null, "the break and the place dropped the entry");
        helper.setBlock(1, 2, 1, Blocks.WATER);
        helper.assertBlockPresent(Blocks.CONCRETE.gray(), new BlockPos(1, 1, 1));
        helper.succeed();
    }

    /**
     * Products G6: a player's blocks are recorded in the chunk's attachment and core reads its ground as
     * BUILT. Both halves of a door are recorded, opening it keeps them, a break and core's own write
     * clear a mark, and the chunk's saved data holds the record and reads back the same.
     */
    @GameTest
    public void aPlayersBlocksAreRecordedAndReadAsBuilt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        FabricWorld world = new FabricWorld(level);
        for (int x = 0; x <= 4; x++) helper.setBlock(x, 0, 1, Blocks.STONE);
        net.minecraft.world.entity.player.Player player = helper.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE);
        BlockPos wall = helper.absolutePos(new BlockPos(1, 1, 1)), door = helper.absolutePos(new BlockPos(3, 1, 1));
        placeAbove(level, player, net.minecraft.world.item.Items.STONE_BRICKS, wall.below());
        placeAbove(level, player, net.minecraft.world.item.Items.OAK_DOOR, door.below());
        helper.assertBlockPresent(Blocks.STONE_BRICKS, new BlockPos(1, 1, 1));
        helper.assertTrue(world.built(wall.getX(), wall.getY(), wall.getZ()), "the placed block is marked");
        helper.assertTrue(!world.built(wall.getX(), wall.getY() - 1, wall.getZ()), "the ground under it is not");
        helper.assertTrue(world.built(door.getX(), door.getY(), door.getZ()) && world.built(door.getX(), door.getY() + 1, door.getZ()),
                "both halves of the door are marked");
        helper.assertTrue(runtime.world.kind(wall.getX(), wall.getY(), wall.getZ()) == BlockKind.BUILT, "core reads the wall as BUILT");
        helper.assertTrue(runtime.world.kind(door.getX(), door.getY(), door.getZ()) == BlockKind.VEGETATION, "a wooden door keeps its kind");
        byte[] kinds = new byte[4096];
        helper.assertTrue(runtime.world.readSection(wall.getX() >> 4, wall.getY() >> 4, wall.getZ() >> 4, kinds), "the section reads");
        helper.assertTrue(kinds[me.alex4386.typhon.core.platform.Keys.local(wall.getX(), wall.getY(), wall.getZ())] == BlockKind.BUILT.ordinal(),
                "and the bulk read sees BUILT too");
        helper.assertTrue(!runtime.world.convertible(wall.getX(), wall.getY(), wall.getZ()), "block expression leaves it");

        // opening the door changes its state, not its block
        BlockPos upper = door.above();
        level.setBlock(upper, level.getBlockState(upper).setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, true), 3);
        helper.assertTrue(world.built(upper.getX(), upper.getY(), upper.getZ()), "an opened door stays marked");

        // the chunk's saved data holds the record, and it reads back the same
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkAt(wall);
        me.alex4386.typhon.core.platform.PlacedBlocks record = chunk.getAttached(FabricPlacedBlocks.TYPE);
        helper.assertTrue(record != null && FabricPlacedBlocks.TYPE.isPersistent(), "a persistent record is attached");
        net.minecraft.nbt.CompoundTag saved = net.minecraft.world.level.chunk.storage.SerializableChunkData.copyOf(level, chunk).write();
        net.minecraft.nbt.Tag stored = saved.getCompound(net.fabricmc.fabric.api.attachment.v1.AttachmentTarget.NBT_ATTACHMENT_KEY)
                .map(t -> t.get("typhon:placed_blocks")).orElse(null);
        helper.assertTrue(stored != null, "the chunk's saved data has the record: " + saved.keySet());
        me.alex4386.typhon.core.platform.PlacedBlocks back = FabricPlacedBlocks.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, stored).getOrThrow();
        helper.assertTrue(record.equals(back), "and reads back the same");

        // a break clears the mark; so does a block core writes there
        helper.destroyBlock(new BlockPos(1, 1, 1));
        helper.assertTrue(!world.built(wall.getX(), wall.getY(), wall.getZ()), "a broken block is no longer marked");
        placeAbove(level, player, net.minecraft.world.item.Items.STONE_BRICKS, wall.below());
        helper.assertTrue(world.built(wall.getX(), wall.getY(), wall.getZ()), "placed again");
        synchronized (runtime) {
            runtime.world.place(1, new int[] {wall.getX()}, new int[] {wall.getY()}, new int[] {wall.getZ()},
                    new BlockKind[] {BlockKind.BASALT}, new byte[] {HostWorld.MODE_PLACE});
        }
        helper.assertTrue(!world.built(wall.getX(), wall.getY(), wall.getZ()), "what core wrote is not the player's");
        helper.setBlock(3, 2, 1, Blocks.AIR);
        helper.setBlock(3, 1, 1, Blocks.AIR);
        helper.assertTrue(!world.built(door.getX(), door.getY(), door.getZ()), "a block set to air by anything clears its mark");
        helper.succeed();
    }

    /**
     * Products P27a: the punishing layer may lean only toward a player in survival or adventure who is
     * neither flying nor gliding and is past the respawn grace.
     */
    @GameTest
    public void creativeFlyingOrJustRespawnedPlayersAreNotEligible(GameTestHelper helper) {
        long now = System.nanoTime();
        net.minecraft.world.entity.player.Player walker = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        helper.assertTrue(FabricBombHits.eligible(walker, 60, now), "survival on foot: eligible");
        helper.assertTrue(FabricBombHits.eligible(helper.makeMockPlayer(net.minecraft.world.level.GameType.ADVENTURE), 60, now), "adventure: eligible");
        helper.assertTrue(!FabricBombHits.eligible(helper.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE), 60, now), "creative: not eligible");
        helper.assertTrue(!FabricBombHits.eligible(helper.makeMockPlayer(net.minecraft.world.level.GameType.SPECTATOR), 60, now), "spectator: not eligible");
        net.minecraft.world.entity.player.Player flyer = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        flyer.getAbilities().flying = true;
        helper.assertTrue(!FabricBombHits.eligible(flyer, 60, now), "flying: not eligible");
        FabricBombHits.respawned(walker.getUUID(), now);
        try {
            helper.assertTrue(!FabricBombHits.eligible(walker, 60, now + 59_000_000_000L), "59 s after a respawn: still in the grace");
            helper.assertTrue(FabricBombHits.eligible(walker, 60, now + 60_000_000_000L), "60 s after: eligible again");
            helper.assertTrue(FabricBombHits.eligible(walker, 0, now), "no grace: eligible at once");
        } finally {
            FabricBombHits.quit(walker.getUUID());
        }
        helper.succeed();
    }

    /**
     * Products P5: a player's blocks are told to the bomb targets as they are placed, and a bomb hit core
     * fired breaks a roof (its mark goes with it), lights one that burns, and hurts and sets alight a
     * player in the open; natural ground is never touched.
     */
    @GameTest
    public void aBombHitBreaksAPlayersRoofSetsFireAndHurts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        for (int x = 0; x <= 4; x++) helper.setBlock(x, 0, 1, Blocks.STONE);
        net.minecraft.world.entity.player.Player builder = helper.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE);
        BlockPos glass = helper.absolutePos(new BlockPos(1, 1, 1)), planks = helper.absolutePos(new BlockPos(3, 1, 1));
        // the test area's frame stands above it: open the sky over both columns, as over a house
        for (BlockPos column : new BlockPos[] {glass, planks}) {
            int sky = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, column.getX(), column.getZ());
            for (int y = column.getY(); y < sky; y++) level.setBlockAndUpdate(column.atY(y), Blocks.AIR.defaultBlockState());
        }
        int before = runtime.bombTargets.roofCount();
        placeAbove(level, builder, net.minecraft.world.item.Items.GLASS, glass.below());
        placeAbove(level, builder, net.minecraft.world.item.Items.OAK_PLANKS, planks.below());
        helper.assertTrue(runtime.bombTargets.roofCount() == before + 2, "both roofs are told to the bomb targets: " + runtime.bombTargets.roofCount());

        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkAt(glass);
        helper.assertTrue(FabricPlacedBlocks.get(chunk, glass.getX(), glass.getY(), glass.getZ()), "the glass is marked a player's");
        int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, glass.getX(), glass.getZ()) - 1;
        helper.assertTrue(top == glass.getY(), "the glass is the top of its column: " + top + " vs " + glass.getY());

        // a hit core fired: the glass breaks and its mark goes, the planks catch fire, and natural ground is never touched
        FabricBombHits.apply(level, new BombHit(null, glass.getX(), glass.getY(), glass.getZ(), 1, 50, true, false, 0));
        helper.assertBlockNotPresent(Blocks.GLASS, new BlockPos(1, 1, 1));
        helper.assertTrue(runtime.bombTargets.roofCount() == before + 1, "the broken roof is forgotten");
        FabricBombHits.apply(level, new BombHit(null, planks.getX(), planks.getY(), planks.getZ(), 1, 50, false, true, 0));
        helper.assertBlockPresent(Blocks.OAK_PLANKS, new BlockPos(3, 1, 1));
        helper.assertTrue(level.getBlockState(planks.above()).is(Blocks.FIRE), "a hot clast lit the planks");
        BlockPos ground = helper.absolutePos(new BlockPos(0, 0, 1));
        FabricBombHits.apply(level, new BombHit(null, ground.getX(), ground.getY(), ground.getZ(), 1, 1e6, true, true, 0));
        helper.assertBlockPresent(Blocks.STONE, new BlockPos(0, 0, 1));

        // someone in the open: hurt by the clast's energy and set alight
        net.minecraft.world.entity.player.Player walker = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        float health = walker.getHealth();
        FabricBombHits.hurt(level, walker, new BombHit(walker.getUUID(), 0, 0, 0, 1, 60, false, true, 6));
        helper.assertTrue(walker.getHealth() < health, "hurt: " + walker.getHealth() + " of " + health);
        helper.assertTrue(walker.getRemainingFireTicks() > 0, "on fire");
        // in the open survival players are aimed at; a roof over the head takes the bombs; creative players are not aimed at
        helper.assertTrue(!FabricBombHits.exempt(walker), "survival: aimed at");
        helper.assertTrue(FabricBombHits.exempt(helper.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE)), "creative: not aimed at");
        BlockPos open = helper.absolutePos(new BlockPos(4, 1, 1));
        int sky = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, open.getX(), open.getZ());
        for (int y = open.getY(); y < sky; y++) level.setBlockAndUpdate(open.atY(y), Blocks.AIR.defaultBlockState());
        helper.assertTrue(!FabricBombHits.roofed(level, open.getX(), open.getY(), open.getZ()), "in the open: not roofed");
        level.setBlockAndUpdate(open.above(3), Blocks.STONE.defaultBlockState());
        helper.assertTrue(FabricBombHits.roofed(level, open.getX(), open.getY(), open.getZ()), "under a roof: sheltered");
        // a hit is found by the player's id in this level; an id not in it does nothing
        net.minecraft.server.level.ServerPlayer joined = helper.makeMockServerPlayerInLevel();
        try {
            FabricBombHits.apply(level, new BombHit(java.util.UUID.randomUUID(), 0, 0, 0, 1, 60, false, true, 6));
            helper.assertTrue(joined.getRemainingFireTicks() <= 0, "an unknown player is not hit");
            FabricBombHits.apply(level, new BombHit(joined.getUUID(), 0, 0, 0, 1, 60, false, true, 6));
            helper.assertTrue(joined.getRemainingFireTicks() > 0, "the player with the hit's id is set alight");
        } finally {
            level.getServer().getPlayerList().remove(joined);
        }
        helper.succeed();
    }

    /** A player places an item's block on top of {@code floor}, as a right click does. */
    private static void placeAbove(ServerLevel level, net.minecraft.world.entity.player.Player player, net.minecraft.world.item.Item item, BlockPos floor) {
        var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(floor).add(0, 0.5, 0), net.minecraft.core.Direction.UP, floor, false);
        var context = new net.minecraft.world.item.context.BlockPlaceContext(level, player, net.minecraft.world.InteractionHand.MAIN_HAND,
                new net.minecraft.world.item.ItemStack(item), hit);
        ((net.minecraft.world.item.BlockItem) item).place(context);
    }

    /** The runtime of a test's level and its reads as the engines see them. */
    private record WorldRuntimeOf(me.alex4386.typhon.core.world.WorldRuntime runtime) {
        WorldRuntimeOf(GameTestHelper helper) {
            this(TyphonMod.dimension(helper.getLevel()).runtime());
        }

        BlockKind kind(BlockPos pos) {
            return runtime.world.kind(pos.getX(), pos.getY(), pos.getZ());
        }
    }

    @GameTest
    public void theLevelsWeatherAndAnAtmosphereModReachTheAir(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        me.alex4386.typhon.core.world.WorldRuntime runtime = TyphonMod.dimension(level).runtime();
        float rain = level.getRainLevel(1f), thunder = level.getThunderLevel(1f);
        try {
            // the server thread owns the level and ticks the runtime: the weather is read on that tick
            level.setRainLevel(1f);
            level.setThunderLevel(1f);
            runtime.tick(1);
            me.alex4386.typhon.core.platform.Weather storm = runtime.weather();
            helper.assertTrue(storm.raining() && storm.thundering() && storm.level() == 1, "the storm reaches core: " + storm);
            me.alex4386.typhon.core.atmos.Atmosphere.Sample air = new me.alex4386.typhon.core.atmos.Atmosphere.Sample();
            runtime.atmosphere.sample(0, 0, runtime.settings.get(me.alex4386.typhon.core.settings.Settings.ATMOSPHERE_TROPOPAUSE), runtime.clockS(), air);
            double stormJet = air.windSpeed();
            helper.assertTrue(air.thundering && air.rainMPerS > 0, "rain and thunder in the air");
            level.setRainLevel(0f);
            level.setThunderLevel(0f);
            runtime.tick(1);
            helper.assertTrue(!runtime.weather().raining() && !runtime.weather().thundering(), "clear again: " + runtime.weather());
            runtime.atmosphere.sample(0, 0, air.tropopauseM, runtime.clockS(), air);
            helper.assertTrue(stormJet > air.windSpeed() && air.rainMPerS == 0, "the storm's wind was stronger: " + stormJet + " against " + air.windSpeed());
            // the test mod's entrypoint is this dimension's input
            helper.assertTrue(runtime.atmosphere.input() != null, "the atmosphere entrypoint gave an input");
            TestAtmosphere.eastWind = 12;
            runtime.atmosphere.sample(0, 0, 1000, runtime.clockS(), air);
            helper.assertTrue(air.windXMPerS == 12 && air.windZMPerS == 0, "the input drives the wind: " + air.windXMPerS);
        } finally {
            TestAtmosphere.eastWind = Double.NaN;
            level.setRainLevel(rain);
            level.setThunderLevel(thunder);
        }
        helper.succeed();
    }

    @GameTest
    public void theGeneratorGivesTheGroundWhereNothingIsLoaded(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        FabricWorld world = new FabricWorld(level);
        // a surface-model cell centre (4k + 2) far from anything loaded
        int x = (1 << 20) + 2, z = (1 << 20) + 2;
        helper.assertTrue(level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null, "the far chunk is not loaded");
        int y = world.generatorHeight(x, z);
        helper.assertTrue(level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null, "asking the generator loaded nothing");
        helper.assertTrue(y == me.alex4386.typhon.core.platform.HostWorld.UNKNOWN || y >= world.minY() && y < world.maxY(),
                "the generator's floor is inside the world: " + y);
        // the terrain model takes it where nobody observed the ground
        me.alex4386.typhon.core.terrain.Terrain terrain = new me.alex4386.typhon.core.terrain.Terrain(new me.alex4386.typhon.core.field.SurfaceModel(null));
        terrain.sources((a, b) -> me.alex4386.typhon.core.platform.HostWorld.UNKNOWN, world::generatorHeight, (a, b) -> level.getSeaLevel());
        terrain.require(x, z, x, z);
        while (!terrain.settled()) terrain.step(0, me.alex4386.typhon.core.job.StepBudget.unlimited());
        if (y != me.alex4386.typhon.core.platform.HostWorld.UNKNOWN) {
            helper.assertTrue(terrain.source(x, z) == me.alex4386.typhon.core.terrain.TerrainTile.GENERATOR, "the column's height is the generator's");
            helper.assertTrue(terrain.heldY(x, z) == y + 1, "the top of the generator's floor: " + terrain.heldY(x, z) + " against " + (y + 1));
        } else {
            helper.assertTrue(terrain.source(x, z) == me.alex4386.typhon.core.terrain.TerrainTile.ESTIMATE, "without a generator height, the estimate");
        }
        helper.assertTrue(level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null, "building the tile loaded nothing");
        helper.succeed();
    }

    @GameTest
    public void onlyTheRealSourceOfACommandOpensAWebSession(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        CommandSourceStack console = server.createCommandSourceStack();
        me.alex4386.typhon.remote.Invoker byConsole = FabricRemote.invoker(FabricCommands.sender(console));
        helper.assertTrue(byConsole != null && byConsole.console(), "the console may open a session");

        net.minecraft.server.level.ServerPlayer player = helper.makeMockServerPlayerInLevel();
        me.alex4386.typhon.remote.Invoker byPlayer = FabricRemote.invoker(FabricCommands.sender(player.createCommandSourceStack()));
        helper.assertTrue(byPlayer != null && player.getUUID().equals(byPlayer.player()), "a player opens a session of their own");

        // a command block (here the null source) that runs "execute as" the player is still a command block
        CommandSourceStack block = console.withSource(net.minecraft.commands.CommandSource.NULL);
        helper.assertTrue(FabricRemote.invoker(FabricCommands.sender(block)) == null, "a command block opens no session");
        helper.assertTrue(FabricRemote.invoker(FabricCommands.sender(block.withEntity(player))) == null,
                "nor one that runs the command as a player");
        helper.succeed();
    }

    // In a dimension of its own (a copy of the flat overworld, in the gametest data's flat_all_dimensions
    // preset), as the fissure test: it starts a guided eruption, whose products may outlive it.
    @GameTest(dimension = "typhon-test:guided")
    public void theCommandTreeIsRegisteredWhole(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        me.alex4386.typhon.core.command.CommandTree tree = FabricCommands.tree;
        java.util.Set<String> expected = new java.util.TreeSet<>();
        for (me.alex4386.typhon.core.command.Node n : tree.all()) {
            boolean shown = true;
            for (me.alex4386.typhon.core.command.Node up = n; up != null; up = up.parent()) shown &= tree.visible(up);
            if (shown) expected.add(n.path());
        }
        java.util.Set<String> registered = new java.util.TreeSet<>();
        com.mojang.brigadier.tree.RootCommandNode<CommandSourceStack> root = server.getCommands().getDispatcher().getRoot();
        for (String name : new String[] {"typhon", "volcano"}) walk(root.getChild(name), "/" + name, registered);
        helper.assertTrue(expected.equals(registered), "the dispatcher holds the tree: missing " + diff(expected, registered) + ", extra "
                + diff(registered, expected));
        java.util.Set<String> alias = new java.util.TreeSet<>();
        walk(root.getChild("vol"), "/volcano", alias);
        helper.assertTrue(alias.equals(registered.stream().filter(p -> p.startsWith("/volcano")).collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new))),
                "/vol is /volcano");
        helper.assertTrue(root.getChild("typhon").getChild("gaia").getChild("candidates") != null && root.getChild("typhon").getChild("gaia").getChild("spawn") == null,
                "what only the Paper plugin runs is not offered here");

        CommandSourceStack source = server.createCommandSourceStack().withLevel(level)
                .withPosition(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO))).withSuppressedOutput();
        FabricVolcano left = TyphonMod.volcanoes.get("treetest");
        if (left != null) TyphonMod.remove(left);
        server.getCommands().performPrefixedCommand(source, "typhon settings world scale.underground 50");
        server.getCommands().performPrefixedCommand(source, "typhon create treetest" + at(helper));
        FabricVolcano volcano = TyphonMod.volcanoes.get("treetest");
        helper.assertTrue(volcano != null && volcano.core.mode() == me.alex4386.typhon.core.plumbing.ControlMode.GUIDED, "created guided");
        server.getCommands().performPrefixedCommand(source, "vol treetest start hawaiian for 6h");
        // the style is solved on a worker and the conduit opens in a later tick of the world
        pumpUntil(volcano.in, () -> volcano.core.plumbing.conduit("main") != null, 20_000);
        me.alex4386.typhon.core.plumbing.ConduitState c = volcano.core.plumbing.conduit("main");
        helper.assertTrue(c != null && c.guidedStyle == me.alex4386.typhon.core.physics.EruptionClassifier.Style.HAWAIIAN
                && c.guidedTargetS == 6 * 3600, "a guided start through the dispatcher");
        server.getCommands().performPrefixedCommand(source, "volcano treetest stop");
        helper.assertTrue(volcano.core.plumbing.conduit("main") == null, "stopped");
        server.getCommands().performPrefixedCommand(source, "volcano treetest delete");
        helper.assertTrue(!TyphonMod.volcanoes.containsKey("treetest"), "deleted");
        helper.succeed();
    }

    private static void walk(com.mojang.brigadier.tree.CommandNode<CommandSourceStack> node, String path, java.util.Set<String> out) {
        out.add(path);
        for (com.mojang.brigadier.tree.CommandNode<CommandSourceStack> child : node.getChildren()) {
            if (child.getName().equals("args")) continue; // the trailing arguments, which the core parses
            String word = child instanceof com.mojang.brigadier.tree.ArgumentCommandNode<?, ?> ? "<" + child.getName() + ">" : child.getName();
            walk(child, path + " " + word, out);
        }
    }

    private static java.util.Set<String> diff(java.util.Set<String> a, java.util.Set<String> b) {
        java.util.Set<String> d = new java.util.TreeSet<>(a);
        d.removeAll(b);
        return d;
    }

    private static String budgetOf(me.alex4386.typhon.core.water.WaterBudget b) {
        return ": seated " + b.seatedKg + ", rain " + b.rainKg + ", fixed " + b.fixedKg + ", edge " + b.edgeKg + ", face " + b.faceKg
                + ", boiled " + b.boiledKg + ", conduit " + b.conduitKg + ", spring " + b.springKg + ", pools " + b.poolsKg;
    }

    /**
     * Blocks of a kind in the top of the columns around a vent (lava lies on the surface, wherever that
     * is), in loaded chunks only. Only the test's own plot: the next test's is 15 blocks along x, and
     * its lava is its own.
     */
    private static int count(FabricWorld world, int x, int y, int z, BlockKind kind) {
        int count = 0;
        for (int dx = -7; dx <= 7; dx++) {
            for (int dz = -7; dz <= 7; dz++) {
                if (!world.columnLoaded(x + dx, z + dz)) continue;
                int top = world.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x + dx, z + dz) - 1;
                for (int down = 0; down < 8 && top - down >= world.minY(); down++) {
                    if (world.kind(x + dx, top - down, z + dz) == kind) count++;
                }
            }
        }
        return count;
    }
}
