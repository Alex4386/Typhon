package me.alex4386.typhon.core.radiant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.testing.TerrainWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Setting blocks alight by radiant heat (P29, step R4). */
class RadiantIgnitionTest {
    static final int WP = RadiantIgnition.WOOD_PILOTED, WS = RadiantIgnition.WOOD_SPONTANEOUS, FP = RadiantIgnition.FINE_PILOTED;

    @Test
    void noWoodIgnitesBelowItsCriticalFlux() {
        assertEquals(Double.POSITIVE_INFINITY, RadiantIgnition.ignitionS(WP, 13.39));
        assertTrue(Double.isFinite(RadiantIgnition.ignitionS(WP, 13.4)));
        assertEquals(Double.POSITIVE_INFINITY, RadiantIgnition.ignitionS(WS, 25.39));
        assertTrue(Double.isFinite(RadiantIgnition.ignitionS(WS, 25.4)));
        // however long the exposure, under the critical flux nothing builds up
        assertEquals(0, RadiantIgnition.advance(0.9, WP, 13.3, 1e9));
        assertEquals(0, RadiantIgnition.advance(0.9, WS, 25.3, 1e9));
        assertEquals(0, RadiantIgnition.advance(0.9, FP, 19.9, 1e9));
    }

    @Test
    void noFineFuelIgnitesWithoutAFlameAtAnyFlux() {
        for (int mode = 0; mode < RadiantIgnition.MODES; mode++) {
            // whatever the flux, a fine fuel with no flame near is never lit
            assertFalse(RadiantIgnition.lights(mode, true, true, false, true), "mode " + mode);
        }
        assertTrue(RadiantIgnition.piloted(FP));
        assertTrue(RadiantIgnition.lights(FP, true, true, true, true));
        // and a fine-fuel event never lights wood, nor a wood event a fine fuel
        assertFalse(RadiantIgnition.lights(FP, true, false, true, true));
        assertFalse(RadiantIgnition.lights(WS, true, true, true, true));
        // wood: spontaneous without a flame, piloted only with one
        assertTrue(RadiantIgnition.lights(WS, true, false, false, true));
        assertFalse(RadiantIgnition.lights(WP, true, false, false, true));
        assertTrue(RadiantIgnition.lights(WP, true, false, true, true));
        // nothing that does not burn, and nothing with fire spread off
        assertFalse(RadiantIgnition.lights(WS, false, false, true, true));
        assertFalse(RadiantIgnition.lights(WS, true, false, true, false));
    }

    @Test
    void theTimeLaws() {
        double p134 = RadiantIgnition.ignitionS(WP, 13.4), p20 = RadiantIgnition.ignitionS(WP, 20), s30 = RadiantIgnition.ignitionS(WS, 30);
        System.out.printf("wood piloted: %.0f s (%.1f min) at 13.4 kW/m², %.0f s at 20; spontaneous %.0f s at 30%n", p134, p134 / 60, p20, s30);
        assertEquals(41, p134 / 60, 0.5);
        assertEquals(222, p20, 1);
        assertEquals(134, s30, 1);
        double f50 = RadiantIgnition.ignitionS(FP, 50), f20 = RadiantIgnition.ignitionS(FP, 20);
        System.out.printf("fine fuel piloted, MC 100 %%: %.1f s at 50 kW/m², %.1f s at 20 (q0 = 0)%n", f50, f20);
        assertEquals(0.3199 * 100 + 10.81, f50, 1e-9);
        assertEquals(f50 * 50 / 20, f20, 1e-9);
    }

    @Test
    void theSpontaneousFactorIsHeldAbove70() {
        assertEquals(2.43, RadiantIgnition.spontaneousFactor(25), 0.01, "Babrauskas: 2.43 at 25 kW/m²");
        assertEquals(2.0, RadiantIgnition.spontaneousFactor(50), 0.01, "2.0 at 50");
        double at70 = RadiantIgnition.spontaneousFactor(70);
        assertEquals(at70, RadiantIgnition.spontaneousFactor(80));
        assertEquals(at70, RadiantIgnition.spontaneousFactor(500));
        assertTrue(RadiantIgnition.spontaneousFactor(69) > at70);
    }

