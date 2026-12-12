package me.alex4386.typhon.core.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.gas.GasBudget;
import me.alex4386.typhon.core.gas.GasSpecies;
import me.alex4386.typhon.core.heat.HeatBudget;
import me.alex4386.typhon.core.heat.HeatSink;
import me.alex4386.typhon.core.heat.HeatSource;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.water.CaveObserver;
import me.alex4386.typhon.core.water.WaterBudget;
import me.alex4386.typhon.core.water.WaterPatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongConsumer;

/**
 * Groundwater, hydrothermal heat and gas as a host runs them: fed by what the cave observer and the
 * surface probes read from the world, shown through the fields, the view and the inspect line, kept
 * across a save, and never written into the world as a block.
 */
class SubsurfaceWaterGasTest {
    static final long NO_LIMIT = Long.MAX_VALUE;
    static final int FLOOR = 66;

    @TempDir
    Path dir;

    private final List<String> log = new ArrayList<>();
    private final StoreIo io = StoreIo.inline((level, message) -> log.add(message));

    /** A world that counts the water anything places in it. */
    static final class CountingWorld extends TestWorld {
        int waterPlaced, placed;

        @Override
        public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes) {
            placed += n;
            for (int i = 0; i < n; i++) if (kinds[i] == BlockKind.WATER) waterPlaced++;
            super.place(n, xs, ys, zs, kinds, modes);
        }
    }

    /**
     * Scoria from the bottom to Y 66 (the datum is the sea level, 63) with a lava sea in a cave at the
     * bottom, a pond, a cave with air over its water, a cave full of water and a pocket of lava.
     */
    private static CountingWorld world() {
        CountingWorld world = new CountingWorld();
        for (int x = -48; x < 96; x++) {
            for (int z = -48; z < 96; z++) {
                world.fill(x, z, -64, -55, BlockKind.LAVA);
                world.fill(x, z, -50, FLOOR, BlockKind.SCORIA);
            }
        }
        for (int x = 16; x < 32; x++) for (int z = 16; z < 32; z++) world.set(x, FLOOR + 1, z, BlockKind.WATER);
        for (int x = 32; x < 48; x++) for (int z = 0; z < 16; z++) {
            world.fill(x, z, 50, 51, BlockKind.WATER);
            world.set(x, 52, z, BlockKind.AIR);
        }
        for (int x = 0; x < 16; x++) for (int z = 32; z < 48; z++) world.fill(x, z, 50, 51, BlockKind.WATER);
        for (int x = 36; x < 40; x++) for (int z = 36; z < 40; z++) world.fill(x, z, 20, 22, BlockKind.LAVA);
        return world;
    }

    private static SettingsLayer global() {
        // these tests were written when the slow domain ran 1000 times faster by default and the source was 5 km down in every world; they keep both explicitly
        SettingsLayer global = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
        global.set(Settings.SPEED_PLUMBING, 1000);
        global.set(Settings.SCALE_MELT_SOURCE_DEPTH, 5000); // and a source 5 km down rather than 40 m a block
        return global;
    }

    /** An intrusion: a steady supply of heat into one cell. */
    private static HeatSource intrusion(int x, int y, int z, double watts) {
        return new HeatSource() {
            @Override
            public void deliver(double fromS, double toS, HeatSink sink) {
                sink.addJ(x, y, z, watts * (toS - fromS));
            }

            @Override
            public void sections(LongConsumer sectionKeys) {
                sectionKeys.accept(Keys.sectionOf(x, y, z));
            }
        };
    }

    private static void run(WorldRuntime runtime, int calls, int ticksEach) {
        for (int i = 0; i < calls; i++) {
            runtime.tick(ticksEach, NO_LIMIT);
            runtime.serveAll();
        }
    }

    @Test
    void theWorldFeedsTheGroundwaterAndNothingWritesWater() throws IOException {
        CountingWorld world = world();
        world.saveDirectory = dir;
        double head, lakeHead, steam, clock, shallow, boiled;
        List<CaveObserver.LavaPocket> pockets;
        long uid;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            // as a host does when the world opens: the lava level is looked for before any volcano is made
            runtime.observeLavaLevel(60, 60);
            for (int i = 0; i < 10_000 && runtime.lavaLevelScans() > 0; i++) runtime.serveAll();
            WorldVolcano volcano = runtime.create("Etna", 60, FLOOR + 1, 60);
            uid = volcano.uid();
            assertEquals(-55, runtime.profile().lavaLevelY(), "the lava sea was found");
            GeoScale scale = volcano.domain().scale;
            runtime.settings.set(Settings.WATER_SCAN_SECTIONS_PER_TICK, 512);
            runtime.settings.set(Settings.WATER_INITIAL_DEPTH, 0);
            assertEquals(0, runtime.water.patchCount(), "no heat, no groundwater patch");
            assertEquals(0, runtime.caves.asked);

            // 80 MW into the rock 100 m under the ground
            runtime.heat.addSource(intrusion(8, 61, 8, 8e7));
            run(runtime, 40, 1);
            assertEquals(1, runtime.water.patchCount(), "the heat brought the patch over it");
            assertTrue(runtime.caves.asked > 0 && runtime.caves.observed > 0, "and the cave observer reads the sections under it");
            run(runtime, 200, 1);

            // what holds the heads: the pond, the open cave, the flooded cave from below
            assertEquals(WaterPatch.FIXED_SURFACE, runtime.water.flags(22, 22));
            lakeHead = runtime.water.headM(22, 22);
            assertEquals(scale.elevationM(FLOOR + 2), lakeHead, 1e-6, "the pond's surface");
            assertEquals(0, runtime.water.flags(4, 20), "dry land beside it is free");
            assertEquals(WaterPatch.FIXED_AQUIFER, runtime.water.flags(40, 8));
            assertEquals(scale.elevationM(52), runtime.water.headM(40, 8), 1e-6, "the water surface in the cave");
            assertEquals(WaterPatch.AQUIFER_FLOOR, runtime.water.flags(8, 40));
            assertTrue(runtime.water.headM(8, 40) >= scale.elevationM(52) - 1e-6);
            assertEquals(51.5f, runtime.reads.channel("aquiferY").get(40, 8), "the channel: Y of the top water block, and a half for an open surface");
            assertEquals(51f, runtime.reads.channel("aquiferY").get(8, 40));
            assertTrue(Float.isNaN(runtime.reads.channel("aquiferY").get(4, 4)));
            pockets = runtime.caves.lavaPockets();
            assertEquals(1, pockets.size(), pockets.toString());
            assertEquals(new CaveObserver.LavaPocket(pockets.get(0).x(), 22, pockets.get(0).z(), 48), pockets.get(0));
            assertTrue(pockets.get(0).x() >= 36 && pockets.get(0).x() < 40 && pockets.get(0).z() >= 36 && pockets.get(0).z() < 40);
            assertEquals(22f, runtime.reads.channel("lavaPocketY").get(pockets.get(0).x(), pockets.get(0).z()));

            // days later the ground over the intrusion steams
            int calls = 0;
            while (calls < 600 && !(runtime.water.steamFluxKgPerM2S(8, 8) > 0)) {
                run(runtime, 10, 1000);
                calls += 10;
            }
            double days = runtime.clockS() / 86_400;
            assertTrue(runtime.water.steamFluxKgPerM2S(8, 8) > 0 && days < 20, "steam after " + days + " days");
            run(runtime, 20, 1000);
            steam = runtime.fields.steamFluxKgPerM2S(8, 8);
            assertTrue(steam > 0);
            double air = runtime.airC(8, 8);
            assertTrue(runtime.fields.groundC(8, 8) > air + 30, "hot ground: " + runtime.fields.groundC(8, 8) + " °C under air of " + air);
            assertEquals(runtime.fields.groundC(8, 8), runtime.view().groundC(8, 8), 0.05, "the view shows the shallow temperature (to its 0.05 K quantum)");
            assertEquals(runtime.water.shallowC(8, 8), runtime.view().groundC(8, 8), 0.05);

            // the column boils all the way up: gas let out under it meets no water. Read before the gas:
            // its acid turns the ground to clay, which wakes the water for passes of a few seconds, and
            // how far a column boils in such a short pass is not the steady state (S8 step 5)
            assertEquals(0, runtime.water.scrubLengthM(8, 8, 100));
            assertTrue(runtime.water.scrubLengthM(70, 70, 100) > 0);

            // gas let out under the steaming column comes out with the steam; elsewhere it waits in the ground
            runtime.gas.injectSubsurface(8, 61, 8, GasSpecies.CO2, 5e4, uid);
            runtime.gas.injectSubsurface(8, 61, 8, GasSpecies.SO2, 500, uid);
            runtime.gas.injectSubsurface(70, 40, 70, GasSpecies.CO2, 1e4, uid);
            run(runtime, 3, 1);
            assertTrue(runtime.fields.ppm(GasSpecies.CO2, 8, FLOOR + 1, 8) > 1000, "CO2 at the fumarole: " + runtime.fields.ppm(GasSpecies.CO2, 8, FLOOR + 1, 8));
            assertTrue(runtime.gas.inTransitKg(GasSpecies.CO2, 70, 70) > 9e3, "no steam there: the gas is on its way");
            GasBudget gas = runtime.gas.budget(uid);
            assertEquals(5e4, gas.releasedKg[GasSpecies.CO2.ordinal()], 1, "all of it, and a first trace of the other");
            assertEquals(0, gas.scrubbedKg[GasSpecies.SO2.ordinal()], "water that boils all the way up scrubs nothing: a dry fumarole");
            assertTrue(runtime.fields.ppm(GasSpecies.SO2, 8, FLOOR + 1, 8) + runtime.fields.ppm(GasSpecies.H2S, 8, FLOOR + 1, 8) > 0);
            for (GasSpecies species : new GasSpecies[] {GasSpecies.CO2, GasSpecies.SO2, GasSpecies.H2S})
                assertEquals(runtime.gas.totalBudget().expectedHeldKg(species), runtime.gas.heldKg(species), 1e-6, species + " is booked");

            // the inspect line is what the fields say, for whoever looks
            FieldSample sample = new FieldSample();
            runtime.fields.sample(8, FLOOR, 8, sample);
            assertEquals(runtime.water.tableDepthM(8, 8), sample.tableDepthM, 1e-9);
            assertEquals(runtime.fields.steamFluxKgPerM2S(8, 8), sample.steamFluxKgPerM2S, 1e-12);
            assertEquals(runtime.fields.ppm(GasSpecies.CO2, 8, FLOOR, 8), sample.co2Ppm, 1e-9);
            me.alex4386.typhon.core.inspect.InspectSample inspected = runtime.inspect.sample(8, FLOOR, 8);
            for (InspectLayer layer : InspectLayer.values()) assertEquals(Inspector.line(layer, inspected), runtime.inspect.line(layer, 8, FLOOR, 8));
            assertTrue(runtime.inspect.line(InspectLayer.HEAT, 8, FLOOR, 8).startsWith(String.format(java.util.Locale.ROOT, "Heat %.0f C", sample.temperatureC)));
            assertTrue(runtime.inspect.line(InspectLayer.WATER, 8, FLOOR, 8)
                    .startsWith(String.format(java.util.Locale.ROOT, "Water table %.1f m below", runtime.fields.waterTableDepthM(8, 8))));
            assertTrue(runtime.inspect.line(InspectLayer.GAS, 8, FLOOR, 8).startsWith(String.format(java.util.Locale.ROOT, "CO2 %.0f ppm", sample.co2Ppm)));
            Map<UUID, String> shown = new HashMap<>();
            UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
            runtime.inspect.toggle(alice, true);
            runtime.inspect.layer(alice, InspectLayer.WATER);
            runtime.inspect.toggle(bob, true);
            runtime.inspect.layer(bob, InspectLayer.GAS);
            me.alex4386.typhon.core.visual.Viewer a = runtime.feed.viewer(alice), b = runtime.feed.viewer(bob);
            a.look(true, 8, FLOOR, 8);
            b.look(false, 0, 0, 0);
            int every = runtime.inspect.updateTicks();
            for (int i = 0; i < every; i++) runtime.tick(1, NO_LIMIT);
            for (UUID who : new UUID[] {alice, bob}) {
                runtime.feed.drain(who, new me.alex4386.typhon.core.visual.VisualFeed.Out() {
                    public void send(byte[] message) {}

                    public void show(me.alex4386.typhon.core.inspect.InspectView view) {
                        shown.put(who, view.actionBar());
                    }

                    public void hide() {}
                });
            }
            assertEquals(2, runtime.inspect.sessions(), "one session per player");
            assertEquals(runtime.inspect.line(InspectLayer.WATER, 8, FLOOR, 8), shown.get(alice));
            assertEquals("Gas: look at a block", shown.get(bob));
            runtime.inspect.quit(bob);
            assertEquals(1, runtime.inspect.sessions(), "a player who leaves takes the session along");

            // the debug listings name the new engines
            List<String> engines = runtime.diagnostics.engines();
            for (String start : new String[] {"water budget", "gas budget", "caves:", "water ", "gas ", "caves "})
                assertTrue(engines.stream().anyMatch(line -> line.startsWith(start)), start + " in " + engines);
            List<String> cell = runtime.diagnostics.cell(22, FLOOR, 22);
            assertTrue(cell.stream().anyMatch(line -> line.contains("held by surface water")), cell.toString());

            // the books
            WaterBudget water = runtime.water.totalBudget();
            double[] balance = runtime.water.balanceKg();
            assertTrue(Math.abs(balance[0] - balance[1]) < 1e-9 * balance[2], "water: " + balance[0] + " against " + balance[1]);
            assertEquals(runtime.water.hydrothermal.steamKg, water.boiledKg, water.boiledKg * 1e-9);
            HeatBudget heat = runtime.heat.budget;
            assertEquals(runtime.water.hydrothermal.steamKg * 2.26e6, heat.steamJ, heat.steamJ * 1e-9);
            assertEquals(heat.expectedJ(), runtime.heat.energyJ(), 1e-9 * (heat.sourceJ + heat.steamJ + heat.lostToAirJ), "every joule is booked");

            head = runtime.water.headM(8, 8);
            clock = runtime.clockS();
            steam = runtime.water.steamFluxKgPerM2S(8, 8); // of the last pass: boiling comes in pulses
            shallow = runtime.water.shallowC(8, 8);
            boiled = runtime.heat.budget.steamJ;
            assertTrue(runtime.save().regionsWritten() >= 3, "heat.cells, water.columns, gas.surface and field.surface");
            assertFalse(runtime.save().wroteAnything(), "nothing stepped, nothing is written");
        }
        assertTrue(log.isEmpty(), log.toString());
        assertEquals(0, world.waterPlaced, "groundwater is simulated only");
        assertEquals(0, world.placed, "and so is everything else here");

        int reads = world.sectionReads;
        try (WorldRuntime runtime = WorldRuntime.open(world, "w", global(), io)) {
            assertEquals(clock, runtime.clockS());
            assertEquals(reads, world.sectionReads, "from the files");
            assertEquals(head, runtime.water.headM(8, 8), 1e-9, "the heads are kept as they were");
            assertEquals(lakeHead, runtime.water.headM(22, 22), 1e-9);
            assertEquals(WaterPatch.FIXED_SURFACE, runtime.water.flags(22, 22));
            assertEquals(WaterPatch.FIXED_AQUIFER, runtime.water.flags(40, 8));
            assertEquals(WaterPatch.AQUIFER_FLOOR, runtime.water.flags(8, 40));
            assertEquals(steam, runtime.water.steamFluxKgPerM2S(8, 8), 1e-12);
            assertEquals(shallow, runtime.water.shallowC(8, 8), 1e-9);
            assertTrue(shallow > 60, "the ground is still hot: " + shallow);
            assertEquals(boiled, runtime.heat.budget.steamJ);
            assertEquals(pockets, runtime.caves.lavaPockets(), "world.json keeps the lava pockets");
            GasBudget gas = runtime.gas.budget(uid);
            assertEquals(6e4, gas.injectedSubsurfaceKg[GasSpecies.CO2.ordinal()], 1e-6, "and the gas budgets");
            assertTrue(runtime.gas.inTransitKg(GasSpecies.CO2, 70, 70) > 9e3, "gas.surface keeps what is on its way");
            assertTrue(runtime.gas.acidDosePpmS(8, 8) > 0, "and the acid the ground took");
            runtime.heat.addSource(intrusion(8, 61, 8, 8e7)); // sources are the host's to add again
            run(runtime, 40, 1000);
            double[] balance = runtime.water.balanceKg();
            assertTrue(Math.abs(balance[0] - balance[1]) < 1e-9 * balance[2], "water after the reopen: " + balance[0] + " against " + balance[1]);
            assertTrue(runtime.heat.budget.steamJ > boiled, "and it steams on");
            assertNull(runtime.volcano("Vesuvius"));
        }
        assertTrue(log.isEmpty(), log.toString());
        assertEquals(0, world.waterPlaced + world.placed);
    }
}
