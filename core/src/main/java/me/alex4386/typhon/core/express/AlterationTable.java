package me.alex4386.typhon.core.express;

import java.util.Locale;

import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.plumbing.DikeMechanics;

/**
 * The metamorphic conversions, as one table both hosts apply. Two kinds of rule:
 * <ul>
 * <li>by kind ({@link #product}): rock that recrystallises at a contact becomes a palette kind,
 * placed and booked by core ({@code PaletteWorld.alter}), so mod rock and stand-ins are covered;
 * <li>by vanilla id ({@link #target}): loose ground, plants' soil, snow, copper. A host turns a block
 * into its namespaced id, asks, and sets the block of the id it gets. A block of another namespace
 * has no id rule.
 * </ul>
 *
 * <p>Plants are not in the table as ids (there are hundreds, and mods add more): the host knows
 * what burns and what is a tree, asks {@link #plants} what the alteration does to them, and runs
 * its own routine (a tree is killed or removed as a whole). {@link Alteration#TOPPLE} and {@link Alteration#CHAR} are
 * host routines too, by the wood's tags: the table keeps plants, small plants and what burns for them, and has no id rule.
 *
 * <p>Baking keeps only what heat does: soil loses its organics (coarse dirt), clay fires to
 * terracotta, the silverfish in infested stone dies. Nothing welds gravel, cobble or coarse dirt
 * to stone at a contact, and sand needs a cement, not heat, to become sandstone; those legacy
 * rules are gone (docs/v1/block-palette.md).
 */
public final class AlterationTable {
    private AlterationTable() {}

    /** What an alteration does to plants: nothing, kills them where they stand (leaves go, wood chars), or removes them. */
    public enum Plants { KEEP, KILL, REMOVE }

    private static final String NS = "minecraft:";

    public static Plants plants(Alteration op) {
        return switch (op) {
            case BAKE, KILL_TREE -> Plants.KILL;
            case CONTACT, CONTACT_AUREOLE, CONTACT_INNER, BURN_TREE -> Plants.REMOVE;
            case OXIDIZE, SCORCH, KILL_PLANT, MELT_SNOW, EVAPORATE, ARGILLIZE, COLLAPSE, CROP_LOSS, TOPPLE, CHAR, WRECK, MOSS, SOIL, HERB, SHRUB,
                    TREE, SINK_ICE -> Plants.KEEP;
        };
    }

    /**
     * Whether small plants (grass, flowers, crops, saplings, mushrooms) go under the alteration.
     * Where {@link #burnables} is false the host leaves everything else that burns alone: a plank
     * floor is not a plant.
     */
    public static boolean herbs(Alteration op) {
        return switch (op) {
            case BAKE, CONTACT, CONTACT_AUREOLE, CONTACT_INNER, KILL_PLANT, KILL_TREE, BURN_TREE -> true;
            case OXIDIZE, SCORCH, MELT_SNOW, EVAPORATE, ARGILLIZE, COLLAPSE, CROP_LOSS, TOPPLE, CHAR, WRECK, MOSS, SOIL, HERB, SHRUB, TREE, SINK_ICE -> false;
        };
    }

    /** Whether everything that burns goes, built or grown: only at the temperatures that light wood. */
    public static boolean burnables(Alteration op) {
        return op == Alteration.BAKE || contact(op) || op == Alteration.BURN_TREE;
    }

    /** Whether the op is one of the contact grades. */
    public static boolean contact(Alteration op) {
        return op == Alteration.CONTACT || op == Alteration.CONTACT_AUREOLE || op == Alteration.CONTACT_INNER;
    }

    /**
     * Where quartz sand recrystallises to quartzite at a contact (°C): about 500 (block palette;
     * verify). Hornfels starts at the aureole grade, {@link HeatField#AUREOLE_C}.
     */
    public static final double QUARTZITE_C = 500;

    /**
     * The contact grade of a block beside a body of molten rock: the highest temperature the far side
     * of the block reaches, by conduction from a sheet of half-thickness {@code halfThicknessM} at
     * {@code magmaC} into wall rock at {@code wallC} ({@link #peakShare}). A block becomes contact rock
     * only where all of it got there, as a block is glass only where all of it cooled fast enough.
     */
    public static Alteration contact(double magmaC, double wallC, double halfThicknessM, double blockM) {
        double peak = wallC + peakShare(blockM, halfThicknessM) * Math.max(0, magmaC - wallC);
        return peak >= QUARTZITE_C ? Alteration.CONTACT_INNER : peak >= HeatField.AUREOLE_C ? Alteration.CONTACT_AUREOLE : Alteration.CONTACT;
    }

