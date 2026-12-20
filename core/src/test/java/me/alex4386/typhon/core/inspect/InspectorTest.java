package me.alex4386.typhon.core.inspect;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.field.FieldSample;
import me.alex4386.typhon.core.testing.RuntimeRig;
import me.alex4386.typhon.core.visual.InspectCells;
import me.alex4386.typhon.core.visual.InspectControl;
import me.alex4386.typhon.core.visual.InspectState;
import me.alex4386.typhon.core.visual.Viewer;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.visual.VisualMessage;
import me.alex4386.typhon.core.visual.VisualProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** The inspect tool: sessions, pins, probe depth, what is sampled, and what a player with and without the mod is shown. */
class InspectorTest {
    private static List<VisualMessage> decoded(RuntimeRig.Received r) throws IOException {
        List<VisualMessage> out = new ArrayList<>();
        for (byte[] m : r.messages) out.add(VisualProtocol.decode(m));
        return out;
    }

    @Test
    void aSessionLivesFromOnToQuitAndMovesWithItsPlayer() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            Inspector inspect = rig.runtime.inspect;
            UUID alice = UUID.randomUUID();
            Viewer v = rig.runtime.feed.viewer(alice);
            v.look(true, 0, 100, 0);
            assertEquals(0, inspect.sessions());
            inspect.toggle(alice, true);
            assertEquals(1, inspect.sessions());
            assertTrue(v.subscribed(), "inspect on subscribes to the subsurface streams");
            rig.tick(inspect.updateTicks());
            RuntimeRig.Received got = rig.drain(alice, new RuntimeRig.Received());
            assertNotNull(got.view, "a vanilla client is shown a view");
            assertTrue(got.view.actionBar().contains("Etna"), got.view.actionBar());
            assertTrue(got.view.markers().length >= 4 && got.view.markers()[0] == 0 && got.view.markers()[1] == 100);

            inspect.toggle(alice, false);
            rig.tick(inspect.updateTicks());
            rig.drain(alice, got);
            assertEquals(1, got.hides, "turning inspect off removes the boss bar");
            assertFalse(v.subscribed());
            assertEquals(0, inspect.sessions());

