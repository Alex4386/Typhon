package me.alex4386.typhon.core.lava;

import static me.alex4386.typhon.core.lava.LavaFieldTest.HOUR;
import static me.alex4386.typhon.core.lava.LavaFieldTest.MINUTE;
import static me.alex4386.typhon.core.lava.LavaFieldTest.assertConserved;
import static me.alex4386.typhon.core.lava.LavaFieldTest.unbounded;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.deposit.DepositGround;
import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Tube roofs in the lava field (products P18a to P18d): when a crust stands over headspace, when it falls in, the
 * heat the stream under it gives it, the hollow rock a drained tube leaves, and the floor a tube with headspace cuts.
 */
class LavaTubeTest {
    /** One block = 10 m: the scale the tube width of 4 m is a sub-grid width at. */
    static final GeoScale TEN = new GeoScale(10, 40, 63, 1);
    /**
     * Basalt erupted at its liquidus, without crystals. The lava tests' 1150 °C basalt holds 28 % crystals at the vent
     * (products P16, waiting on the owner) and stands metres thick on this ramp without draining; tube-fed Hawaiian
     * lava carries few crystals.
     */
    static final Magma HOT = new Magma(50, LavaRheology.liquidusC(50), 0.1, 0);
    /** The supply drops from 0.5 to 0.1 m³/s after this, and the run ends at {@link #END}. */
    static final int DROP = 12 * HOUR, END = 16 * HOUR;

    @TempDir
    Path dir;

    /** A walled channel one cell wide, falling one block every ten cells (10 %) towards +x from Y 100 at the vent. */
    static TerrainWorld ramp() {
        return new TerrainWorld((x, z) -> z == 0 && x >= 0 ? 100 - Math.floorDiv(x, 10) : 130);
    }

    /** The vent at the head of the channel: 0.5 m³/s for {@link #DROP}, then 0.1 m³/s until {@link #END}, in host steps of {@code tick} s. */
    static LavaField tube(TerrainWorld world, LavaConfig config, double tick) {
        LavaField field = LavaFieldTest.field(world, config, TEN);
        feed(field, world, tick);
        return field;
    }

    static void feed(LavaField field, HostWorld world, double tick) {
        field.source(0, 0, 0.5, HOT);
        boolean dropped = false;
        long calls = Math.round(END / tick);
        for (long i = 0; i < calls; i++) {
            if (!dropped && i * tick >= DROP) {
                field.source(0, 0, 0.1, HOT);
                dropped = true;
            }
            field.lava.advance(world, tick);
            field.step(world, tick);
        }
    }

    /** The molten cells of a field whose crust stands as a roof over headspace, along the channel. */
    static List<LavaField.Cell> roofs(LavaField field) {
        List<LavaField.Cell> roofs = new ArrayList<>();
        for (LavaField.Cell c : field.lava.columns.values()) if (c.field == field && c.rock < 0 && c.roof > 0) roofs.add(c);
        roofs.sort(Comparator.comparingInt((LavaField.Cell c) -> c.x).thenComparingInt(c -> c.z));
        return roofs;
    }

    /** The thinnest roof that spans {@code spanM} unloaded: c = ρ g L² / (2 T), where the clamped beam's stress is T. */
    static double critical(LavaConfig config, double spanM) {
        return config.densityKgPerM3 * Magma.GRAVITY * spanM * spanM / (2 * config.crustTensileStrengthPa);
    }

    @Test
    void aFlowOnASlopeKeepsARoofOverHeadspaceAfterItsSupplyDrops() {
        LavaConfig config = unbounded();
        TerrainWorld world = ramp();
        LavaField field = tube(world, config, 10);
        List<LavaField.Cell> roofs = roofs(field);
        assertFalse(roofs.isEmpty(), "a roof stands somewhere along the channel: " + field.stats());
        boolean flowing = false;
        for (LavaField.Cell c : roofs) {
            double melt = c.h - c.crust;
            String at = "at x " + c.x + ": melt " + melt + " m, roof " + c.roof + " m, crust " + c.crust + " m";
            assertTrue(melt > 0 && melt < c.roof, "headspace over melt " + at);
            assertEquals(c.roof, field.roofM(c.x, c.z));
            assertEquals(config.tubeWidthM, TubeRoof.spanM(c, TEN.metresPerBlock(), config.tubeWidthM), "a lone tube " + at);
            assertTrue(c.crust >= critical(config, config.tubeWidthM), "it spans its 4 m tube as a beam " + at);
            assertTrue(c.t > LavaRheology.solidusC(c.silica), "molten under it " + at);
            flowing |= c.shear > 0;
        }
        assertTrue(flowing, "melt moves on under a roof");
        assertConserved(field, world);

        // a crust without strength never stands: no roof, the same books
        LavaConfig weak = unbounded();
        weak.crustTensileStrengthPa = 0;
        TerrainWorld bare = ramp();
        LavaField open = tube(bare, weak, 10);
        assertTrue(roofs(open).isEmpty());
        assertConserved(open, bare);
    }

    /** A flat trough two cells wide and six long at 5 m a block, each cell holding 3 m of lava, settled. */
    static LavaField trough(TerrainWorld world, LavaConfig config) {
        LavaField field = LavaFieldTest.field(world, config, LavaFieldTest.SCALE);
        for (int x = 0; x < 6; x++) for (int z = 0; z < 2; z++) field.add(x, z, 3 * LavaFieldTest.SCALE.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, 10 * MINUTE);
        return field;
    }

    static TerrainWorld troughWorld() {
        return new TerrainWorld((x, z) -> x >= 0 && x < 6 && z >= 0 && z < 2 ? 100 : 130);
    }

    /** Gives every molten cell of the trough a roof {@code crust} thick, half a metre over its melt, awake. */
    static List<LavaField.Cell> roof(LavaField field, double crust) {
        List<LavaField.Cell> cells = new ArrayList<>();
        for (LavaField.Cell c : field.lava.columns.values()) {
            if (c.field != field || c.rock >= 0) continue;
            c.crust = crust;
            c.roof = c.h - crust + 0.5;
            field.wake(c);
            cells.add(c);
        }
        return cells;
    }

