package me.alex4386.typhon.core.express;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.express.OreTable.Mineral;
import me.alex4386.typhon.core.palette.PaletteCells;
import me.alex4386.typhon.core.palette.PaletteWorld;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.HostWorld;
import me.alex4386.typhon.core.platform.Palette;
import me.alex4386.typhon.core.plumbing.MetalPhase;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Test;

/** Magmatic ore as blocks: host variants, the chromite stand-in, and how many blocks a floor mass makes. */
class OreTableTest {
    private static String placed(Mineral m, String hostId) {
        BlockKind kind = OreTable.variant(m, "minecraft:" + hostId);
        return kind == null ? null : Palette.placed(kind);
    }

    /** The host block decides the variant, as vanilla's ore placement does: the deepslate family, else the stone family. */
    @Test
    void theHostBlockPicksTheVariant() {
        for (String dark : new String[] {"deepslate", "tuff", "basalt", "smooth_basalt", "blackstone"}) {
            assertEquals("minecraft:deepslate_iron_ore", placed(Mineral.SULFIDE, dark), dark);
            assertEquals("minecraft:deepslate_copper_ore", placed(Mineral.COPPER, dark), dark);
            assertEquals("minecraft:deepslate_gold_ore", placed(Mineral.GOLD, dark), dark);
            assertEquals("minecraft:deepslate_iron_ore", placed(Mineral.MAGNETITE, dark), dark);
        }
        for (String light : new String[] {"stone", "granite", "diorite", "andesite"}) {
            assertEquals("minecraft:iron_ore", placed(Mineral.SULFIDE, light), light);
            assertEquals("minecraft:copper_ore", placed(Mineral.COPPER, light), light);
            assertEquals("minecraft:gold_ore", placed(Mineral.GOLD, light), light);
        }
        // hornfels (placed as deepslate) and the rock Typhon writes: by kind
        assertEquals(BlockKind.DEEPSLATE_SULFIDE_ORE, OreTable.variant(Mineral.SULFIDE, BlockKind.HORNFELS));
        assertEquals(BlockKind.DEEPSLATE_MAGNETITE_ORE, OreTable.variant(Mineral.MAGNETITE, BlockKind.GABBRO));
        assertEquals(BlockKind.DEEPSLATE_COPPER_ORE, OreTable.variant(Mineral.COPPER, BlockKind.DOLERITE));
        assertEquals(BlockKind.SULFIDE_ORE, OreTable.variant(Mineral.SULFIDE, BlockKind.GRANODIORITE));
        assertEquals(BlockKind.MAGNETITE_ORE, OreTable.variant(Mineral.MAGNETITE, BlockKind.MICRODIORITE));
        // massive ore has no host variant; sandstone and quartzite take no magmatic ore
        assertEquals(BlockKind.MASSIVE_ORE, OreTable.variant(Mineral.MASSIVE_OXIDE, BlockKind.GRANITE));
        assertEquals("minecraft:raw_iron_block", Palette.placed(BlockKind.MASSIVE_ORE));
        assertNull(placed(Mineral.SULFIDE, "sandstone"));
        assertNull(OreTable.variant(Mineral.COPPER, BlockKind.QUARTZITE));
        for (BlockKind k : BlockKind.values()) if (OreTable.ore(k)) assertTrue(OreTable.mineral(k) != null, k + " has a mineral");
    }

    /**
     * Chromite (owner decision 3): on vanilla the base block of its host, deepslate or stone, not an
     * ore block; a stand-in for the mod's own block, read back exactly through the store.
     */
    @Test
    void chromiteStandsOnTheBaseBlockOfItsHost() {
        Palette.Entry dark = Palette.entry(BlockKind.DEEPSLATE_CHROMITE_ORE, Palette.SilicaClass.NONE);
        Palette.Entry light = Palette.entry(BlockKind.CHROMITE_ORE, Palette.SilicaClass.NONE);
        assertEquals("minecraft:deepslate", dark.vanillaId());
        assertEquals("minecraft:stone", light.vanillaId());
        assertTrue(dark.standIn() && light.standIn());
        assertEquals("typhon:deepslate_chromite_ore", dark.modId());
        assertEquals("typhon:chromite_ore", light.modId());
        assertEquals(BlockKind.DEEPSLATE_CHROMITE_ORE, OreTable.variant(Mineral.CHROMITE, BlockKind.GABBRO));

        TestWorld host = new TestWorld() {
            @Override
            public void place(int n, int[] xs, int[] ys, int[] zs, BlockKind[] kinds, byte[] modes, byte[] axes, byte[] silica) {
                for (int i = 0; i < n; i++) set(xs[i], ys[i], zs[i], Palette.natural(Palette.placed(kinds[i])));
            }

            @Override
            public int paletteId(int x, int y, int z) {
                BlockKind k = kind(x, y, z);
                return k == BlockKind.DENSE_ROCK ? Palette.idNumber("minecraft:deepslate") : -1;
            }
        };
        PaletteWorld world = new PaletteWorld(host, new PaletteCells(null));
        world.place(1, new int[] {0}, new int[] {10}, new int[] {0}, new BlockKind[] {BlockKind.DEEPSLATE_CHROMITE_ORE}, new byte[] {HostWorld.MODE_PLACE});
        assertEquals(BlockKind.DENSE_ROCK, host.kind(0, 10, 0), "vanilla sees deepslate");
        assertEquals(BlockKind.DEEPSLATE_CHROMITE_ORE, world.kind(0, 10, 0), "the store reads it back as chromite");
    }