    @Test
    void progressUnderASteppedFluxResetsBelowCritical() {
        RadiantIgnition.Book book = new RadiantIgnition.Book(16);
        long block = RadiantField.pack(3, 70, -4);
        long[] blocks = {block};
        byte[] faces = {2};
        double clock = 100;
        book.pass(clock, 1, blocks, new double[] {20_000}, faces);
        assertEquals(0, book.tracked(), "the first pass steps nothing");
        // 60 s at 20 kW/m²: piloted wood and fine fuel build up, spontaneous does not
        book.pass(clock += 60, 1, blocks, new double[] {20_000}, faces);
        assertEquals(60 / RadiantIgnition.ignitionS(WP, 20), book.progress(block, WP), 1e-12);
        assertEquals(60 / RadiantIgnition.ignitionS(FP, 20), book.progress(block, FP), 1e-12);
        assertEquals(0, book.progress(block, WS));
        // 10 s at 30: on from there, and spontaneous wood starts
        double before = book.progress(block, WP);
        book.pass(clock += 10, 1, blocks, new double[] {30_000}, faces);
        assertEquals(before + 10 / RadiantIgnition.ignitionS(WP, 30), book.progress(block, WP), 1e-12);
        assertEquals(10 / RadiantIgnition.ignitionS(WS, 30), book.progress(block, WS), 1e-12);
        // under the critical flux everything goes back to 0, and the entry with it
        book.pass(clock += 60, 1, blocks, new double[] {10_000}, faces);
        assertEquals(0, book.tracked());
        assertEquals(0, book.progress(block, WP));
        // at 30 kW/m² spontaneous wood is posted after its own time, and starts again
        double t = RadiantIgnition.ignitionS(WS, 30);
        book.pass(clock += 0.6 * t, 1, blocks, new double[] {30_000}, faces);
        assertEquals(0.6, book.progress(block, WS), 1e-12);
        List<RadiantIgnition.Event> events = new ArrayList<>();
        book.pass(clock += 0.6 * t, 1, blocks, new double[] {30_000}, faces);
        book.drain(events::add, 100);
        assertTrue(events.contains(new RadiantIgnition.Event(3, 70, -4, 2, WS)), events.toString());
        assertTrue(events.contains(new RadiantIgnition.Event(3, 70, -4, 2, WP)), "piloted wood is faster");
        assertTrue(events.contains(new RadiantIgnition.Event(3, 70, -4, 2, FP)));
        assertEquals(0, book.progress(block, WS));
    }

    @Test
    void theProgressMapEmptiesWhenItsCandidatesGo() {
        RadiantIgnition.Book book = new RadiantIgnition.Book(16);
        long[] blocks = {RadiantField.pack(0, 64, 0), RadiantField.pack(1, 64, 0), RadiantField.pack(2, 64, 0)};
        double[] flux = {20_000, 30_000, 14_000};
        byte[] faces = {0, 0, 0};
        book.pass(0, 3, blocks, flux, faces);
        book.pass(10, 3, blocks, flux, faces);
        assertEquals(3, book.tracked());
        // one block is no longer a candidate (burnt, shielded, the lava gone): its entry goes
        book.pass(20, 2, new long[] {blocks[0], blocks[1]}, flux, faces);
        assertEquals(2, book.tracked());
        assertEquals(0, book.progress(blocks[2], WP));
        book.pass(30, 0, new long[0], new double[0], new byte[0]);
        assertEquals(0, book.tracked());
        // nothing can light anything for a while: the next pass steps nothing
        book.pass(40, 3, blocks, flux, faces);
        book.idle();
        book.pass(1e6, 3, blocks, flux, faces);
        assertEquals(0, book.tracked(), "a pass after an idle one steps nothing");
    }

