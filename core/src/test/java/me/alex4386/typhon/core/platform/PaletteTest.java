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
}