    /** No phase, no ore: a floor mass with nothing in it makes no block. */
    @Test
    void nothingSegregatedMakesNoOre() {
        int[] n = OreTable.blocks(new MetalPhase(), new MetalPhase(), 4000, 3000);
        for (int b : n) assertEquals(0, b);
    }

    /**
     * Ni, Cu and Au of disseminated sulfide are in the same rock: 4000 kg of sulfide with 3 % Ni, 3 % Cu
     * and 10 ppm Au in blocks of 2700 kg rock is about 4 blocks (Ni and Cu each fill 4.4 at 1 %), not
     * 4 + 4 + 2, and each block holds its metal at the grade it shows.
     */
    @Test
    void disseminatedSulfideIsCountedOnce() {
        double v = 1, rock = 2700;
        MetalPhase sulfide = new MetalPhase();
        sulfide.massKg = 4000;
        sulfide.niKg = 120;
        sulfide.cuKg = 120;
        sulfide.auKg = 0.04;
        int[] n = OreTable.blocks(sulfide, new MetalPhase(), v, rock);
        assertEquals(0, n[Mineral.MASSIVE_SULFIDE.ordinal()], "less than a block of sulfide");
        int blocks = n[Mineral.SULFIDE.ordinal()] + n[Mineral.COPPER.ordinal()] + n[Mineral.GOLD.ordinal()];
        assertEquals(4, blocks);
        assertTrue(n[Mineral.SULFIDE.ordinal()] > 0 && n[Mineral.COPPER.ordinal()] > 0 && n[Mineral.GOLD.ordinal()] > 0);
        double[] s = OreTable.shares(sulfide, new MetalPhase(), v, n);
        assertTrue(s[Mineral.SULFIDE.ordinal()] * sulfide.niKg >= rock * v * OreTable.NI_GRADE, "a block is at its grade");
    }

    /**
     * Massive ore (owner decision 4): a block wholly of the phase is a raw iron block; the rest of the
     * phase makes blocks at a grade, and the shares of all blocks of a phase add up to what they hold.
     */
    @Test
    void wholeBlocksOfThePhaseAreMassiveOre() {
        double v = 4000, rock = 3000;
        MetalPhase sulfide = new MetalPhase(), oxide = new MetalPhase();
        sulfide.massKg = 2.5 * OreTable.SULFIDE_KG_PER_M3 * v;
        sulfide.feKg = 0.6 * sulfide.massKg;
        sulfide.niKg = 0.04 * sulfide.massKg;
        sulfide.cuKg = 0.02 * sulfide.massKg;
        oxide.massKg = 0.5 * OreTable.MAGNETITE_KG_PER_M3 * v;
        oxide.feKg = 0.7 * oxide.massKg;
        int[] n = OreTable.blocks(sulfide, oxide, v, rock);
        assertEquals(2, n[Mineral.MASSIVE_SULFIDE.ordinal()]);
        assertEquals(0, n[Mineral.MASSIVE_OXIDE.ordinal()], "half a block of magnetite is not massive");
        // the fifth of the sulfide that is left: Ni 0.04 × 0.2 × 2.5 × 4600 × 4000 kg at 1 % of 12 000 t a block
        // fills 3.07 blocks, its Cu 1.53: three blocks of rock, shared two to one
        assertEquals((int) Math.floor(0.04 * 0.2 * sulfide.massKg / (rock * v * OreTable.NI_GRADE)),
                n[Mineral.SULFIDE.ordinal()] + n[Mineral.COPPER.ordinal()]);
        assertEquals(2, n[Mineral.SULFIDE.ordinal()]);
        assertEquals(1, n[Mineral.COPPER.ordinal()]);
        assertEquals((int) Math.floor(oxide.feKg / (rock * v * OreTable.FE_GRADE)), n[Mineral.MAGNETITE.ordinal()]);
        assertTrue(n[Mineral.SULFIDE.ordinal()] > 0 && n[Mineral.COPPER.ordinal()] > 0 && n[Mineral.MAGNETITE.ordinal()] > 0);
        assertEquals(0, n[Mineral.CHROMITE.ordinal()], "no chromite phase yet");
        double[] s = OreTable.shares(sulfide, oxide, v, n);
        double sumS = 0, sumO = 0;
        for (Mineral m : Mineral.values()) {
            if (m.sulfide()) sumS += s[m.ordinal()] * n[m.ordinal()];
            else sumO += s[m.ordinal()] * n[m.ordinal()];
        }
        assertEquals(1, sumS, 1e-12);
        assertEquals(1, sumO, 1e-12);
        assertEquals(0.4, s[Mineral.MASSIVE_SULFIDE.ordinal()], 1e-12, "each massive block holds a block of the phase");
    }
}
