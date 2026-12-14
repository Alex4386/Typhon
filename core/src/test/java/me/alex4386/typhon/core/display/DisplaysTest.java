package me.alex4386.typhon.core.display;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DisplaysTest {
    private static final DisplayLook BOMB = DisplayLook.block("minecraft:magma_block", 1, 1, 1, 0, 0, 0, 1, 15, 256);
    private static final UUID P = new UUID(0, 1), Q = new UUID(0, 2);

    private final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);

    /** Everything a player was sent, as text, in order. */
    static final class Log implements VirtualDisplay.Out {
        final List<String> lines = new ArrayList<>();
        final List<Integer> spawned = new ArrayList<>(), removed = new ArrayList<>();
        int moves;

        @Override
        public void spawn(int id, DisplayLook look, double x, double y, double z, int period) {
            spawned.add(id);
            lines.add("spawn " + id + " " + look.id() + " " + x + " " + y + " " + z + " T" + period);
        }

        @Override
        public void data(int id, DisplayLook look, int period) {
            lines.add("data " + id + " " + look.brightness() + " T" + period);
        }

        @Override
        public void move(int id, double x, double y, double z) {
            moves++;
            lines.add("move " + id + " " + x + " " + y + " " + z);
        }

        @Override
        public void remove(int[] ids) {
            for (int id : ids) removed.add(id);
            lines.add("remove " + Arrays.toString(ids));
        }
    }

    private Displays displays() {
        return new Displays(settings);
    }

    /** One tick: the host reports the players (at, looking along +z), the planner runs, the host drains. */
    private static void tick(Displays d, long tick, Object... playersAndLogs) {
        for (int i = 0; i < playersAndLogs.length; i += 2) d.seen(d.viewer((UUID) playersAndLogs[i]));
        d.tick(tick, StepBudget.unlimited());
        for (int i = 0; i < playersAndLogs.length; i += 2) d.drain((UUID) playersAndLogs[i], (Log) playersAndLogs[i + 1]);
    }

    private static void place(Displays d, UUID id, double x, double y, double z, float yaw, boolean mod) {
        DisplayViewer v = d.viewer(id);
        v.at(x, y, z, yaw, 0, 160);
        v.mod(mod);
    }

    @Test
    void aDisplaySpawnsMovesByKeyframesAndGoes() {
        Displays d = displays();
        Log log = new Log();
        place(d, P, 0, 64, 0, 0, false);
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, log);
        assertTrue(log.lines.isEmpty(), "nothing without displays");
        // a bomb thrown along +z in front of the player, 10 blocks away
        DisplayMotion arc = new DisplayMotion(0, 70, 10, 0, 0.5, 0.2, 0, -0.08, 0, t);
        int id = d.add(BOMB, arc);
        assertTrue(d.active());
        tick(d, t, P, log);
        assertEquals(List.of(id), log.spawned, "spawned at once");
        int keyframe = (int) settings.get(Settings.DISPLAY_KEYFRAME_TICKS);
        assertTrue(log.lines.get(0).endsWith("T" + keyframe), "in full detail: " + log.lines.get(0));
        // the first keyframe goes with the spawn, to where the bomb will be one period on
        assertEquals("move " + id + " " + arc.x(t + keyframe) + " " + arc.y(t + keyframe) + " " + arc.z(t + keyframe), log.lines.get(1));
        int movesBefore = log.moves;
        for (int k = 1; k <= 4 * keyframe; k++) tick(d, t + k, P, log);
        assertEquals(movesBefore + 4, log.moves, "one keyframe a period");
        t += 4 * keyframe + 1;
        d.remove(id);
        tick(d, t, P, log);
        assertEquals(List.of(id), log.removed, "gone with the display");
        assertFalse(d.active() && d.find(P).shownCount() > 0);
        tick(d, t + 1, P, log);
        assertFalse(d.active(), "nothing left anywhere: hosts stop reporting");
    }

    @Test
    void aStandingDisplayMovesOnlyWhenItIsMoved() {
        Displays d = displays();
        Log log = new Log();
        place(d, P, 0, 64, 0, 0, false);
        int id = d.add(BOMB, DisplayMotion.at(3, 64, 3, 0));
        for (long t = 0; t < 60; t++) tick(d, t, P, log);
        assertEquals(1, log.spawned.size());
        assertEquals(0, log.moves, "no keyframes for a display at rest");
        d.move(id, DisplayMotion.at(4, 64, 3, 60));
        d.look(id, DisplayLook.block("minecraft:blackstone", 1, 1, 1, 0, 0, 0, 1, -1, 256));
        tick(d, 60, P, log);
        assertEquals(1, log.moves);
        assertTrue(log.lines.contains("data " + id + " -1 T4"), log.lines.toString());
    }

    @Test
    void aClientWithTheModGetsNoEntitiesAndLosesThoseItHad() {
        Displays d = displays();
        Log plain = new Log(), mod = new Log();
        place(d, P, 0, 64, 0, 0, false);
        place(d, Q, 0, 64, 0, 0, true);
        int id = d.add(BOMB, DisplayMotion.at(0, 64, 5, 0));
        for (long t = 0; t < Displays.JOIN_GRACE_TICKS + 2; t++) tick(d, t, P, plain, Q, mod);
        assertEquals(List.of(id), plain.spawned);
        assertTrue(mod.lines.isEmpty(), "the mod draws from our own data");
        // the plain client says hello late: what it was sent goes
        d.find(P).mod(true);
        tick(d, 100, P, plain, Q, mod);
        assertEquals(List.of(id), plain.removed);
    }

    @Test
    void noDisplayBeforeTheJoinGrace() {
        Displays d = displays();
        Log log = new Log();
        d.add(BOMB, DisplayMotion.at(0, 64, 5, 0));
        place(d, P, 0, 64, 0, 0, false);
        for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, log);
        assertTrue(log.lines.isEmpty(), "a joining Fabric client may still say hello");
        tick(d, Displays.JOIN_GRACE_TICKS, P, log);
        assertEquals(1, log.spawned.size());
    }

    @Test
    void outOfRangeIsTakenAwayAndALeavingPlayerIsForgotten() {
        Displays d = displays();
        Log log = new Log();
        place(d, P, 0, 64, 0, 0, false);
        int id = d.add(DisplayLook.block("minecraft:stone", 1, 1, 1, 0, 0, 0, 1, -1, 48), DisplayMotion.at(0, 64, 40, 0));
        for (long t = 0; t <= Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, log);
        assertEquals(List.of(id), log.spawned, "inside its range of 48 blocks");
        place(d, P, 0, 64, -20, 0, false);
        tick(d, 30, P, log);
        assertEquals(List.of(id), log.removed, "60 blocks away: out of its range");
        place(d, P, 0, 64, 0, 0, false);
        tick(d, 31, P, log);
        assertEquals(2, log.spawned.size(), "back in range: sent again");
        d.leave(P);
        assertEquals(null, d.find(P));
        int lines = log.lines.size();
        d.tick(32, StepBudget.unlimited());
        d.drain(P, log);
        assertEquals(lines, log.lines.size(), "nothing for a player who left");
    }

    @Test
    void inViewNearAndThreatenedComeFirstAndFarOutOfViewAtLowerDetail() {
        settings.set(Settings.VISUAL_BYTES_PER_TICK, 256);
        Displays d = displays();
        Log log = new Log();
        place(d, P, 0, 64, 0, 0, false); // looking along +z
        for (long t = 0; t < Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, log);
        long t = Displays.JOIN_GRACE_TICKS;
        DisplayLook far = DisplayLook.block("minecraft:magma_block", 1, 1, 1, 0, 0, 0, 1, 15, 512);
        // behind the player, 120 blocks away: lower detail; added first so that order does not decide
        int behind = d.add(far, new DisplayMotion(0, 64, -120, 0.1, 0, 0, 0, 0, 0, t));
        // ahead of the player, as far: in view
        int ahead = d.add(far, new DisplayMotion(0, 64, 120, 0.1, 0, 0, 0, 0, 0, t));
        // behind and far, but landing on the player
        int threat = d.add(far, new DisplayMotion(0, 64, -121, 0.1, 0, 0, 0, 0, 0, t));
        d.hazard(threat, 0, 64, 0, 5);
        tick(d, t, P, log);
        // 256 bytes a tick: one spawn and its keyframe go first, the rest waits
        assertEquals(ahead, log.spawned.getFirst(), "in view first: " + log.lines);
        for (long k = 1; k < 10; k++) tick(d, t + k, P, log);
        assertTrue(log.spawned.indexOf(threat) < log.spawned.indexOf(behind), "the threatening one before the harmless one: " + log.lines);
        String behindSpawn = log.lines.stream().filter(l -> l.startsWith("spawn " + behind + " ")).findFirst().orElseThrow();
        int keyframe = (int) settings.get(Settings.DISPLAY_KEYFRAME_TICKS);
        int expected = (int) Math.ceil(keyframe * Math.sqrt(120 / settings.get(Settings.DISPLAY_NEAR_BLOCKS)));
        assertTrue(behindSpawn.endsWith("T" + expected), "a longer period out of view: " + behindSpawn);
    }

    @Test
    void underTheBudgetFarDisplaysAreDroppedAndTheAverageHoldsTheSetting() {
        int perTick = 1024;
        settings.set(Settings.VISUAL_BYTES_PER_TICK, perTick);
        Displays d = displays();
        Log log = new Log();
        place(d, P, 0, 64, 0, 0, false);
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, log);
        // 400 bombs in flight all around, out to 150 blocks: far more than 1 KiB a tick can carry
        for (int i = 0; i < 400; i++) {
            double a = i * 2.399963, r = 5 + 145.0 * i / 400;
            d.add(BOMB, new DisplayMotion(r * Math.sin(a), 80, r * Math.cos(a), 0.2 * Math.cos(a), 0.3, -0.2 * Math.sin(a), 0, -0.08, 0, t));
        }
        long start = t, bytesBefore = d.find(P).bytes();
        for (int k = 0; k < 200; k++, t++) tick(d, t, P, log);
        DisplayViewer v = d.find(P);
        double average = (double) (v.bytes() - bytesBefore) / (t - start);
        VirtualDisplay.Costs c = d.costs();
        assertTrue(average <= perTick + (double) (c.spawn() + c.move()) / (t - start), "average " + average + " bytes a tick");
        assertTrue(d.dropped > 0, "far ones were held back");
        assertTrue(v.backlogBytes() <= (long) settings.get(Settings.DISPLAY_KEYFRAME_TICKS) * perTick + 400L * (c.spawn() + c.move()),
                "the backlog stays bounded: " + v.backlogBytes());
        assertTrue(v.backlog() <= 400, "one record per display at most");
    }

    @Test
    void twoRunsSendTheSameRecords() {
        assertEquals(run(), run());
    }

    private List<String> run() {
        settings.set(Settings.VISUAL_BYTES_PER_TICK, 2048);
        Displays d = displays();
        Log a = new Log(), b = new Log();
        place(d, P, 0, 64, 0, 0, false);
        place(d, Q, 30, 64, 30, 90, false);
        long t = 0;
        for (; t < Displays.JOIN_GRACE_TICKS; t++) tick(d, t, P, a, Q, b);
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            ids.add(d.add(BOMB, new DisplayMotion(i % 17 - 8, 70, i % 23 - 11, 0.01 * i, 0.4, -0.01 * i, 0, -0.08, 0, t)));
        }
        for (int k = 0; k < 80; k++, t++) {
            if (k % 10 == 9) d.remove(ids.get(k));
            tick(d, t, P, a, Q, b);
        }
        List<String> all = new ArrayList<>(a.lines);
        all.add("--");
        all.addAll(b.lines);
        return all;
    }

    @Test
    void theRoundRobinReachesEveryPlayerUnderATightBudget() {
        Displays d = displays();
        UUID[] ids = new UUID[12];
        Log[] logs = new Log[12];
        for (int i = 0; i < 12; i++) {
            ids[i] = new UUID(1, i);
            logs[i] = new Log();
            place(d, ids[i], i, 64, 0, 0, false);
        }
        d.add(BOMB, DisplayMotion.at(5, 64, 5, 0));
        for (long t = 0; t < Displays.JOIN_GRACE_TICKS + 12; t++) {
            for (UUID id : ids) d.seen(d.viewer(id));
            d.tick(t, StepBudget.ofUnits(1)); // spent after one player
            for (int i = 0; i < 12; i++) d.drain(ids[i], logs[i]);
            assertTrue(d.lastPlanned >= 1);
        }
        for (Log l : logs) assertEquals(1, l.spawned.size(), "every player got the display");
    }

    @Test
    void aBlockDisplayIsCentredOnItsPosition() {
        float s = (float) Math.sqrt(0.5);
        DisplayLook look = DisplayLook.block(BlockKind.SCORIA, Palette.SilicaClass.values()[0], 2, 1, 0.5f, 0, s, 0, s, 15, 64);
        // the model's centre (0.5, 0.5, 0.5), scaled, turned and moved, lands on the origin
        double[] c = DisplayLook.rotate(look.qx(), look.qy(), look.qz(), look.qw(), 0.5 * look.sx(), 0.5 * look.sy(), 0.5 * look.sz());
        assertArrayEquals(new double[] {0, 0, 0}, new double[] {c[0] + look.tx(), c[1] + look.ty(), c[2] + look.tz()}, 1e-6);
        assertEquals(Palette.entry(BlockKind.SCORIA, Palette.SilicaClass.values()[0]).vanillaId(), look.id());
    }

    @Test
    void aDisplayWithAnEndGoesByItselfAndTheTestLoadKeepsItsCount() {
        Displays d = displays();
        int id = d.add(BOMB, DisplayMotion.at(0, 64, 0, 0), 10);
        for (long t = 0; t < 10; t++) d.tick(t, StepBudget.unlimited());
        assertTrue(d.contains(id));
        d.tick(10, StepBudget.unlimited());
        assertFalse(d.contains(id), "gone at its end");
        d.test(25, 0, 64, 0, 400);
        for (long t = 11; t < 400; t++) {
            d.tick(t, StepBudget.unlimited());
            assertEquals(25, d.size(), "every landed bomb is thrown again");
        }
        d.tick(400, StepBudget.unlimited());
        assertEquals(0, d.size(), "the load stops at its end");
    }
}
