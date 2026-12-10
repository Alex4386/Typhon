package me.alex4386.typhon.core.express;

import java.util.Locale;

/**
 * The metamorphic conversions of the legacy plugin ({@code VolcanoMetamorphism}) as one table of
 * block-id rules that both hosts apply: a host turns a block into its namespaced id, asks
 * {@link #target}, and sets the block of the id it gets. Ids are vanilla's; a block of another
 * namespace has no rule.
 *
 * <p>Plants are not in the table as ids (there are hundreds, and mods add more): the host knows
 * what burns and what is a tree, asks {@link #plants} what the alteration does to them, and runs
 * its own routine (a tree is killed or removed as a whole).
 *
 * <p>The legacy rules, kept: dirt, grass, podzol and farmland dry to coarse dirt, coarse dirt
 * hardens to stone; cobblestone, gravel and infested stone weld to stone; sand becomes sandstone,
 * red sand red sandstone, clay terracotta. The legacy code also meant stone in contact with lava
 * to become rock of the magma and copper to weather, but returned before it reached either; both
 * are rules here ({@link Alteration#CONTACT} makes stone deepslate, the contact hornfels of a
 * vanilla crust; {@link Alteration#OXIDIZE} moves copper one stage on).
 */
public final class AlterationTable {
    private AlterationTable() {}

    /** What an alteration does to plants: nothing, kills them where they stand (leaves go, wood chars), or removes them. */
    public enum Plants { KEEP, KILL, REMOVE }

    private static final String NS = "minecraft:";

    public static Plants plants(Alteration op) {
        return switch (op) {
            case BAKE, KILL_TREE -> Plants.KILL;
            case CONTACT, BURN_TREE -> Plants.REMOVE;
            case OXIDIZE, SCORCH, KILL_PLANT, MELT_SNOW, EVAPORATE -> Plants.KEEP;
        };
    }

    /**
     * Whether small plants (grass, flowers, crops, saplings, mushrooms) go under the alteration.
     * Where {@link #burnables} is false the host leaves everything else that burns alone: a plank
     * floor is not a plant.
     */
    public static boolean herbs(Alteration op) {
        return switch (op) {
            case BAKE, CONTACT, KILL_PLANT, KILL_TREE, BURN_TREE -> true;
            case OXIDIZE, SCORCH, MELT_SNOW, EVAPORATE -> false;
        };
    }

    /** Whether everything that burns goes, built or grown: only at the temperatures that light wood. */
    public static boolean burnables(Alteration op) {
        return op == Alteration.BAKE || op == Alteration.CONTACT || op == Alteration.BURN_TREE;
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
            case CONTACT -> name.equals("stone") ? "deepslate" : bake(name);
            case OXIDIZE -> oxidize(name);
            case SCORCH -> scorch(name);
            case MELT_SNOW -> melt(name);
            case EVAPORATE -> name.equals("water") ? "air" : null;
            case KILL_PLANT, KILL_TREE, BURN_TREE -> null;
        };
        return to == null ? null : NS + to;
    }

    /** For a host whose block names are upper-case enum constants. */
    public static String id(String enumName) {
        return NS + enumName.toLowerCase(Locale.ROOT);
    }

    private static String bake(String name) {
        if (name.equals("coarse_dirt")) return "stone";
        if (name.equals("dirt") || name.equals("rooted_dirt") || name.equals("grass_block") || name.equals("podzol")
                || name.equals("farmland") || name.equals("dirt_path") || name.equals("mycelium")) return "coarse_dirt";
        if (name.equals("sand")) return "sandstone";
        if (name.equals("red_sand")) return "red_sandstone";
        if (name.equals("clay")) return "terracotta";
        if (name.equals("gravel") || name.equals("cobblestone") || name.equals("mossy_cobblestone")) return "stone";
        if (name.startsWith("infested_")) return name.equals("infested_deepslate") ? "deepslate" : "stone";
        if (name.equals("cobbled_deepslate")) return "deepslate";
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
