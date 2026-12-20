package me.alex4386.typhon.core.express;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.BlockKind;

import org.junit.jupiter.api.Test;

/** The metamorphic rules both hosts apply. */
class AlterationTableTest {
    private static String bake(String name) {
        return AlterationTable.target(Alteration.BAKE, "minecraft:" + name);
    }

    @Test
    void bakingKeepsOnlyWhatHeatDoes() {
        assertEquals("minecraft:coarse_dirt", bake("dirt"));
        assertEquals("minecraft:coarse_dirt", bake("grass_block"));
        assertEquals("minecraft:coarse_dirt", bake("podzol"));
        assertEquals("minecraft:coarse_dirt", bake("farmland"));
        assertEquals("minecraft:terracotta", bake("clay"));
        // the silverfish dies, the stone it hid in stays
        assertEquals("minecraft:stone", bake("infested_stone"));
        assertEquals("minecraft:deepslate", bake("infested_deepslate"));
        assertEquals("minecraft:stone_bricks", bake("infested_stone_bricks"));
        // nothing welds loose ground at a contact, and sand needs a cement, not heat
        for (String loose : new String[] {"coarse_dirt", "cobblestone", "mossy_cobblestone", "cobbled_deepslate", "gravel", "sand", "red_sand"}) {
            assertNull(bake(loose), loose);
            assertNull(AlterationTable.target(Alteration.CONTACT_INNER, "minecraft:" + loose), loose);
        }
        assertNull(bake("stone"), "heat alone leaves stone what it is");
        assertNull(bake("diamond_ore"));
        assertNull(bake("chest"));
        assertNull(bake("oak_log"), "plants are the host's routine");
        assertNull(AlterationTable.target(Alteration.BAKE, "mod:dirt"), "only vanilla's ids have rules");
        assertNull(AlterationTable.target(Alteration.BAKE, null));
    }

    @Test
    void contactRockIsKeyedOnKinds() {
        // stone becomes hornfels, not deepslate by id: the kind is placed, as deepslate on a vanilla world
        assertNull(AlterationTable.target(Alteration.CONTACT_AUREOLE, "minecraft:stone"));
        assertEquals(BlockKind.HORNFELS, AlterationTable.product(Alteration.CONTACT_AUREOLE, BlockKind.ROCK, "minecraft:stone"));
        assertEquals(BlockKind.HORNFELS, AlterationTable.product(Alteration.CONTACT_AUREOLE, BlockKind.DENSE_ROCK, "minecraft:deepslate"));
        for (BlockKind fine : new BlockKind[] {BlockKind.BASALT, BlockKind.ANDESITE, BlockKind.DACITE, BlockKind.RHYOLITE, BlockKind.TUFF, BlockKind.HYALOCLASTITE})
            assertEquals(BlockKind.HORNFELS, AlterationTable.product(Alteration.CONTACT_AUREOLE, fine, null), fine.name());
        // cobble and bricks read as ROCK too, but are no protolith
        assertNull(AlterationTable.product(Alteration.CONTACT_INNER, BlockKind.ROCK, "minecraft:cobblestone"));
        assertNull(AlterationTable.product(Alteration.CONTACT_INNER, BlockKind.ROCK, null));
        // sandstone only in the inner aureole
        assertEquals(BlockKind.QUARTZITE, AlterationTable.product(Alteration.CONTACT_INNER, BlockKind.SEDIMENT, "minecraft:sandstone"));
        assertNull(AlterationTable.product(Alteration.CONTACT_AUREOLE, BlockKind.SEDIMENT, "minecraft:sandstone"));
        // coarse and medium igneous hosts stay; so does contact rock
        for (BlockKind stays : new BlockKind[] {BlockKind.GRANITE, BlockKind.GABBRO, BlockKind.DIORITE, BlockKind.GRANODIORITE,
                BlockKind.DOLERITE, BlockKind.HORNFELS, BlockKind.QUARTZITE})
            assertNull(AlterationTable.product(Alteration.CONTACT_INNER, stays, null), stays.name());
        // below the aureole grade nothing recrystallises; soil still bakes
        assertNull(AlterationTable.product(Alteration.CONTACT, BlockKind.ROCK, "minecraft:stone"));
        assertEquals("minecraft:coarse_dirt", AlterationTable.target(Alteration.CONTACT, "minecraft:dirt"));
    }

