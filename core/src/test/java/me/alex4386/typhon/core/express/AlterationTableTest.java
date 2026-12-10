package me.alex4386.typhon.core.express;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

/** The metamorphic rules both hosts apply. */
class AlterationTableTest {
    private static String bake(String name) {
        return AlterationTable.target(Alteration.BAKE, "minecraft:" + name);
    }

    @Test
    void theLegacyRulesAreKept() {
        assertEquals("minecraft:coarse_dirt", bake("dirt"));
        assertEquals("minecraft:coarse_dirt", bake("grass_block"));
        assertEquals("minecraft:coarse_dirt", bake("podzol"));
        assertEquals("minecraft:coarse_dirt", bake("farmland"));
        assertEquals("minecraft:stone", bake("coarse_dirt"));
        assertEquals("minecraft:stone", bake("cobblestone"));
        assertEquals("minecraft:stone", bake("gravel"));
        assertEquals("minecraft:stone", bake("infested_stone"));
        assertEquals("minecraft:deepslate", bake("infested_deepslate"));
        assertEquals("minecraft:sandstone", bake("sand"));
        assertEquals("minecraft:red_sandstone", bake("red_sand"));
        assertEquals("minecraft:terracotta", bake("clay"));
        assertNull(bake("stone"), "heat alone leaves stone what it is");
        assertNull(bake("diamond_ore"));
        assertNull(bake("chest"));
        assertNull(bake("oak_log"), "plants are the host's routine");
        assertNull(AlterationTable.target(Alteration.BAKE, "mod:dirt"), "only vanilla's ids have rules");
        assertNull(AlterationTable.target(Alteration.BAKE, null));
    }

    @Test
    void contactIsBakingAndStoneBecomesContactRock() {
        assertEquals("minecraft:deepslate", AlterationTable.target(Alteration.CONTACT, "minecraft:stone"));
        assertEquals("minecraft:sandstone", AlterationTable.target(Alteration.CONTACT, "minecraft:sand"));
        assertNull(AlterationTable.target(Alteration.CONTACT, "minecraft:deepslate"));
        assertNull(AlterationTable.target(Alteration.CONTACT, "minecraft:obsidian"));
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
}
