package me.alex4386.plugin.typhon.volcano;

import org.bukkit.Material;

import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.typhon.core.field.IgneousRock;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.platform.Palette;

/**
 * The blocks the plugin's own v0 routines (vent plug, bombs) place for a vent's composition, taken
 * from the core's palette until those routines are rebuilt on the core. The v0 picks (amethyst,
 * quartz, crying obsidian, netherrack, nether quartz ore) are on the gamification list in
 * {@code docs/ai/v0-parity.md}.
 *
 * <p>These blocks are set by the plugin, not through the core, so no stand-in is booked in the
 * palette store: a scoria bomb reads back as the basalt its block naturally is.
 */
public class VolcanoComposition {
    private VolcanoComposition() {}

    /** The SiO2 (wt%) of a vent's silicate level, a fraction. */
    private static double silicaWt(double silicateLevel) {
        return silicateLevel * 100;
    }

    /**
     * A bomb that landed: basaltic clots are vesicular, scoria; more silicic magma throws dense clasts
     * of its own fine rock (breadcrust bombs). How far it flew does not change what it is.
     */
    public static Material getBombRock(double silicateLevel) {
        double silica = silicaWt(silicateLevel);
        return material(Palette.SilicaClass.of(silica) == Palette.SilicaClass.MAFIC ? BlockKind.SCORIA : IgneousRock.name(silica, IgneousRock.Grain.FINE));
    }

    /** Lava of the vent's composition that froze at the surface: the fine rock of its silica. */
    public static Material getExtrusiveRock(double silicateLevel) {
        return material(IgneousRock.name(silicaWt(silicateLevel), IgneousRock.Grain.FINE));
    }

    private static Material material(BlockKind kind) {
        Material material = Material.matchMaterial(Palette.placed(kind));
        if (material == null) throw new IllegalStateException("the palette's block for " + kind + " is no block of this server");
        return material;
    }

    public static boolean isVolcanicRock(Material material) {
        String materialName = TyphonUtils.toLowerCaseDumbEdition(material.name());

        return (
                material == Material.STONE ||
                        material == Material.DEEPSLATE ||
			material == Material.COBBLED_DEEPSLATE ||
			material == Material.NETHERRACK ||
                        material == Material.DIORITE ||
                        material == Material.ANDESITE ||
                        materialName.contains("ore") ||
                        material == Material.MAGMA_BLOCK ||
                        material == Material.OBSIDIAN ||
                        materialName.contains("basalt") ||
                        material == Material.ANCIENT_DEBRIS ||
                        material == Material.TUFF ||
                        // fumarole deposits (26.2)
                        material == Material.SULFUR ||
                        material == Material.POTENT_SULFUR ||
                        material == Material.CINNABAR
        );
    }

}
