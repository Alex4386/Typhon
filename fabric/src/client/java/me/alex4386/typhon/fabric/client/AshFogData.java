package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.core.products.AshAir;
import me.alex4386.typhon.core.products.Breathing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * The built-in datapack's share of products step P9, shared by the Fabric mod and the Paper plugin (which copies
 * it into its jar): the ash-fog biomes, their biome tags, and the recipes of the respirators.
 *
 * <p>Biomes: for each vanilla overworld biome and fog level, {@code typhon:ash_fog_<level>/<biome>}, tinted from the
 * biome's own colours (decision D31): its climate, water and sounds as they are, its grass and foliage (from the
 * vanilla colour maps, as the client works them out) and sky blended towards ash grey, the fog ash grey and ended
 * at the level's distance ({@link AshAir#FOG_END_BLOCKS}), and falling ash particles. Plus a plain
 * {@code typhon:ash_fog_<level>} for biomes of other packs. They are never placed in the world: the hosts send
 * them by packet only.
 *
 * <p>Recipes: the mod's items where they are registered; in vanilla-compatibility mode and on Paper, vanilla items
 * with item components ({@code typhon:vanilla/...}), marked in their custom data as the hosts read them.
 */
final class AshFogData implements DataProvider {
    /**
     * Colours and shares of the ash-fog biomes: presentation choices (flagged). Fog ash grey; per level the share
     * of ash grey blended into grass and foliage, into the sky, and the chance of a falling-ash particle.
     */
    static final int ASH = 0x8C8A85;
    static final double[] GROUND_SHARE = {0.25, 0.45, 0.65, 0.8}, SKY_SHARE = {0.35, 0.6, 0.8, 0.95};
    static final double[] PARTICLES = {0.01, 0.03, 0.08, 0.2};
    /** The overworld's own sky (its dimension type), for biomes that set none. */
    static final int OVERWORLD_SKY = 0x78A7FF;

    private final PackOutput output;

    AshFogData(PackOutput output) {
        this.output = output;
    }