    @Test
    void theGradeIsWhatTheHeatReachesThroughTheBlock() {
        // half the step at the contact, less further out, more beside a thicker sheet
        assertEquals(0.5, AlterationTable.peakShare(0, 10), 1e-12);
        assertTrue(AlterationTable.peakShare(10, 10) < AlterationTable.peakShare(5, 10));
        assertTrue(AlterationTable.peakShare(10, 100) > AlterationTable.peakShare(10, 10));
        assertTrue(AlterationTable.peakShare(1e-3, 10) > 0.49);
        // basalt lava one 10 m block thick heats no block of the ground through: the floor stays
        assertSame(Alteration.CONTACT, AlterationTable.contact(1150, 15, 5, 10));
        // a basalt sill 300 m thick (Palisades) bakes the next 10 m block into the inner aureole
        assertSame(Alteration.CONTACT_INNER, AlterationTable.contact(1150, 15, 150, 10));
        // a cooler rhyolite contact reaches the aureole grade but not the quartzite grade
        assertSame(Alteration.CONTACT_AUREOLE, AlterationTable.contact(850, 15, 150, 10));
    }

    @Test
    void copperWeathersOneStageAndWaxedCopperStays() {
        assertEquals("minecraft:exposed_copper", AlterationTable.target(Alteration.OXIDIZE, "minecraft:copper_block"));
        assertEquals("minecraft:weathered_copper", AlterationTable.target(Alteration.OXIDIZE, "minecraft:exposed_copper"));
        assertEquals("minecraft:oxidized_copper", AlterationTable.target(Alteration.OXIDIZE, "minecraft:weathered_copper"));
        assertNull(AlterationTable.target(Alteration.OXIDIZE, "minecraft:oxidized_copper"));
        assertEquals("minecraft:exposed_cut_copper_stairs", AlterationTable.target(Alteration.OXIDIZE, "minecraft:cut_copper_stairs"));
        assertEquals("minecraft:weathered_copper_door", AlterationTable.target(Alteration.OXIDIZE, "minecraft:exposed_copper_door"));
        assertNull(AlterationTable.target(Alteration.OXIDIZE, "minecraft:waxed_copper_block"));
        assertNull(AlterationTable.target(Alteration.OXIDIZE, "minecraft:copper_ore"));
        assertNull(AlterationTable.target(Alteration.OXIDIZE, "minecraft:raw_copper_block"));
        assertNull(AlterationTable.target(Alteration.OXIDIZE, "minecraft:stone"));
        assertNull(AlterationTable.target(Alteration.BAKE, "minecraft:copper_block"));
    }

    @Test
    void whatHappensToPlantsIsToldNotTabulated() {
        assertSame(AlterationTable.Plants.KILL, AlterationTable.plants(Alteration.BAKE));
        assertSame(AlterationTable.Plants.REMOVE, AlterationTable.plants(Alteration.CONTACT));
        assertSame(AlterationTable.Plants.KEEP, AlterationTable.plants(Alteration.OXIDIZE));
        assertEquals("minecraft:grass_block", AlterationTable.id("GRASS_BLOCK"));
        assertSame(Alteration.CONTACT, Alteration.of(Alteration.CONTACT.ordinal()));
    }

