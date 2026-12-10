package me.alex4386.typhon.core.lava;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VolcanoScale;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntBinaryOperator;

class LavaFieldTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0), RHYOLITE = new Magma(74, 850, 0.1, 0);

    /** Rock up to floor(x, z), water up to seaY where that is higher, and whatever was placed since. */
    static class World implements HostWorld {
        final IntBinaryOperator floor;
        int seaY = Integer.MIN_VALUE;
        final Map<BlockPos, BlockKind> placed = new HashMap<>();
        final Map<Long, Integer> top = new HashMap<>();
        java.util.function.BiPredicate<Integer, Integer> closed = (x, z) -> false;
        int placeCalls, closedWrites, columnReads;

        World(IntBinaryOperator floor) { this.floor = floor; }
        public int minY() { return -64; }
        public int maxY() { return 320; }
        public int surfaceY(int x, int z) {
            int y = Math.max(floor.applyAsInt(x, z), seaY);
            for (int up = top.getOrDefault((long) x << 32 | z & 0xffffffffL, y); up > y; up--) {
                if (kind(x, up, z) != BlockKind.AIR) return up;
            }
            return y;
        }
        public BlockKind kind(int x, int y, int z) {
            BlockKind kind = placed.get(new BlockPos(x, y, z));
            if (kind != null) return kind;
            return y <= floor.applyAsInt(x, z) ? BlockKind.ROCK : y <= seaY ? BlockKind.WATER : BlockKind.AIR;
        }
        public void place(int x, int y, int z, BlockKind kind) {
            placeCalls++;
            if (closed.test(x, z)) closedWrites++;
            placed.put(new BlockPos(x, y, z), kind);
            top.merge((long) x << 32 | z & 0xffffffffL, y, Math::max);
        }
        public boolean open(int x, int z) { return !closed.test(x, z); }
        public void columns(int n, int[] xs, int[] zs, int[] floorY, int[] water, boolean[] open) {
            columnReads++;
            HostWorld.super.columns(n, xs, zs, floorY, water, open);
        }
        long count(BlockKind kind) { return placed.values().stream().filter(k -> k == kind).count(); }
    }

    /** One block = 5 m and 125 m³, one tick = 1 s. */
    static final VolcanoScale SCALE = new VolcanoScale(5, 1, 125);
    static final int MINUTE = 60, HOUR = 3600;

    /** Ground falling one block every three blocks towards +x, from Y 100 at the vent. */
    static World slope() {
        return new World((x, z) -> 100 - Math.floorDiv(x, 3));
    }

    /** A config whose budgets never bind, so a test sees the physics alone. */
    static LavaConfig unbounded() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        return config;
    }

    static void run(LavaField field, World world, int seconds) {
        for (int t = 0; t < seconds; t += 10) field.step(world, 10);
    }

    /** A vent at the origin erupting {@code m3PerS} for {@code onSeconds}, watched until {@code endSeconds}. */
    static LavaField erupt(LavaConfig config, World world, Magma magma, double m3PerS, int onSeconds, int endSeconds) {
        LavaField field = new LavaField(config, SCALE, 0, 0);
        field.source(0, 0, m3PerS, magma);
        run(field, world, onSeconds);
        field.source(0, 0, 0, magma);
        run(field, world, endSeconds - onSeconds);
        return field;
    }

    static void assertConserved(LavaField field, World world) {
        LavaField.Stats stats = field.stats();
        assertEquals(stats.eruptedM3(), stats.pendingM3() + stats.fieldM3() + stats.solidifiedM3(),
                1e-6 * stats.eruptedM3(), "erupted = waiting at the vent + standing + rock");
        assertEquals(stats.solidifiedM3(), SCALE.blocksToCubicMetres(stats.placedBlocks())
                + field.carriedM() * SCALE.cubicMetresPerBlock() / SCALE.metresPerBlock(), 1e-6 * stats.eruptedM3());
        assertTrue(Math.abs(field.carriedM()) <= 2 * SCALE.metresPerBlock(), "carried " + field.carriedM() + " m");
        long rock = world.placed.values().stream()
                .filter(kind -> kind != BlockKind.AIR && kind != BlockKind.WATER && kind != BlockKind.LAVA
                        && kind != BlockKind.MOLTEN_CRUST)
                .count();
        assertEquals(stats.placedBlocks() - stats.waitingBlocks(), rock, "every block of rock counted is in the world");
    }

    @Test
    void rheologySeparatesBasaltFromRhyoliteAndStiffensOnCooling() {
        assertTrue(LavaRheology.viscosityPaS(1150, 50) < 1e4);
        assertTrue(LavaRheology.viscosityPaS(850, 74) > 1e8);
        assertTrue(LavaRheology.yieldStrengthPa(1000, 50) > 100 * LavaRheology.yieldStrengthPa(1150, 50));
        assertTrue(LavaRheology.viscosityPaS(1020, 50) > 100 * LavaRheology.viscosityPaS(1150, 50));
        assertEquals(BlockKind.BASALT, LavaRheology.rock(50, false, 0));
        assertEquals(BlockKind.RHYOLITE, LavaRheology.rock(74, false, 0));
        assertEquals(BlockKind.ASH, LavaRheology.rock(50, true, 0.9));
        assertEquals(BlockKind.BASALT, LavaRheology.rock(50, true, 0.1));
        assertEquals(BlockKind.OBSIDIAN, LavaRheology.rock(74, true, 0.1));
    }

    @Test
    void volumeIsConservedWhileFlowingAndOnceFrozen() {
        World world = slope();
        LavaField field = new LavaField(unbounded(), SCALE, 0, 0);
        field.source(0, 0, 5, BASALT);
        run(field, world, 30 * MINUTE);
        assertEquals(5.0 * 30 * MINUTE, field.stats().eruptedM3(), 1e-6);
        assertConserved(field, world);
        field.add(4, 0, 500, BASALT); // a splash away from the vent
        field.source(0, 0, 0, BASALT);
        run(field, world, 30 * MINUTE);
        assertEquals(5.0 * 30 * MINUTE + 500, field.stats().eruptedM3(), 1e-6);
        assertConserved(field, world);
        field.freezeAll(world);
        assertEquals(0, field.stats().cells());
        assertEquals(0, world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST));
        assertConserved(field, world);
        assertEquals(field.stats().eruptedM3(), SCALE.blocksToCubicMetres(field.stats().placedBlocks()), 250);
    }

    @Test
    void basaltRunsLongAndThinRhyolitePilesIntoADome() {
        LavaField basalt = erupt(unbounded(), slope(), BASALT, 5, 30 * MINUTE, 30 * MINUTE);
        LavaField rhyolite = erupt(unbounded(), slope(), RHYOLITE, 5, 30 * MINUTE, 30 * MINUTE);
        assertTrue(basalt.stats().lengthM() > 5 * rhyolite.stats().lengthM(),
                basalt.stats().lengthM() + " m of basalt, " + rhyolite.stats().lengthM() + " m of rhyolite");
        assertTrue(basalt.thicknessM(0, 0) < 2, "basalt at the vent is " + basalt.thicknessM(0, 0) + " m thick");
        assertTrue(rhyolite.thicknessM(0, 0) > 15, "the dome is " + rhyolite.thicknessM(0, 0) + " m high");
        assertTrue(rhyolite.stats().areaM2() < basalt.stats().areaM2() / 10);
    }

    @Test
    void aFlowStopsAndFreezesOnceItsSupplyEnds() {
        World world = slope();
        LavaField field = erupt(unbounded(), world, BASALT, 0.3, HOUR, 2 * HOUR);
        double length = field.stats().lengthM();
        assertTrue(field.stats().cells() > 0, "still molten an hour after the supply ended");
        for (int hour = 2; hour < 48 && field.stats().cells() > 0; hour++) run(field, world, HOUR);
        assertEquals(0, field.stats().cells(), "everything froze");
        assertEquals(length, field.stats().lengthM(), 2 * SCALE.metresPerBlock(), "the front stood long before it froze");
        assertEquals(0, world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST));
        assertTrue(world.count(BlockKind.BASALT) > 0);
        assertConserved(field, world);
        double seconds = field.stats().seconds();
        run(field, world, HOUR);
        assertEquals(0, field.stats().lagSeconds(), "an empty field owes no time");
        assertEquals(seconds, field.stats().seconds());
    }

    @Test
    void moreSupplyMakesALongerFlow() {
        double low = erupt(unbounded(), slope(), BASALT, 0.3, HOUR, HOUR).stats().lengthM();
        double high = erupt(unbounded(), slope(), BASALT, 3, HOUR, HOUR).stats().lengthM();
        assertTrue(high > 1.5 * low, low + " m at 0.3 m³/s, " + high + " m at 3 m³/s");
    }

    @Test
    void lavaUnderAStandingCrustGoesFartherThanLavaWhoseCrustNeverStands() {
        LavaConfig bare = unbounded();
        bare.crustTensileStrengthPa = 0;
        double roofed = erupt(unbounded(), slope(), BASALT, 0.3, 3 * HOUR, 4 * HOUR).stats().lengthM();
        double open = erupt(bare, slope(), BASALT, 0.3, 3 * HOUR, 4 * HOUR).stats().lengthM();
        assertTrue(roofed >= open + 2 * SCALE.metresPerBlock(), roofed + " m roofed, " + open + " m open");
    }

    @Test
    void waterQuenchesTheFlowShortAndChangesItsRock() {
        World dry = slope(), sea = slope();
        sea.seaY = 95; // the shore is 15 blocks from the vent
        LavaField onLand = erupt(unbounded(), dry, BASALT, 5, HOUR, HOUR);
        LavaField intoSea = erupt(unbounded(), sea, BASALT, 5, HOUR, HOUR);
        assertTrue(intoSea.stats().lengthM() < 0.9 * onLand.stats().lengthM(),
                intoSea.stats().lengthM() + " m into the sea, " + onLand.stats().lengthM() + " m on land");
        assertTrue(intoSea.stats().steamKgPerS() > 0);
        assertFalse(intoSea.steam(10).isEmpty());
        assertEquals(0, onLand.stats().steamKgPerS());
        intoSea.freezeAll(sea);
        onLand.freezeAll(dry);
        assertTrue(sea.count(BlockKind.ASH) > 0, "shallow quenched basalt is hyaloclastite");
        assertEquals(0, dry.count(BlockKind.ASH));
        assertConserved(intoSea, sea);
    }

    @Test
    void theResultDoesNotDependOnTheHostTickPeriod() {
        // the same 20 physical minutes as 1 s ticks in tens, 1 s ticks singly, and 0.05 s ticks in sevens
        LavaField tens = new LavaField(unbounded(), SCALE, 0, 0);
        LavaField singly = new LavaField(unbounded(), SCALE, 0, 0);
        LavaField fine = new LavaField(unbounded(), SCALE.withSecondsPerTick(0.05), 0, 0);
        World a = slope(), b = slope(), c = slope();
        for (LavaField field : new LavaField[] {tens, singly, fine}) field.source(0, 0, 3, BASALT);
        for (int i = 0; i < 2 * MINUTE; i++) tens.step(a, 10);
        for (int i = 0; i < 20 * MINUTE; i++) singly.step(b, 1);
        for (int ticks = 0; ticks < 20 * MINUTE * 20; ticks += 7) fine.step(c, 7);
        for (LavaField other : new LavaField[] {singly, fine}) {
            assertEquals(tens.stats().lengthM(), other.stats().lengthM(), 0.02 * tens.stats().lengthM());
            assertEquals(tens.stats().cells(), other.stats().cells(), 0.02 * tens.stats().cells());
            assertEquals(tens.stats().fieldM3(), other.stats().fieldM3(), 0.02 * tens.stats().fieldM3());
            assertEquals(tens.thicknessM(0, 0), other.thicknessM(0, 0), 0.02 * tens.thicknessM(0, 0));
        }
    }

    @Test
    void closedColumnsAreNeverWrittenAndTheirLavaIsKept() {
        World world = slope();
        world.closed = (x, z) -> x >= 10; // an unloaded chunk or a protected region across the flow's path
        LavaField field = erupt(unbounded(), world, BASALT, 5, HOUR, HOUR);
        assertEquals(0, world.closedWrites);
        assertEquals(0, field.thicknessM(10, 0));
        assertTrue(field.thicknessM(9, 0) > 0, "the lava ponds against the closed columns");
        for (var cell : field.visual(new BlockPos(0, 100, 0), 0, 0, 1 << 20)) assertTrue(cell.dx() < 10);
        assertConserved(field, world);

        // a column that closes under the lava is left as it is, and keeps its lava until it opens again
        world.closed = (x, z) -> x >= 5;
        field.freezeAll(world);
        assertEquals(0, world.closedWrites);
        assertTrue(field.stats().waitingBlocks() > 0, "its rock waits");
        assertConserved(field, world);
        world.closed = (x, z) -> false;
        field.step(world, 1);
        assertEquals(0, field.stats().waitingBlocks());
        assertConserved(field, world);

        // a vent in a closed column erupts nothing; the volume waits
        World shut = slope();
        shut.closed = (x, z) -> true;
        LavaField waiting = erupt(unbounded(), shut, BASALT, 5, 10 * MINUTE, 20 * MINUTE);
        assertEquals(0, shut.placeCalls);
        assertEquals(5.0 * 10 * MINUTE, waiting.stats().pendingM3(), 1e-6);
        assertEquals(0, waiting.stats().cells());
    }

    @Test
    void aSavedFieldGoesOnWhereItWas() throws IOException {
        World world = slope();
        LavaField field = new LavaField(unbounded(), SCALE, 0, 0);
        field.source(0, 0, 5, BASALT);
        run(field, world, 20 * MINUTE);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        field.save(bytes);
        LavaField loaded = LavaField.load(new ByteArrayInputStream(bytes.toByteArray()), unbounded(), SCALE);

        LavaField.Stats before = field.stats(), after = loaded.stats();
        assertEquals(before.eruptedM3(), after.eruptedM3());
        assertEquals(before.fieldM3(), after.fieldM3());
        assertEquals(before.solidifiedM3(), after.solidifiedM3());
        assertEquals(before.placedBlocks(), after.placedBlocks());
        assertEquals(before.cells(), after.cells());
        assertEquals(before.lengthM(), after.lengthM());
        assertEquals(before.seconds(), after.seconds());
        BlockPos vent = new BlockPos(0, 100, 0);
        assertEquals(field.visual(vent, 0, 0, 1 << 20), loaded.visual(vent, 0, 0, 1 << 20));

        // the vent is still erupting in the loaded field, and the lava is still the world's
        run(loaded, world, 20 * MINUTE);
        assertEquals(5.0 * 40 * MINUTE, loaded.stats().eruptedM3(), 1e-6);
        assertTrue(loaded.stats().lengthM() > before.lengthM());
        loaded.freezeAll(world);
        assertConserved(loaded, world);
    }

    @Test
    void cellUpdatesStayWithinTheBudgetAndTheFieldFallsBehindInstead() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = 150;
        World world = slope();
        LavaField field = new LavaField(config, SCALE, 0, 0);
        field.source(0, 0, 5, BASALT);
        boolean bound = false;
        for (int i = 0; i < 720; i++) {
            field.step(world, 10);
            assertTrue(field.stats().cellUpdatesLastStep() <= 150);
            bound |= field.stats().cellUpdatesLastStep() == 150;
        }
        assertTrue(bound, "the scenario is big enough to hit the budget");
        LavaField.Stats stats = field.stats();
        assertTrue(stats.lagSeconds() > 60, "the field fell behind the clock instead of stalling the tick");
        assertTrue(stats.seconds() > 60 && stats.cells() > 150, "but every cell kept its turn: " + stats);
        assertEquals(5.0 * 2 * HOUR, stats.eruptedM3(), 1e-6);
        assertTrue(stats.pendingM3() > 0, "lava the field has not got to yet waits at the vent");
        assertConserved(field, world);
        assertTrue(world.columnReads <= stats.seconds() / 0.5 + 1, "terrain is read at most once per internal step");
    }

    @Test
    void blockWritesStayWithinTheBudgetAndCatchUpLater() {
        LavaConfig config = unbounded();
        config.maxBlocksPerStep = 16; // more than any one column of this dome
        World world = slope();
        LavaField field = new LavaField(config, SCALE, 0, 0);
        field.source(0, 0, 50, RHYOLITE);
        boolean bound = false;
        for (int i = 0; i < 60; i++) {
            int before = world.placeCalls;
            field.step(world, 60);
            assertTrue(world.placeCalls - before <= 16, world.placeCalls - before + " blocks in a step");
            assertEquals(world.placeCalls - before, field.stats().blocksLastStep());
            bound |= field.stats().blocksLastStep() > 12;
        }
        assertTrue(bound, "the scenario is big enough to hit the budget");
        long shown = world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST);
        config.maxBlocksPerStep = Integer.MAX_VALUE;
        field.source(0, 0, 0, RHYOLITE);
        field.step(world, 1);
        assertTrue(world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST) > shown, "the backlog was written");
        assertConserved(field, world);
    }

    @Test
    void theVisualIsBoundedAndNearestFirst() {
        LavaField field = erupt(unbounded(), slope(), BASALT, 5, 20 * MINUTE, 20 * MINUTE);
        assertTrue(field.stats().cells() > 50);
        var cells = field.visual(new BlockPos(0, 100, 0), 30, 0, 50);
        assertEquals(50, cells.size());
        double last = 0;
        for (var cell : cells) {
            double distance = Math.hypot(cell.dx() - 30, cell.dz());
            assertTrue(distance >= last, distance + " after " + last);
            last = distance;
            assertTrue(cell.thickness() > 0 && cell.temperatureC() > 900, cell.toString());
        }
        assertTrue(last < 30, "the 50 cells are the ones around the focus");
    }

    /**
     * Lava pouring off a plateau into a deep drop is stirred so hard that its crust shrinks to almost
     * nothing; that must count as no crust, not as a number that is none (found by the Fabric game test).
     */
    @Test
    void lavaOverACliffStaysFinite() {
        World world = new World((x, z) -> Math.abs(x) + Math.abs(z) > 6 ? -65 : 3);
        VolcanoScale scale = VolcanoScale.forWorld(-64, 320).withSecondsPerTick(3.6);
        LavaField field = new LavaField(new LavaConfig(), scale, 0, 0);
        field.add(0, 0, scale.blocksToCubicMetres(3), new Magma(50, 1200, 0, 0));
        for (int i = 0; i < 10; i++) field.step(world, 10);
        LavaField.Stats s = field.stats();
        assertEquals(s.eruptedM3(), s.pendingM3() + s.fieldM3() + s.solidifiedM3(), 1e-6 * s.eruptedM3());
        assertTrue(s.cells() < 500, "the lava stays near the plateau, it covers " + s.cells() + " columns");
    }

    @Test
    void lavaThatWaitedAtAClosedVentComesOutAtTheRateItWasSupplied() {
        LavaConfig config = unbounded();
        config.terrainRefreshSteps = 1;
        World world = slope();
        world.closed = (x, z) -> true;
        LavaField field = new LavaField(config, SCALE, 0, 0);
        field.source(0, 0, 5, BASALT);
        run(field, world, 10 * MINUTE);
        field.source(0, 0, 0, BASALT); // the eruption ended while the vent was closed
        double backlog = field.stats().pendingM3();
        assertEquals(5.0 * 10 * MINUTE, backlog, 1e-6);

        world.closed = (x, z) -> false;
        run(field, world, MINUTE);
        double out = backlog - field.stats().pendingM3();
        assertTrue(out > 0 && out <= 5.0 * MINUTE * 1.01, "a minute's supply in a minute, not the backlog: " + out);
        assertTrue(field.thicknessM(0, 0) < SCALE.metresPerBlock(), "no tower on the vent: " + field.thicknessM(0, 0));
        run(field, world, 10 * MINUTE);
        assertEquals(0, field.stats().pendingM3(), 1e-6);
        assertConserved(field, world);
    }

    @Test
    void freezingEverythingEndsALaggingSupplyToo() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = 150;
        World world = slope();
        LavaField field = new LavaField(config, SCALE, 0, 0);
        field.source(0, 0, 5, BASALT);
        for (int i = 0; i < 720; i++) field.step(world, 10);
        assertTrue(field.stats().pendingM3() > 0 && field.stats().lagSeconds() > 60, "the field lags");
        field.freezeAll(world);
        for (int i = 0; i < 60; i++) field.step(world, 10);
        LavaField.Stats stats = field.stats();
        assertEquals(0, stats.cells());
        assertEquals(0, stats.pendingM3());
        assertEquals(0, stats.lagSeconds());
        assertEquals(0, world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST));
        assertConserved(field, world);
    }

    @Test
    void exaggeratedVolumeMakesASmallerEruptionNotAFlatterGround() {
        VolcanoScale hundredfold = SCALE.withCubicMetresPerBlock(100 * SCALE.cubicMetresPerBlock());
        World world = slope(), other = slope();
        LavaField field = new LavaField(unbounded(), SCALE, 0, 0), exaggerated = new LavaField(unbounded(), hundredfold, 0, 0);
        field.source(0, 0, 5, BASALT);
        exaggerated.source(0, 0, 500, BASALT);
        run(field, world, 20 * MINUTE);
        run(exaggerated, other, 20 * MINUTE);
        assertTrue(field.stats().lengthM() > 5 * SCALE.metresPerBlock());
        assertEquals(field.stats().lengthM(), exaggerated.stats().lengthM(), 1e-9);
        assertEquals(field.stats().cells(), exaggerated.stats().cells());
        for (int x = 0; x < 20; x++) assertEquals(field.thicknessM(x, 0), exaggerated.thicknessM(x, 0), 1e-9);
        assertEquals(100 * field.stats().fieldM3(), exaggerated.stats().fieldM3(), 1e-6 * exaggerated.stats().fieldM3());
    }

    @Test
    void aSplashIsNotFlowLength() {
        World world = slope();
        LavaField field = new LavaField(unbounded(), SCALE, 0, 0);
        field.add(60, 7, 2000, BASALT); // a bomb, far from the vent
        run(field, world, 10 * MINUTE);
        assertTrue(field.stats().cells() > 1 || field.stats().solidifiedM3() > 0);
        assertEquals(0, field.stats().lengthM());
        field.source(0, 0, 5, BASALT);
        run(field, world, 10 * MINUTE);
        double length = field.stats().lengthM();
        assertTrue(length > 0 && length < 50 * SCALE.metresPerBlock(), "the vent's own lava counts: " + length);
    }

    @Test
    void theFieldHoldsExactlyTheBlocksItShowsUntilTheyAreRock() {
        World world = new World((x, z) -> x == 0 && z == 0 ? 90 : 100); // a pit: the lava stays in it
        LavaField field = new LavaField(unbounded(), SCALE, 0, 0);
        field.add(0, 0, SCALE.blocksToCubicMetres(3), BASALT);
        run(field, world, 10);
        assertEquals(BlockKind.LAVA, world.kind(0, 93, 0));
        assertTrue(field.holds(0, 91, 0) && field.holds(0, 93, 0));
        assertFalse(field.holds(0, 90, 0), "not its floor");
        assertFalse(field.holds(0, 94, 0), "nor above it");
        assertFalse(field.holds(0, 60, 0), "nor a cave below");
        assertFalse(field.holds(1, 91, 0));

        world.closed = (x, z) -> true; // frozen, but the rock cannot be written: the lava blocks are still the field's
        field.freezeAll(world);
        assertEquals(0, field.thicknessM(0, 0));
        assertEquals(BlockKind.LAVA, world.kind(0, 93, 0));
        assertTrue(field.holds(0, 93, 0));
        world.closed = (x, z) -> false;
        field.step(world, 1);
        assertFalse(field.holds(0, 93, 0), "rock is the world's");
        assertEquals(3, world.count(BlockKind.BASALT));
    }

    @Test
    void twoFieldsNeverShareAColumn() {
        World world = new World((x, z) -> 100);
        LavaField a = new LavaField(unbounded(), SCALE, 0, 0), b = new LavaField(unbounded(), SCALE, 6, 0);
        java.util.List<LavaField> both = java.util.List.of(a, b);
        a.source(0, 0, 5, BASALT);
        b.source(6, 0, 5, BASALT);
        for (int t = 0; t < 30 * MINUTE; t += 10) {
            a.step(world, 10, both);
            b.step(world, 10, both);
            for (int x = -3; x <= 9; x++) assertFalse(a.thicknessM(x, 0) > 0 && b.thicknessM(x, 0) > 0, "both at " + x);
        }
        assertTrue(a.thicknessM(2, 0) > 0 && b.thicknessM(4, 0) > 0, "the flows met");
        a.freezeAll(world);
        b.freezeAll(world);
        long rock = world.placed.values().stream().filter(kind -> kind == BlockKind.BASALT).count();
        assertEquals(a.stats().placedBlocks() + b.stats().placedBlocks(), rock, "every block counted stands, none twice");
        assertEquals(0, world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST));
    }

    @Test
    void whatStandsOverTheWaterIsNotWater() {
        World world = new World((x, z) -> 100);
        world.seaY = 101; // one block of water
        world.place(0, 107, 0, BlockKind.VEGETATION); // a canopy over it
        world.place(1, 102, 0, BlockKind.VEGETATION); // a bridge on it
        int[] xs = {0, 1}, zs = {0, 0}, floor = new int[2], water = new int[2];
        world.columns(2, xs, zs, floor, water, new boolean[2]);
        assertEquals(100, floor[0]);
        assertEquals(1, water[0]);
        assertEquals(100, floor[1]);
        assertEquals(1, water[1]);
        assertEquals(1, world.waterDepth(new BlockPos(0, 100, 0)));
    }
}