    @Test
    void aThinRoofOverAWideRunFallsInWhileAThickOneStandsAsTheBeamSays() {
        LavaConfig config = unbounded();
        double rho = config.densityKgPerM3, strength = config.crustTensileStrengthPa;
        // the closed form: σ = (ρ g c + q) L² / (2 c²)
        for (double span : new double[] {4, 10, 20}) {
            double c = critical(config, span);
            assertEquals(strength, TubeRoof.beamStressPa(c, span, 0, rho), 1e-9 * strength);
            assertTrue(TubeRoof.stands(c * 1.001, span, 0, rho, strength));
            assertFalse(TubeRoof.stands(c * 0.999, span, 0, rho, strength));
            assertEquals((rho * Magma.GRAVITY * c + 5e3) * span * span / (2 * c * c), TubeRoof.beamStressPa(c, span, 5e3, rho), 1e-9 * strength);
        }
        assertEquals(0.204, critical(config, 4), 0.001, "a 4 m tube needs a roof of about 0.2 m");
        assertEquals(1.27, critical(config, 10), 0.01, "a 10 m span about 1.3 m");

        // the trough is two cells across: its roofs span 2 × 5 m
        double wide = 2 * LavaFieldTest.SCALE.metresPerBlock(), step = LavaFieldTest.SCALE.metresPerBlock() / config.courantSpeedMPerS;
        TerrainWorld thickWorld = troughWorld();
        LavaField thick = trough(thickWorld, config);
        List<LavaField.Cell> thickCells = roof(thick, 1.1 * critical(config, wide));
        assertEquals(12, thickCells.size());
        for (LavaField.Cell c : thickCells) assertEquals(wide, TubeRoof.spanM(c, LavaFieldTest.SCALE.metresPerBlock(), config.tubeWidthM));
        thick.step(thickWorld, step);
        for (LavaField.Cell c : thickCells) assertTrue(c.rock < 0 && c.roof > 0, "a thick roof stands at x " + c.x + " z " + c.z);

        TerrainWorld thinWorld = troughWorld();
        LavaField thin = trough(thinWorld, config);
        List<LavaField.Cell> thinCells = roof(thin, 0.9 * critical(config, wide));
        double before = thin.stats().fieldM3(), hBefore = 0;
        double[] coreBefore = new double[thinCells.size()];
        for (int i = 0; i < thinCells.size(); i++) {
            hBefore += thinCells.get(i).h;
            coreBefore[i] = thinCells.get(i).t;
        }
        thin.step(thinWorld, step);
        int fell = 0;
        double hAfter = 0;
        for (int i = 0; i < thinCells.size(); i++) {
            LavaField.Cell c = thinCells.get(i);
            assertTrue(c.rock < 0);
            hAfter += c.h;
            if (c.roof == 0) {
                // a skylight: the crust went back into the melt at the solidus
                fell++;
                assertEquals(0, c.crust);
                assertTrue(c.t < coreBefore[i] && c.t > LavaRheology.solidusC(c.silica), "the crust chilled the melt: " + c.t);
            } else {
                // a neighbour across fell first: what is left spans less, and stands by the same beam
                assertTrue(TubeRoof.stands(c.crust, TubeRoof.spanM(c, LavaFieldTest.SCALE.metresPerBlock(), config.tubeWidthM), 0, rho,
                        strength));
            }
        }
        assertTrue(fell >= 6, fell + " of 12 thin roofs fell in: at least one of each pair across");
        // volume conserved through the collapse
        assertEquals(hBefore, hAfter, 1e-9 * hBefore);
        assertEquals(before, thin.stats().fieldM3(), 1e-9 * before);
        assertConserved(thin, thinWorld);
        assertConserved(thick, thickWorld);
    }

    @Test
    void tubesReplayBitForBitAndDoNotDependOnSleepOrTheHostTickPeriod() {
        TerrainWorld a = ramp(), b = ramp();
        LavaField first = tube(a, unbounded(), 10), again = tube(b, unbounded(), 10);
        assertEquals(first.stateHash(), again.stateHash(), "the same run gives the same state");

        // A field that never sleeps, or is stepped every second, is not bit-identical (nor is it without roofs): the
        // front advances in pulses over the ramp's 10 m steps, and a roof keeps the height the melt had when it stood,
        // which varies by up to a quarter between such runs. Which cells hold a roof, and how thick it grew, do not.
        LavaConfig awake = unbounded();
        awake.sleep = false;
        TerrainWorld c = ramp(), d = ramp();
        LavaField reference = tube(c, awake, 10), singly = tube(d, unbounded(), 1);
        for (LavaField other : new LavaField[] {reference, singly}) {
            String runs = describe(roofs(first)) + " against" + describe(roofs(other));
            for (int x = 0; x <= 4; x++) {
                LavaField.Cell mine = first.lava.columns.get(Keys.column(x, 0));
                LavaField.Cell theirs = other.lava.columns.get(Keys.column(x, 0));
                assertTrue(mine.roof > 0 && theirs.roof > 0, "a roof at x " + x + " in both: " + runs);
                assertEquals(mine.crust, theirs.crust, 0.02 * mine.crust, "as thick at x " + x + ": " + runs);
            }
            assertConserved(other, other == reference ? c : d);
        }
    }

    static String describe(List<LavaField.Cell> roofs) {
        StringBuilder sb = new StringBuilder();
        for (LavaField.Cell c : roofs) sb.append(String.format(" [x %d roof %.3f crust %.3f melt %.3f]", c.x, c.roof, c.crust, c.h - c.crust));
        return sb.toString();
    }

    /** What a cell keeps on disk that the roof touches, over every molten cell of the field: equal means saved and read back whole. */
    static long tubeHash(LavaField field) {
        List<LavaField.Cell> cells = new ArrayList<>();
        for (LavaField.Cell c : field.lava.columns.values()) if (c.field == field && c.rock < 0) cells.add(c);
        cells.sort(Comparator.comparingInt((LavaField.Cell c) -> c.x).thenComparingInt(c -> c.z));
        long hash = 17;
        for (LavaField.Cell c : cells) {
            for (double v : new double[] {c.x, c.z, c.base, c.h, c.t, c.crust, c.roof, c.age, c.silica, c.crystals, c.porosity})
                hash = (hash ^ Double.doubleToLongBits(v)) * 0x100000001B3L;
        }
        return hash;
    }

    @Test
    void aHalfDrainedTubeIsSavedAndReadBackWithItsHeadspace() throws IOException {
        TestWorld world = new TestWorld();
        for (int x = -4; x <= 80; x++)
            for (int z = -3; z <= 3; z++) world.fill(x, z, 40, z == 0 && x >= 0 ? 100 - Math.floorDiv(x, 10) : 130, BlockKind.ROCK);
        StoreIo io = StoreIo.inline((level, message) -> { throw new AssertionError(message); });
        com.google.gson.JsonObject saved;
        long hash;
        int roofs;
        try (WorldStore store = WorldStore.open(dir, io)) {
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            LavaField field = lava.field(7, "main", unbounded(), TEN, LavaFieldTest.settings(), 0, 0);
            feed(field, world, 10);
            roofs = roofs(field).size();
            assertTrue(roofs > 0, "a tube with headspace to save");
            hash = tubeHash(field);
            saved = field.save();
            lava.beforeSave();
            store.save();
        }
        try (WorldStore store = WorldStore.open(dir, io)) {
            LavaWorld lava = new LavaWorld(new WorldReads(world), store);
            LavaField field = lava.field(7, "main", unbounded(), TEN, LavaFieldTest.settings(), 0, 0);
            field.restore(saved);
            field.step(world, 0); // the cells are only taken up
            assertEquals(0, lava.cellsDropped + lava.orphansDropped, "the blocks still show every cell");
            assertEquals(roofs, roofs(field).size());
            assertEquals(hash, tubeHash(field), "every cell as it was, roofs and headspace included");
        }
    }

    // ---- the stream's heat (P18b) ----