    /**
     * The highest temperature reached at a distance {@code d} from the contact of a sheet of
     * half-thickness L emplaced at once, as a share of the step from the wall's temperature to the
     * magma's: conduction alone, no latent heat and no flow through the sheet (both would heat more;
     * Jaeger 1964). T = ½[erf((2L + d)/s) − erf(d/s)] with s = 2√(κt); its peak in time is at
     * s² = 4L(L + d)/ln((2L + d)/d). ½ at the contact.
     */
    public static double peakShare(double d, double halfThicknessM) {
        if (!(halfThicknessM > 0)) return 0;
        if (!(d > 0)) return 0.5;
        double far = 2 * halfThicknessM + d;
        double s = Math.sqrt(4 * halfThicknessM * (halfThicknessM + d) / Math.log(far / d));
        return 0.5 * (DikeMechanics.erf(far / s) - DikeMechanics.erf(d / s));
    }

    /**
     * The kind a block becomes under an alteration, by what it is, or null where no kind rule applies
     * (the id rules of {@link #target} may). Contact rock (block palette):
     * <ul>
     * <li>fine-grained rock at the aureole grade becomes HORNFELS: the fine volcanic kinds, tuff, and
     * stone and deepslate by id ({@code ROCK} and {@code DENSE_ROCK} also hold cobble, bricks and the like);
     * <li>sandstone in the inner aureole becomes QUARTZITE;
     * <li>coarse and medium igneous rock stays: it already holds a high-temperature assemblage.
     * </ul>
     *
     * @param vanillaId the block's id, or null where the palette does not name it
     */
    public static BlockKind product(Alteration op, BlockKind kind, String vanillaId) {
        if (op == Alteration.ARGILLIZE) return argillic(kind, vanillaId);
        if (op != Alteration.CONTACT_AUREOLE && op != Alteration.CONTACT_INNER) return null;
        return switch (kind) {
            case BASALT, PILLOW, ANDESITE, DACITE, RHYOLITE, SCORIA, RED_SCORIA, TUFF, HYALOCLASTITE -> BlockKind.HORNFELS;
            case ROCK -> (NS + "stone").equals(vanillaId) ? BlockKind.HORNFELS : null;
            case DENSE_ROCK -> (NS + "deepslate").equals(vanillaId) ? BlockKind.HORNFELS : null;
            case SEDIMENT -> op == Alteration.CONTACT_INNER && (NS + "sandstone").equals(vanillaId) ? BlockKind.QUARTZITE : null;
            default -> null;
        };
    }

    /**
     * What acid gas turns to argillic rock: rock with feldspar or volcanic glass to leach, of every grain
     * class, and the world's own stone, deepslate and tuff by id ({@code ROCK} and {@code DENSE_ROCK}
     * also hold cobble, bricks and the like, which are left). Ash and pumice are glass and leach. Not
     * loose soil, sand, gravel or debris (no rule; flag), not obsidian (glass leaches, but the block is
     * kept for what it is), not ore, sulfur or clay, and not argillic rock again.
     */
    private static BlockKind argillic(BlockKind kind, String vanillaId) {
        return switch (kind) {
            case BASALT, PILLOW, ANDESITE, DACITE, RHYOLITE, SCORIA, RED_SCORIA, TUFF, HYALOCLASTITE, ASH, PUMICE, DOLERITE, GABBRO, MICRODIORITE, DIORITE,
                    GRANODIORITE, MICROGRANITE, GRANITE, HORNFELS -> BlockKind.ARGILLIC;
            case ROCK -> (NS + "stone").equals(vanillaId) ? BlockKind.ARGILLIC : null;
            case DENSE_ROCK -> (NS + "deepslate").equals(vanillaId) ? BlockKind.ARGILLIC : null;
            default -> null;
        };
    }

    /**
     * The id of the block that {@code blockId} becomes under an alteration, or null where it stays
     * what it is.
     *
     * @param blockId a namespaced id in lower case, as "minecraft:stone"
     */
    public static String target(Alteration op, String blockId) {
        if (blockId == null || !blockId.startsWith(NS)) return null;
        String name = blockId.substring(NS.length());
        String to = switch (op) {
            case BAKE -> bake(name);
            case CONTACT, CONTACT_AUREOLE, CONTACT_INNER -> bake(name);
            case OXIDIZE -> oxidize(name);
            case SCORCH -> scorch(name);
            case MELT_SNOW -> melt(name);
            case SINK_ICE -> melt(name) != null ? "air" : null;
            case EVAPORATE -> name.equals("water") ? "air" : null;
            case MOSS -> mossy(name);
            case SOIL -> soil(name);
            case HERB -> name.equals("coarse_dirt") || name.equals("dirt") ? "grass_block" : null;
            case KILL_PLANT, KILL_TREE, BURN_TREE, ARGILLIZE, COLLAPSE, CROP_LOSS, TOPPLE, CHAR, WRECK, SHRUB, TREE -> null;
        };
        return to == null ? null : NS + to;
    }

