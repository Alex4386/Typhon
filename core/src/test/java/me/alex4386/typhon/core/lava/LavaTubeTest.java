package me.alex4386.typhon.core.lava;

import static me.alex4386.typhon.core.lava.LavaFieldTest.HOUR;
import static me.alex4386.typhon.core.lava.LavaFieldTest.MINUTE;
import static me.alex4386.typhon.core.lava.LavaFieldTest.assertConserved;
import static me.alex4386.typhon.core.lava.LavaFieldTest.unbounded;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Keys;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.store.WorldStore;
import me.alex4386.typhon.core.testing.TerrainWorld;
import me.alex4386.typhon.core.testing.TestWorld;
import me.alex4386.typhon.core.world.WorldReads;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Tube roofs in the lava field (products P18a): when a crust stands over headspace, and when it falls in. */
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
}
