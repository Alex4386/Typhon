package me.alex4386.typhon.core.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.field.RockTable;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

class PaletteTest {
    /** A missing RockTable row gives density, conductivity and permeability 0: the static switch has no default. */
    @Test
    void everyKindThatIsRockHasARow() {
        for (BlockKind kind : BlockKind.values()) {
            if (RockTable.isVoid(kind)) continue;
            assertTrue(RockTable.density(kind) > 0, kind + " has no density");
            assertTrue(RockTable.conductivity(kind) > 0, kind + " has no conductivity");
            assertTrue(RockTable.specificHeat(kind) > 0, kind + " has no specific heat");
        }
    }

    @Test
    void entriesAreNamespacedAndUnique() {
        Set<String> seen = new HashSet<>();
        for (Palette.Entry e : Palette.entries()) {
            assertTrue(e.vanillaId().startsWith("minecraft:"), e.toString());
            assertTrue(e.modId() == null || e.modId().startsWith("typhon:"), e.toString());
            assertTrue(seen.add(e.kind() + "/" + e.silica()), "two entries for " + e.kind() + " " + e.silica());
        }
    }

    /** Every kind a host places by kind alone has an entry, and the read map gives each id one kind. */
    @Test
    void placedKindsReadBackAsAKind() {
        for (Palette.Entry e : Palette.entries()) {
            String id = Palette.placed(e.kind());
            if (id == null) continue;
            assertEquals(e.vanillaId(), id, e.toString());
            assertNotNull(Palette.natural(id), id + " reads back as nothing");
        }
    }

    /** Native Fabric never places a stand-in: each has a mod block. */
    @Test
    void everyStandInHasAModBlock() {
        for (Palette.Entry e : Palette.entries()) assertTrue(!e.standIn() || e.modId() != null, e + " is a stand-in without a mod block");
    }

    /** Each id reads back as what it is in a world nobody built on. */
    @Test
    void idsReadAsTheirNaturalKind() {
        assertEquals(BlockKind.GRANITE, Palette.natural("minecraft:granite"));
        assertEquals(BlockKind.TUFF, Palette.natural("minecraft:tuff"));
        assertEquals(BlockKind.BASALT, Palette.natural("minecraft:smooth_basalt"));
        assertTrue(Palette.entry(BlockKind.RHYOLITE, Palette.SilicaClass.NONE).standIn());
        assertTrue(Palette.entry(BlockKind.HYALOCLASTITE, Palette.SilicaClass.MAFIC).standIn());
        assertTrue(!Palette.entry(BlockKind.TUFF, Palette.SilicaClass.FELSIC).standIn());
    }

    /** ASH, TUFF, HYALOCLASTITE and OBSIDIAN have one entry per silica class; loose ash's block follows its class. */
    @Test
    void classedKindsHaveAnEntryPerClass() {
        for (BlockKind kind : new BlockKind[] {BlockKind.ASH, BlockKind.TUFF, BlockKind.HYALOCLASTITE, BlockKind.OBSIDIAN}) {
            for (Palette.SilicaClass c : new Palette.SilicaClass[] {Palette.SilicaClass.MAFIC, Palette.SilicaClass.INTERMEDIATE, Palette.SilicaClass.FELSIC}) {
                assertEquals(c, Palette.entry(kind, c).silica(), kind + " " + c);
            }
        }
        assertEquals("minecraft:black_concrete_powder", Palette.entry(BlockKind.ASH, Palette.SilicaClass.of(50)).vanillaId());
        assertEquals("minecraft:light_gray_concrete_powder", Palette.entry(BlockKind.ASH, Palette.SilicaClass.of(72)).vanillaId());
        assertNull(Palette.placed(BlockKind.ASH), "the class picks ash's block, not the kind");
        assertEquals("minecraft:tuff", Palette.placed(BlockKind.HYALOCLASTITE));
        assertEquals(Palette.entry(BlockKind.BASALT, Palette.SilicaClass.NONE), Palette.entry(BlockKind.BASALT, Palette.SilicaClass.FELSIC));
    }

    /**
     * Each mod block shows one kind, and is written back as one vanilla block. Ash, whose mod block
     * keeps no class, goes back as the intermediate class.
     */
    @Test
    void eachModBlockHasOneKindAndOneWayBack() {
        for (var e : Palette.modBlocks().entrySet()) {
            assertEquals(1, e.getValue().stream().map(Palette.Entry::kind).distinct().count(), e.getKey() + " shows one kind");
            assertEquals(e.getKey(), Palette.vanillaOf(e.getKey()).modId());
            assertTrue(e.getKey().startsWith("typhon:"), e.getKey());
        }
        assertEquals("typhon:dacite", Palette.modPlaced(BlockKind.DACITE));
        assertEquals("typhon:hyaloclastite", Palette.modPlaced(BlockKind.HYALOCLASTITE), "one block for every class");
        assertNull(Palette.modPlaced(BlockKind.BASALT), "vanilla's basalt is honest: no mod block");
        assertEquals("minecraft:gray_concrete_powder", Palette.vanillaOf("typhon:ash").vanillaId());
        assertEquals("minecraft:tuff", Palette.vanillaOf("typhon:hyaloclastite").vanillaId());
        assertNull(Palette.vanillaOf("typhon:no_such_block"));
    }

