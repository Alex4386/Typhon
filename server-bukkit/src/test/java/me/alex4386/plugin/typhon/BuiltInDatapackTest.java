package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.Breathing;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * What the jar carries for products steps P9 and P29: the paper-plugin.yml that names the bootstrapper, and the
 * built-in datapack it discovers (the ash-fog biomes, the vanilla respirator recipes and the radiant-heat damage
 * type with its vanilla tags and the fine-fuel block tag, which the build copies from the Fabric data generator). A missing piece would only show as an error at server start. The bootstrap itself and the
 * breathing on players need a live server: they are not tested here.
 */
class BuiltInDatapackTest {
    private static String read(String path) throws IOException {
        try (InputStream in = BuiltInDatapackTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "in the jar: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void thePaperPluginYmlNamesTheBootstrapperAndNoPluginYmlIsLeft() throws IOException {
        String yml = read("/paper-plugin.yml");
        assertTrue(yml.contains("bootstrapper: " + TyphonBootstrap.class.getName()), "the bootstrapper adds the datapack");
        assertTrue(yml.contains("main: " + TyphonPlugin.class.getName()));
        // the libraries on the test class path carry their own plugin.yml: only this project's resources are looked at
        java.net.URL own = BuiltInDatapackTest.class.getResource("/paper-plugin.yml");
        assertTrue(own != null && !java.nio.file.Files.exists(java.nio.file.Path.of(own.getPath().replaceFirst("^/(?=[A-Za-z]:)", "")).resolveSibling("plugin.yml")),
                "a plugin.yml would make Paper skip the bootstrapper");
    }

    @Test
    void theDatapackCarriesTheAshFogBiomesAndTheVanillaRecipes() throws IOException {
        assertTrue(read("/typhon_datapack/pack.mcmeta").contains("\"pack\""));
        for (int level = 1; level <= AshAir.LEVELS; level++) {
            read("/typhon_datapack/data/typhon/worldgen/biome/ash_fog_" + level + ".json");
            read("/typhon_datapack/data/typhon/worldgen/biome/ash_fog_" + level + "/plains.json");
        }
        read("/typhon_datapack/data/typhon/tags/worldgen/biome/ash_fog_deny.json");
        for (String kind : new String[] {Breathing.KIND_DUST_MASK, Breathing.KIND_GAS_MASK}) {
            String recipe = read("/typhon_datapack/data/typhon/recipe/vanilla/" + kind + ".json");
            assertTrue(recipe.contains("\"" + Breathing.ITEM_DATA + "\""), "the item data Paper reads back");
            assertTrue(recipe.contains("\"" + Breathing.ITEM_KIND + "\": \"" + kind + "\""), kind);
            assertTrue(recipe.contains("\"damage_on_hurt\": false"), "blows do not wear a mask");
        }
        assertNull(BuiltInDatapackTest.class.getResource("/typhon_datapack/data/typhon/recipe/dust_mask.json"), "the mod's own recipes stay out");
    }

    @Test
    void theDatapackCarriesTheRadiantHeatDamageTypeAndItsVanillaTags() throws IOException {
        String type = read("/typhon_datapack/data/typhon/damage_type/radiant_heat.json");
        assertTrue(type.contains("\"message_id\": \"onFire\""), "vanilla clients have the death message");
        for (String tag : new String[] {"is_fire", "bypasses_armor"}) {
            String values = read("/typhon_datapack/data/minecraft/tags/damage_type/" + tag + ".json");
            assertTrue(values.contains("\"typhon:radiant_heat\""), tag);
        }
    }

    @Test
    void theDatapackCarriesTheFineFuelTag() throws IOException {
        // what radiant heat lights only with a flame next to it (P29): leaves, grass and the like
        String tag = read("/typhon_datapack/data/typhon/tags/block/fine_fuel.json");
        for (String entry : new String[] {"#minecraft:leaves", "minecraft:short_grass", "minecraft:tall_grass", "minecraft:vine"})
            assertTrue(tag.contains("\"" + entry + "\""), entry);
    }
}