    /**
     * The id of the block a succession op lays on top of {@code blockId}, in the air over it, or null: a moss carpet where
     * the block has no mossy variant ({@link Alteration#MOSS}), short grass on a grass block ({@link Alteration#HERB}).
     * Vanilla's mossy blocks are only cobblestone and stone bricks, so on the palette's rock moss is a carpet.
     *
     * @param blockId the block's id after {@link #target} applied, as "minecraft:grass_block"
     */
    public static String above(Alteration op, String blockId) {
        if (blockId == null) return null;
        return switch (op) {
            case MOSS -> target(Alteration.MOSS, blockId) == null && !blockId.startsWith(NS + "mossy_") ? NS + "moss_carpet" : null;
            case HERB -> (NS + "grass_block").equals(blockId) ? NS + "short_grass" : null;
            default -> null;
        };
    }

    /**
     * Whether a palette kind weathers to soil under {@link Alteration#SOIL}: the volcanic rock and tephra deposits lie in
     * (lava rock, scoria, pumice, ash, tuff, debris). For a host that places its own blocks for them, which have no
     * vanilla id rule; the block becomes coarse dirt. Obsidian is left: glass this dense weathers slowest (flag).
     */
    public static boolean weathers(BlockKind kind) {
        return switch (kind) {
            case BASALT, PILLOW, ANDESITE, DACITE, RHYOLITE, SCORIA, RED_SCORIA, PUMICE, ASH, TUFF, HYALOCLASTITE, DEBRIS -> true;
            default -> false;
        };
    }

    /** Cobblestone and stone bricks grow their mossy variant, with their walls, slabs and stairs. */
    private static String mossy(String name) {
        if (name.equals("cobblestone") || name.equals("cobblestone_wall") || name.equals("cobblestone_slab")
                || name.equals("cobblestone_stairs") || name.equals("stone_bricks") || name.equals("stone_brick_wall")
                || name.equals("stone_brick_slab") || name.equals("stone_brick_stairs")) return "mossy_" + name;
        return null;
    }

    /**
     * The palette's vanilla stand-ins for volcanic rock and tephra ({@code platform.Palette}) weather to coarse dirt: basalt,
     * smooth basalt and blackstone (lava rock, scoria), andesite, granite (rhyolite), tuff, gravel (debris) and the
     * concrete powders of ash and pumice. The soil an old ground keeps is left as it is.
     */
    private static String soil(String name) {
        return switch (name) {
            case "basalt", "smooth_basalt", "blackstone", "andesite", "granite", "tuff", "gravel", "black_concrete_powder", "gray_concrete_powder",
                    "light_gray_concrete_powder", "white_concrete_powder" -> "coarse_dirt";
            default -> null;
        };
    }

    /** For a host whose block names are upper-case enum constants. */
    public static String id(String enumName) {
        return NS + enumName.toLowerCase(Locale.ROOT);
    }

    /** Soil loses its organics, clay fires, the silverfish in infested stone dies and leaves the stone. */
    private static String bake(String name) {
        if (name.equals("dirt") || name.equals("rooted_dirt") || name.equals("grass_block") || name.equals("podzol")
                || name.equals("farmland") || name.equals("dirt_path") || name.equals("mycelium")) return "coarse_dirt";
        if (name.equals("clay")) return "terracotta";
        if (name.startsWith("infested_")) {
            String host = name.substring("infested_".length());
            return host.equals("chiseled_stone_bricks") || host.equals("cracked_stone_bricks") || host.equals("mossy_stone_bricks")
                    || host.equals("stone_bricks") || host.equals("cobblestone") || host.equals("deepslate") ? host : "stone";
        }
        return null;
    }

    /** Living ground dries to bare dirt. */
    private static String scorch(String name) {
        if (name.equals("grass_block") || name.equals("podzol") || name.equals("mycelium") || name.equals("farmland")
                || name.equals("moss_block") || name.equals("pale_moss_block") || name.equals("rooted_dirt") || name.equals("mud")) return "dirt";
        return null;
    }

    /** Snow goes, ice becomes the water it is. Powder snow is snow; packed and blue ice are ice. */
    private static String melt(String name) {
        if (name.equals("snow") || name.equals("snow_block") || name.equals("powder_snow")) return "air";
        if (name.equals("ice") || name.equals("frosted_ice") || name.equals("packed_ice") || name.equals("blue_ice")) return "water";
        return null;
    }

    /** Copper weathers one stage; waxed copper is sealed and stays. */
    private static String oxidize(String name) {
        if (!name.contains("copper") || name.startsWith("waxed_") || name.startsWith("raw_") || name.endsWith("_ore")) return null;
        if (name.startsWith("oxidized_")) return null;
        if (name.startsWith("weathered_")) return "oxidized_" + name.substring("weathered_".length());
        if (name.startsWith("exposed_")) return "weathered_" + name.substring("exposed_".length());
        // the unweathered block is "copper_block", its weathered stages drop the "_block"
        if (name.equals("copper_block")) return "exposed_copper";
        if (name.startsWith("copper_") || name.startsWith("cut_copper") || name.startsWith("chiseled_copper")) return "exposed_" + name;
        return null;
    }
}
