package me.alex4386.typhon.core.radiant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.testing.RuntimeRig;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldRuntime;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The two switches of radiant heat (P29): off, the world runs as without them; turning one off leaves nothing behind. */
class RadiantToggleTest {
    /** A flow fed at 40 m³/s on bare rock, for {@code ticks}: the field's, the ledger's and the blocks' state, and the radiant counters. */
    static long[] flow(boolean on, int ticks) throws IOException {
        try (RuntimeRig rig = new RuntimeRig(48)) {
            WorldRuntime runtime = rig.runtime;
            runtime.settings.set(Settings.EFFECTS_RADIANT_HARM, on ? 1 : 0);
            runtime.settings.set(Settings.EFFECTS_RADIANT_IGNITION, on ? 1 : 0);
            LavaConfig config = new LavaConfig();
            config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
            LavaField field = rig.volcano.lava("main", config, rig.volcano.record.ventX, rig.volcano.record.ventZ);
            field.source(0, 0, 40, RuntimeRig.BASALT);
            List<RadiantIgnition.Event> events = new ArrayList<>();
            for (int t = 0; t < ticks; t++) {
                rig.tick(1);
                runtime.drainIgnitions(events::add);
            }
            long blocks = 17;
            for (int x = -48; x < 48; x++)
                for (int z = -48; z < 48; z++)
                    for (int y = 95; y <= 115; y++) blocks = blocks * 31 + rig.world.kind(x, y, z).ordinal();
            RadiantField radiant = runtime.radiant;
            System.out.printf("switches %s: %d cells; radiant passes %d, batches %d, scans %d, sections wanted %d, candidates %d, events %d%n",
                    on ? "on" : "off", field.stats().cells(), radiant.passes, radiant.batches, radiant.scans, radiant.sections.wanted(),
                    radiant.lastCandidates, events.size());
            return new long[] {field.stateHash(), Double.doubleToLongBits(runtime.lava.deposits.bookedM), runtime.lava.deposits.hotColumns(),
                    blocks, radiant.passes, radiant.batches, radiant.scans, radiant.sections.wanted(), events.size()};
        }
    }

    @Test
    void bothSwitchesOffOrOnGiveTheSameWorld() throws IOException {
        long[] off = flow(false, 300), on = flow(true, 300);
        // no entities and nothing that burns: the radiant work is read-only
        assertEquals(Arrays.toString(Arrays.copyOf(off, 4)), Arrays.toString(Arrays.copyOf(on, 4)), "lava, ledger and block state");
        assertTrue(on[4] > 0 && on[6] > 0, "switched on, the sources are copied and the candidates scanned");
        assertEquals(0, on[8], "nothing burns");
        // switched off, no radiant work is counted and the section store wants nothing
        for (int i = 4; i < 9; i++) assertEquals(0, off[i], "counter " + i);
    }

    @Test
    void turningIgnitionOffClearsProgressAndQueue() {
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100);
        RadiantFieldTest.Rig rig = new RadiantFieldTest.Rig(world);
        boolean[] ignite = {true};
        rig.field.ignitionGate = () -> ignite[0];
        LavaField pond = rig.field(RadiantFieldTest.unbounded());
        pond.add(0, 0, 9 * 5 * RadiantFieldTest.SCALE.columnAreaM2(), RadiantFieldTest.BASALT);
        for (int t = 0; t < 20; t += 10) {
            rig.lava.advance(world, 10);
            pond.step(world, 10);
        }
        rig.field.passNow();
        int top = Integer.MIN_VALUE;
        RadianceSources src = rig.field.sources();
        for (int i = 0; i < src.elements(); i++) top = Math.max(top, (int) src.ey[i]);
        // planks over the pond: they heat up, and are posted
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) rig.blocks.put(RadiantFieldTest.Rig.pos(x, top + 1, z), BlockKind.VEGETATION);
        for (int tick = 0; tick < 400 && rig.field.ignition.waiting() == 0; tick++) {
            rig.lava.clock(rig.lava.clockS() + 3.6);
            rig.tick();
            rig.serve();
        }
        assertTrue(rig.field.ignition.waiting() > 0, "posted");
        assertTrue(rig.field.sections.wanted() > 0);
        ignite[0] = false;
        rig.tick();
        assertEquals(0, rig.field.ignition.waiting(), "the queue is cleared");
        assertEquals(0, rig.field.ignition.tracked(), "the progress is cleared");
        assertEquals(0, rig.field.sections.wanted(), "no receivers, no candidate boxes: nothing is wanted");
        // on again: it starts clean, and the first pass steps nothing
        long passes = rig.field.ignition.passes;
        ignite[0] = true;
        for (int tick = 0; tick < 3; tick++) {
            rig.lava.clock(rig.lava.clockS() + 3.6);
            rig.tick();
            rig.serve();
        }
        assertTrue(rig.field.ignition.passes > passes);
        assertEquals(0, rig.field.ignition.waiting());
        assertFalse(rig.field.ignition.tracked() > 0);
    }
}
