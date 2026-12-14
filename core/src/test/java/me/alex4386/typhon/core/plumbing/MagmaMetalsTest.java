package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The metals tracer: kept in volcano.json and magma.cells, and carried by mixing alone (step 8 of the palette note). */
class MagmaMetalsTest {
    private static final Magma.Metals RICH = new Magma.Metals(12, 9, 300, 600, 150, 4, 10, 0.05, 0.1, 1.5);
    private static final Magma.Metals POOR = new Magma.Metals(6, 2, 20, 30, 40, 0.5, 0.2, 0.2, 0.01, -0.5);

    @Test
    void metalsSurviveTheJson() throws IOException {
        Magma m = new Magma(55, 1100, 2, 0.1, 0.05, 0.2, RICH);
        assertEquals(m, Plumbing.magma(Plumbing.magma(m)));
    }

    @Test
    void aMagmaWithoutMetalsCarriesMorb() {
        assertEquals(Magma.Metals.BASALT, new Magma(50, 1200, 0.5, 0).metals());
        assertEquals(RICH, new Magma(50, 1200, 0.5, 0, 0, 0, RICH).withTemperature(900, 0.4).metals());
    }

    @Test
    void cellsMixMetalsByVolume() {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        double cell = rig.domain.grid.volumeM3(y);
        cells.intrude(0, y, 0, 0.25 * cell, new Magma(50, 1200, 0.5, 0, 0, 0, RICH), y);
        cells.intrude(0, y, 0, 0.5 * cell, new Magma(60, 1100, 2, 0, 0, 0, POOR), y);
        MagmaCells.Section sec = cells.sectionAt(0, y, 0);
        int i = sec.domain.grid.cell(0, y, 0);
        Magma.Metals mixed = sec.metals(i, Magma.Metals.BASALT);
        assertEquals((12 * 0.25 + 6 * 0.5) / 0.75, mixed.feoWt(), 1e-5);
        assertEquals((300 * 0.25 + 20 * 0.5) / 0.75, mixed.niPpm(), 1e-3);
        assertEquals((600 * 0.25 + 30 * 0.5) / 0.75, mixed.crPpm(), 1e-3);
        assertEquals((150 * 0.25 + 40 * 0.5) / 0.75, mixed.cuPpm(), 1e-3);
        assertEquals((4 * 0.25 + 0.5 * 0.5) / 0.75, mixed.auPpb(), 1e-5);
        assertEquals(Magma.Metals.BASALT.mgoWt(), mixed.mgoWt(), "MgO is the body's, not the cell's");
    }

    @Test
    void blendingMixesEveryMetal() {
        Magma a = new Magma(50, 1200, 0.5, 0.1, 0.1, 0, RICH), b = new Magma(60, 1000, 2, 0.1, 0.1, 0, POOR);
        Magma.Metals m = Reservoir.blend(a, 3, b, 1).metals();
        assertEquals(0.75 * 9 + 0.25 * 2, m.mgoWt(), 1e-9);
        assertEquals(0.75 * 10 + 0.25 * 0.2, m.pgePpb(), 1e-9);
        assertEquals(0.75 * 0.05 + 0.25 * 0.2, m.clWt(), 1e-9);
        assertEquals(0.75 * 0.1 + 0.25 * 0.01, m.fWt(), 1e-9, "F mixes by volume like Cl: its mass is kept");
        assertEquals(0.75 * 1.5 + 0.25 * -0.5, m.fo2Dfmq(), 1e-9);
    }