    @Test
    void theQueueCapHoldsAndOverflowIsPostedNextPass() {
        int cap = 4, n = 10;
        RadiantIgnition.Book book = new RadiantIgnition.Book(cap);
        long[] blocks = new long[n];
        double[] flux = new double[n];
        byte[] faces = new byte[n];
        for (int i = 0; i < n; i++) {
            blocks[i] = RadiantField.pack(i, 64, 0);
            flux[i] = 100_000;
            faces[i] = 2;
        }
        book.pass(0, n, blocks, flux, faces);
        book.pass(1000, n, blocks, flux, faces);
        assertEquals(cap, book.waiting(), "the cap holds");
        // the first block went in all three modes, the second in one: the rest wait at progress 1
        assertEquals(n - 1, book.tracked());
        assertEquals(1, book.progress(blocks[1], WS));
        Set<RadiantIgnition.Event> all = new HashSet<>();
        List<RadiantIgnition.Event> drained = new ArrayList<>();
        for (int pass = 0; pass < 20 && all.size() < n * RadiantIgnition.MODES; pass++) {
            drained.clear();
            book.drain(drained::add, 100);
            for (RadiantIgnition.Event e : drained) assertTrue(all.add(e), "posted once: " + e);
            book.pass(1000, n, blocks, flux, faces); // the same clock: no new heating
            assertTrue(book.waiting() <= cap);
        }
        book.drain(e -> assertTrue(all.add(e)), 100);
        assertEquals(n * RadiantIgnition.MODES, all.size(), "every block in every mode, once");
        assertEquals(0, book.tracked());
    }

    @Test
    void candidateBoxesAreEmptyForSurfacesUnder13kW() {
        LavaConfig config = new LavaConfig();
        RadianceSources.Copy cool = new RadianceSources.Copy(), hot = new RadianceSources.Copy();
        for (int x = 0; x < 8; x++)
            for (int z = 0; z < 8; z++) {
                cool.cells.add(new RadianceSources.Copy.Cell(x, z, 100, 1100, 0.04, 20, RadiantFieldTest.SCALE, config));
                hot.cells.add(new RadianceSources.Copy.Cell(x, z, 100, 1100, 0.01, 20, RadiantFieldTest.SCALE, config));
            }
        RadianceSources c = RadianceSources.build(cool), h = RadianceSources.build(hot);
        double coolE = 0, hotE = 0;
        for (int p = 0; p < c.patches(); p++) coolE = Math.max(coolE, c.maxE[p]);
        for (int p = 0; p < h.patches(); p++) hotE = Math.max(hotE, h.maxE[p]);
        System.out.printf("crust 4 cm: E %.1f kW/m²; crust 1 cm: E %.1f kW/m²%n", coolE / 1000, hotE / 1000);
        assertTrue(coolE > Radiance.Q_FLOOR && coolE < 13_400, "cool: " + coolE);
        assertTrue(RadiantField.candidateBoxes(c).isEmpty());
        List<int[]> boxes = RadiantField.candidateBoxes(h);
        assertEquals(h.patches(), boxes.size());
        for (int p = 0; p < h.patches(); p++) {
            int[] box = boxes.get(p);
            double reach = Math.sqrt(h.power[0][p] / (Math.PI * 13_400)) / RadiantFieldTest.SCALE.metresPerBlock();
            assertTrue(box[0] <= h.x0[0][p] - reach && box[3] >= h.x1[0][p] + reach - 1, "grown by the reach");
            assertEquals(100, box[1], "nothing under the top");
            assertEquals((int) Math.floor(100 + reach), box[4]);
        }
    }