    /**
     * The deposits' kinds (products G3): each a stand-in with a mod block, falling back mildly. Pumice
     * is white powder, read back without its entry as ash; debris is gravel; red scoria blackstone.
     */
    @Test
    void theDepositKindsAreStandInsThatFallBackMildly() {
        assertEquals("minecraft:white_concrete_powder", Palette.placed(BlockKind.PUMICE));
        assertEquals("minecraft:blackstone", Palette.placed(BlockKind.RED_SCORIA));
        assertEquals("minecraft:gravel", Palette.placed(BlockKind.DEBRIS));
        assertEquals("typhon:pumice", Palette.modPlaced(BlockKind.PUMICE));
        assertEquals("typhon:red_scoria", Palette.modPlaced(BlockKind.RED_SCORIA));
        assertEquals("typhon:debris", Palette.modPlaced(BlockKind.DEBRIS));
        for (BlockKind kind : new BlockKind[] {BlockKind.PUMICE, BlockKind.RED_SCORIA, BlockKind.DEBRIS})
            assertTrue(Palette.entry(kind, Palette.SilicaClass.NONE).standIn(), kind + " is a stand-in");
        assertEquals(BlockKind.ASH, Palette.natural("minecraft:white_concrete_powder"));
        assertEquals(BlockKind.GRAVEL, Palette.natural("minecraft:gravel"));
        assertEquals(BlockKind.BASALT, Palette.natural("minecraft:blackstone"));
        assertTrue(Palette.ids().size() < 128, "an id number fits a byte");
    }

    /** Lapilli by clast type (products decision 18): a juvenile clast that floats is pumice, one that sinks scoria; lithic clasts gravel. */
    @Test
    void lapilliAreWrittenByClastType() {
        // Plinian dacite pumice: 75 % vesicles in a 2400 kg/m³ melt, 600 kg/m³
        assertEquals(BlockKind.PUMICE, Palette.lapilli(true, 0.75, 2400));
        // basaltic-andesite scoria of a cinder cone: 55 % vesicles in a 2650 kg/m³ melt, about 1200 kg/m³
        assertEquals(BlockKind.SCORIA, Palette.lapilli(true, 0.55, 2650));
        // reticulite, basaltic pumice: 95 % vesicles
        assertEquals(BlockKind.PUMICE, Palette.lapilli(true, 0.95, 2750));
        assertEquals(BlockKind.GRAVEL, Palette.lapilli(false, 0.9, 2400));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Palette.lapilli(true, 1.2, 2400));
    }

    /** Pumice's row comes from its porosity: a clast lighter than water, a bed lighter still. */
    @Test
    void pumiceDensityFollowsFromItsPorosity() {
        double solid = RockTable.density(BlockKind.PUMICE) / (1 - RockTable.porosity(BlockKind.PUMICE));
        assertEquals(2350, solid, 1e-9, "bed density over solid fraction is the glass");
        assertTrue(RockTable.density(BlockKind.PUMICE) >= 400, "within the 400-1000 kg/m³ of pumice beds (block-palette.md)");
        assertTrue(RockTable.density(BlockKind.PUMICE) < 1000, "pumice floats");
        assertTrue(RockTable.density(BlockKind.PUMICE) < RockTable.density(BlockKind.SCORIA));
        assertTrue(RockTable.density(BlockKind.DEBRIS) > RockTable.density(BlockKind.PUMICE));
        assertEquals(RockTable.density(BlockKind.SCORIA), RockTable.density(BlockKind.RED_SCORIA));
    }

    /**
     * The doc's tables say what the palette does: each kind with a row in docs/v1/block-palette.md
     * names its vanilla block there, and its mod block or none. Tests run in the core project directory.
     */
    @Test
    void theDocsRowsMatchThePalette() throws java.io.IOException {
        java.nio.file.Path doc = java.nio.file.Path.of("..", "docs", "v1", "block-palette.md");
        assertTrue(java.nio.file.Files.isRegularFile(doc), "missing " + doc.toAbsolutePath());
        java.util.List<String> lines = java.nio.file.Files.readAllLines(doc);
        int checked = 0;
        for (Palette.Entry e : Palette.entries()) {
            String row = null;
            for (String line : lines)
                if (line.startsWith("| " + e.kind().name() + " |") || line.startsWith("| " + e.kind().name() + " (new")) row = line;
            if (row == null) continue;
            String vanilla = e.vanillaId().substring("minecraft:".length());
            // the three ash colours share one cell: `black_`, `gray_` or `light_gray_concrete_powder`
            boolean named = row.contains("`" + vanilla + "`") || vanilla.endsWith("_concrete_powder") && row.contains("concrete_powder");
            assertTrue(named, e.kind() + " row names " + vanilla + ": " + row);
            String mod = e.modId() == null ? "—" : "`" + e.modId() + "`";
            assertTrue(row.contains(mod), e.kind() + " row names " + mod + ": " + row);
            checked++;
        }
        for (BlockKind kind : new BlockKind[] {BlockKind.PUMICE, BlockKind.RED_SCORIA, BlockKind.DEBRIS}) {
            boolean found = false;
            for (String line : lines) found |= line.startsWith("| " + kind.name() + " ");
            assertTrue(found, kind + " has a row");
        }
        assertTrue(checked > 10, "rows found: " + checked);
    }
}