            inspect.toggle(alice, true);
            assertEquals(1, inspect.pin(alice, 1, 99, 1, "vent"));
            InspectSession taken = inspect.take(alice);
            assertNull(inspect.find(alice), "taken out of this world");
            inspect.adopt(alice, taken);
            assertSame(taken, inspect.find(alice));
            assertEquals(1, inspect.find(alice).pinCount(), "pins come along");
            inspect.quit(alice);
            assertNull(inspect.find(alice));
            assertEquals(0, inspect.sessions());
        }
    }

    @Test
    void pinsKeepARingOfTheLastSamplesOfEveryLayer() throws IOException {
        Pin pin = new Pin(1, 2, 3, "a");
        InspectSample s = new InspectSample();
        for (int i = 0; i < Pin.HISTORY + 10; i++) {
            s.f.temperatureC = i;
            s.f.lavaThicknessM = 2 * i;
            pin.record(s, i * 20L, i * 72.0);
        }
        assertEquals(Pin.HISTORY, pin.held());
        assertEquals(Pin.HISTORY + 9, pin.value(InspectLayer.HEAT, 0));
        assertEquals(10, pin.value(InspectLayer.HEAT, Pin.HISTORY - 1));
        assertTrue(Double.isNaN(pin.value(InspectLayer.HEAT, Pin.HISTORY)), "older than the ring holds");
        assertEquals(2 * (Pin.HISTORY + 9), pin.value(InspectLayer.LAVA, 0), "every layer is kept, not only the one shown");
        float[] history = pin.history(InspectLayer.HEAT, 4);
        assertArrayEquals(new float[] {Pin.HISTORY + 6, Pin.HISTORY + 7, Pin.HISTORY + 8, Pin.HISTORY + 9}, history, "oldest first");
        assertEquals((Pin.HISTORY + 9) * 20L, pin.tick(0));
        assertEquals(72.0 * (Pin.HISTORY + 9), pin.clockS(0));

        try (RuntimeRig rig = new RuntimeRig(24)) {
            Inspector inspect = rig.runtime.inspect;
            UUID bob = UUID.randomUUID();
            rig.runtime.feed.viewer(bob).look(true, 5, 100, 5);
            inspect.toggle(bob, true);
            for (int i = 1; i <= InspectSession.MAX_PINS; i++) assertEquals(i, inspect.pin(bob, i, 90, 0, null));
            assertEquals(0, inspect.pin(bob, 99, 90, 0, null), "at most eight");
            assertEquals(-3, inspect.togglePin(bob, 3, 90, 0), "clicking a pinned block unpins it");
            assertEquals(3, inspect.togglePin(bob, 5, 100, 5), "and the free number is used again");
            assertTrue(inspect.unpin(bob, 8));
            assertFalse(inspect.unpin(bob, 8));
            long before = inspect.find(bob).pins[0].samples;
            rig.tick(2 * Inspector.PIN_TICKS);
            assertEquals(before + 2, inspect.find(bob).pins[0].samples, "one sample a second while inspect is on");
            List<String> table = inspect.pinsTable(bob);
            assertEquals(1 + 7, table.size(), table.toString());
            List<String> watch = inspect.watch(bob, 60);
            assertTrue(watch.get(1).contains("a minute"), watch.toString());
            assertEquals(7, inspect.unpinAll(bob));
        }
    }

    @Test
    void theSampleIsWhatTheFieldsSayAndSurvivesTheWire() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.magma(-4, 40, -4, 3, 45, 3, 1, RuntimeRig.BASALT);
            rig.tick(5);
            for (int[] at : new int[][] {{0, 42, 0}, {0, 100, 0}, {10, 60, -7}}) {
                InspectSample s = rig.runtime.inspect.sample(at[0], at[1], at[2]);
                FieldSample f = new FieldSample();
                rig.runtime.fields.sample(at[0], at[1], at[2], f);
                assertEquals(f.temperatureC, s.f.temperatureC);
                assertEquals(f.tableDepthM, s.f.tableDepthM);
                assertEquals(f.co2Ppm, s.f.co2Ppm);
                assertEquals(f.magmaFraction, s.f.magmaFraction);
                assertEquals(f.silicaWt, s.f.silicaWt, 0);
                assertEquals(f.lavaThicknessM, s.f.lavaThicknessM);
                assertEquals(f.upM, s.f.upM);
                assertEquals("Etna", s.volcano);
                float[] slots = s.slots();
                InspectSample back = new InspectSample().slots(slots, at[0], at[1], at[2], 0, 0, s.volcano, s.reservoirId);
                assertArrayEquals(slots, back.slots(), "a client rebuilds the same values");
                for (InspectLayer layer : InspectLayer.values()) assertNotNull(Inspector.line(layer, back));
            }
            InspectSample magma = rig.runtime.inspect.sample(0, 42, 0);
            assertTrue(magma.f.magmaFraction > 0.9, "magma in the cell: " + magma.f.magmaFraction);
            assertTrue(Inspector.line(InspectLayer.MAGMA, magma).startsWith(String.format(Locale.ROOT, "Magma %.1f wt%% SiO2", magma.f.silicaWt)),
                    Inspector.line(InspectLayer.MAGMA, magma));
            assertTrue(Inspector.line(InspectLayer.LAVA, magma).startsWith("No lava here"));
            assertEquals(magma.f.magmaFraction, InspectLayer.MAGMA.value(magma));
        }
    }

    @Test
    void theProbeSamplesBelowTheLookedAtBlock() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.magma(-4, 40, -4, 3, 45, 3, 1, RuntimeRig.BASALT);
            Inspector inspect = rig.runtime.inspect;
            UUID carol = UUID.randomUUID();
            rig.runtime.feed.viewer(carol).look(true, 0, 100, 0);
            inspect.toggle(carol, true);
            inspect.layer(carol, InspectLayer.MAGMA);
            assertEquals(58, inspect.depth(carol, 58));
            assertEquals(Inspector.MAX_DEPTH, inspect.depth(carol, 1 << 20), "clamped");
            inspect.depth(carol, 58);
            assertArrayEquals(new int[] {0, 42, 0}, inspect.target(carol));
            rig.tick(inspect.updateTicks());
            InspectSession s = inspect.find(carol);
            assertEquals(42, s.last.f.y);
            assertEquals(rig.runtime.fields.elevationM(0, 100, 0) - rig.runtime.fields.elevationM(0, 42, 0), s.last.probeM, 1e-9);
            assertTrue(s.last.probeM > 58, "underground blocks are longer than one metre: " + s.last.probeM);
            RuntimeRig.Received got = rig.drain(carol, new RuntimeRig.Received());
            assertTrue(got.view.actionBar().startsWith(String.format(Locale.ROOT, "-%.0f m Magma", s.last.probeM)), got.view.actionBar());
            assertTrue(got.view.barTitle().startsWith("Crystals"), got.view.barTitle());
        }
    }

    @Test
    void aClientWithTheModGetsMessagesAndAVanillaClientTheView() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            Inspector inspect = rig.runtime.inspect;
            UUID mod = UUID.randomUUID(), vanilla = UUID.randomUUID();
            Viewer m = rig.runtime.feed.viewer(mod), v = rig.runtime.feed.viewer(vanilla);
            m.mod(VisualProtocol.VERSION);
            m.at(0, 101, 0, 160);
            v.at(0, 101, 0, 160);
            m.look(true, 0, 100, 0);
            v.look(true, 0, 100, 0);
            assertFalse(VisualFeed.fallback(m, VisualFeed.Fallback.INSPECT_VIEW));
            assertTrue(VisualFeed.fallback(v, VisualFeed.Fallback.INSPECT_VIEW));
            assertTrue(VisualFeed.fallback(m, VisualFeed.Fallback.EFFECT_PARTICLES), "the mod does not draw effects yet");
            inspect.toggle(mod, true);
            inspect.toggle(vanilla, true);
            inspect.overlay(mod, true);
            inspect.pin(mod, 3, 100, 3, "rim");
            rig.tick(Inspector.OVERLAY_UPDATES * inspect.updateTicks());
            RuntimeRig.Received toMod = rig.drain(mod, new RuntimeRig.Received()), toVanilla = rig.drain(vanilla, new RuntimeRig.Received());
            assertNull(toMod.view, "no action bar for the mod: its panel shows it");
            assertNotNull(toVanilla.view);
            assertTrue(toVanilla.messages.isEmpty(), "a vanilla client gets no bytes");
            List<VisualMessage> got = decoded(toMod);
            InspectState state = (InspectState) got.stream().filter(x -> x instanceof InspectState).findFirst().orElseThrow();
            assertTrue(state.hasTarget() && state.x() == 0 && state.y() == 100 && state.volcano().equals("Etna"));
            assertEquals(InspectSample.SLOTS, state.values().length);
            assertEquals(1, state.pins().size());
            assertEquals("rim", state.pins().get(0).label());
            assertEquals(Inspector.WIRE_HISTORY, state.pins().get(0).history().length);
            InspectSample back = new InspectSample().slots(state.values(), state.x(), state.y(), state.z(), state.kind(), state.probeDepth(),
                    state.volcano(), state.reservoirId());
            assertEquals(toVanilla.view.actionBar(), Inspector.line(InspectLayer.OVERVIEW, back), "the HUD and the action bar say the same");
            InspectCells cells = (InspectCells) got.stream().filter(x -> x instanceof InspectCells).findFirst().orElseThrow();
            assertEquals(Inspector.OVERLAY_SIDE, cells.side());
            assertEquals(-16, cells.x0());
        }
    }

    @Test
    void controlsAreCheckedAndRateLimited() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            Inspector inspect = rig.runtime.inspect;
            UUID dave = UUID.randomUUID();
            rig.runtime.feed.viewer(dave).look(true, 2, 100, 2);
            assertFalse(inspect.control(dave, new InspectControl(InspectControl.ON, 0), false, 0), "without the permission");
            assertNull(inspect.find(dave));
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.ON, 0), true, 0));
            assertTrue(inspect.find(dave).on);
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.LAYER_NEXT, 0), true, 0));
            assertEquals(InspectLayer.HEAT, inspect.find(dave).layer);
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.LAYER_PREV, 0), true, 0));
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.LAYER_PREV, 0), true, 0));
            assertEquals(InspectLayer.AIRBORNE_ASH, inspect.find(dave).layer, "the cycle wraps");
            assertFalse(inspect.control(dave, new InspectControl(InspectControl.LAYER_SET, 99), true, 0));
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.PIN, 0), true, 0));
            assertEquals(2, inspect.find(dave).pins[0].x, "the looked-at block is pinned");
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.DEPTH, 12), true, 0));
            assertEquals(12, inspect.find(dave).probeDepth);
            for (int i = 0; i < 3; i++) inspect.control(dave, new InspectControl(InspectControl.OVERLAY_ON, 0), true, 0);
            assertFalse(inspect.control(dave, new InspectControl(InspectControl.OVERLAY_OFF, 0), true, 999), "the eleventh in a second is refused");
            assertTrue(inspect.find(dave).overlay);
            assertTrue(inspect.control(dave, new InspectControl(InspectControl.OVERLAY_OFF, 0), true, 1000), "the next second takes it");
            assertFalse(inspect.find(dave).overlay);
        }
    }

    @Test
    void theStressLayerIsTheVolcanosStressFieldAndTheMagmaLineHasTheForecast() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.tick(2);
            InspectSample s = rig.runtime.inspect.sample(5, 40, 3);
            var load = rig.volcano.plumbing.stressAt(5, 40, 3);
            assertNotNull(load, "rock under the volcano");
            assertEquals(load.ratio(), s.stressRatio, 0);
            assertEquals(load.strikeRad(), s.stressStrikeRad, 0);
            assertEquals(s.stressRatio, InspectLayer.STRESS.value(s), 0);
            assertTrue(Inspector.line(InspectLayer.STRESS, s).startsWith("Stress "), Inspector.line(InspectLayer.STRESS, s));
            assertTrue(Inspector.line(InspectLayer.MAGMA, s).contains("forecast:"), Inspector.line(InspectLayer.MAGMA, s));
            InspectSample back = new InspectSample().slots(s.slots(), 5, 40, 3, -1, 0, s.volcano, s.reservoirId);
            assertEquals(Inspector.line(InspectLayer.MAGMA, s), Inspector.line(InspectLayer.MAGMA, back), "a client with the mod shows the same line");
            assertEquals((float) s.stressRatio, (float) back.stressRatio, 0);
            assertTrue(Double.isNaN(rig.runtime.inspect.sample(5, 200, 3).stressRatio), "no stress in the air");
        }
    }

    /** Products P26f: the lahar layer is the last passage published over the column; the ice layer counts the snow and ice under it. */
    @Test
    void theLaharLayerShowsThePassageAndTheIceLayerTheIceUnderTheBlock() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            int ix = 40, iz = -40, top = rig.world.surfaceY(ix, iz);
            rig.world.fill(ix, iz, top + 1, top + 20, me.alex4386.typhon.core.platform.BlockKind.ICE);
            rig.tick(2);
            double now = rig.runtime.clockS();
            InspectSample none = rig.runtime.inspect.sample(36, 100, 36);
            assertTrue(Double.isNaN(none.laharDepthM));
            assertEquals("No lahar has passed here", Inspector.line(InspectLayer.LAHAR, none));
            rig.runtime.view().mudflow(36, 36, new me.alex4386.typhon.core.field.FieldView.Mudflow(now - 10, now + 600, 2.5f, 6, 6, 0, 1800, 0.45f));
            rig.runtime.view().publish();
            InspectSample s = rig.runtime.inspect.sample(37, 100, 38);
            assertEquals(2.5, s.laharDepthM, 1e-6);
            assertEquals(1, s.laharFlowing);
            assertEquals(2.5, InspectLayer.LAHAR.value(s), 1e-6);
            String line = Inspector.line(InspectLayer.LAHAR, s);
            assertTrue(line.startsWith("Lahar flowing: 2.50 m deep at 6.0 m/s, 45 % sediment"), line);
            InspectSample back = new InspectSample().slots(s.slots(), 37, 100, 38, -1, 0, s.volcano, s.reservoirId);
            assertEquals(line, Inspector.line(InspectLayer.LAHAR, back), "a client with the mod shows the same line");
            // the ice: asked for at the first look, counted once the column is read
            rig.runtime.inspect.sample(ix, top + 21, iz);
            rig.tick(4);
            InspectSample ice = rig.runtime.inspect.sample(ix, top + 21, iz);
            double mpb = rig.runtime.domainAt(ix, iz).scale.metresPerBlock();
            assertEquals(20 * mpb, ice.iceM, 1e-9, Inspector.line(InspectLayer.ICE, ice));
            assertTrue(ice.iceHeadM == ice.iceHeadM, "Shreve's head at the bed");
            assertTrue(Inspector.line(InspectLayer.ICE, ice).startsWith("Ice "), Inspector.line(InspectLayer.ICE, ice));
            assertTrue(Double.isNaN(ice.vaultWaterM3), "no vault near");
        }
    }

    /**
     * Products P22e: the flank layer is the lowest factor of safety of the search covering the column, and the forecast lists
     * the flanks least stable first. The search is a 300 m cone at 30° (c 433 kPa, φ 30°, λ 0.125) on 10 m blocks, run on
     * held workers here and handed to the runtime.
     */
    @Test
    void theFlankLayerShowsTheLowestFThroughTheColumnAndTheForecastTheLeastStableFlankFirst() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.tick(2);
            long uid = rig.volcano.uid();
            me.alex4386.typhon.core.settings.GeoScale scale = new me.alex4386.typhon.core.settings.GeoScale(10, 10, 0, 1);
            double tan = Math.tan(Math.toRadians(30));
            java.util.ArrayDeque<Runnable> held = new java.util.ArrayDeque<>();
            var solvers = new me.alex4386.typhon.core.products.Solvers(held::add);
            var applies = new me.alex4386.typhon.core.products.ApplyQueue();
            var fs = new me.alex4386.typhon.core.products.flank.FlankStability(solvers,
                    new me.alex4386.typhon.core.products.flank.FlankStability.World() {
                        @Override
                        public me.alex4386.typhon.core.products.flank.FlankStability.Volcano volcano(long u) {
                            return u == uid ? new me.alex4386.typhon.core.products.flank.FlankStability.Volcano(0, 0, scale) : null;
                        }

                        @Override
                        public double surfaceY(int x, int z) {
                            return 10 + Math.max(0, 30 - Math.hypot(x + 0.5, z + 0.5) * tan);
                        }

                        @Override
                        public void inputs(long u, int x, int z, double groundM, double reliefM, int from, int to,
                                me.alex4386.typhon.core.products.flank.FlankStability.ColumnInputs out) {
                            out.uniform(from, to, 433e3, tan);
                            out.unitWeight = 20e3;
                        }
                    });
            InspectSample none = rig.runtime.inspect.sample(30, 100, 0);
            assertTrue(Double.isNaN(none.flankF), "no search yet");
            assertEquals("Flank: no stability search covers this column", Inspector.line(InspectLayer.FLANK, none));
            fs.request(uid);
            for (int t = 0; t < 1_000_000 && (fs.busy(uid) || solvers.inFlight() > 0 || !applies.isEmpty() || !held.isEmpty()); t++) {
                me.alex4386.typhon.core.job.StepBudget b = me.alex4386.typhon.core.job.StepBudget.ofUnits(10_000);
                fs.step(b);
                solvers.step(b, applies);
                applies.drain(b);
                while (!held.isEmpty()) held.poll().run();
            }
            assertNotNull(fs.map(uid).result, "searched");
            rig.runtime.products.flank(fs);
            InspectSample s = rig.runtime.inspect.sample(30, 100, 0);
            double minF = fs.map(uid).minF(30, 0);
            assertTrue(minF > 1 && minF < 10, "a flank column's F " + minF);
            assertEquals(minF, s.flankF, 0);
            assertEquals(minF, InspectLayer.FLANK.value(s), 0);
            assertTrue(s.flankVolumeM3 > 0);
            String line = Inspector.line(InspectLayer.FLANK, s);
            assertTrue(line.startsWith(String.format(Locale.ROOT, "Flank F %.2f on the least stable surface through here", minF)), line);
            InspectSample back = new InspectSample().slots(s.slots(), 30, 100, 0, -1, 0, s.volcano, s.reservoirId);
            assertEquals(line, Inspector.line(InspectLayer.FLANK, back), "a client with the mod shows the same line");
            assertTrue(InspectLayer.FLANK.quantise(minF) > 0, "the overlay shows it");
            assertEquals(255, InspectLayer.FLANK.quantise(0.8), "failing ground is the brightest");
            // the forecast: each flank's least stable surface, least stable first
            var flanks = fs.flanks(uid);
            var reversed = new ArrayList<>(flanks);
            java.util.Collections.reverse(reversed);
            var fc = me.alex4386.typhon.core.plumbing.Forecast.of(rig.volcano.plumbing, null).withFlanks(reversed);
            assertEquals(flanks, fc.flanks());
            assertEquals(fs.map(uid).result.global.f(), fc.flanks().getFirst().factorOfSafety(), 0);
            for (int k = 1; k < fc.flanks().size(); k++)
                assertTrue(fc.flanks().get(k - 1).factorOfSafety() <= fc.flanks().get(k).factorOfSafety(), fc.flanks().toString());
        }
    }

    /** Products P27b: the overview line says the punishing layer is on, with its odds and the bombs' reach, only where it is on and disclosed. */
    @Test
    void theOverviewDisclosesThePunishingLayerWhereItIsOn() throws IOException {
        try (RuntimeRig rig = new RuntimeRig(24)) {
            rig.tick(2);
            String off = Inspector.line(InspectLayer.OVERVIEW, rig.runtime.inspect.sample(0, 100, 0));
            assertFalse(off.contains("punishing"), off);
            rig.runtime.settings.set(me.alex4386.typhon.core.settings.Settings.PUNISHING_ENABLED, 1);
            rig.runtime.settings.set(me.alex4386.typhon.core.settings.Settings.PUNISHING_BOMBS_PLAYER_ODDS, 0.25);
            InspectSample s = rig.runtime.inspect.sample(0, 100, 0);
            String on = Inspector.line(InspectLayer.OVERVIEW, s);
            assertTrue(on.contains("punishing layer on") && on.contains("odds 0.25") && on.contains("1.25x"), on);
            assertTrue(s.bombReachM >= 0, "the reach the bombs give now");
            InspectSample back = new InspectSample().slots(s.slots(), 0, 100, 0, -1, 0, s.volcano, s.reservoirId);
            assertEquals(on, Inspector.line(InspectLayer.OVERVIEW, back), "a client with the mod shows the same line");
            rig.runtime.settings.set(me.alex4386.typhon.core.settings.Settings.PUNISHING_DISCLOSE, 0);
            String hidden = Inspector.line(InspectLayer.OVERVIEW, rig.runtime.inspect.sample(0, 100, 0));
            assertFalse(hidden.contains("punishing"), hidden);
        }
    }
}