    @Override
    public String getName() {
        return "Typhon ash-fog biomes and respirator recipes";
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache) {
        Path data = output.getOutputFolder(PackOutput.Target.DATA_PACK).resolve("typhon");
        List<CompletableFuture<?>> all = new ArrayList<>();
        try {
            BufferedImage grass = image("grass"), foliage = image("foliage"), dry = image("dry_foliage");
            JsonObject plains = vanilla("data/minecraft/worldgen/biome/plains.json");
            for (int level = 1; level <= AshAir.LEVELS; level++) {
                all.add(DataProvider.saveStable(cache, variant(plains, level, grass, foliage, dry), data.resolve("worldgen/biome/ash_fog_" + level + ".json")));
                for (JsonElement e : vanilla("data/minecraft/tags/worldgen/biome/is_overworld.json").getAsJsonArray("values")) {
                    String id = e.getAsString();
                    String path = id.substring(id.indexOf(':') + 1);
                    JsonObject biome = vanilla("data/minecraft/worldgen/biome/" + path + ".json");
                    all.add(DataProvider.saveStable(cache, variant(biome, level, grass, foliage, dry),
                            data.resolve("worldgen/biome/ash_fog_" + level + "/" + path + ".json")));
                }
            }
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        for (String tag : new String[] {"ash_fog_allow", "ash_fog_deny"}) {
            JsonObject t = new JsonObject();
            t.add("values", new JsonArray());
            all.add(DataProvider.saveStable(cache, t, data.resolve("tags/worldgen/biome/" + tag + ".json")));
        }
        recipes(cache, data.resolve("recipe"), all);
        return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
    }

    // ---- biomes ----

    private static JsonObject variant(JsonObject biome, int level, BufferedImage grass, BufferedImage foliage, BufferedImage dry) {
        JsonObject out = new JsonObject();
        for (String key : new String[] {"has_precipitation", "temperature", "temperature_modifier", "downfall"})
            if (biome.has(key)) out.add(key, biome.get(key).deepCopy());
        double temperature = Math.clamp(biome.get("temperature").getAsDouble(), 0, 1), downfall = Math.clamp(biome.get("downfall").getAsDouble(), 0, 1);
        JsonObject effects = biome.getAsJsonObject("effects").deepCopy();
        double g = GROUND_SHARE[level - 1], s = SKY_SHARE[level - 1];
        String modifier = effects.has("grass_color_modifier") ? effects.remove("grass_color_modifier").getAsString() : "none";
        int grassColor = effects.has("grass_color") ? color(effects.get("grass_color")) : colormap(grass, temperature, downfall);
        // the client's modifiers, worked out here as the override takes their place
        if (modifier.equals("dark_forest")) grassColor = ((grassColor & 0xFEFEFE) + 0x28340A) >> 1;
        else if (modifier.equals("swamp")) grassColor = 0x6A7039;
        effects.addProperty("grass_color", hex(blend(grassColor, ASH, g)));
        int foliageColor = effects.has("foliage_color") ? color(effects.get("foliage_color")) : colormap(foliage, temperature, downfall);
        effects.addProperty("foliage_color", hex(blend(foliageColor, ASH, g)));
        int dryColor = effects.has("dry_foliage_color") ? color(effects.get("dry_foliage_color")) : colormap(dry, temperature, downfall);
        effects.addProperty("dry_foliage_color", hex(blend(dryColor, ASH, g)));
        out.add("effects", effects);

        JsonObject attributes = new JsonObject();
        JsonObject source = biome.has("attributes") ? biome.getAsJsonObject("attributes") : new JsonObject();
        for (String key : source.keySet()) if (!key.startsWith("minecraft:gameplay/")) attributes.add(key, source.get(key).deepCopy());
        int sky = source.has("minecraft:visual/sky_color") && source.get("minecraft:visual/sky_color").isJsonPrimitive()
                ? color(source.get("minecraft:visual/sky_color")) : OVERWORLD_SKY;
        attributes.addProperty("minecraft:visual/sky_color", hex(blend(sky, ASH, s)));
        attributes.addProperty("minecraft:visual/fog_color", hex(ASH));
        float end = AshAir.FOG_END_BLOCKS[level - 1];
        attributes.add("minecraft:visual/fog_start_distance", modified(0, "minimum"));
        attributes.add("minecraft:visual/fog_end_distance", modified(end, "minimum"));
        attributes.add("minecraft:visual/sky_fog_end_distance", modified(end, "minimum"));
        attributes.add("minecraft:visual/cloud_fog_end_distance", modified(end, "minimum"));
        JsonObject particle = new JsonObject(), type = new JsonObject();
        type.addProperty("type", "minecraft:white_ash");
        particle.add("particle", type);
        particle.addProperty("probability", PARTICLES[level - 1]);
        JsonArray particles = new JsonArray();
        particles.add(particle);
        JsonObject append = new JsonObject();
        append.add("argument", particles);
        append.addProperty("modifier", "append");
        attributes.add("minecraft:visual/ambient_particles", append);
        out.add("attributes", attributes);
        out.add("carvers", new JsonArray());
        out.add("features", new JsonArray());
        return out;
    }

    private static JsonObject modified(double argument, String modifier) {
        JsonObject o = new JsonObject();
        o.addProperty("argument", argument);
        o.addProperty("modifier", modifier);
        return o;
    }

    /** The colour map's pixel for a climate, as the client's {@code GrassColor} and {@code FoliageColor} take it. */
    static int colormap(BufferedImage map, double temperature, double downfall) {
        downfall *= temperature;
        int x = (int) ((1 - temperature) * 255), y = (int) ((1 - downfall) * 255);
        return map.getRGB(x, y) & 0xFFFFFF;
    }

    static int blend(int from, int to, double share) {
        int r = (int) Math.round(((from >> 16) & 255) * (1 - share) + ((to >> 16) & 255) * share);
        int g = (int) Math.round(((from >> 8) & 255) * (1 - share) + ((to >> 8) & 255) * share);
        int b = (int) Math.round((from & 255) * (1 - share) + (to & 255) * share);
        return (r << 16) | (g << 8) | b;
    }

    private static int color(JsonElement e) {
        if (e.getAsJsonPrimitive().isNumber()) return e.getAsInt() & 0xFFFFFF;
        return Integer.parseInt(e.getAsString().substring(1), 16) & 0xFFFFFF;
    }

    private static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%06x", rgb & 0xFFFFFF);
    }

