package me.alex4386.typhon.core.products;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.display.DisplayLook;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.Displays;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Pumice rafts as displays and the blocks players stand on over them (products P15d). */
class RaftDisplayTest {
    static final int SEA_TOP = 63;
    static final UUID NEAR = new UUID(0, 1), FAR = new UUID(0, 2), MOD = new UUID(0, 3);

    /** What a player was sent. */
    static final class Log implements VirtualDisplay.Out {
        final List<String> spawned = new ArrayList<>();
        final List<double[]> moves = new ArrayList<>();
        final List<Integer> removed = new ArrayList<>();

        @Override
        public void spawn(int id, DisplayLook look, double x, double y, double z, int period) {
            spawned.add(look.id());
        }

        @Override
        public void data(int id, DisplayLook look, int period) {}

        @Override
        public void move(int id, double x, double y, double z) {
            moves.add(new double[] {x, y, z});
        }

        @Override
        public void remove(int[] ids) {
            for (int id : ids) removed.add(id);
        }
    }

    final RaftsTest.Sea sea = new RaftsTest.Sea();
    final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    final Displays displays = new Displays(settings);
    final RaftDisplay draw = new RaftDisplay(displays, (x, z) -> sea.water(x, z) ? SEA_TOP : HostWorld.UNKNOWN);
    final Log near = new Log(), far = new Log(), mod = new Log();
    long tick;

    /** A cold raft of 10⁵ kg of 3 cm pumice, porosity 0.75, a metre a block, at (0.5, 0.5): about 24 blocks across. */
    Rafts.Parcel raft() {
        sea.windX = 0;
        assertEquals(1e5, sea.rafts.offer(1, "v", 0.5, 0.5, 0.032, 1e5, RaftsTest.clast(0.75), RaftsTest.GLASS, Double.NaN, 70, 1));
        return sea.rafts.parcels().get(0);
    }

    /** Eyes at (x, y, z), looking along +z. */
    void place(UUID id, double x, double y, double z, boolean hasMod) {
        DisplayViewer v = displays.viewer(id);
        v.at(x, y, z, 0, 0, 160);
        v.mod(hasMod);
    }

    /** One tick: the rafts step a second of drift, the displays and the planner run, the players are drained. */
    void tick() {
        sea.run(1, 1);
        for (UUID id : new UUID[] {NEAR, FAR, MOD}) displays.seen(displays.viewer(id));
        draw.tick(sea.rafts, displays.viewers(), true, tick, StepBudget.unlimited());
        displays.tick(tick, StepBudget.unlimited());
        displays.drain(NEAR, near);
        displays.drain(FAR, far);
        displays.drain(MOD, mod);
        tick++;
    }

    @Test
    void aRaftIsShownNearAPlayerAndNotBeyondItsRangeAndAlsoToTheMod() {
        Rafts.Parcel p = raft();
        double side = RaftDisplay.sideBlocks(p);
        // bulk volume 10⁵ / (600 × 0.6) m³ over 0.5 m
        assertEquals(Math.sqrt(1e5 / (600 * Rafts.PACKING) / RaftDisplay.THICKNESS_M), side, 1e-6);
        place(NEAR, 20, SEA_TOP + 3, -20, false);
        place(FAR, 5000, SEA_TOP + 3, 0, false);
        place(MOD, -20, SEA_TOP + 3, -20, true);
        for (int i = 0; i <= Displays.JOIN_GRACE_TICKS; i++) tick();
        assertEquals(1, draw.size());
        assertEquals(List.of("minecraft:white_concrete_powder"), near.spawned, "the pumice stand-in");
        assertEquals(List.of(), far.spawned, "beyond the range: nothing");
        assertEquals(List.of("minecraft:white_concrete_powder"), mod.spawned, "the mod does not draw rafts: its players get the display");
        // its top at the water's surface
        double[] at = displays.position(draw.display(p), tick);
        assertEquals(SEA_TOP - Math.round(RaftDisplay.THICKNESS_M * 16) / 16.0 / 2, at[1], 1e-9);
    }

    @Test
    void theDisplayMovesWithTheDriftAndGoesWhenTheRaftDoes() {
        Rafts.Parcel p = raft();
        place(NEAR, 0, SEA_TOP + 3, -20, false);
        place(FAR, 5000, SEA_TOP + 3, 0, false);
        place(MOD, 5000, SEA_TOP + 3, 0, true);
        for (int i = 0; i <= Displays.JOIN_GRACE_TICKS; i++) tick();
        assertEquals(1, near.spawned.size());
        // a 20 m/s wind: 0.4 m/s of drift, a block every 2.5 ticks here
        sea.windX = 20;
        double x0 = p.x();
        for (int i = 0; i < 40; i++) tick();
        assertTrue(p.x() > x0 + 10, "the raft drifted: " + p.x());
        assertTrue(!near.moves.isEmpty(), "keyframes went");
        double[] last = near.moves.get(near.moves.size() - 1);
        assertEquals(p.x(), last[0], 2, "the last keyframe is about where the raft is");
        assertEquals(p.x(), displays.position(draw.display(p), tick)[0], 1, "the display follows the parcel");
        // ashore: what is left strands, and its display goes
        int id = draw.display(p);
        sea.shoreX = (int) Math.floor(p.x()) + 2;
        for (int i = 0; i < 20; i++) tick();
        assertEquals(0, sea.rafts.size());
        assertEquals(0, draw.size());
        assertTrue(near.removed.contains(id));
    }