    @Test
    void theRegionLayerKeepsTheCellMetals() throws IOException {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        cells.intrude(0, y, 0, 0.6 * rig.domain.grid.volumeM3(y), new Magma(50, 1200, 0.5, 0, 0, 0, RICH), y);
        MagmaCells.Section sec = cells.sectionAt(0, y, 0);
        // a frozen sheet's record: its silica, grain and the axis of its columns
        sec.sheetSilica = new float[4096];
        sec.sheetGrain = new byte[4096];
        sec.sheetAxis = new byte[4096];
        sec.sheetSilica[7] = 52;
        sec.sheetGrain[7] = 1;
        sec.sheetAxis[7] = me.alex4386.typhon.core.platform.HostWorld.AXIS_Z;
        MagmaLayer layer = new MagmaLayer(rig.domains);
        MagmaLayer.Region region = layer.empty(0);
        region.sections.put(0, sec);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        layer.write(region, new DataOutputStream(bytes));
        MagmaLayer.Region back = layer.read(0, new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        MagmaCells.Section read = back.sections.get(0);
        assertNotNull(read);
        int i = sec.domain.grid.cell(0, y, 0);
        assertEquals(sec.metals(i, Magma.Metals.BASALT), read.metals(i, Magma.Metals.BASALT));
        assertEquals(RICH.fWt(), read.metals(i, RICH).fWt(), "F is the body's: the cells keep what they are given");
        assertEquals(me.alex4386.typhon.core.platform.HostWorld.AXIS_Z, read.sheetAxis[7]);
        assertEquals(52f, read.sheetSilica[7]);
    }

    /** A save's snapshot writes what write would have written when it was taken, whatever the section does after. */
    @Test
    void theSnapshotOfASaveWritesWhatTheSectionHeldWhenItWasTaken() throws IOException {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        cells.intrude(0, y, 0, 0.6 * rig.domain.grid.volumeM3(y), new Magma(50, 1200, 0.5, 0, 0, 0, RICH), y);
        MagmaCells.Section sec = cells.sectionAt(0, y, 0);
        sec.ore = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
        OreCell ore = new OreCell();
        ore.sulfide.massKg = 2e6;
        sec.ore.put(3, ore);
        MagmaLayer layer = new MagmaLayer(rig.domains);
        MagmaLayer.Region region = layer.empty(0);
        region.sections.put(0, sec);
        ByteArrayOutputStream direct = new ByteArrayOutputStream();
        layer.write(region, new DataOutputStream(direct));
        me.alex4386.typhon.core.store.RegionLayer.Payload payload = layer.snapshot(region);
        // the world goes on after the snapshot: the save does not see it
        int i = sec.domain.grid.cell(0, y, 0);
        sec.m[i] = 0.1f;
        sec.silica[i] = 70;
        ore.sulfide.massKg = 9e9;
        ByteArrayOutputStream later = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(later);
        payload.write(out);
        out.flush();
        org.junit.jupiter.api.Assertions.assertArrayEquals(direct.toByteArray(), later.toByteArray());
    }

    /** ore.cells goes with its section: what is planned, written and booked comes back, and only the unwritten share would remelt. */
    @Test
    void theRegionLayerKeepsTheBookedOre() throws IOException {
        PlumbingRig rig = new PlumbingRig().crust(-1500);
        MagmaCells cells = rig.world.cells;
        int y = -20;
        cells.intrude(0, y, 0, 0.6 * rig.domain.grid.volumeM3(y), new Magma(50, 1200, 0.5, 0, 0, 0, RICH), y);
        MagmaCells.Section sec = cells.sectionAt(0, y, 0);
        int i = sec.domain.grid.cell(0, y, 0);
        OreCell cell = new OreCell();
        cell.planned[me.alex4386.typhon.core.express.OreTable.Mineral.SULFIDE.ordinal()] = 4;
        cell.written[me.alex4386.typhon.core.express.OreTable.Mineral.SULFIDE.ordinal()] = 1;
        cell.queued[me.alex4386.typhon.core.express.OreTable.Mineral.SULFIDE.ordinal()] = 2;
        cell.sulfide.massKg = 3e7;
        cell.sulfide.niKg = 1e6;
        cell.oxide.crKg = 5e3;
        cell.sulfide.fKg = 7;
        sec.ore = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
        sec.ore.put(i, cell);
        MagmaLayer layer = new MagmaLayer(rig.domains);
        MagmaLayer.Region region = layer.empty(0);
        region.sections.put(0, sec);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        layer.write(region, new DataOutputStream(bytes));
        OreCell read = layer.read(0, new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))).sections.get(0).ore.get(i);
        assertNotNull(read);
        assertEquals(4, read.planned[me.alex4386.typhon.core.express.OreTable.Mineral.SULFIDE.ordinal()]);
        assertEquals(3, read.pending(), "what was queued and not confirmed is planned again");
        assertEquals(cell.sulfide.toJson(), read.sulfide.toJson());
        assertEquals(5e3, read.oxide.crKg);
        assertEquals(0.75, read.unwrittenShare(true), 1e-12);
        assertEquals(1, read.unwrittenShare(false), "no oxide block: all of it is unwritten");
    }

    /** A recharge of different magma: the pool mixes to the volume-weighted mean, its cells take it, and no metal is made or lost. */
    @Test
    void aRechargeMixesIntoThePoolAndItsCells() {
        PlumbingRig rig = new PlumbingRig().crust(-1500).observe(40).dynamics(0, 1e10);
        rig.plumbing.intrude(Plumbing.Intrusion.SILL, 1.5e7, 300);
        for (int i = 0; i < 400 && rig.plumbing.reservoirs().isEmpty(); i++) rig.tick(60);
        Reservoir r = rig.plumbing.reservoirs().get(0);
        rig.run(3, 60);
        double volume = r.volumeM3, cu = r.magma.metals().cuPpm();
        assertEquals(rig.plumbing.site().supply.metals().cuPpm(), cu, 1e-3, "the body has the metals of the supply it came from");
        Magma in = r.magma.withMetals(POOR);
        double added = 0.25 * volume;
        rig.world.finder.recharge(r, added, in);
        rig.run(3, 60);
        r = rig.plumbing.reservoirs().get(0);
        double expected = (cu * volume + POOR.cuPpm() * added) / (volume + added);
        assertEquals(expected, r.magma.metals().cuPpm(), 0.02 * expected, "volume-weighted Cu");
        assertTrue(r.magma.metals().mgoWt() < rig.plumbing.site().supply.metals().mgoWt(), "MgO mixed too");
        // the cells of the pool carry the pool's metals
        double sum = 0, held = 0;
        int[] at = new int[3];
        for (int c = 0; c < r.cells(); c++) {
            ReservoirFinder.position(r, c, at);
            MagmaCells.Section sec = r.sections[c];
            double v = sec.m[r.cells[c]] * sec.domain.grid.volumeM3(at[1]);
            sum += v * sec.cu[r.cells[c]];
            held += v;
        }
        assertEquals(r.magma.metals().cuPpm(), sum / held, 1e-3 * expected);
    }
}