    private static JsonObject vanilla(String path) throws IOException {
        try (InputStream in = AshFogData.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IOException("not on the class path: " + path);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static BufferedImage image(String name) throws IOException {
        String path = "assets/minecraft/textures/colormap/" + name + ".png";
        try (InputStream in = AshFogData.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IOException("not on the class path: " + path);
            return ImageIO.read(in);
        }
    }

    // ---- recipes ----

    private static void recipes(CachedOutput cache, Path dir, List<CompletableFuture<?>> all) {
        // the mod's items, where they are registered
        all.add(DataProvider.saveStable(cache, conditioned(shapeless(List.of("minecraft:paper", "minecraft:paper", "minecraft:string"),
                result("typhon:dust_mask", null)), true), dir.resolve("dust_mask.json")));
        all.add(DataProvider.saveStable(cache, conditioned(shapeless(gasMaskIngredients("typhon:gas_mask"),
                result("typhon:gas_mask", null)), true), dir.resolve("gas_mask.json")));
        // vanilla items with components, where they are not (vanilla-compatibility mode, Paper)
        JsonObject dust = new JsonObject();
        dust.addProperty("minecraft:max_stack_size", 1);
        dust.addProperty("minecraft:max_damage", Breathing.DUST_MASK_DAMAGE);
        dust.add("minecraft:equippable", equippable(null, null));
        common(dust, "Dust mask", Breathing.KIND_DUST_MASK);
        all.add(DataProvider.saveStable(cache, conditioned(shapeless(List.of("minecraft:paper", "minecraft:paper", "minecraft:string"),
                result("minecraft:paper", dust)), false), dir.resolve("vanilla/dust_mask.json")));
        JsonObject gas = new JsonObject();
        gas.addProperty("minecraft:max_damage", Breathing.GAS_MASK_DAMAGE);
        gas.add("minecraft:attribute_modifiers", new JsonArray());
        gas.add("minecraft:equippable", equippable("minecraft:leather", "minecraft:item.armor.equip_leather"));
        common(gas, "Gas mask", Breathing.KIND_GAS_MASK);
        all.add(DataProvider.saveStable(cache, conditioned(shapeless(gasMaskIngredients(null), result("minecraft:leather_helmet", gas)), false),
                dir.resolve("vanilla/gas_mask.json")));
    }

    /** A face piece (a leather cap, or a mask whose cartridge is spent), a glass visor, and a cartridge: charcoal in iron. */
    private static List<Object> gasMaskIngredients(String modMask) {
        List<Object> list = new ArrayList<>();
        if (modMask == null) list.add("minecraft:leather_helmet");
        else list.add(List.of("minecraft:leather_helmet", modMask));
        list.add("minecraft:glass_pane");
        list.add("minecraft:charcoal");
        list.add("minecraft:charcoal");
        list.add("minecraft:iron_ingot");
        return list;
    }

    /**
     * Worn on the head; blows to the wearer do not wear it: its damage shows the filter's wear only. A leather cap keeps
     * its look and sound ({@code asset} and {@code sound} non-null).
     */
    private static JsonObject equippable(String asset, String sound) {
        JsonObject e = new JsonObject();
        e.addProperty("slot", "head");
        if (asset != null) e.addProperty("asset_id", asset);
        if (sound != null) e.addProperty("equip_sound", sound);
        e.addProperty("damage_on_hurt", false);
        return e;
    }

    private static void common(JsonObject components, String name, String kind) {
        components.addProperty("minecraft:damage", 0);
        components.addProperty("minecraft:item_name", name);
        JsonObject ours = new JsonObject();
        ours.addProperty(Breathing.ITEM_KIND, kind);
        JsonObject custom = new JsonObject();
        custom.add(Breathing.ITEM_DATA, ours);
        components.add("minecraft:custom_data", custom);
        // a resource pack may give it its own model; without one it looks like its base item
        JsonObject model = new JsonObject();
        JsonArray strings = new JsonArray();
        strings.add("typhon:" + kind);
        model.add("strings", strings);
        components.add("minecraft:custom_model_data", model);
    }

    private static JsonObject result(String id, JsonObject components) {
        JsonObject r = new JsonObject();
        r.addProperty("id", id);
        if (components != null) r.add("components", components);
        return r;
    }

    private static JsonObject shapeless(List<?> ingredients, JsonObject result) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "minecraft:crafting_shapeless");
        o.addProperty("category", "equipment");
        JsonArray in = new JsonArray();
        for (Object i : ingredients) {
            if (i instanceof List<?> any) {
                JsonArray a = new JsonArray();
                for (Object j : any) a.add((String) j);
                in.add(a);
            } else in.add((String) i);
        }
        o.add("ingredients", in);
        o.add("result", result);
        return o;
    }

    /** Loads with the mod's items ({@code modItems}) or without them; Paper does not read the condition and loads the vanilla ones. */
    private static JsonObject conditioned(JsonObject recipe, boolean modItems) {
        JsonObject contains = new JsonObject();
        contains.addProperty("condition", "fabric:registry_contains");
        contains.addProperty("registry", "minecraft:item");
        JsonArray values = new JsonArray();
        values.add("typhon:dust_mask");
        contains.add("values", values);
        JsonObject condition = contains;
        if (!modItems) {
            condition = new JsonObject();
            condition.addProperty("condition", "fabric:not");
            condition.add("value", contains);
        }
        JsonArray conditions = new JsonArray();
        conditions.add(condition);
        JsonObject out = new JsonObject();
        out.add("fabric:load_conditions", conditions);
        for (String key : recipe.keySet()) out.add(key, recipe.get(key));
        return out;
    }
}
