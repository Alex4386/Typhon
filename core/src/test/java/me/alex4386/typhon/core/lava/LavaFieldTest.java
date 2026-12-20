package me.alex4386.typhon.core.lava;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;

/** The lava field's physics and its books, on terrain given by a function. Persistence is in LavaStoreTest. */
class LavaFieldTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0), RHYOLITE = new Magma(74, 850, 0.1, 0);

    /** One block = 5 m and 125 m³. */
    static final GeoScale SCALE = new GeoScale(5, 40, 63, 1);
    static final int MINUTE = 60, HOUR = 3600;

    /** Ground falling one block every three blocks towards +x, from Y 100 at the vent. */
    static TerrainWorld slope() {
        return new TerrainWorld((x, z) -> 100 - Math.floorDiv(x, 3));
    }

    static TerrainWorld plane() {
        return new TerrainWorld((x, z) -> 100);
    }

    /** A config whose budgets never bind, so a test sees the physics alone. */
    static LavaConfig unbounded() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = config.maxBlocksPerStep = Integer.MAX_VALUE;
        return config;
    }

    static SettingsLayer settings() {
        return new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    }

    /** A field of its own world, with its vent at the origin. */
    static LavaField field(TerrainWorld world, LavaConfig config) {
        return field(world, config, SCALE);
    }

    static LavaField field(TerrainWorld world, LavaConfig config, GeoScale scale) {
        return new LavaWorld(new WorldReads(world)).field(1, "main", config, scale, settings(), 0, 0);
    }

    static void run(LavaField field, TerrainWorld world, int seconds) {
        for (int t = 0; t < seconds; t += 10) {
            field.lava.advance(world, 10);
            field.step(world, 10);
        }
    }

    /** A vent at the origin erupting {@code m3PerS} for {@code onSeconds}, watched until {@code endSeconds}. */
    static LavaField erupt(LavaConfig config, TerrainWorld world, Magma magma, double m3PerS, int onSeconds, int endSeconds) {
        LavaField field = field(world, config);
        field.source(0, 0, m3PerS, magma);
        run(field, world, onSeconds);
        field.source(0, 0, 0, magma);
        run(field, world, endSeconds - onSeconds);
        return field;
    }

    static void assertConserved(LavaField field, TerrainWorld world) {
        LavaField.Stats stats = field.stats();
        assertEquals(stats.eruptedM3() + stats.erodedM3(),
                stats.pendingM3() + stats.fieldM3() + stats.solidifiedM3() + stats.droppedM3() + stats.removedM3(), 1e-6 * stats.eruptedM3(),
                "erupted + cut from tube floors = waiting at the vent + standing + rock + taken off as another product");
        assertEquals(stats.solidifiedM3(), field.scale.blocksToCubicMetres(stats.placedBlocks()) + stats.residualM3(),
                1e-6 * stats.eruptedM3(), "rock = blocks + what is thinner than a block");
        assertEquals(stats.placedBlocks() - stats.waitingBlocks(), world.rockPlaced, "every block of rock counted is in the world");
        assertEquals(stats.cells(), stats.activeCells() + stats.sleepingCells());
    }

    static long molten(TerrainWorld world) {
        return world.count(BlockKind.LAVA) + world.count(BlockKind.MOLTEN_CRUST);
    }

    @Test
    void rheologySeparatesBasaltFromRhyoliteAndStiffensOnCooling() {
        assertTrue(LavaRheology.viscosityPaS(1150, 50, 0) < 1e4);
        assertTrue(LavaRheology.viscosityPaS(850, 74, 0) > 1e8);
        assertTrue(LavaRheology.yieldStrengthPa(1000, 50, 0) > 100 * LavaRheology.yieldStrengthPa(1150, 50, 0));
        assertTrue(LavaRheology.viscosityPaS(1020, 50, 0) > 100 * LavaRheology.viscosityPaS(1150, 50, 0));
        assertEquals(BlockKind.BASALT, LavaRheology.rock(50, false, 0, 0));
        assertEquals(BlockKind.RHYOLITE, LavaRheology.rock(74, false, 0, 0));
        assertEquals(BlockKind.HYALOCLASTITE, LavaRheology.rock(50, true, 0.9, 0));
        // the water quench shatters lava of every silica
        assertEquals(BlockKind.HYALOCLASTITE, LavaRheology.rock(58, true, 0.9, 0));
        assertEquals(BlockKind.HYALOCLASTITE, LavaRheology.rock(74, true, 0.9, 0));
    }

    @Test
    void frozenLavaIsNamedByTheTasLimits() {
        assertEquals(BlockKind.BASALT, LavaRheology.rock(51, false, 0, 0));
        assertEquals(BlockKind.ANDESITE, LavaRheology.rock(53, false, 0, 0));
        assertEquals(BlockKind.DACITE, LavaRheology.rock(64, false, 0, 0));
        assertEquals(BlockKind.RHYOLITE, LavaRheology.rock(73, false, 0, 0));
        // the estimated alkalis cross the dacite-rhyolite line between the series' dacite and its rhyolite
        assertTrue(IgneousRock.DACITE_RHYOLITE_WT > 67.91 && IgneousRock.DACITE_RHYOLITE_WT < 73.97, "" + IgneousRock.DACITE_RHYOLITE_WT);
        assertEquals(77 - IgneousRock.DACITE_RHYOLITE_WT, IgneousRock.alkaliWt(IgneousRock.DACITE_RHYOLITE_WT), 1e-6);
    }

    @Test
    void coherentLavaUnderWaterIsPillowIfMaficAndGlassWhereItCooledFastEnough() {
        assertEquals(BlockKind.PILLOW, LavaRheology.rock(50, true, 0.1, 0));
        assertEquals(BlockKind.PILLOW, LavaRheology.rock(50, true, 0.1, 1e3), "pillows have glass rims, not glass through");
        assertEquals(BlockKind.HYALOCLASTITE, LavaRheology.rock(74, true, 0.6, 0), "silicic lava with high fragmentation shatters");
        assertEquals(Palette.SilicaClass.FELSIC, Palette.SilicaClass.of(74));
        assertEquals(BlockKind.OBSIDIAN, LavaRheology.rock(74, true, 0.1, IgneousRock.criticalCoolingRateKPerS(74)));
        assertEquals(BlockKind.RHYOLITE, LavaRheology.rock(74, true, 0.1, 0.5 * IgneousRock.criticalCoolingRateKPerS(74)));
        assertEquals(BlockKind.ANDESITE, LavaRheology.rock(58, true, 0.1, 0.5 * IgneousRock.criticalCoolingRateKPerS(58)));
    }

    /** The rock of each block of a deposit {@code thickM} thick on ground at 15 °C under air at 15 °C, top block first. */
    private static BlockKind[] column(double silica, double thickM, double blockM) {
        int n = (int) Math.floor(thickM / blockM + 1e-9);
        BlockKind[] kinds = new BlockKind[n];
        LavaConfig config = new LavaConfig();
        double kappa = config.crustConductivityWPerMK / (config.densityKgPerM3 * config.specificHeatJPerKgK);
        for (int i = 1; i <= n; i++) {
            double rate = LavaRheology.blockCoolingRateKPerS(silica, 0, thickM, (i - 1) * blockM, i * blockM, 15, 15, kappa);
            kinds[n - i] = LavaRheology.rock(silica, false, 0, rate);
        }
        return kinds;
    }

    @Test
    void aRhyoliteFlowIsGlassNearItsFacesAndCrystallineInItsCore() {
        // degassed rhyolite, 30 m thick, at a metre per block: glass where the rate passes, rhyolite in the core
        BlockKind[] flow = column(74, 30, 1);
        assertEquals(BlockKind.OBSIDIAN, flow[0], "the top cools fastest");
        assertEquals(BlockKind.OBSIDIAN, flow[flow.length - 1], "and so does the base");
        assertEquals(BlockKind.RHYOLITE, flow[flow.length / 2], "the core crystallises");
        int glass = 0;
        for (BlockKind k : flow) if (k == BlockKind.OBSIDIAN) glass++;
        assertTrue(glass > 2 && glass < flow.length - 2, glass + " of " + flow.length + " blocks glass");
        // the rate falls with depth: glass only in an unbroken band under the top
        boolean crystalline = false;
        for (int i = 0; i < flow.length / 2; i++) {
            if (flow[i] != BlockKind.OBSIDIAN) crystalline = true;
            else assertFalse(crystalline, "glass under crystalline rock at block " + i);
        }
    }

    @Test
    void aBasaltBlockOnDryLandIsNeverGlass() {
        // basalt glass rinds are millimetres to centimetres: no block of a flow is glass through, at any thickness
        for (double blockM : new double[] {0.1, 1, 10})
            for (double thick = blockM; thick <= 40 * blockM; thick += blockM)
                for (BlockKind k : column(50, thick, blockM)) assertEquals(BlockKind.BASALT, k, thick + " m at " + blockM + " m per block");
        // andesite neither, at the default scale
        for (BlockKind k : column(58, 20, 10)) assertEquals(BlockKind.ANDESITE, k);
    }

    @Test
    void volumeIsConservedWhileFlowingAndOnceFrozen() {
        TerrainWorld world = slope();
        LavaField field = field(world, unbounded());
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
        assertEquals(0, field.stats().waitingCells());
        assertEquals(0, molten(world));
        assertEquals(0, field.lava.columns(), "nothing of the field is left in the world's table");
        assertConserved(field, world);
        assertEquals(field.stats().eruptedM3(), field.stats().solidifiedM3(), 1e-6 * field.stats().eruptedM3());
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

    /** A crystal-rich rhyolite dome on flat ground (45 % crystals, as Soufrière's), left to settle for two hours. */
    static LavaField settledDome(TerrainWorld world) {
        Magma dome = new Magma(74, 850, 0.1, 0.45);
        LavaField field = field(world, unbounded());
        field.source(0, 0, 5, dome);
        run(field, world, 30 * MINUTE);
        field.source(0, 0, 0, dome);
        run(field, world, 2 * HOUR);
        return field;
    }

    @Test
    void removeTakesFromTheTopCrustFirstWakesHigherNeighboursAndKeepsTheBooks() {
        TerrainWorld world = plane();
        LavaField field = settledDome(world);
        double area = SCALE.columnAreaM2(), h = field.thicknessM(0, 0), crust = field.crustM(0, 0);
        assertTrue(h > 15 && crust > 0, h + " m under " + crust + " m of crust");
        assertTrue(field.standingM(1, 0) > 0, "the dome reaches past the vent");

        // less than the crust: only crust goes, the melt under it stays
        double melt = h - crust, first = 0.5 * crust * area;
        assertEquals(first, field.remove(0, 0, first), 1e-9 * first);
        assertEquals(h - 0.5 * crust, field.standingM(0, 0), 1e-9 * h);
        assertEquals(melt, field.meltM(0, 0), 1e-9 * h);
        assertEquals(first, field.stats().removedM3(), 1e-9 * first);
        assertConserved(field, world);

        // more than stands: it takes what there is and says so; the neighbours now stand higher and flow in
        double left = field.standingM(0, 0) * area;
        assertEquals(left, field.remove(0, 0, 10 * left), 1e-9 * left);
        assertEquals(0, field.standingM(0, 0), 1e-9);
        for (int k = 0; k < 8; k++) {
            LavaField.Cell n = field.lava.columns.get(me.alex4386.typhon.core.platform.Keys.column(LavaField.DX[k], LavaField.DZ[k]));
            assertTrue(n == null || n.rock >= 0 || !n.asleep, "a higher neighbour is awake");
        }
        assertEquals(first + left, field.stats().removedM3(), 1e-9 * left);
        assertConserved(field, world);
        assertEquals(0, field.remove(5_000, 5_000, 1), "nothing where no lava stands");
        run(field, world, 10 * MINUTE);
        assertTrue(field.standingM(0, 0) > 0, "the neighbours flowed into the hole");
        assertConserved(field, world);
    }

    @Test
    void thePileOverTheVentIsWhatAnObserverWouldMeasureOfADome() {
        TerrainWorld world = plane();
        LavaField field = settledDome(world);
        LavaField.Pile pile = field.pile(0, 0);
        assertEquals(field.standingM(0, 0), pile.heightM());
        assertTrue(pile.radiusM() >= SCALE.metresPerBlock() && pile.volumeM3() > 0, pile.toString());
        LavaField.Stats stats = field.stats();
        assertTrue(pile.volumeM3() <= stats.fieldM3() + 1e-9 * stats.fieldM3(), pile.volumeM3() + " of " + stats.fieldM3());
        // every column of the pile is within its radius and a block thick
        double r = Math.sqrt(stats.areaM2() / Math.PI);
        assertTrue(pile.radiusM() <= 2 * r, pile.radiusM() + " m against the area's " + r + " m");
        assertTrue(field.pile(0, 0) == pile, "asked again within the step, the same answer");
        assertEquals(LavaField.Pile.NONE, field.pile(5_000, 5_000));
    }

    /** The basalt of {@link #BASALT} with 45 % crystals brought from the vent (a crystal-rich dome lava's share). */
    static final Magma CRYSTAL_BASALT = new Magma(50, 1150, 0.1, 0.45);

    @Test
    void crystalsAndVesiclesMixByVolumeAndAreConserved() {
        // a pit one column wide and ten blocks deep: what erupts into it stays in that one column
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100);
        LavaField field = field(world, unbounded());
        Magma few = new Magma(50, 1150, 0.1, 0.1), many = new Magma(50, 1150, 0.1, 0.5);
        field.source(0, 0, 5, few, 0.4);
        run(field, world, 30);
        field.source(0, 0, 0, few, 0.4);
        run(field, world, MINUTE);
        assertEquals(0, field.stats().pendingM3(), 1e-9, "all of the first lava is out before the second comes");
        assertEquals(0.1, field.carriedCrystals(0, 0), 1e-6);
        assertEquals(0.4, field.porosity(0, 0), 1e-6);
        field.source(0, 0, 5, many, 0);
        run(field, world, 30);
        field.source(0, 0, 0, many, 0);
        run(field, world, MINUTE);
        LavaField.Stats stats = field.stats();
        assertEquals(1, stats.cells(), "the pit holds it all");
        assertEquals(0, stats.solidifiedM3());
        double volume = field.thicknessM(0, 0) * SCALE.columnAreaM2();
        assertEquals(stats.eruptedM3(), volume, 1e-9 * volume);
        assertEquals(0.5 * 0.1 + 0.5 * 0.5, field.carriedCrystals(0, 0), 1e-6, "equal volumes of 10 % and 50 % crystals");
        assertEquals(0.5 * 0.4, field.porosity(0, 0), 1e-6);
    }

    @Test
    void lavaBringingCrystalsStandsThickerAtTheVent() {
        LavaField free = erupt(unbounded(), slope(), BASALT, 5, 30 * MINUTE, 30 * MINUTE);
        LavaField rich = erupt(unbounded(), slope(), CRYSTAL_BASALT, 5, 30 * MINUTE, 30 * MINUTE);
        assertEquals(0.45, rich.carriedCrystals(0, 0), 1e-6);
        assertTrue(rich.thicknessM(0, 0) > free.thicknessM(0, 0),
                rich.thicknessM(0, 0) + " m with 45 % crystals, " + free.thicknessM(0, 0) + " m without");
        assertTrue(rich.stats().lengthM() < free.stats().lengthM(),
                rich.stats().lengthM() + " m with 45 % crystals, " + free.stats().lengthM() + " m without");
    }

    @Test
    void crystalLavaDoesNotDependOnTheHostTickPeriodAndReplaysBitForBit() {
        TerrainWorld a = slope(), b = slope(), c = slope();
        LavaField tens = field(a, unbounded()), again = field(b, unbounded()), singly = field(c, unbounded());
        for (LavaField field : new LavaField[] {tens, again, singly}) field.source(0, 0, 3, CRYSTAL_BASALT, 0.3);
        for (int i = 0; i < 2 * MINUTE; i++) {
            tens.step(a, 10);
            again.step(b, 10);
        }
        for (int i = 0; i < 20 * MINUTE; i++) singly.step(c, 1);
        assertEquals(tens.stateHash(), again.stateHash(), "the same run gives the same state");
        assertEquals(tens.stats().lengthM(), singly.stats().lengthM(), 0.02 * tens.stats().lengthM());
        assertEquals(tens.stats().cells(), singly.stats().cells(), 0.02 * tens.stats().cells());
        assertEquals(tens.stats().fieldM3(), singly.stats().fieldM3(), 0.02 * tens.stats().fieldM3());
        assertEquals(tens.thicknessM(0, 0), singly.thicknessM(0, 0), 0.02 * tens.thicknessM(0, 0));
    }

    @Test
    void aFlowStopsAndFreezesOnceItsSupplyEnds() {
        TerrainWorld world = slope();
        LavaField field = erupt(unbounded(), world, BASALT, 0.3, HOUR, 2 * HOUR);
        double length = field.stats().lengthM();
        assertTrue(field.stats().cells() > 0, "still molten an hour after the supply ended");
        for (int hour = 2; hour < 48 && field.stats().cells() > 0; hour++) run(field, world, HOUR);
        assertEquals(0, field.stats().cells(), "everything froze");
        assertEquals(length, field.stats().lengthM(), 2 * SCALE.metresPerBlock(), "the front stood long before it froze");
        assertEquals(0, molten(world));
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
        TerrainWorld dry = slope(), sea = slope();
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
        assertTrue(sea.count(BlockKind.HYALOCLASTITE) > 0, "shallow quenched basalt is hyaloclastite");
        assertEquals(0, dry.count(BlockKind.HYALOCLASTITE));
        assertConserved(intoSea, sea);
    }

    @Test
    void theResultDoesNotDependOnTheHostTickPeriod() {
        // the same 20 physical minutes in steps of 10 s, of 1 s, and of 0.35 s
        TerrainWorld a = slope(), b = slope(), c = slope();
        LavaField tens = field(a, unbounded()), singly = field(b, unbounded()), fine = field(c, unbounded());
        for (LavaField field : new LavaField[] {tens, singly, fine}) field.source(0, 0, 3, BASALT);
        for (int i = 0; i < 2 * MINUTE; i++) tens.step(a, 10);
        for (int i = 0; i < 20 * MINUTE; i++) singly.step(b, 1);
        for (int ticks = 0; ticks < 20 * MINUTE * 20; ticks += 7) fine.step(c, 0.35);
        for (LavaField other : new LavaField[] {singly, fine}) {
            assertEquals(tens.stats().lengthM(), other.stats().lengthM(), 0.02 * tens.stats().lengthM());
            assertEquals(tens.stats().cells(), other.stats().cells(), 0.02 * tens.stats().cells());
            assertEquals(tens.stats().fieldM3(), other.stats().fieldM3(), 0.02 * tens.stats().fieldM3());
            assertEquals(tens.thicknessM(0, 0), other.thicknessM(0, 0), 0.02 * tens.thicknessM(0, 0));
        }
    }

    @Test
    void closedColumnsAreNeverWrittenAndTheirLavaIsKept() {
        TerrainWorld world = slope();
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
        assertTrue(field.stats().waitingCells() > 0, "its rock waits");
        assertTrue(field.lava.taken(7, 0), "and its column stays the field's");
        assertConserved(field, world);
        // nobody says that the columns opened (a protection was lifted): they are tried again after a while
        world.closed = (x, z) -> false;
        field.step(world, 1);
        assertTrue(field.stats().waitingCells() > 0, "a closed column is not asked about at every step");
        for (int i = 0; i < 64; i++) field.step(world, 1);
        assertEquals(0, field.stats().waitingCells());
        assertEquals(0, field.stats().waitingBlocks());
        assertFalse(field.lava.taken(7, 0));
        assertEquals(0, molten(world));
        assertConserved(field, world);

        // a vent in a closed column erupts nothing; the volume waits
        TerrainWorld shut = slope();
        shut.closed = (x, z) -> true;
        LavaField waiting = erupt(unbounded(), shut, BASALT, 5, 10 * MINUTE, 20 * MINUTE);
        assertEquals(0, shut.placeCalls);
        assertEquals(5.0 * 10 * MINUTE, waiting.stats().pendingM3(), 1e-6);
        assertEquals(0, waiting.stats().cells());
    }

    @Test
    void cellUpdatesStayWithinTheBudgetAndTheFieldFallsBehindInstead() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = 150;
        config.sleep = false; // every cell in every sweep, so that the budget binds
        TerrainWorld world = slope();
        LavaField field = field(world, config);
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
        assertTrue(world.probeCalls <= stats.seconds() / 0.5 + 1, "terrain is read at most once per internal step");
    }

    @Test
    void blockWritesStayWithinTheBudgetAndCatchUpLater() {
        LavaConfig config = unbounded();
        config.maxBlocksPerStep = 16; // more than any one column of this dome
        TerrainWorld world = slope();
        LavaField field = field(world, config);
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
        long shown = molten(world);
        config.maxBlocksPerStep = Integer.MAX_VALUE;
        field.source(0, 0, 0, RHYOLITE);
        field.step(world, 1);
        assertTrue(molten(world) > shown, "the backlog was written");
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
            assertTrue(cell.thickness() >= 0 && cell.temperatureC() > 900, cell.toString()); // a film at the front rounds to no thickness
        }
        assertTrue(last < 30, "the 50 cells are the ones around the focus");
    }

    /**
     * Lava pouring off a plateau into a deep drop is stirred so hard that its crust shrinks to almost
     * nothing; that must count as no crust, not as a number that is none (found by the Fabric game test).
     */
    @Test
    void lavaOverACliffStaysFinite() {
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) + Math.abs(z) > 6 ? -60 : 3);
        GeoScale scale = new GeoScale(4000.0 / 384, 40, 63, 1);
        LavaField field = field(world, new LavaConfig(), scale);
        field.add(0, 0, scale.blocksToCubicMetres(3), new Magma(50, 1200, 0, 0));
        for (int i = 0; i < 10; i++) field.step(world, 36);
        LavaField.Stats s = field.stats();
        assertEquals(s.eruptedM3(), s.pendingM3() + s.fieldM3() + s.solidifiedM3(), 1e-6 * s.eruptedM3());
        assertTrue(s.cells() < 500, "the lava stays near the plateau, it covers " + s.cells() + " columns");
        assertTrue(s.cells() > 13 || s.solidifiedM3() > 0, "it went over the edge");

        // a column with no ground at all is not flowed into: nothing says what is down there
        TerrainWorld island = new TerrainWorld((x, z) -> Math.abs(x) + Math.abs(z) > 2 ? -65 : 3);
        LavaField onIsland = field(island, unbounded(), scale);
        onIsland.add(0, 0, scale.blocksToCubicMetres(3), new Magma(50, 1200, 0, 0));
        for (int i = 0; i < 10; i++) onIsland.step(island, 36);
        assertTrue(onIsland.stats().cells() + onIsland.stats().waitingCells() <= 13, "the void is a wall");
        assertEquals(0, onIsland.thicknessM(3, 0));
    }

    @Test
    void lavaThatWaitedAtAClosedVentComesOutAtTheRateItWasSupplied() {
        LavaConfig config = unbounded();
        TerrainWorld world = slope();
        world.closed = (x, z) -> true;
        LavaField field = field(world, config);
        field.lava.terrainRefreshTicks = 1;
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
    void aClosedColumnIsAskedAgainWhenTheHostSaysItChanged() {
        LavaConfig config = unbounded();
        // a basin whose eastern half is not loaded
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 8 && Math.abs(z) <= 4 ? 98 : 100);
        world.closed = (x, z) -> x >= 2;
        LavaField field = field(world, config);
        field.lava.terrainRefreshTicks = 0; // a host that reports every change: nothing is re-read on a timer
        field.source(0, 0, 20, BASALT);
        run(field, world, 10 * MINUTE);
        field.source(0, 0, 0, BASALT);
        run(field, world, 20 * MINUTE);
        assertTrue(field.thicknessM(1, 0) > 0);
        assertEquals(0, field.thicknessM(2, 0));
        assertEquals(field.stats().cells(), field.stats().sleepingCells(), "the lake stands against the closed columns, asleep");

        world.closed = (x, z) -> false;
        run(field, world, 5 * MINUTE);
        assertEquals(0, field.thicknessM(2, 0), "nobody said so: the columns are still taken for closed");
        field.lava.reads.chunkLoaded(0, 0);
        field.lava.reads.chunkLoaded(0, -1);
        run(field, world, 5 * MINUTE);
        assertTrue(field.thicknessM(2, 0) > 0, "the lava beside the opened columns woke and went on");
        assertTrue(field.thicknessM(8, 0) > 0, "to the far end of the basin");
        assertConserved(field, world);
    }

    @Test
    void freezingEverythingEndsALaggingSupplyToo() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = 150;
        config.sleep = false;
        TerrainWorld world = slope();
        LavaField field = field(world, config);
        field.source(0, 0, 5, BASALT);
        for (int i = 0; i < 720; i++) field.step(world, 10);
        assertTrue(field.stats().pendingM3() > 0 && field.stats().lagSeconds() > 60, "the field lags");
        field.freezeAll(world);
        for (int i = 0; i < 60; i++) field.step(world, 10);
        LavaField.Stats stats = field.stats();
        assertEquals(0, stats.cells());
        assertEquals(0, stats.pendingM3());
        assertEquals(0, stats.lagSeconds());
        assertEquals(0, molten(world));
        assertConserved(field, world);
    }

    @Test
    void exaggeratedVolumeMakesASmallerEruptionNotAFlatterGround() {
        GeoScale hundredfold = new GeoScale(5, 40, 63, 100);
        TerrainWorld world = slope(), other = slope();
        LavaField field = field(world, unbounded()), exaggerated = field(other, unbounded(), hundredfold);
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
        TerrainWorld world = slope();
        LavaField field = field(world, unbounded());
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
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100); // a pit: the lava stays in it
        LavaField field = field(world, unbounded());
        field.add(0, 0, SCALE.blocksToCubicMetres(3), BASALT);
        run(field, world, 10);
        assertEquals(BlockKind.LAVA, world.kind(0, 93, 0));
        assertTrue(field.holds(0, 91, 0) && field.holds(0, 93, 0) && field.lava.holds(0, 93, 0));
        assertFalse(field.holds(0, 90, 0), "not its floor");
        assertFalse(field.holds(0, 94, 0), "nor above it");
        assertFalse(field.holds(0, 60, 0), "nor a cave below");
        assertFalse(field.holds(1, 91, 0));
        assertEquals(1150, field.lava.rockTemperatureC(0, 0), 5, "the surface of that column is the lava");

        world.closed = (x, z) -> true; // frozen, but the rock cannot be written: the lava blocks are still the field's
        field.freezeAll(world);
        assertEquals(0, field.thicknessM(0, 0));
        assertEquals(BlockKind.LAVA, world.kind(0, 93, 0));
        assertTrue(field.holds(0, 93, 0));
        world.closed = (x, z) -> false;
        field.lava.columnLoaded(0, 0); // its chunk loaded: the rock that waited for it is written at the next step
        field.step(world, 1);
        assertFalse(field.holds(0, 93, 0), "rock is the world's");
        assertEquals(3, world.count(BlockKind.BASALT));
        assertEquals(3, world.rockPlaced);
    }

    @Test
    void twoFieldsNeverShareAColumn() {
        TerrainWorld world = plane();
        LavaWorld lava = new LavaWorld(new WorldReads(world));
        LavaField a = lava.field(1, "main", unbounded(), SCALE, settings(), 0, 0);
        LavaField b = lava.field(2, "main", unbounded(), SCALE, settings(), 6, 0);
        assertTrue(lava.field(1, "main", unbounded(), SCALE, settings(), 0, 0) == a, "a field is made once");
        a.source(0, 0, 5, BASALT);
        b.source(6, 0, 5, BASALT);
        for (int t = 0; t < 30 * MINUTE; t += 10) {
            a.step(world, 10);
            b.step(world, 10);
            for (int x = -3; x <= 9; x++) assertFalse(a.thicknessM(x, 0) > 0 && b.thicknessM(x, 0) > 0, "both at " + x);
        }
        assertTrue(a.thicknessM(2, 0) > 0 && b.thicknessM(4, 0) > 0, "the flows met");
        assertTrue(lava.fieldAt(0, 0) == a && lava.fieldAt(6, 0) == b);
        assertEquals(a.stats().cells() + b.stats().cells(), lava.columns(), "one table, one entry a column");
        assertTrue(lava.holds(0, 101, 0) && a.holds(0, 101, 0) && !b.holds(0, 101, 0));
        a.freezeAll(world);
        b.freezeAll(world);
        assertEquals(a.stats().placedBlocks() + b.stats().placedBlocks(), world.rockPlaced, "every block counted stands, none twice");
        assertEquals(0, molten(world));
        assertEquals(0, lava.columns());
    }

    // ---- eight directions ----

    @Test
    void lavaOnAPlaneSpreadsRound() {
        TerrainWorld world = plane();
        LavaField field = field(world, unbounded());
        field.source(0, 0, 20, BASALT);
        run(field, world, HOUR);
        int axis = 0, diagonal = 0;
        while (field.thicknessM(axis + 1, 0) > 0) axis++;
        while (field.thicknessM(diagonal + 1, diagonal + 1) > 0) diagonal++;
        double alongAxis = axis, alongDiagonal = diagonal * Math.sqrt(2);
        assertTrue(axis >= 12, "the field is large enough to have a shape: " + axis + " columns along the axis");
        assertEquals(alongAxis, alongDiagonal, 0.1 * alongAxis,
                "extent along the axis and along the diagonal (a four-neighbour field gives 1 : 0.7)");
        // and the same in every quadrant
        int west = 0, north = 0;
        while (field.thicknessM(-west - 1, 0) > 0) west++;
        while (field.thicknessM(0, -north - 1) > 0) north++;
        assertEquals(axis, west, 1);
        assertEquals(axis, north, 1);
    }

    @Test
    void lavaDoesNotSqueezeBetweenTwoWallsDiagonally() {
        // a walled yard with the vent in it; its only gap is diagonal, between two wall columns
        TerrainWorld world = new TerrainWorld((x, z) -> {
            boolean yard = Math.abs(x) <= 2 && Math.abs(z) <= 2;
            boolean wall = !yard && Math.abs(x) <= 3 && Math.abs(z) <= 3;
            return wall ? 110 : yard ? 100 : 90;
        });
        LavaField field = field(world, unbounded());
        field.source(0, 0, 2, BASALT);
        run(field, world, HOUR);
        assertTrue(field.thicknessM(2, 2) > 1, "the yard filled to its corner");
        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                if (Math.abs(x) > 2 || Math.abs(z) > 2) assertEquals(0, field.thicknessM(x, z), "lava at " + x + " " + z);
            }
        }

        // open one of the two columns beside the corner and it runs out: over that column and diagonally past it
        TerrainWorld gap = new TerrainWorld((x, z) -> {
            if (x == 3 && z == 2) return 100;
            boolean yard = Math.abs(x) <= 2 && Math.abs(z) <= 2;
            boolean wall = !yard && Math.abs(x) <= 3 && Math.abs(z) <= 3;
            return wall ? 110 : yard ? 100 : 90;
        });
        LavaField leaking = field(gap, unbounded());
        leaking.source(0, 0, 2, BASALT);
        run(leaking, gap, HOUR);
        LavaField.Stats stats = leaking.stats();
        assertTrue(stats.cells() + stats.waitingCells() + stats.placedBlocks() > 26 || stats.lengthM() > 4 * SCALE.metresPerBlock(),
                "lava left the yard: " + stats);
    }

    @Test
    void columnsStandAtRightAnglesToTheNearestCoolingSurface() {
        // a pit 11 x 11 blocks and 10 deep, filled about 6 blocks deep with basalt, frozen in place
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 5 && Math.abs(z) <= 5 ? 90 : 100);
        LavaField field = field(world, unbounded());
        field.source(0, 0, 50, BASALT);
        run(field, world, 1800);
        field.source(0, 0, 0, BASALT);
        field.freezeAll(world);
        int top = world.surfaceY(0, 0);
        assertTrue(top >= 94 && top < 100, "a pond several blocks deep that stays in its pit: top at " + top);
        for (int y = 91; y <= top; y++) {
            assertEquals(BlockKind.BASALT, world.kind(0, y, 0));
            assertEquals(HostWorld.AXIS_Y, world.axis(0, y, 0), "the middle of the pond cools through its top and base, at " + y);
        }
        int middle = (91 + top) / 2;
        // half a block from a wall the wall is nearer than the top or the base: the columns lie flat, across it
        assertEquals(HostWorld.AXIS_X, world.axis(5, middle, 0), "beside the wall at +x");
        assertEquals(HostWorld.AXIS_X, world.axis(-5, middle, 0), "beside the wall at -x");
        assertEquals(HostWorld.AXIS_Z, world.axis(0, middle, 5), "beside the wall at +z");
        assertEquals(HostWorld.AXIS_Z, world.axis(0, middle, -5), "beside the wall at -z");
        // the lowest and the highest block are half a block from the base and the top: upright beside the wall too
        assertEquals(HostWorld.AXIS_Y, world.axis(5, 91, 0));
        assertEquals(HostWorld.AXIS_Y, world.axis(5, top, 0));
        // a column in from the wall, the frozen pond beside it is the body, not a face
        assertEquals(HostWorld.AXIS_Y, world.axis(3, middle, 0), "1.5 blocks from the wall, " + (middle - 90) + " above the base");
    }

    @Test
    void aThinFlowStandsUpright() {
        // a block or two thick, the top and the base are always the nearest faces, walls or not
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 5 && Math.abs(z) <= 5 ? 97 : 100);
        LavaField field = field(world, unbounded());
        field.source(0, 0, 20, BASALT);
        run(field, world, 1100);
        field.source(0, 0, 0, BASALT);
        field.freezeAll(world);
        assertTrue(world.rockPlaced > 100, world.rockPlaced + " blocks of rock");
        assertTrue(world.surfaceY(0, 0) <= 99, "at most two blocks thick: top at " + world.surfaceY(0, 0));
        assertTrue(world.axes.isEmpty(), "every block upright: " + world.axes);
    }

    // ---- display and deposit ----

    @Test
    void thinLavaIsShownExaggeratedUpToOneBlockThenTrueToScale() {
        TerrainWorld world = plane();
        SettingsLayer settings = settings();
        GeoScale ten = new GeoScale(10, 40, 63, 1);
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", unbounded(), ten, settings, 0, 0);
        assertEquals(2.5, settings.get(Settings.SCALE_LAVA_DISPLAY_THICKNESS));
        assertEquals(0, field.displayedM(0));
        assertEquals(4, field.displayedM(1), 1e-12, "1 m shows as 0.4 block");
        assertEquals(10, field.displayedM(2.5), 1e-12, "the display thickness shows as one block");
        assertEquals(10, field.displayedM(7), 1e-12, "and stays one block");
        assertEquals(10, field.displayedM(10), 1e-12);
        assertEquals(50, field.displayedM(50), 1e-12, "a dome is true to scale");

        // live: an admin makes it 5 m, and the next step shows the same lava thinner
        settings.set(Settings.SCALE_LAVA_DISPLAY_THICKNESS, 5);
        assertEquals(4, field.displayedM(1), 1e-12, "not before the field's next step");
        field.step(world, 1);
        assertEquals(2, field.displayedM(1), 1e-12);

        // blocks smaller than the display thickness: never shown thinner than it is
        LavaField small = field(plane(), unbounded(), new GeoScale(1, 40, 63, 1));
        assertEquals(0.4, small.displayedM(0.4), 1e-12);
        assertEquals(6, small.displayedM(6), 1e-12);
    }

    @Test
    void aSheetThinnerThanABlockShowsAsLavaAndFreezesWithoutRaisingTheGround() {
        TerrainWorld world = plane();
        GeoScale ten = new GeoScale(10, 40, 63, 1);
        LavaField field = field(world, unbounded(), ten);
        field.source(0, 0, 30, BASALT);
        run(field, world, 20 * MINUTE);
        assertTrue(field.thicknessM(0, 0) > 0.5 && field.thicknessM(0, 0) < 10, "a sheet: " + field.thicknessM(0, 0) + " m at the vent");
        assertEquals(BlockKind.LAVA, world.kind(0, 101, 0), "shown as a block of lava although it is thinner");
        assertEquals(BlockKind.AIR, world.kind(0, 102, 0));
        int area = field.stats().cells();
        assertTrue(area > 20);

        field.freezeAll(world);
        assertEquals(0, molten(world));
        assertEquals(0, field.stats().placedBlocks(), "no block of rock: nothing was a block thick");
        assertEquals(0, world.rockPlaced);
        long columns = world.count(BlockKind.BASALT);
        assertTrue(columns >= area, "every column's surface block became lava rock");
        assertEquals(columns, world.converted, "once, however often lava froze on it");
        for (int x = -3; x <= 3; x++) {
            assertEquals(100, world.floorY(x, 0), "the ground did not rise at " + x);
            assertEquals(BlockKind.BASALT, world.kind(x, 100, 0));
        }
        assertEquals(BlockKind.ROCK, world.kind(60, 100, 0), "ground the lava never reached is untouched");
        assertTrue(field.lava.residualM(0, 0) > 0.5, "the column keeps what froze on it");
        assertEquals(field.stats().solidifiedM3(), field.stats().residualM3(), 1e-9 * field.stats().solidifiedM3());
        assertConserved(field, world);
    }

    @Test
    void repeatedThinFlowsRaiseTheGroundByExactlyTheirSum() {
        // a pit one column wide in blocks of 10 m, filled 2 m at a time
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100);
        GeoScale ten = new GeoScale(10, 40, 63, 1);
        LavaField field = field(world, unbounded(), ten);
        for (int flow = 1; flow <= 10; flow++) {
            field.add(0, 0, 2 * ten.columnAreaM2(), BASALT);
            field.lava.advance(world, 10);
            field.step(world, 10);
            assertEquals(2, field.thicknessM(0, 0), 1e-9);
            field.freezeAll(world);
            assertEquals(90 + flow / 5, world.floorY(0, 0), "after " + flow + " flows of 2 m");
            assertEquals(flow / 5, field.stats().placedBlocks());
            assertEquals(2.0 * (flow % 5), field.lava.residualM(0, 0), 1e-5);
            assertEquals(0, molten(world));
        }
        assertEquals(2, world.rockPlaced, "ten flows of 2 m are two blocks of 10 m, not ten");
        assertEquals(BlockKind.BASALT, world.kind(0, 92, 0));
        assertEquals(BlockKind.AIR, world.kind(0, 93, 0));
        assertConserved(field, world);

        // a flow thicker than a block leaves its whole blocks and keeps the rest
        field.add(0, 0, 27 * ten.columnAreaM2(), BASALT);
        field.step(world, 10);
        assertEquals(BlockKind.LAVA, world.kind(0, 95, 0), "27 m show as three blocks");
        field.freezeAll(world);
        assertEquals(94, world.floorY(0, 0));
        assertEquals(7, field.lava.residualM(0, 0), 1e-5);
        assertEquals(BlockKind.AIR, world.kind(0, 95, 0), "the third lava block was only display");
        assertConserved(field, world);
    }

    @Test
    void theNextFlowRunsOverTheRealGroundNotTheBlocks() {
        // two pits side by side; 8 m froze in the first: its real ground is 8 m higher, the blocks show nothing
        TerrainWorld world = new TerrainWorld((x, z) -> z == 0 && (x == 0 || x == 1) ? 90 : 100);
        GeoScale ten = new GeoScale(10, 40, 63, 1);
        LavaField field = field(world, unbounded(), ten);
        world.closed = (x, z) -> x == 1;
        field.add(0, 0, 8 * ten.columnAreaM2(), BASALT);
        field.step(world, 10);
        field.freezeAll(world);
        world.closed = (x, z) -> false;
        field.lava.reads.invalidate(1, 0);
        assertEquals(90, world.floorY(0, 0));
        assertEquals(8, field.lava.residualM(0, 0), 1e-5);

        // lava poured into the second pit spills into the first only once it stands above those 8 m
        field.add(1, 0, 6 * ten.columnAreaM2(), BASALT);
        run(field, world, 5 * MINUTE);
        assertEquals(0, field.thicknessM(0, 0), "6 m of lava beside 8 m of rock: nothing crosses");
        assertEquals(6, field.thicknessM(1, 0), 1e-9);
        field.add(1, 0, 6 * ten.columnAreaM2(), BASALT);
        run(field, world, 5 * MINUTE);
        assertTrue(field.thicknessM(0, 0) > 0.5, "12 m beside 8 m: it spills over");
        assertEquals(12, field.thicknessM(0, 0) + field.thicknessM(1, 0), 1e-6);
        assertEquals(field.thicknessM(1, 0), 8 + field.thicknessM(0, 0), 0.5, "to a level surface over the real ground");
    }

    // ---- warm rock ----

    @Test
    void warmRockCoolsInClosedFormAndTakesLessHeatFromTheNextFlow() {
        GeoScale ten = new GeoScale(10, 40, 63, 1);
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100);
        LavaField field = field(world, unbounded(), ten);
        LavaWorld lava = field.lava;
        assertEquals(lava.defaultAmbientC, lava.rockTemperatureC(0, 0), "cold ground");
        field.add(0, 0, 6 * ten.columnAreaM2(), BASALT);
        field.step(world, 10);
        field.freezeAll(world);
        double fresh = lava.rockTemperatureC(0, 0);
        assertTrue(fresh > 900 && fresh <= 1000, "just frozen: " + fresh);
        lava.advance(world, 30 * 86400.0);
        double month = lava.rockTemperatureC(0, 0);
        assertTrue(month < fresh && month > 400, "a 6 m slab after a month: " + month);
        assertEquals(lava.defaultAmbientC + (fresh - lava.defaultAmbientC) * LavaWorld.erf(6 / (2 * Math.sqrt(2 / 2.4e6 * 30 * 86400))),
                month, 1, "ambient + ΔT·erf(slab / 2√(κt))");

        // the same thin lava on that warm rock and on cold ground, an hour on
        TerrainWorld coldWorld = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100);
        LavaField cold = field(coldWorld, unbounded(), ten);
        field.add(0, 0, 1 * ten.columnAreaM2(), BASALT);
        cold.add(0, 0, 1 * ten.columnAreaM2(), BASALT);
        for (int i = 0; i < 360; i++) {
            field.step(world, 10);
            cold.step(coldWorld, 10);
        }
        assertTrue(field.thicknessM(0, 0) > 0 && cold.thicknessM(0, 0) > 0, "both still molten");
        assertTrue(field.temperatureC(0, 0) > cold.temperatureC(0, 0) + 1,
                "on warm rock " + field.temperatureC(0, 0) + " °C, on cold ground " + cold.temperatureC(0, 0) + " °C");

        // the closed form has a long tail: metres of rock are cold again only after many thousands of years
        field.freezeAll(world);
        lava.advance(world, 500 * 365.25 * 86400);
        double centuries = lava.rockTemperatureC(0, 0);
        assertTrue(centuries < 100 && centuries > lava.defaultAmbientC, "after 500 years: " + centuries);
        lava.advance(world, 1e5 * 365.25 * 86400);
        assertEquals(lava.defaultAmbientC, lava.rockTemperatureC(0, 0), lava.rock.coldRockK);
    }

    // ---- active and sleeping cells ----

    @Test
    void aSettledFieldSleepsAndCostsAlmostNothing() {
        // a lake in a basin: once it is level nothing moves, and only the cells whose turn it is are touched
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 12 && Math.abs(z) <= 12 ? 98 : 100);
        LavaField field = field(world, unbounded());
        field.source(0, 0, 40, BASALT);
        run(field, world, 7 * MINUTE); // about a metre deep
        assertEquals(0, field.stats().sleepingCells(), "a lake that is being fed moves all over");
        field.source(0, 0, 0, BASALT);
        for (int minute = 0; minute < 180 && field.stats().activeCells() > 0; minute += 5) run(field, world, 5 * MINUTE);
        LavaField.Stats stats = field.stats();
        assertEquals(625, stats.cells(), "the basin is full");
        assertTrue(stats.sleepingCells() > 0.9 * stats.cells(), stats.sleepingCells() + " of " + stats.cells() + " asleep");
        field.step(world, 0.5); // one internal step
        assertTrue(field.stats().cellUpdatesLastStep() <= stats.cells() / LavaField.MIN_REST_STEPS + stats.activeCells() + 20,
                field.stats().cellUpdatesLastStep() + " updates for " + stats.cells() + " cells");

        // lava poured in at one corner wakes what it reaches
        field.add(-12, -12, 4000, BASALT);
        run(field, world, 20);
        assertTrue(field.stats().activeCells() > stats.activeCells(), "fed cells are awake");
        assertConserved(field, world);

        // and the sleeping lake still freezes, under a crust that grew meanwhile
        assertTrue(field.crustM(5, 5) > 0.02, "a sleeping cell's crust grows: " + field.crustM(5, 5));
        for (int hour = 0; hour < 24 * 20 && field.stats().cells() > 0; hour++) run(field, world, HOUR);
        assertEquals(0, field.stats().cells(), "the lake froze");
        assertEquals(0, molten(world));
        assertConserved(field, world);
    }

    @Test
    void aLakeThatStandsCostsLessTheLongerItStands() {
        // the lake of the test above, left alone: a crust grows as √t, so the turns of a sleeping cell grow apart
        TerrainWorld world = new TerrainWorld((x, z) -> Math.abs(x) <= 12 && Math.abs(z) <= 12 ? 98 : 100);
        LavaField field = field(world, unbounded());
        field.source(0, 0, 40, BASALT);
        run(field, world, 7 * MINUTE);
        field.source(0, 0, 0, BASALT);
        run(field, world, 3 * HOUR);
        LavaField.Stats settled = field.stats();
        assertEquals(625, settled.cells());
        assertEquals(settled.cells(), settled.sleepingCells(), "all of it sleeps");
        long updates = 0;
        for (int t = 0; t < HOUR; t += 10) {
            field.step(world, 10);
            updates += field.stats().cellUpdatesLastStep();
        }
        long internalSteps = HOUR * 2; // 5 m blocks at 10 m/s
        long everySixteenSteps = internalSteps * settled.cells() / LavaField.MIN_REST_STEPS;
        assertTrue(updates * 50 < everySixteenSteps, updates + " updates in an hour for " + settled.cells()
                + " cells; a turn every " + LavaField.MIN_REST_STEPS + " steps would be " + everySixteenSteps);
        assertTrue(updates >= settled.cells() / 2, "but they are still looked at: " + updates);
        assertConserved(field, world);
    }

    @Test
    void aPondThatSleepsFreezesWhenOneThatNeverSleepsDoes() {
        // long turns must not change the physics: the crust and the freezing time of a pond, against the reference
        LavaConfig awake = unbounded();
        awake.sleep = false;
        TerrainWorld a = new TerrainWorld((x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100), b = new TerrainWorld(
                (x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 98 : 100);
        LavaField sleeping = field(a, unbounded()), reference = field(b, awake);
        for (LavaField field : new LavaField[] {sleeping, reference}) field.add(0, 0, 9 * 0.6 * SCALE.columnAreaM2(), BASALT);
        double frozeSleeping = -1, frozeReference = -1;
        for (int t = 0; t < 30 * 24 * HOUR && (frozeSleeping < 0 || frozeReference < 0); t += 60) {
            sleeping.step(a, 60);
            reference.step(b, 60);
            if (t == 5 * HOUR) {
                assertTrue(sleeping.stats().sleepingCells() == 9 && reference.stats().cells() == 9,
                        "both stand, one asleep: " + sleeping.stats() + " and " + reference.stats());
                assertEquals(reference.crustM(0, 0), sleeping.crustM(0, 0), 0.03 * reference.crustM(0, 0), "crust after 5 h");
                assertEquals(reference.temperatureC(0, 0), sleeping.temperatureC(0, 0), 5, "core after 5 h");
            }
            if (frozeSleeping < 0 && sleeping.stats().cells() == 0) frozeSleeping = t;
            if (frozeReference < 0 && reference.stats().cells() == 0) frozeReference = t;
        }
        assertTrue(frozeSleeping > 5 * HOUR && frozeReference > 5 * HOUR, "both froze: " + frozeSleeping + ", " + frozeReference);
        assertEquals(frozeReference, frozeSleeping, 0.03 * frozeReference, "freeze time (s)");
        assertConserved(sleeping, a);
        assertConserved(reference, b);
    }

    @Test
    void aFieldTooLargeForItsBudgetRunsSlowInsteadOfOwingEverMore() {
        LavaConfig config = new LavaConfig();
        config.maxCellUpdatesPerStep = 40;
        config.maxLagS = 60;
        TerrainWorld world = slope();
        LavaField field = field(world, config);
        field.source(0, 0, 5, BASALT);
        for (int t = 0; t < HOUR; t += 10) {
            field.step(world, 10);
            assertTrue(field.stats().lagSeconds() <= config.maxLagS + 10 + 1e-9, "owed: " + field.stats().lagSeconds());
        }
        LavaField.Stats stats = field.stats();
        assertTrue(stats.cells() > 40, "more cells than a step pays for: " + stats);
        assertTrue(stats.skippedSeconds() > 0, "time was given up: " + stats);
        assertEquals(HOUR, stats.seconds() + stats.lagSeconds() + stats.skippedSeconds(), 1e-6, "every second is simulated, owed or given up");
        assertEquals(5.0 * HOUR, stats.eruptedM3(), 1e-6, "no lava is given up with it");
        assertConserved(field, world);
        // one that keeps up gives nothing up
        assertEquals(0, erupt(new LavaConfig(), slope(), BASALT, 0.3, 10 * MINUTE, 20 * MINUTE).stats().skippedSeconds());
    }

    @Test
    void rockThatWaitsForAClosedColumnIsNotAskedAboutAtEveryStep() {
        TerrainWorld world = slope();
        LavaField field = erupt(unbounded(), world, BASALT, 5, 20 * MINUTE, 20 * MINUTE);
        world.closed = (x, z) -> true; // every chunk unloaded under the flow
        field.freezeAll(world);
        int waiting = field.stats().waitingCells();
        assertTrue(waiting > 50, "a flow's worth of rock waits: " + waiting);
        world.openCalls = 0;
        for (int i = 0; i < 128; i++) field.step(world, 1);
        assertTrue(world.openCalls > 0 && world.openCalls <= 2 * waiting,
                "set aside with their chunks and asked again every 64 steps, once per column, not at every step: " + world.openCalls
                        + " calls in 128 steps for " + waiting + " cells");
        assertEquals(waiting, field.stats().waitingCells());

        // the block budget is looked at before the host is asked: a backlog costs what is written, not what waits
        world.closed = (x, z) -> false;
        field.config.maxBlocksPerStep = 5;
        field.lava.columnLoaded(0, 0);
        world.openCalls = 0;
        field.step(world, 1);
        int left = field.stats().waitingCells();
        assertTrue(left > 0 && left < waiting, "the budget let some through: " + left + " of " + waiting);
        assertEquals(waiting - left, world.openCalls, "only the cells that were written were asked about");
        field.config.maxBlocksPerStep = Integer.MAX_VALUE;
        for (int cx = -1; cx <= 8; cx++) for (int cz = -2; cz <= 2; cz++) field.lava.columnLoaded(cx, cz);
        field.step(world, 1);
        assertEquals(0, field.stats().waitingCells());
        assertEquals(0, molten(world));
        assertConserved(field, world);
    }

    @Test
    void lavaOnTheTopBlockOfTheWorldFreezesWithoutWaitingForEver() {
        // an edifice at the build limit: around the vent every floor is the highest block there is, and lava
        // on it can show and build nothing
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 318 : 319);
        assertEquals(320, world.maxY);
        LavaField field = field(world, unbounded());
        field.add(0, 0, SCALE.blocksToCubicMetres(20), BASALT);
        run(field, world, MINUTE);
        assertTrue(field.stats().cells() > 5 && field.thicknessM(1, 0) > 0, "lava stands on the top blocks: " + field.stats());
        field.freezeAll(world);
        assertEquals(0, field.stats().waitingCells(), "nothing waits for a block above the world");
        assertFalse(field.lava.taken(1, 0));
        assertEquals(0, molten(world));
        assertConserved(field, world);
    }

    @Test
    void aResidualIsAShareOfABlockForAFieldOfAnotherScale() {
        GeoScale ten = new GeoScale(10, 40, 63, 1), two = new GeoScale(2, 40, 63, 1);
        TerrainWorld world = new TerrainWorld((x, z) -> x == 0 && z == 0 ? 90 : 100); // a pit: the lava stays in it
        LavaWorld lava = new LavaWorld(new WorldReads(world));
        LavaField coarse = lava.field(1, "main", unbounded(), ten, settings(), 0, 0);
        coarse.add(0, 0, 9 * ten.columnAreaM2(), BASALT);
        coarse.step(world, 10);
        coarse.freezeAll(world);
        assertEquals(0, world.rockPlaced, "9 m of a 10 m block: no block");
        assertEquals(9, lava.residualM(0, 0), 1e-6);

        // a volcano with 2 m blocks sends a film over it: nine tenths of a block lie there, not four and a half blocks
        LavaField fine = lava.field(2, "main", unbounded(), two, settings(), 0, 0);
        fine.add(0, 0, 0.3 * two.columnAreaM2(), BASALT);
        fine.step(world, 1);
        fine.freezeAll(world);
        assertEquals(1, world.rockPlaced, "0.9 of a block and 0.3 m of a 2 m block: one block, not four");
        assertEquals(0.1, lava.residualM(0, 0), 1e-4, "and a twentieth of a block left, in the new field's metres");
        assertEquals(91, world.floorY(0, 0));
    }

    @Test
    void aSleepingFieldDoesWhatOneThatNeverSleepsDoes() {
        LavaConfig awake = unbounded();
        awake.sleep = false;
        TerrainWorld a = slope(), b = slope();
        LavaField sleeping = field(a, unbounded()), reference = field(b, awake);
        sleeping.source(0, 0, 0.3, BASALT);
        reference.source(0, 0, 0.3, BASALT);
        long sleepingUpdates = 0, referenceUpdates = 0;
        int mostAsleep = 0;
        double frozeSleeping = -1, frozeReference = -1;
        for (int t = 0; t < 48 * HOUR && (frozeSleeping < 0 || frozeReference < 0); t += 10) {
            if (t == HOUR) {
                sleeping.source(0, 0, 0, BASALT);
                reference.source(0, 0, 0, BASALT);
            }
            sleeping.step(a, 10);
            reference.step(b, 10);
            LavaField.Stats s = sleeping.stats(), r = reference.stats();
            sleepingUpdates += s.cellUpdatesLastStep();
            referenceUpdates += r.cellUpdatesLastStep();
            mostAsleep = Math.max(mostAsleep, s.sleepingCells());
            assertEquals(0, r.sleepingCells());
            if (t % (30 * MINUTE) == 0 && t > 0) {
                assertEquals(r.cells(), s.cells(), 0.05 * r.cells() + 2, "footprint after " + t + " s");
                assertEquals(r.fieldM3(), s.fieldM3(), 0.02 * r.eruptedM3(), "molten volume after " + t + " s");
                assertEquals(r.solidifiedM3(), s.solidifiedM3(), 0.02 * r.eruptedM3(), "frozen volume after " + t + " s");
                assertEquals(r.lengthM(), s.lengthM(), SCALE.metresPerBlock(), "length after " + t + " s");
            }
            if (t > HOUR && frozeSleeping < 0 && s.cells() == 0) frozeSleeping = t;
            if (t > HOUR && frozeReference < 0 && r.cells() == 0) frozeReference = t;
        }
        assertTrue(frozeSleeping >= 0 && frozeReference >= 0, "both froze");
        assertEquals(frozeReference, frozeSleeping, 0.05 * frozeReference, "freeze time (s)");
        assertTrue(mostAsleep > 20, "much of the stagnating field slept: " + mostAsleep);
        assertTrue(sleepingUpdates < 0.8 * referenceUpdates, sleepingUpdates + " updates against " + referenceUpdates);
        assertConserved(sleeping, a);
        assertConserved(reference, b);
    }
}