    /** Heat of a cell's lava over 0 °C (J) as the field books it: the melt at its enthalpy, the crust at the solidus's. */
    static double heatJ(LavaField field, LavaField.Cell c) {
        LavaConfig config = field.config;
        double liquidus = LavaRheology.liquidusC(c.silica), solidus = LavaRheology.solidusC(c.silica);
        double enthalpy = config.specificHeatJPerKgK * c.t
                + config.latentHeatJPerKg * Math.clamp((c.t - solidus) / (liquidus - solidus), 0, 1);
        return config.densityKgPerM3 * field.scale.columnAreaM2()
                * ((c.h - c.crust) * enthalpy + c.crust * config.specificHeatJPerKgK * solidus);
    }

    /** One cooling sub-step of a cell; asserts that its heat, the ground's and what its top gave off add up as before. */
    static void coolKeepingHeat(LavaField field, LavaField.Cell c, double step) {
        double before = heatJ(field, c), ground = field.groundLossJ(), top = field.surfaceLossJ();
        field.cool(c, step);
        double after = heatJ(field, c) + field.groundLossJ() - ground + field.surfaceLossJ() - top;
        assertEquals(before, after, 1e-9 * before, "heat kept at x " + c.x + " z " + c.z);
    }

    /** Puts {@code to} in the state of {@code from}: the same lava, crust, roof, ground and flow. */
    static void copy(LavaField.Cell from, LavaField.Cell to) {
        to.h = from.h;
        to.t = from.t;
        to.crust = from.crust;
        to.roof = from.roof;
        to.silica = from.silica;
        to.crystals = from.crystals;
        to.age = from.age;
        to.groundC = from.groundC;
        to.groundSlabM = from.groundSlabM;
        to.airC = from.airC;
        to.shear = from.shear;
        to.drive = from.drive;
    }

    @Test
    void meltMovingUnderACrustGivesItHeatWhichTheMeltPays() {
        LavaConfig config = unbounded();
        TerrainWorld world = troughWorld();
        LavaField field = trough(world, config);
        List<LavaField.Cell> cells = roof(field, 0.3);
        cells.sort(Comparator.comparingInt((LavaField.Cell c) -> c.x).thenComparingInt(c -> c.z));
        double step = 0.25, solidus = LavaRheology.solidusC(cells.get(0).silica);

        // a roof over headspace and moving melt: it grows by its top's loss less the stream's heat, slower than over still melt
        LavaField.Cell moving = cells.get(0), still = cells.get(1);
        moving.shear = 0.1;
        copy(moving, still);
        still.shear = 0;
        assertTrue(TubeRoof.streamsUnder(moving, LavaFieldTest.SCALE.metresPerBlock(), config.crustTensileStrengthPa));
        assertFalse(TubeRoof.streamsUnder(still, LavaFieldTest.SCALE.metresPerBlock(), config.crustTensileStrengthPa));
        double crust = moving.crust, top = moving.roof + moving.crust, space = moving.roof - (moving.h - moving.crust);
        coolKeepingHeat(field, moving, step);
        coolKeepingHeat(field, still, step);
        assertTrue(moving.crust > crust && moving.crust < still.crust, moving.crust + " m against " + still.crust + " m over still melt");
        assertTrue(moving.t < still.t, "the stream's heat comes out of the melt");
        assertEquals(top, moving.roof + moving.crust, 1e-12, "the roof's top stays");
        assertEquals(space, moving.roof - (moving.h - moving.crust), 1e-12, "the melt freezes onto the roof: the headspace stays");

        // q = Nu k ΔT / (2 depth), ΔT the core over the solidus
        double melt = moving.h - moving.crust;
        assertEquals(config.streamNusselt * config.meltConductivityWPerMK * (moving.t - solidus) / (2 * melt),
                TubeRoof.streamWPerM2(moving.t, solidus, melt, config.streamNusselt, config.meltConductivityWPerMK), 1e-9);
        assertEquals(0, TubeRoof.streamWPerM2(solidus, solidus, melt, config.streamNusselt, config.meltConductivityWPerMK));

        // a thick roof over shallow melt: the stream gives more than the top loses, and the roof melts back from below
        LavaField.Cell thick = cells.get(2);
        thick.crust = thick.h - 0.2;
        thick.roof = 0.7;
        thick.shear = 0.1;
        crust = thick.crust;
        top = thick.roof + thick.crust;
        space = thick.roof - (thick.h - thick.crust);
        coolKeepingHeat(field, thick, step);
        assertTrue(thick.crust < crust, "it melts back: " + crust + " m to " + thick.crust + " m");
        assertEquals(top, thick.roof + thick.crust, 1e-12, "from below: its top stays");
        assertEquals(space, thick.roof - (thick.h - thick.crust), 1e-12, "and the melt rises with its underside");

        // a full tube: the crust rides on the melt but holds against the drag, and the stream gives it heat as well
        LavaField.Cell full = cells.get(3), pond = cells.get(4);
        full.roof = 0;
        full.shear = 0.1;
        full.drive = 100;
        copy(full, pond);
        pond.shear = 0;
        assertTrue(TubeRoof.streamsUnder(full, LavaFieldTest.SCALE.metresPerBlock(), config.crustTensileStrengthPa));
        coolKeepingHeat(field, full, step);
        coolKeepingHeat(field, pond, step);
        assertTrue(full.crust < pond.crust, full.crust + " m against " + pond.crust + " m");

        // a stream that gives more than the whole crust takes melts it all, and what is left warms the melt
        LavaField.Cell thin = cells.get(5);
        thin.crust = 0.001;
        thin.roof = thin.h - thin.crust + 0.5;
        thin.shear = 0.1;
        config.streamNusselt = 1e7;
        coolKeepingHeat(field, thin, step);
        config.streamNusselt = new LavaConfig().streamNusselt;
        assertEquals(0, thin.crust);
        assertEquals(0, thin.roof, "no roof left: the column is open");
        assertTrue(thin.t > solidus);
    }

    /** Ten metres a cell; the channel's floor falls 5 % a cell up to {@link #KNEE}, then two blocks a cell to {@link #SINK}. */
    static final int KNEE = 25, SINK = 35, DAY = 24 * HOUR;
    static final double SLOPE = 0.05;

    /** The floor of the benchmark channel at x, in blocks: a whole block and the share of one the ledger keeps as veneer. */
    static double channelFloor(int x) {
        return x <= KNEE ? 200 - x * SLOPE : 200 - KNEE * SLOPE - 2.0 * (x - KNEE);
    }

