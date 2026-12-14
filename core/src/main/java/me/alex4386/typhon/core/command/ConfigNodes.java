package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.command.ConfigNode.Kind;
import me.alex4386.typhon.core.command.ConfigNode.Owner;
import me.alex4386.typhon.core.command.ConfigNode.Type;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Every config node, registered once. Settings and nodes share one key space under {@code set}, so
 * a group prefix belongs to exactly one kind: registration fails on a clash ({@link #check}).
 */
public final class ConfigNodes {
    private ConfigNodes() {}

    /** The style names a user types: the classifier's styles in lower case. */
    public static final List<String> STYLES;
    static {
        List<String> styles = new ArrayList<>();
        for (EruptionClassifier.Style s : EruptionClassifier.Style.values()) styles.add(s.name().toLowerCase(Locale.ROOT));
        STYLES = List.copyOf(styles);
    }

    private static final Map<String, ConfigNode> VOLCANO = new LinkedHashMap<>(), VENT = new LinkedHashMap<>();

    private static ConfigNode add(ConfigNode n) {
        Map<String, ConfigNode> map = n.kind() == Kind.VOLCANO ? VOLCANO : VENT;
        if (map.containsKey(n.key())) throw new IllegalArgumentException("node registered twice: " + n.key());
        map.put(n.key(), n);
        return n;
    }

    private static ConfigNode number(String key, Kind kind, Owner owner, double min, double max, String unit, String inherits, String def,
                                     String description) {
        return add(new ConfigNode(key, Type.NUMBER, min, max, unit, description, kind, owner, null, inherits, def));
    }

    private static ConfigNode integer(String key, Kind kind, Owner owner, double min, double max, String unit, String def, String description) {
        return add(new ConfigNode(key, Type.INTEGER, min, max, unit, description, kind, owner, null, null, def));
    }

    private static ConfigNode toggle(String key, Kind kind, Owner owner, String inherits, String def, String description) {
        return add(new ConfigNode(key, Type.TOGGLE, 0, 1, "", description, kind, owner, null, inherits, def));
    }

    // ---- the site: what the deep source is supplied with (volcano) --------------------------------

    public static final ConfigNode SOURCE_SILICA = number("source.silica", Kind.VOLCANO, Owner.CORE, 40, 80, "wt%", null,
            "the site's", "SiO2 of the magma the deep source is supplied with");
    public static final ConfigNode SOURCE_TEMPERATURE = number("source.temperature", Kind.VOLCANO, Owner.CORE, 600, 1500, "°C", null,
            "the site's", "Temperature of the supplied magma");
    public static final ConfigNode SOURCE_WATER = number("source.water", Kind.VOLCANO, Owner.CORE, 0, 10, "wt%", null,
            "the site's", "Dissolved water of the supplied magma (basalt 0.5–1, andesite 2–4, rhyolite 4–6)");
    public static final ConfigNode SOURCE_CO2 = number("source.co2", Kind.VOLCANO, Owner.CORE, 0, 5, "wt%", null,
            "the site's", "Dissolved CO2 of the supplied magma");
    public static final ConfigNode SOURCE_SULFUR = number("source.sulfur", Kind.VOLCANO, Owner.CORE, 0, 2, "wt%", null,
            "the site's", "Dissolved sulfur of the supplied magma");
    public static final ConfigNode SOURCE_CHLORINE = number("source.chlorine", Kind.VOLCANO, Owner.CORE, 0, 2, "wt%", null,
            "the site's", "Cl of the supplied magma; until set, what the setting's mantle melt carries");
    public static final ConfigNode SOURCE_FLUORINE = number("source.fluorine", Kind.VOLCANO, Owner.CORE, 0, 2, "wt%", null,
            "the site's", "F of the supplied magma; until set, what the setting's mantle melt carries (MORB 0.01–0.03)");

    // ---- volcano switches of the host engines -------------------------------------------------------

    public static final ConfigNode LAVA_ACCEPT_POURED = toggle("lava.acceptPoured", Kind.VOLCANO, Owner.HOST, null, "off",
            "Whether lava a player pours near a vent joins the volcano's lava field");
    public static final ConfigNode LAVA_ALLOW_PICK_UP = toggle("lava.allowPickUp", Kind.VOLCANO, Owner.HOST, null, "off",
            "Whether players may take the volcano's lava with a bucket");
    public static final ConfigNode RECOVERY_ENABLED = toggle("recovery.enabled", Kind.VOLCANO, Owner.HOST, null, "on",
            "Whether plants return to the volcano's cooled ground (primary succession)");
    public static final ConfigNode RECOVERY_SOIL_CHANCE = number("recovery.soilChance", Kind.VOLCANO, Owner.HOST, 0, 1, "fraction", null,
            "0.5", "Chance per recovery pass that bare rock weathers to soil (a legacy roll, until the succession stage)");
    public static final ConfigNode RECOVERY_TREE_CHANCE = number("recovery.treeChance", Kind.VOLCANO, Owner.HOST, 0, 1, "fraction", null,
            "0.1", "Chance per recovery pass that a tree grows on soil (a legacy roll, until the succession stage)");

    // ---- a vent's own magma and its manual flux ------------------------------------------------------

    public static final ConfigNode MAGMA_SILICA = number("magma.silica", Kind.VENT, Owner.CORE, 40, 80, "wt%", "source.silica",
            "inherit", "SiO2 of this vent's own magma (intrusions, a guided start without a reservoir)");
    public static final ConfigNode MAGMA_TEMPERATURE = number("magma.temperature", Kind.VENT, Owner.CORE, 600, 1500, "°C", "source.temperature",
            "inherit", "Temperature of this vent's own magma");
    public static final ConfigNode MAGMA_WATER = number("magma.water", Kind.VENT, Owner.CORE, 0, 10, "wt%", "source.water",
            "inherit", "Dissolved water of this vent's own magma (basalt 0.5–1, andesite 2–4, rhyolite 4–6 wt%)");
    public static final ConfigNode MAGMA_CO2 = number("magma.co2", Kind.VENT, Owner.CORE, 0, 5, "wt%", "source.co2",
            "inherit", "Dissolved CO2 of this vent's own magma");
    public static final ConfigNode MAGMA_SULFUR = number("magma.sulfur", Kind.VENT, Owner.CORE, 0, 2, "wt%", "source.sulfur",
            "inherit", "Dissolved sulfur of this vent's own magma");
    public static final ConfigNode MAGMA_CHLORINE = number("magma.chlorine", Kind.VENT, Owner.CORE, 0, 2, "wt%", "source.chlorine",
            "inherit", "Cl of this vent's own magma");
    public static final ConfigNode MAGMA_FLUORINE = number("magma.fluorine", Kind.VENT, Owner.CORE, 0, 2, "wt%", "source.fluorine",
            "inherit", "F of this vent's own magma");
    public static final ConfigNode LAVA_SUPPLY = number("lava.supply", Kind.VENT, Owner.CORE, 0, 1e7, "m³/s", null,
            "0", "Dense-rock flux a manual start at this vent holds; 0 = what the conduit carries at a typical overpressure");
    public static final ConfigNode ERUPTION_STYLE = add(new ConfigNode("eruption.style", Type.CHOICE, 0, 0, "",
            "Style a guided start without a style asks for; the solver finds the conditions, nothing is forced", Kind.VENT, Owner.CORE,
            withNone(STYLES), null, "none"));
    public static final ConfigNode ERUPTION_KEEP_STYLE = toggle("eruption.keepStyle", Kind.VENT, Owner.CORE, null, "on",
            "Whether a guided eruption is solved again when its surroundings change the observed style (the sea reaches the vent, ...)");

    // ---- a vent's host engines (Paper) ------------------------------------------------------------------

    public static final ConfigNode BOMBS_POWER_MIN = number("bombs.power.min", Kind.VENT, Owner.HOST, 0, 100, "", null, "1",
            "Smallest explosion power of a landing bomb (a legacy range, flagged)");
    public static final ConfigNode BOMBS_POWER_MAX = number("bombs.power.max", Kind.VENT, Owner.HOST, 0, 100, "", null, "1",
            "Largest explosion power of a landing bomb (a legacy range, flagged)");
    public static final ConfigNode BOMBS_RADIUS_MIN = integer("bombs.radius.min", Kind.VENT, Owner.HOST, 0, 64, "blocks", "1",
            "Smallest bomb radius (a legacy range, flagged)");
    public static final ConfigNode BOMBS_RADIUS_MAX = integer("bombs.radius.max", Kind.VENT, Owner.HOST, 0, 64, "blocks", "1",
            "Largest bomb radius (a legacy range, flagged)");
    public static final ConfigNode BOMBS_INTERVAL = integer("bombs.interval", Kind.VENT, Owner.HOST, 0, 72000, "ticks", "20",
            "Ticks between two bomb salvos (a legacy timer, flagged)");
    public static final ConfigNode BOMBS_BASE_Y = add(new ConfigNode("bombs.baseY", Type.AUTO, -30_000_000, 30_000_000, "Y",
            "Height bombs are launched from; auto: the vent's summit", Kind.VENT, Owner.HOST, null, null, "auto"));
    public static final ConfigNode BOMBS_COUNT_MIN = integer("bombs.count.min", Kind.VENT, Owner.HOST, 0, 10_000, "bombs", "0",
            "Fewest bombs of one manual explosion");
    public static final ConfigNode BOMBS_COUNT_MAX = integer("bombs.count.max", Kind.VENT, Owner.HOST, 0, 10_000, "bombs", "0",
            "Most bombs of one manual explosion");
    public static final ConfigNode EXPLOSION_SIZE = integer("explosion.size", Kind.VENT, Owner.HOST, 0, 100, "", "1",
            "Power of the explosions at the vent");
    public static final ConfigNode EXPLOSION_DAMAGE_SIZE = integer("explosion.damageSize", Kind.VENT, Owner.HOST, 0, 100, "", "0",
            "Power of the explosions at the vent that break blocks");
    public static final ConfigNode VENT_RADIUS = integer("vent.radius", Kind.VENT, Owner.HOST, 1, 1000, "blocks", "20",
            "Crater radius of the vent");
    public static final ConfigNode VENT_SHAPE = add(new ConfigNode("vent.shape", Type.CHOICE, 0, 0, "", "Crater or fissure; never changes the angle",
            Kind.VENT, Owner.HOST, List.of("crater", "fissure"), null, "crater"));
    public static final ConfigNode VENT_FISSURE_LENGTH = integer("vent.fissure.length", Kind.VENT, Owner.HOST, 1, 10_000, "blocks", "10",
            "Length of a fissure vent");
    public static final ConfigNode VENT_FISSURE_ANGLE = add(new ConfigNode("vent.fissure.angle", Type.AUTO, -360, 360, "°",
            "Direction of a fissure vent; auto: the direction you look in (not from the web)", Kind.VENT, Owner.HOST, null, null, "0"));
    public static final ConfigNode SLIDE_ANGLE = add(new ConfigNode("slide.angle", Type.AUTO, -360, 360, "°",
            "Direction of a landslide; auto: the steepest descending flank around the vent", Kind.VENT, Owner.HOST, null, null, "auto"));
    public static final ConfigNode RECOVERY_ENABLED_VENT = toggle("recovery.enabled", Kind.VENT, Owner.HOST, "recovery.enabled", "inherit",
            "Whether plants return to this vent's cooled ground; follows the volcano unless set");

    private static List<String> withNone(List<String> styles) {
        List<String> list = new ArrayList<>(styles);
        list.add("none");
        return list;
    }

    /** The node of a volcano or a vent with that key, or null. */
    public static ConfigNode get(Kind kind, String key) {
        return (kind == Kind.VOLCANO ? VOLCANO : VENT).get(key);
    }

    public static List<ConfigNode> all(Kind kind) {
        return Collections.unmodifiableList(new ArrayList<>((kind == Kind.VOLCANO ? VOLCANO : VENT).values()));
    }

    /** Group prefixes that belong to settings. */
    public static Set<String> settingGroups() {
        Set<String> groups = new LinkedHashSet<>();
        for (Setting s : Settings.all()) groups.add(s.key.substring(0, s.key.indexOf('.')));
        return groups;
    }

    /** Group prefixes that belong to nodes. */
    public static Set<String> nodeGroups() {
        Set<String> groups = new LinkedHashSet<>();
        for (ConfigNode n : VOLCANO.values()) groups.add(n.group());
        for (ConfigNode n : VENT.values()) groups.add(n.group());
        return groups;
    }

    /**
     * Fails when a group prefix is both a setting's and a node's, so that a key under {@code set}
     * names exactly one thing.
     */
    public static void check() {
        Set<String> clash = new LinkedHashSet<>(settingGroups());
        clash.retainAll(nodeGroups());
        if (!clash.isEmpty()) throw new IllegalStateException("settings and nodes share the group(s) " + clash);
    }

    static {
        check();
    }
}
