package me.alex4386.typhon.core.products.pdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Doors and masonry against a flow's pressure (products plan P13, Spence et al. 2005 Table 7) and their record. */
class WallsTest {
    @Test
    void eachClassBreaksAtItsTable7Resistance() {
        assertEquals(3500, Walls.breakPa(Walls.DOOR, 20), "an old wooden door");
        assertEquals(5500, Walls.breakPa(Walls.INFILL, 20), "a terracotta tile in-fill panel");
        assertEquals(11_500, Walls.breakPa(Walls.TUFF, 20), "the middle of 10–13 kPa");
        assertEquals(23_000, Walls.breakPa(Walls.VOLCANIC, 20), "the middle of 20–26 kPa");
        assertEquals(Glass.breakPa(600), Walls.breakPa(Walls.PANE, 600), "glass by its own rule");
        assertEquals(Glass.breakPa(600), Walls.breakPa(Walls.GLASS, 600));
        // no effect of heat is given for doors and walls
        assertEquals(Walls.breakPa(Walls.TUFF, 20), Walls.breakPa(Walls.TUFF, 800));
        assertFalse(Walls.breaks(Walls.TUFF, 11_000, 20), "11 kPa: tuff holds");
        assertTrue(Walls.breaks(Walls.TUFF, 12_000, 20), "12 kPa: tuff breaks");
        assertTrue(Walls.breaks(Walls.DOOR, 3500, 20), "a door at its resistance");
        assertFalse(Walls.breaks(Walls.VOLCANIC, 0, 20), "no load, no break");
        // the weak first: glass, door, in-fill, tuff, volcanic masonry
        assertTrue(Walls.breakPa(Walls.GLASS, 20) < Walls.breakPa(Walls.DOOR, 20));
        assertTrue(Walls.breakPa(Walls.DOOR, 20) < Walls.breakPa(Walls.INFILL, 20));
        assertTrue(Walls.breakPa(Walls.INFILL, 20) < Walls.breakPa(Walls.TUFF, 20));
        assertTrue(Walls.breakPa(Walls.TUFF, 20) < Walls.breakPa(Walls.VOLCANIC, 20));
    }

    @Test
    void blocksAreClassedByTheirIds() {
        assertEquals(Walls.GLASS, Walls.kind("tinted_glass"));
        assertEquals(Walls.PANE, Walls.kind("red_stained_glass_pane"));
        assertEquals(Walls.DOOR, Walls.kind("oak_door"));
        assertEquals(Walls.DOOR, Walls.kind("crimson_door"));
        assertEquals(-1, Walls.kind("iron_door"), "no class for an iron door");
        assertEquals(-1, Walls.kind("copper_door"));
        assertEquals(Walls.INFILL, Walls.kind("terracotta"));
        assertEquals(Walls.INFILL, Walls.kind("white_glazed_terracotta"));
        assertEquals(Walls.TUFF, Walls.kind("tuff_bricks"));
        assertEquals(-1, Walls.kind("tuff_brick_wall"), "not a full block");
        assertEquals(-1, Walls.kind("tuff_slab"));
        assertEquals(Walls.VOLCANIC, Walls.kind("polished_basalt"));
        assertEquals(-1, Walls.kind("stone_bricks"), "no class in Table 7");
        assertEquals(-1, Walls.kind("oak_planks"));
    }

    @Test
    void aBrokenBlockJoinsTheDepositByItsClass() {
        assertEquals(Glass.PANE_SHARE, Walls.share(Walls.PANE));
        assertEquals(1, Walls.share(Walls.TUFF));
        assertEquals(0, Walls.share(Walls.DOOR), "a wooden door leaves nothing in the deposit");
        assertEquals(Glass.DENSITY, Walls.density(Walls.GLASS));
    }

    @Test
    void entriesKeepTheirClassAndADoorShowsItsBroadSides() {
        int e = Windows.entry(-64, Windows.SOUTH | Windows.NORTH, Walls.VOLCANIC);
        assertEquals(-64, Windows.y(e));
        assertEquals(Windows.SOUTH | Windows.NORTH, Windows.faces(e));
        assertEquals(Walls.VOLCANIC, Windows.kind(e));
        assertFalse(Windows.pane(e));
        assertTrue(Windows.pane(Windows.entry(300, Windows.ALL, true)));
        assertEquals(Walls.GLASS, Windows.kind(Windows.entry(300, Windows.ALL, false)));
        assertEquals(Windows.EAST | Windows.WEST, Walls.doorFaces(true, false), "closed, facing along x");
        assertEquals(Windows.SOUTH | Windows.NORTH, Walls.doorFaces(true, true), "swung open a quarter turn");
        assertEquals(Windows.SOUTH | Windows.NORTH, Walls.doorFaces(false, false));
        assertEquals(Windows.EAST | Windows.WEST, Walls.doorFaces(false, true));
    }
}