    /**
     * Keszthelyi's Wahaula tube in one channel: 3 m³/s of basalt at its liquidus down a walled channel one cell (10 m)
     * wide on a smooth 5 % slope, which the ledger's veneer makes of the blocks' steps. An ocean entry takes the lava
     * off at {@link #SINK} every host step. After a day the channel is roofed by hand to {@link #KNEE} with a crust
     * {@code roofM} thick on its melt, a metre of headspace under it: on a channel this fast the model's crust is
     * stirred back at the shear rate and never stands by itself, and Keszthelyi's budget is of a mature tube. The
     * crust laid on is volume the books do not know, so they are not checked here. Ten days of physical time in
     * internal steps of a second.
     */
    static LavaField wahaula(TerrainWorld world, double roofM) {
        LavaField field = LavaFieldTest.field(world, unbounded(), TEN);
        double block = TEN.metresPerBlock();
        for (int x = 1; x <= SINK; x++) {
            double floor = channelFloor(x);
            int base = (int) Math.floor(floor);
            field.lava.deposits.lavaFroze(x, 0, base, 0, (floor - base) * block, 0, block, field.lava.ambientC(x, 0), 0, -1e9, 0,
                    HOT.silicaWt(), BlockKind.BASALT, false);
        }
        field.source(0, 0, 3, HOT);
        int tick = 10;
        for (int t = 0; t < 10 * DAY; t += tick) {
            if (t == DAY) {
                for (int x = 1; x < KNEE; x++) {
                    LavaField.Cell c = field.lava.columns.get(Keys.column(x, 0));
                    double melt = c.h - c.crust;
                    c.crust = roofM;
                    c.h = melt + roofM;
                    c.roof = melt + 1;
                    field.wake(c);
                }
            }
            field.lava.advance(world, tick);
            field.step(world, tick);
            field.drain(SINK, 0);
        }
        return field;
    }