    @Test
    void aPlankOverAFreshPondCatchesFireOnItsLowerFace() {
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100);
        RadiantFieldTest.Rig rig = new RadiantFieldTest.Rig(world);
        rig.field.ignitionGate = () -> true;
        LavaField pond = rig.field(RadiantFieldTest.unbounded());
        pond.add(0, 0, 9 * 5 * RadiantFieldTest.SCALE.columnAreaM2(), RadiantFieldTest.BASALT);
        for (int t = 0; t < 20; t += 10) {
            rig.lava.advance(world, 10);
            pond.step(world, 10);
        }
        rig.field.passNow();
        RadianceSources src = rig.field.sources();
        int top = Integer.MIN_VALUE;
        double most = 0;
        for (int i = 0; i < src.elements(); i++) {
            top = Math.max(top, (int) src.ey[i]);
            most = Math.max(most, src.e[i]);
        }
        System.out.printf("fresh pond: top y %d, largest E %.1f kW/m²%n", top, most / 1000);
        // a plank one block over the top, with air between: its lower face looks down at the pond
        rig.blocks.put(RadiantFieldTest.Rig.pos(0, top + 1, 0), BlockKind.VEGETATION);
        List<RadiantIgnition.Event> events = new ArrayList<>();
        for (int tick = 0; tick < 400 && events.isEmpty(); tick++) {
            rig.lava.clock(rig.lava.clockS() + 3.6);
            rig.tick();
            rig.serve();
            rig.field.ignition.drain(events::add, 100);
        }
        System.out.printf("candidates %d, faces computed %d, events %s%n", rig.field.lastCandidates, rig.field.facesComputed, events);
        assertFalse(events.isEmpty(), "the plank was posted");
        for (RadiantIgnition.Event e : events) {
            assertEquals(0, e.x());
            assertEquals(top + 1, e.y());
            assertEquals(3, e.face(), "its lower face");
        }
    }

    @Test
    void aLargePassIsBookedInBudgetedPiecesAndComesOutTheSame() {
        int n = 100_000;
        long[] blocks = new long[n];
        double[] flux = new double[n];
        byte[] faces = new byte[n];
        for (int i = 0; i < n; i++) {
            blocks[i] = RadiantField.pack(i % 300, 64 + i / 90_000, i / 300);
            // a tenth over the piloted wood flux, the rest under every critical flux
            flux[i] = i % 10 == 0 ? 30_000 : 5_000;
        }
        RadiantIgnition.Book whole = new RadiantIgnition.Book(16), pieces = new RadiantIgnition.Book(16);
        whole.pass(0, n, blocks, flux, faces);
        whole.pass(10, n, blocks, flux, faces);
        pieces.pass(0, n, blocks, flux, faces);
        RadiantIgnition.Book.Pass pass = pieces.begin(10, n, blocks, flux, faces);
        int steps = 0;
        while (!pass.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(1000))) {
            steps++;
            assertTrue(pieces.passing());
            // the progress so far stands until the pass is done
            assertEquals(0, pieces.progress(blocks[0], RadiantIgnition.WOOD_PILOTED));
        }
        assertFalse(pieces.passing());
        assertTrue(steps >= 99, "steps: " + steps);
        assertEquals(n / 10, whole.tracked(), "only candidates at a critical flux are kept");
        assertEquals(whole.tracked(), pieces.tracked());
        for (int i = 0; i < n; i += 997)
            for (int m = 0; m < RadiantIgnition.MODES; m++) assertEquals(whole.progress(blocks[i], m), pieces.progress(blocks[i], m));
        // cleared under way, the pass does nothing more
        RadiantIgnition.Book.Pass dropped = pieces.begin(20, n, blocks, flux, faces);
        assertFalse(dropped.step(me.alex4386.typhon.core.job.StepBudget.ofUnits(10)));
        pieces.clear();
        assertTrue(dropped.step(me.alex4386.typhon.core.job.StepBudget.unlimited()));
        assertEquals(0, pieces.tracked());
    }
}
