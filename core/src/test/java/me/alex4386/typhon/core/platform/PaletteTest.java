package me.alex4386.typhon.core.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
}