    @Test
    void acidTurnsRockToArgillicRockAndLeavesTheRest() {
        for (BlockKind rock : new BlockKind[] {BlockKind.BASALT, BlockKind.ANDESITE, BlockKind.RHYOLITE, BlockKind.TUFF, BlockKind.SCORIA, BlockKind.ASH,
                BlockKind.GRANITE, BlockKind.HORNFELS}) {
            assertSame(BlockKind.ARGILLIC, AlterationTable.product(Alteration.ARGILLIZE, rock, null), rock.name());
        }
        assertSame(BlockKind.ARGILLIC, AlterationTable.product(Alteration.ARGILLIZE, BlockKind.ROCK, "minecraft:stone"));
        assertSame(BlockKind.ARGILLIC, AlterationTable.product(Alteration.ARGILLIZE, BlockKind.DENSE_ROCK, "minecraft:deepslate"));
        assertNull(AlterationTable.product(Alteration.ARGILLIZE, BlockKind.ROCK, "minecraft:cobblestone"), "what people built stays");
        for (BlockKind kept : new BlockKind[] {BlockKind.SOIL, BlockKind.SAND, BlockKind.CLAY, BlockKind.ARGILLIC, BlockKind.SULFUR, BlockKind.OBSIDIAN, BlockKind.ORE}) {
            assertNull(AlterationTable.product(Alteration.ARGILLIZE, kept, null), kept.name());
        }
        assertNull(AlterationTable.target(Alteration.ARGILLIZE, "minecraft:stone"), "no id rule: the kind rule places it");
        assertSame(AlterationTable.Plants.KEEP, AlterationTable.plants(Alteration.ARGILLIZE));
    }

    @Test
    void successionGrowsMossSoilAndGrass() {
        // mossy variants exist for cobblestone and stone bricks only; anywhere else moss is a carpet on top
        assertEquals("minecraft:mossy_cobblestone", AlterationTable.target(Alteration.MOSS, "minecraft:cobblestone"));
        assertEquals("minecraft:mossy_stone_brick_stairs", AlterationTable.target(Alteration.MOSS, "minecraft:stone_brick_stairs"));
        assertNull(AlterationTable.target(Alteration.MOSS, "minecraft:basalt"));
        assertEquals("minecraft:moss_carpet", AlterationTable.above(Alteration.MOSS, "minecraft:basalt"));
        assertNull(AlterationTable.above(Alteration.MOSS, "minecraft:cobblestone"), "the block itself turns mossy");
        assertNull(AlterationTable.above(Alteration.MOSS, "minecraft:mossy_cobblestone"));
        // the palette's volcanic stand-ins weather to coarse dirt, ash and pumice powders included
        for (String rock : new String[] {"basalt", "smooth_basalt", "blackstone", "andesite", "granite", "tuff", "gravel", "black_concrete_powder",
                "gray_concrete_powder", "light_gray_concrete_powder", "white_concrete_powder"})
            assertEquals("minecraft:coarse_dirt", AlterationTable.target(Alteration.SOIL, "minecraft:" + rock), rock);
        assertNull(AlterationTable.target(Alteration.SOIL, "minecraft:dirt"), "old soil stays");
        assertNull(AlterationTable.target(Alteration.SOIL, "minecraft:obsidian"));
        assertTrue(AlterationTable.weathers(BlockKind.SCORIA));
        assertTrue(AlterationTable.weathers(BlockKind.ASH));
        assertTrue(!AlterationTable.weathers(BlockKind.OBSIDIAN) && !AlterationTable.weathers(BlockKind.ROCK));
        // herbs: soil to a grass block, short grass on it
        assertEquals("minecraft:grass_block", AlterationTable.target(Alteration.HERB, "minecraft:coarse_dirt"));
        assertEquals("minecraft:grass_block", AlterationTable.target(Alteration.HERB, "minecraft:dirt"));
        assertNull(AlterationTable.target(Alteration.HERB, "minecraft:basalt"), "herbs need soil first");
        assertEquals("minecraft:short_grass", AlterationTable.above(Alteration.HERB, "minecraft:grass_block"));
        // shrubs and trees are host routines; none of these touches what stands or burns
        for (Alteration op : new Alteration[] {Alteration.MOSS, Alteration.SOIL, Alteration.HERB, Alteration.SHRUB, Alteration.TREE}) {
            assertSame(AlterationTable.Plants.KEEP, AlterationTable.plants(op), op.name());
            assertTrue(!AlterationTable.herbs(op) && !AlterationTable.burnables(op), op.name());
        }
        assertNull(AlterationTable.target(Alteration.TREE, "minecraft:grass_block"));
        assertNull(AlterationTable.target(Alteration.SOIL, "typhon:scoria"), "a host's own blocks go by kind");
    }
}
