package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertTrue;

import me.alex4386.typhon.core.platform.Palette;
import org.junit.jupiter.api.Test;

import java.util.Locale;

/**
 * Every block id of the core's palette is a material of the Paper API this plugin is built against.
 * {@code Material} cannot be initialised without a live server, so its constants are looked up by
 * name without initialising the class, the name {@code Material.matchMaterial} resolves an id to.
 */
class PaletteMaterialsTest {
    private static boolean known(String id) throws ClassNotFoundException {
        Class<?> material = Class.forName("org.bukkit.Material", false, PaletteMaterialsTest.class.getClassLoader());
        String name = id.substring(id.indexOf(':') + 1).toUpperCase(Locale.ROOT);
        try {
            return material.getDeclaredField(name).isEnumConstant();
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    @Test
    void everyPaletteIdIsAMaterial() throws Exception {
        for (Palette.Entry e : Palette.entries()) assertTrue(known(e.vanillaId()), e.toString());
        for (String id : Palette.naturalIds().keySet()) assertTrue(known(id), id);
    }
}