    /** The roof over the core and melt of a cell at which the stream's heat pays its top's loss: a steady roof (m). */
    static double steadyRoofM(LavaField field, LavaField.Cell c) {
        LavaConfig config = field.config;
        double solidus = LavaRheology.solidusC(c.silica);
        double stream = TubeRoof.streamWPerM2(c.t, solidus, c.h - c.crust, config.streamNusselt, config.meltConductivityWPerMK);
        double lo = 1e-3, hi = 100;
        for (int i = 0; i < 100; i++) {
            double mid = 0.5 * (lo + hi);
            if (field.surfaceLoss(c.t, mid, false, c.airC) > stream) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    @Test
    @Tag("long")
    void aTubeCoolsAsKeszthelyisWahaulaTubeAndItsRoofSettlesInsteadOfGrowingAsTheSquareRootOfTime() {
        TerrainWorld thinWorld = new TerrainWorld((x, z) -> z == 0 && x >= 0 && x <= SINK ? (int) Math.floor(channelFloor(x)) : 300);
        TerrainWorld thickWorld = new TerrainWorld((x, z) -> z == 0 && x >= 0 && x <= SINK ? (int) Math.floor(channelFloor(x)) : 300);
        LavaField thin = wahaula(thinWorld, 0.25), thick = wahaula(thickWorld, 2.5);
        // cooling along the tube from x 3 to x 20 (170 m), at least 2 cells from the open vent and from the end of the roof
        double[] perKm = new double[2];
        LavaField[] runs = {thin, thick};
        for (int i = 0; i < 2; i++) {
            LavaField.Cell from = runs[i].lava.columns.get(Keys.column(3, 0)), to = runs[i].lava.columns.get(Keys.column(20, 0));
            perKm[i] = (from.t - to.t) / (17 * TEN.metresPerBlock() / 1000);
            // Keszthelyi 1994 Table 5-2: 0.44-1.2 °C/km in the Wahaula tube, 3 m³/s on slopes of 2-10 %
            assertTrue(perKm[i] >= 0.44 && perKm[i] <= 1.2, perKm[i] + " °C/km");
        }
        assertEquals(perKm[0], perKm[1], 0.02 * perKm[0], "the core pays the stream's heat whatever the roof");
        for (int x = 3; x <= 20; x++) {
            LavaField.Cell a = thin.lava.columns.get(Keys.column(x, 0)), b = thick.lava.columns.get(Keys.column(x, 0));
            String at = "at x " + x + ": roofs " + a.crust + " and " + b.crust + " m";
            assertTrue(a.roof > 0 && b.roof > 0, "both still tubes with headspace " + at);
            assertTrue(a.crust > 0.25 && b.crust < 2.5, "the thin roof grew and the thick one melted back " + at);
            double steady = steadyRoofM(thin, a);
            // Keszthelyi 1994 Table 5-1: Wahaula roofs 1-3 m
            assertTrue(steady >= 1 && steady <= 3, "steady roof " + steady + " m " + at);
            assertTrue(a.crust < steady && b.crust > steady, "both on their way to the steady roof of " + steady + " m " + at);
        }
    }

    // ---- hollow tubes (P18c) ----

    /** The benchmark's channel ({@link #channelFloor}) as blocks, walled to Y 300. */
    static TerrainWorld channel() {
        return new TerrainWorld((x, z) -> z == 0 && x >= 0 && x <= SINK ? (int) Math.floor(channelFloor(x)) : 300);
    }

    /**
     * The benchmark's channel fed 3 m³/s of liquidus basalt for three hours, then roofed by hand to {@link #KNEE}: 0.3 m of
     * each cell's melt becomes its crust, which stands 1.5 m over the melt left (the volume stays; on a channel this
     * fast the crust never stands by itself, see {@link #wahaula}). The supply ends then. What melt still moves runs out
     * through the tube to the ocean entry at {@link #SINK}; the rest freezes under the roof. Forty days in host steps of 10 s.
     */
    static LavaField drainedChannel(TerrainWorld world, SettingsLayer settings) {
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", unbounded(), TEN, settings, 0, 0);
        double block = TEN.metresPerBlock();
        for (int x = 1; x <= SINK; x++) {
            double floor = channelFloor(x);
            int base = (int) Math.floor(floor);
            field.lava.deposits.lavaFroze(x, 0, base, 0, (floor - base) * block, 0, block, field.lava.ambientC(x, 0), 0, -1e9, 0,
                    HOT.silicaWt(), BlockKind.BASALT, false);
        }
        field.source(0, 0, 3, HOT);
        int tick = 10;
        for (int t = 0; t < 40 * DAY; t += tick) {
            if (t == 3 * HOUR) {
                for (int x = 1; x < KNEE; x++) {
                    LavaField.Cell c = field.lava.columns.get(Keys.column(x, 0));
                    double melt = c.h - 0.3;
                    c.crust = 0.3;
                    c.roof = melt + 1.5;
                    field.wake(c);
                }
                field.source(0, 0, 0, HOT);
            }
            field.lava.advance(world, tick);
            field.step(world, tick);
            field.drain(SINK, 0);
        }
        return field;
    }

    /** A layer of global settings with the passage display (D9) as given. */
    static SettingsLayer passages(boolean on, double minM) {
        SettingsLayer layer = LavaFieldTest.settings();
        assertTrue(layer.set(Settings.DISPLAY_TUBE_PASSAGES, on ? 1 : 0).applied());
        assertTrue(layer.set(Settings.DISPLAY_TUBE_PASSAGE_MIN, minM).applied());
        return layer;
    }

    @Test
    void aTubeWhoseSupplyEndsFreezesHollowWithAirInItsVoidAndRockAboveAndBelow() {
        TerrainWorld world = channel();
        LavaField field = drainedChannel(world, LavaFieldTest.settings());
        double[] tube = new double[2];
        int hollow = 0, passages = 0;
        for (int x = 1; x < KNEE; x++) {
            if (field.lava.columns.get(Keys.column(x, 0)) != null) continue; // still molten under its roof
            int base = (int) Math.floor(channelFloor(x)), top = world.surfaceY(x, 0);
            DepositGround.Column g = field.lava.deposits.stored(x, top, 0);
            String at = "at x " + x + ": " + world.kind(x, base - 1, 0) + " " + world.kind(x, base, 0) + " " + world.kind(x, base + 1, 0)
                    + (g == null ? "" : ", void " + g.voidM + " m in Y " + g.voidBaseY + ".." + g.voidTopY + " under " + g.tubeRoofM + " m");
            assertTrue(g != null && g.topY == top, "the ledger lists the rock " + at);
            if (!(g.voidM > 0)) continue; // its roof fell in first: a skylight, frozen solid
            hollow++;
            assertTrue(g.tubeRoofM > 0.3, "under the roof that grew " + at);
            assertTrue(field.lava.tube(x, 0, tube), at);
            assertEquals(g.voidM, tube[0], 1e-6);
            assertEquals(g.tubeRoofM, tube[1], 1e-6);
            if (g.voidBaseY == DepositGround.NO_Y) {
                // lower than display.tubePassageMin: kept, not drawn
                assertTrue(g.voidM <= 1 + 1e-6, at);
                assertTrue(DepositLedger.solid(world.kind(x, base, 0)), at);
                continue;
            }
            passages++;
            assertTrue(g.voidM >= 1 - 1e-6, at);
            // lower than a block, under a column whose lava showed one block: the passage is the floor block, the roof the block on it
            assertEquals(base, g.voidBaseY, at);
            assertEquals(base, g.voidTopY, at);
            assertEquals(base + 1, top, at);
            assertEquals(BlockKind.AIR, world.kind(x, base, 0), "air in the void " + at);
            BlockKind roof = world.kind(x, base + 1, 0);
            assertTrue(DepositLedger.solid(roof) && roof != BlockKind.ROCK, "lava rock over it " + at);
            assertEquals(BlockKind.ROCK, world.kind(x, base - 1, 0), "the ground under it " + at);
        }
        assertTrue(hollow >= 20 && passages >= 20, hollow + " tube cells froze hollow, " + passages + " drawn as passages");
        assertConserved(field, world);
    }

    /** A pit one cell across, its floor at Y 100, walled to Y 130. */
    static TerrainWorld pit() {
        return new TerrainWorld((x, z) -> x == 0 && z == 0 ? 100 : 130);
    }

    /** 3 m of lava settled in the pit for ten minutes; then {@code crustM} of its melt is its crust (the volume stays), and it drains back into its vent. */
    static LavaField drainedPit(TerrainWorld world, SettingsLayer settings, double crustM) {
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", unbounded(), TEN, settings, 0, 0);
        field.add(0, 0, 3 * TEN.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, 10 * MINUTE);
        LavaField.Cell c = field.lava.columns.get(Keys.column(0, 0));
        assertEquals(3, c.h, 1e-3);
        c.crust = crustM;
        assertEquals((3 - crustM) * TEN.columnAreaM2(), field.drain(0, 0), 0.1, "the melt under the crust is taken");
        LavaFieldTest.run(field, world, MINUTE);
        assertEquals(0, field.stats().cells() + field.stats().waitingCells(), "frozen and written");
        return field;
    }

    @Test
    void aPondDrainedUnderACrustThatSpansItFreezesHollowAndThePassageSettingDrawsItOrNot() {
        // on: a 2.5 m void under a 0.5 m roof, lower than a block: a passage in the floor block under a one-block roof
        TerrainWorld on = pit();
        LavaField shown = drainedPit(on, passages(true, 1), 0.5);
        assertEquals(BlockKind.ROCK, on.kind(0, 99, 0));
        assertEquals(BlockKind.AIR, on.kind(0, 100, 0));
        assertTrue(DepositLedger.solid(on.kind(0, 101, 0)) && on.kind(0, 101, 0) != BlockKind.ROCK, "lava rock roofs it: " + on.kind(0, 101, 0));
        assertEquals(BlockKind.AIR, on.kind(0, 102, 0));
        DepositGround.Column g = shown.lava.deposits.stored(0, 101, 0);
        assertEquals(101, g.topY);
        assertEquals(100, g.voidBaseY);
        assertEquals(100, g.voidTopY);
        assertEquals(2.5, g.voidM, 1e-3);
        assertEquals(0.5, g.tubeRoofM, 1e-3);
        assertEquals(g.tubeRoofM, g.thicknessM(0), 1e-6, "its layer is the roof's rock: the void is no rock");
        assertEquals(g.voidM + g.tubeRoofM - 10, g.residualM, 1e-4, "the roof's block stands ahead of the lava's top, 3 m over the floor");
        assertEquals(1, shown.stats().placedBlocks(), "one block of rock: the roof");
        assertConserved(shown, on);

        // off: nothing lower than a block is carved; the floor turns to lava rock, and the ledger keeps the void all the same
        TerrainWorld off = pit();
        LavaField hidden = drainedPit(off, passages(false, 1), 0.5);
        assertTrue(DepositLedger.solid(off.kind(0, 100, 0)) && off.kind(0, 100, 0) != BlockKind.ROCK, "" + off.kind(0, 100, 0));
        assertEquals(BlockKind.AIR, off.kind(0, 101, 0));
        DepositGround.Column h = hidden.lava.deposits.stored(0, 100, 0);
        assertEquals(100, h.topY);
        assertEquals(DepositGround.NO_Y, h.voidBaseY);
        assertEquals(g.voidM, h.voidM, 1e-9);
        assertEquals(g.tubeRoofM, h.tubeRoofM, 1e-9);
        assertEquals(0, hidden.stats().placedBlocks());
        assertConserved(hidden, off);

        // a void lower than display.tubePassageMin is not drawn either
        TerrainWorld low = pit();
        drainedPit(low, passages(true, 3), 0.5);
        assertTrue(DepositLedger.solid(low.kind(0, 100, 0)));

        // a floor a player built is never carved (G6): the roof's block stands on it, and the void is kept, not drawn
        TerrainWorld built = pit();
        built.place(0, 100, 0, BlockKind.BUILT);
        LavaField over = drainedPit(built, passages(true, 1), 0.5);
        assertEquals(BlockKind.BUILT, built.kind(0, 100, 0));
        assertTrue(DepositLedger.solid(built.kind(0, 101, 0)));
        DepositGround.Column b = over.lava.deposits.stored(0, 101, 0);
        assertEquals(DepositGround.NO_Y, b.voidBaseY);
        assertEquals(g.voidM, b.voidM, 1e-9);

        // a crust too thin to span the pond (0.2 m over a 4 m tube) sinks with the melt: a glaze on the floor, no void
        TerrainWorld glaze = pit();
        LavaField glazed = drainedPit(glaze, passages(true, 1), 0.1);
        assertTrue(DepositLedger.solid(glaze.kind(0, 100, 0)));
        assertEquals(0, glazed.lava.deposits.stored(0, 100, 0).voidM);
        assertConserved(glazed, glaze);
    }

    /** The pit at 5 m a block, its lava set to the melt, crust and roof given (m) and frozen: at the solidus, or drained to a film. */
    static TerrainWorld frozenPit(SettingsLayer settings, double meltM, double crustM, double roofM) {
        TerrainWorld world = pit();
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", unbounded(), LavaFieldTest.SCALE, settings, 0, 0);
        field.add(0, 0, 3 * LavaFieldTest.SCALE.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, 10 * MINUTE);
        LavaField.Cell c = field.lava.columns.get(Keys.column(0, 0));
        c.h = meltM + crustM;
        c.crust = crustM;
        c.roof = roofM;
        if (meltM > field.config.minFilmM) c.t = LavaRheology.solidusC(c.silica);
        field.wake(c);
        LavaFieldTest.run(field, world, MINUTE);
        assertEquals(0, field.stats().cells() + field.stats().waitingCells(), "frozen and written");
        return world;
    }

    @Test
    void aVoidOfABlockOrMoreIsDrawnTrueToScaleAndALowerOneInsideTallRock() {
        for (boolean on : new boolean[] {true, false}) {
            // 12 m of void under a 1 m roof at 5 m a block: two blocks of rock, the lower one in the void
            TerrainWorld tall = frozenPit(passages(on, 1), 0.0005, 1, 12);
            assertEquals(BlockKind.ROCK, tall.kind(0, 100, 0), "the floor stays");
            assertEquals(BlockKind.AIR, tall.kind(0, 101, 0), "true to scale, whatever the setting");
            assertTrue(DepositLedger.solid(tall.kind(0, 102, 0)), "the roof");
            assertEquals(BlockKind.AIR, tall.kind(0, 103, 0));

            // a 1.5 m void over 6 m of lava that froze at the solidus, under a 3 m roof: two blocks, the passage inside them
            TerrainWorld lined = frozenPit(passages(on, 1), 6, 3, 7.5);
            assertEquals(BlockKind.ROCK, lined.kind(0, 100, 0), "the floor stays");
            if (on) assertEquals(BlockKind.AIR, lined.kind(0, 101, 0), "the passage, under the roof's block");
            else assertTrue(DepositLedger.solid(lined.kind(0, 101, 0)), "nothing lower than a block carved");
            assertTrue(DepositLedger.solid(lined.kind(0, 102, 0)), "the roof");
            assertEquals(BlockKind.AIR, lined.kind(0, 103, 0));
        }
    }

    // ---- downcutting and inflation (P18d) ----

    /**
     * The benchmark's channel ({@link #channelFloor}) fed 3 m³/s of liquidus basalt that goes on, its tube cutting at
     * {@code rate} (m/s). At three hours the cells from {@code from} to {@code to} are roofed by hand as in {@link
     * #drainedChannel}: 0.3 m of melt becomes their crust, 1.5 m over the melt left, and their floors then (m, over Y 0)
     * go into {@code ground} by x. The run ends {@code hours} later.
     */
    static LavaField cuttingChannel(TerrainWorld world, double rate, int from, int to, int hours, double[] ground) {
        LavaConfig config = unbounded();
        config.tubeDowncutMPerS = rate;
        return cuttingChannel(world, LavaTubeTest::channelFloor, config, from, to, hours, ground);
    }

    /**
     * {@link #cuttingChannel} on a channel whose floor (in blocks) is {@code floor} by x, with {@code config}. A cell whose
     * melt is under a metre is roofed with a third of it.
     */
    static LavaField cuttingChannel(TerrainWorld world, java.util.function.IntToDoubleFunction floor, LavaConfig config, int from,
            int to, int hours, double[] ground) {
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", config, TEN, LavaFieldTest.settings(), 0, 0);
        double block = TEN.metresPerBlock();
        for (int x = 1; x <= SINK; x++) {
            double y = floor.applyAsDouble(x);
            int base = (int) Math.floor(y);
            field.lava.deposits.lavaFroze(x, 0, base, 0, (y - base) * block, 0, block, field.lava.ambientC(x, 0), 0, -1e9, 0,
                    HOT.silicaWt(), BlockKind.BASALT, false);
        }
        field.source(0, 0, 3, HOT);
        int tick = 10;
        for (int t = 0; t < (3 + hours) * HOUR; t += tick) {
            if (t == 3 * HOUR) {
                for (int x = from; x <= to; x++) {
                    LavaField.Cell c = field.lava.columns.get(Keys.column(x, 0));
                    double crust = Math.min(0.3, (c.h - c.crust) / 3), melt = c.h - crust;
                    c.crust = crust;
                    c.roof = melt + 1.5;
                    ground[x] = c.base * TEN.metresPerBlock() + c.veneer;
                    field.wake(c);
                }
            }
            field.lava.advance(world, tick);
            field.step(world, tick);
            field.drain(SINK, 0);
        }
        return field;
    }

    /** How far a cell's floor is below where it was ({@code ground} by x, m). */
    static double cutM(LavaField.Cell c, double[] ground) {
        return ground[c.x] - (c.base * TEN.metresPerBlock() + c.veneer);
    }

    @Test
    void aTubeWithHeadspaceCutsItsFloorAtItsRateAndAFlatFullTubeInflatesWithoutCutting() {
        assertEquals(0.1 / 86400, new LavaConfig().tubeDowncutMPerS, 1e-18, "10 cm/day (Kauahikaua et al. 1998)");
        // 0.5 m an hour instead of 10 cm a day, so that two hours show it; the 4 m tube cuts 0.4 of its 10 m cell's floor
        double rate = 0.5 / HOUR, share = new LavaConfig().tubeWidthM / TEN.metresPerBlock(), twoHours = rate * share * 2 * HOUR;
        TerrainWorld world = channel();
        double[] ground = new double[SINK + 1];
        LavaField field = cuttingChannel(world, rate, 1, KNEE - 1, 2, ground);
        double cut = 0;
        int tubes = 0;
        for (int x = 1; x < KNEE; x++) {
            LavaField.Cell c = field.lava.columns.get(Keys.column(x, 0));
            String at = "at x " + x + ": cut " + cutM(c, ground) + " m, roof " + c.roof + " m over " + (c.h - c.crust) + " m of melt";
            assertTrue(c.rock < 0, "molten " + at);
            cut += cutM(c, ground);
            if (!(c.roof > 0)) continue; // its roof fell in or the tube filled: it cut only while it had headspace
            tubes++;
            // it cuts while its melt runs: at most the rate over the two hours; near the vent, where the melt runs on
            // without a pause, the rate over the two hours (farther down the stream comes in pulses)
            assertTrue(cutM(c, ground) > 0 && cutM(c, ground) <= twoHours + 1e-4, "the floor dropped by the rate " + at);
            if (x <= 5) assertEquals(twoHours, cutM(c, ground), 0.01 * twoHours, "the rate " + at);
        }
        assertTrue(tubes >= 20, tubes + " tubes with headspace");
        // the last runs out onto the open channel, which does not cut: no deeper than that bed (its base level)
        LavaField.Cell last = field.lava.columns.get(Keys.column(KNEE - 1, 0)), open = field.lava.columns.get(Keys.column(KNEE, 0));
        assertTrue(cutM(last, ground) <= ground[KNEE - 1] - (open.base * TEN.metresPerBlock() + open.veneer) + 1e-9,
                "the tube's end cut " + cutM(last, ground) + " m");
        assertEquals(cut * TEN.columnAreaM2(), field.stats().erodedM3(), 1e-6 * field.stats().erodedM3(), "the cut rock joined the melt");
        assertConserved(field, world);

        // the same run again is the same, bit for bit
        TerrainWorld again = channel();
        assertEquals(field.stateHash(), cuttingChannel(again, rate, 1, KNEE - 1, 2, new double[SINK + 1]).stateHash());

        // A flat trough fed by its vent under a crust that holds: the tube stays full, inflates and cuts nothing.
        LavaConfig config = unbounded();
        config.tubeDowncutMPerS = rate;
        TerrainWorld flat = troughWorld();
        LavaField full = LavaFieldTest.field(flat, config, LavaFieldTest.SCALE);
        full.source(0, 0, 0.5, HOT);
        LavaFieldTest.run(full, flat, 30 * MINUTE);
        full.source(0, 0, 0.1, HOT);
        List<LavaField.Cell> cells = new ArrayList<>();
        for (LavaField.Cell c : full.lava.columns.values()) if (c.field == full && c.rock < 0) cells.add(c);
        assertEquals(12, cells.size(), "the trough is covered");
        double[] before = new double[cells.size()];
        for (int i = 0; i < cells.size(); i++) {
            LavaField.Cell c = cells.get(i);
            c.crust = Math.min(0.5, c.h / 2); // riding on the melt; it spans a 4 m tube as a beam over 0.2 m
            before[i] = c.base * LavaFieldTest.SCALE.metresPerBlock() + c.topM();
            full.wake(c);
        }
        LavaFieldTest.run(full, flat, 2 * HOUR);
        for (int i = 0; i < cells.size(); i++) {
            LavaField.Cell c = cells.get(i);
            String at = "at x " + c.x + " z " + c.z + ": top " + before[i] + " to " + (c.base * LavaFieldTest.SCALE.metresPerBlock() + c.topM())
                    + " m, roof " + c.roof + ", melt " + (c.h - c.crust);
            assertTrue(c.rock < 0, "molten " + at);
            // a flat bed is its own base level: at most a frozen film on it is taken up, never the rock under it
            assertTrue(c.veneer >= -1e-9, "its floor is not cut " + at + ", veneer " + c.veneer + " m");
            assertTrue(c.base * LavaFieldTest.SCALE.metresPerBlock() + c.topM() > before[i] + 0.1, "it inflated " + at);
        }
        assertTrue(full.stats().erodedM3() < 1e-3 * 12 * LavaFieldTest.SCALE.columnAreaM2(), "a flat tube cuts nothing: "
                + full.stats().erodedM3() + " m³ of films");
        assertConserved(full, flat);
    }

    /**
     * The benchmark's channel to x 24, then a flat basin three blocks lower to the ocean entry at {@link #SINK}: a tube that
     * ends at x 24 runs out over a cliff into the lava ponded in the basin.
     */
    static double cliffFloor(int x) {
        return x < KNEE ? channelFloor(x) : channelFloor(KNEE - 1) - 3;
    }

    static TerrainWorld cliff() {
        return new TerrainWorld((x, z) -> z == 0 && x >= 0 && x <= SINK ? (int) Math.floor(cliffFloor(x)) : 300);
    }

    @Test
    void aTubeThatCutsThroughItsFloorBlockMovesDownOntoTheBlockUnderIt() {
        // a tube at the lip of a cliff, over 8 m of veneer on its floor block, cutting while its melt runs, for four hours:
        // down through blocks, to the floor of the basin it runs out into. Its melt at the lip is thin, so the tube is a
        // metre wide and a roof a third of the melt spans it; its floor drops 100 m an hour, the cell's 10 m an hour.
        double rate = 100.0 / HOUR, block = TEN.metresPerBlock();
        LavaConfig config = unbounded();
        config.tubeDowncutMPerS = rate;
        config.tubeWidthM = 1;
        TerrainWorld world = cliff();
        int x = KNEE - 1;
        double[] ground = new double[SINK + 1];
        LavaField field = cuttingChannel(world, LavaTubeTest::cliffFloor, config, x, x, 4, ground);
        assertEquals(198.8 * block, ground[x], 1e-3, "on the veneer, under a film at most");
        LavaField.Cell c = field.lava.columns.get(Keys.column(x, 0));
        String at = "base " + c.base + ", veneer " + c.veneer + " m, roof " + c.roof + " m, shown " + c.shown + ":";
        for (int y = c.base - 1; y <= 200; y++) at += " " + y + " " + world.kind(x, y, 0);
        assertTrue(c.rock < 0 && c.roof > 0, "still a tube " + at);
        assertTrue(c.base < 198, "it moved down through its floor block " + at);
        assertTrue(c.veneer > -block && c.veneer <= 0, "what it cut into the block it stands on is its veneer " + at);
        assertTrue(cutM(c, ground) <= rate / 10 * 4 * HOUR + 1e-4, "cut " + cutM(c, ground) + " m " + at);
        double basin = cliffFloor(KNEE) * block;
        assertTrue(c.base * block + c.veneer >= basin - 1e-6, "no deeper than the basin it runs out into " + at);
        // the column: the ground under it, its lava from the lowest block it cut up, air over it
        assertEquals(BlockKind.ROCK, world.kind(x, c.base, 0), at);
        assertTrue(c.base + c.shown >= 198, at);
        for (int y = c.base + 1; y <= c.base + c.shown; y++) {
            BlockKind kind = world.kind(x, y, 0);
            assertTrue(kind == BlockKind.LAVA || kind == BlockKind.MOLTEN_CRUST, "lava in block " + y + " " + at);
            assertTrue(field.holds(x, y, 0), "the field's lava in block " + y + " " + at);
        }
        assertEquals(BlockKind.AIR, world.kind(x, c.base + c.shown + 1, 0), at);
        assertEquals(198 - c.base, world.converted, "each floor block it cut through was turned to lava");
        assertEquals(field.stats().erodedM3(), cutM(c, ground) * TEN.columnAreaM2(), 1e-6 * field.stats().erodedM3());
        assertConserved(field, world);

        // a floor a player built is never cut through (G6): the cut stops at it
        TerrainWorld built = cliff();
        built.place(x, 198, 0, BlockKind.BUILT);
        LavaField over = cuttingChannel(built, LavaTubeTest::cliffFloor, config, x, x, 4, ground);
        LavaField.Cell b = over.lava.columns.get(Keys.column(x, 0));
        assertEquals(198, b.base);
        assertEquals(-block, b.veneer, 1e-6, "cut through the veneer and down to the bottom of the block, no further");
        assertEquals(BlockKind.BUILT, built.kind(x, 198, 0));
        assertConserved(over, built);
    }

    // ---- roofs of booked voids under later loads (P18e) ----

    /**
     * The drained pit of {@link #drainedPit} (its void drawn as a passage in the floor block at 100 under the roof's block at
     * 101), and then 3 m of new lava poured into it for ten minutes.
     */
    static LavaField pouredPit(TerrainWorld world, double crustM) {
        LavaField field = drainedPit(world, passages(true, 1), crustM);
        field.add(0, 0, 3 * TEN.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, 10 * MINUTE);
        return field;
    }

    /** The deposit ledger's owed blocks written through a writer of its own: rubble is no lava rock of the field's books. */
    static void writeDeposits(LavaField field, TerrainWorld world) {
        DepositLedger ledger = field.lava.deposits;
        me.alex4386.typhon.core.engine.BlockWriter writer = new me.alex4386.typhon.core.engine.BlockWriter();
        ledger.writer = writer;
        writer.receipt(me.alex4386.typhon.core.engine.BlockWriter.DEPOSIT, ledger::receipt);
        writer.newTick(100);
        ledger.drain(me.alex4386.typhon.core.job.StepBudget.unlimited());
        writer.flushAll(world);
    }

    @Test
    void lavaOverAThinTubeRoofBreaksItIntoRubbleAndTakesTheRoomWhileAThickRoofCarriesIt() {
        // a 0.5 m roof over a 4 m tube carries 18.5 kPa: 0.7 m of lava. 3 m breaks it.
        TerrainWorld thin = pit();
        LavaField broke = pouredPit(thin, 0.5);
        DepositLedger ledger = broke.lava.deposits;
        DepositGround.Column g = ledger.stored(0, 101, 0);
        assertEquals(101, g.topY);
        assertEquals(1, ledger.roofsFallen);
        assertFalse(g.roofedVoid());
        assertEquals(0, g.voidM);
        assertEquals(BlockKind.DEBRIS, g.kind(0));
        assertEquals(0.5, ledger.fallenRoofM, 1e-3);
        assertEquals(ledger.fallenRoofM, g.thicknessM(0), 1e-6, "the rubble is the roof's rock");
        assertEquals(0.5 + 2.5 - 10 - 2.5, g.residualM, 1e-3, "the roof's block stands ahead of the rock by the void as well now");
        LavaField.Cell c = broke.lava.columns.get(Keys.column(0, 0));
        assertTrue(c != null && c.rock < 0, "still molten");
        assertEquals(101, c.base);
        assertEquals(-2.5, c.veneer, 1e-3, "the lava's floor dropped by the void's height");
        assertEquals(3, c.h, 1e-3, "its volume the same");
        assertConserved(broke, thin);
        writeDeposits(broke, thin);
        assertEquals(BlockKind.DEBRIS, thin.kind(0, 100, 0), "the rubble fills the passage");
        assertTrue(DepositLedger.solid(thin.kind(0, 101, 0)), "the roof's block stays under the lava");

        // a 1.5 m roof over a 1.5 m void carries 243 kPa: the 3 m of lava stand on it
        TerrainWorld thick = pit();
        LavaField held = pouredPit(thick, 1.5);
        DepositGround.Column h = held.lava.deposits.stored(0, 101, 0);
        assertTrue(h.roofedVoid());
        assertEquals(1.5, h.voidM, 1e-3);
        assertEquals(0, held.lava.deposits.roofsFallen);
        LavaField.Cell d = held.lava.columns.get(Keys.column(0, 0));
        assertEquals(0, d.veneer, 1e-9);
        assertConserved(held, thick);
        writeDeposits(held, thick);
        assertEquals(BlockKind.AIR, thick.kind(0, 100, 0), "the passage stays");
    }

    @Test
    void lavaOverATallVoidLoadsItsRoofAsRockAndTheColumnComesDownByTheVoid() {
        // at 5 m a block a 12 m void, drawn as one block under the roof's, under a 1 m roof that carries 99.5 kPa: 3.9 m of
        // lava (the melt is set by hand, as in frozenPit, so the field's volume books do not hold here). The 6 m poured on it would leave the roof's block shown more than a block ahead of the rock: the molten lava
        // does not take the room, the roof is checked again when the lava's rock is booked on it, and falls in then
        TerrainWorld world = pit();
        LavaField field = new LavaWorld(new WorldReads(world)).field(1, "main", unbounded(), LavaFieldTest.SCALE, passages(true, 1), 0, 0);
        field.add(0, 0, 3 * LavaFieldTest.SCALE.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, 10 * MINUTE);
        LavaField.Cell c = field.lava.columns.get(Keys.column(0, 0));
        c.h = 1.0005;
        c.crust = 1;
        c.roof = 12;
        field.wake(c);
        LavaFieldTest.run(field, world, MINUTE);
        DepositLedger ledger = field.lava.deposits;
        DepositGround.Column g = ledger.stored(0, 102, 0);
        assertTrue(g.roofedVoid());
        assertEquals(101, g.voidBaseY);
        assertEquals(101, g.voidTopY);
        double residual = g.residualM;

        field.add(0, 0, 6 * LavaFieldTest.SCALE.columnAreaM2(), HOT);
        LavaFieldTest.run(field, world, MINUTE);
        LavaField.Cell lava = field.lava.columns.get(Keys.column(0, 0));
        assertTrue(lava.rock < 0 && lava.h > 3.9, "molten, past the roof's load: " + lava.h);
        assertEquals(0, ledger.roofsFallen, "the room is not the molten lava's");
        assertEquals(residual, lava.veneer, 1e-6, "it stands on the rock over the void");
        field.freezeAll(world);
        LavaFieldTest.run(field, world, MINUTE);
        assertEquals(1, ledger.roofsFallen, "the rock booked on it breaks it");
        // the lava's rock: one block (103) and 4 m on the 3 m it stood on; the column comes down by the 12 m void
        DepositGround.Column after = ledger.stored(0, 103, 0);
        assertEquals(103, after.topY, "its blocks are owed: no writer");
        assertEquals(102, after.fallTo);
        assertEquals(101, after.debrisLo);
        assertEquals(101, after.debrisHi);
        assertEquals(BlockKind.DEBRIS, after.kind(1));
        assertEquals(ledger.fallenRoofM, after.thicknessM(1), 1e-5, "the rubble is the roof");

        writeDeposits(field, world);
        assertEquals(BlockKind.ROCK, world.kind(0, 100, 0));
        assertEquals(BlockKind.DEBRIS, world.kind(0, 101, 0));
        assertTrue(DepositLedger.solid(world.kind(0, 102, 0)), "the rock over the rubble: " + world.kind(0, 102, 0));
        assertEquals(BlockKind.AIR, world.kind(0, 103, 0));
        assertEquals(102, after.topY, "the column came down a block");
        assertEquals(103 * 5 + residual + 6 - 5 - 12, 102 * 5 + after.residualM, 1e-3, "by the void's height");
    }
}