    @Test
    void aPlayerOverARaftHasTopsUnderThemAndNoneInTheWaterOrWithFootingOff() {
        raft();
        place(NEAR, 3.5, SEA_TOP + 1.62, 2.5, false);
        place(FAR, 5000, SEA_TOP + 1.62, 0, false);
        place(MOD, 3.5, SEA_TOP - 0.8, 2.5, true);
        tick();
        int[] tops = displays.viewer(NEAR).tops();
        assertEquals(27, tops.length, "the 3 × 3 blocks around the feet, all under the raft");
        for (int i = 0; i < tops.length; i += 3) {
            assertEquals(SEA_TOP - 1, tops[i + 1], "the block just under the water's top");
            assertTrue(Math.abs(tops[i] - 3) <= 1 && Math.abs(tops[i + 2] - 2) <= 1);
        }
        assertEquals(0, displays.viewer(FAR).tops().length, "far from the raft");
        assertEquals(0, displays.viewer(MOD).tops().length, "swimming under the raft's top: none, it would trap them");
        // feet given by the host: sneaking on it still has them
        displays.viewer(MOD).feet(SEA_TOP);
        tick();
        assertEquals(27, displays.viewer(MOD).tops().length);
        // at the raft's edge only the columns it covers
        double half = RaftDisplay.look(RaftDisplay.sideBlocks(sea.rafts.parcels().get(0)), 0.5).sx() / 2;
        // the last column whose middle the raft (centred on x 0.5) covers
        int edge = (int) Math.floor(half);
        place(NEAR, edge + 1.5, SEA_TOP + 1.62, 0.5, false);
        tick();
        tops = displays.viewer(NEAR).tops();
        assertEquals(9, tops.length, "one row of three: the columns past the edge are not covered");
        for (int i = 0; i < tops.length; i += 3) assertEquals(edge, tops[i]);
        // off
        draw.tick(sea.rafts, displays.viewers(), false, tick, StepBudget.unlimited());
        assertArrayEquals(new int[0], displays.viewer(NEAR).tops());
    }

    /** How far over its budget a tick's work may go: the last piece started before the budget was spent. */
    static final int SLACK = 16;

    @Test
    void manyParcelsAreDrawnWithinTheBudgetNearestThePlayerFirst() {
        // 4900 rafts of 100 kg, 4 blocks apart, none touching; a player in the middle
        sea.windX = 0;
        int side = 70;
        for (int i = 0; i < side; i++)
            for (int j = 0; j < side; j++)
                sea.rafts.offer(1, "v", 0.5 + 4 * i, 0.5 + 4 * j, 0.032, 100, RaftsTest.clast(0.75), RaftsTest.GLASS, Double.NaN, 70, 1);
        assertEquals(side * side, sea.rafts.size(), "none merged");
        double px = 136, pz = 136;
        place(NEAR, px, SEA_TOP + 3, pz, false);
        place(FAR, 5000, SEA_TOP + 3, 0, false);
        place(MOD, 5000, SEA_TOP + 3, 0, true);
        // a budget is checked between pieces of work: one ring's look at the index may go over, a few units here
        int units = 300;
        StepBudget budget = StepBudget.ofUnits(units);
        draw.tick(sea.rafts, displays.viewers(), true, 0, budget);
        assertTrue(budget.units() <= units + SLACK, "within the budget: " + budget.units());
        int first = draw.size(), near = 0;
        assertTrue(first > 50 && first < side * side / 4, "a part of them: " + first);
        for (Rafts.Parcel p : sea.rafts.parcels()) {
            boolean shown = draw.display(p) >= 0;
            // the index's cell the player stands in, 128 to 143, is drawn first
            if (Math.abs(p.x() - px) <= 6 && Math.abs(p.z() - pz) <= 6) assertTrue(shown, "the nearest first: " + p.x() + ", " + p.z());
            if (shown && Math.abs(p.x() - px) <= 32 && Math.abs(p.z() - pz) <= 32) near++;
        }
        assertTrue(near > first / 3, "of those drawn, many near the player: " + near + " of " + first);
        // the rest come in the following ticks, each within its budget
        for (long t = 1; t < 60 && draw.size() < side * side; t++) {
            budget = StepBudget.ofUnits(units);
            draw.tick(sea.rafts, displays.viewers(), true, t, budget);
            assertTrue(budget.units() <= units + SLACK, "within the budget: " + budget.units());
        }
        assertEquals(side * side, draw.size(), "all drawn in time");
    }
}
