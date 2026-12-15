package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.fabric.TyphonBlocks;

import net.fabricmc.fabric.api.client.datagen.v1.provider.FabricModelProvider;
import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricBlockLootSubProvider;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags;
import net.minecraft.client.data.models.BlockModelGenerators;
import net.minecraft.client.data.models.ItemModelGenerators;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.resource.conditions.v1.ResourceConditions;
import java.util.function.BiConsumer;
import net.minecraft.world.level.block.Block;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Writes the assets and data of the mod's blocks ({@code ./gradlew :fabric:runDatagen}) into
 * {@code src/main/generated}: blockstates, models, item models, lang, loot tables and tags. The
 * output is committed; run it again after a block is added. Textures are not generated here: see
 * {@code tools/textures}.
 */
public final class TyphonDataGenerator implements DataGeneratorEntrypoint {
    @Override
    public void onInitializeDataGenerator(FabricDataGenerator generator) {
        FabricDataGenerator.Pack pack = generator.createPack();
        pack.addProvider(Models::new);
        pack.addProvider(Lang::new);
        pack.addProvider(Loot::new);
        pack.addProvider((FabricPackOutput output) -> new AshFogData(output));
        pack.addProvider((FabricPackOutput output) -> new RadiantHeatData(output));
        Blocks blocks = pack.addProvider(Blocks::new);
        pack.addProvider((FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) -> new ItemTagsOf(output, registries, blocks));
    }

    // ---- which block is what, from its id ----

    private static Map<String, Block> all() {
        return TyphonBlocks.blocks();
    }

    private static String path(String id) {
        return id.substring(id.indexOf(':') + 1);
    }

    private static boolean ore(String id) {
        return id.endsWith("_ore");
    }

    /** Ore in a dark host, as vanilla names its deepslate ores. */
    private static boolean darkHost(String id) {
        return path(id).startsWith("deepslate_");
    }

    /** Magnetite and Fe-Ni sulfide stand in for vanilla iron ore, and drop and count as it does. */
    private static boolean ironOre(String id) {
        return ore(id) && (id.contains("magnetite") || id.contains("sulfide"));
    }

    /** Loose tephra and debris: dug with a shovel, as the powder and gravel they stand on. */
    private static boolean loose(String id) {
        String path = path(id);
        return path.equals("ash") || path.equals("pumice") || path.equals("debris");
    }

    private static boolean wood(String id) {
        return path(id).equals("charred_log");
    }

    /** Solid rock: neither ore, nor loose, nor wood. */
    private static boolean rock(String id) {
        return !ore(id) && !loose(id) && !wood(id);
    }

    private static List<Block> where(Predicate<String> test) {
        return all().entrySet().stream().filter(e -> test.test(e.getKey())).map(Map.Entry::getValue).toList();
    }

    private static ResourceKey<Block> key(Block block) {
        return BuiltInRegistries.BLOCK.getResourceKey(block).orElseThrow();
    }

    // ---- providers ----

    private static final class Models extends FabricModelProvider {
        Models(FabricPackOutput output) {
            super(output);
        }

        @Override
        public void generateBlockStateModels(BlockModelGenerators generators) {
            for (Map.Entry<String, Block> e : all().entrySet()) {
                if (wood(e.getKey())) generators.woodProvider(e.getValue()).log(e.getValue());
                else generators.createTrivialCube(e.getValue());
            }
        }

        @Override
        public void generateItemModels(ItemModelGenerators generators) {
            // block items take their block's model; the respirators are flat items
            generators.generateFlatItem(me.alex4386.typhon.fabric.TyphonItems.dustMask, net.minecraft.client.data.models.model.ModelTemplates.FLAT_ITEM);
            generators.generateFlatItem(me.alex4386.typhon.fabric.TyphonItems.gasMask, net.minecraft.client.data.models.model.ModelTemplates.FLAT_ITEM);
        }
    }

    private static final class Lang extends FabricLanguageProvider {
        Lang(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
            super(output, registries);
        }

        @Override
        public void generateTranslations(HolderLookup.Provider registries, TranslationBuilder builder) {
            for (Map.Entry<String, Block> e : all().entrySet()) builder.add(e.getValue(), name(path(e.getKey())));
            builder.add(me.alex4386.typhon.fabric.TyphonItems.dustMask, "Dust Mask");
            builder.add(me.alex4386.typhon.fabric.TyphonItems.gasMask, "Gas Mask");
            builder.add("key.category.typhon.inspect", "Typhon inspect");
            builder.add("key.typhon.inspect.layer", "Next inspect layer");
            builder.add("key.typhon.inspect.pin", "Pin the block looked at");
            builder.add("key.typhon.inspect.overlay", "Inspect overlay on/off");
            builder.add("key.typhon.inspect.deeper", "Probe one block deeper");
            builder.add("key.typhon.inspect.shallower", "Probe one block shallower");
        }

        /** "deepslate_magnetite_ore" is "Deepslate Magnetite Ore". */
        private static String name(String path) {
            StringBuilder b = new StringBuilder();
            for (String word : path.split("_")) {
                if (!b.isEmpty()) b.append(' ');
                b.append(word.substring(0, 1).toUpperCase(Locale.ROOT)).append(word.substring(1));
            }
            return b.toString();
        }
    }

    private static final class Loot extends FabricBlockLootSubProvider {
        Loot(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
            super(output, registries);
        }

        @Override
        public void generate() {
            for (Map.Entry<String, Block> e : all().entrySet()) {
                if (ironOre(e.getKey())) add(e.getValue(), createOreDrop(e.getValue(), Items.RAW_IRON));
                else dropSelf(e.getValue());
            }
        }

        /**
         * Each table loads only where its block is registered: in vanilla-compatibility mode the
         * files are there and the blocks and items are not, which would fail the load.
         */
        @Override
        public void generate(BiConsumer<ResourceKey<LootTable>, LootTable.Builder> output) {
            super.generate((key, table) -> {
                String path = key.identifier().getPath(); // blocks/<name>
                Identifier block = Identifier.fromNamespaceAndPath(key.identifier().getNamespace(), path.substring(path.indexOf('/') + 1));
                withConditions(output, ResourceConditions.registryContains(Registries.BLOCK, block)).accept(key, table);
            });
        }
    }

    static final class Blocks extends FabricTagsProvider.BlockTagsProvider {
        Blocks(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
            super(output, registries);
        }

        /**
         * Entries are optional: in vanilla-compatibility mode the blocks are not registered while these
         * files still load, and one missing required entry would void the whole tag (and the vanilla
         * tags that include it).
         */
        private void tag(TagKey<Block> tag, Predicate<String> test) {
            var builder = builder(tag);
            for (Block block : where(test)) builder.addOptional(key(block));
        }

        @Override
        protected void addTags(HolderLookup.Provider registries) {
            tag(BlockTags.MINEABLE_WITH_PICKAXE, id -> rock(id) || ore(id));
            tag(BlockTags.MINEABLE_WITH_SHOVEL, TyphonDataGenerator::loose);
            tag(BlockTags.MINEABLE_WITH_AXE, TyphonDataGenerator::wood);
            // as vanilla's iron ore; chromite ore too, an ore of the same hardness
            tag(BlockTags.NEEDS_STONE_TOOL, TyphonDataGenerator::ore);
            // stone of the overworld: moss, sculk and dripstone treat it as stone. Worldgen never meets it.
            tag(BlockTags.BASE_STONE_OVERWORLD, TyphonDataGenerator::rock);
            tag(BlockTags.IRON_ORES, TyphonDataGenerator::ironOre);
            tag(ConventionalBlockTags.ORES, TyphonDataGenerator::ore);
            tag(ConventionalBlockTags.IRON_ORES, TyphonDataGenerator::ironOre);
            tag(ConventionalBlockTags.ORES_IN_GROUND_STONE, id -> ore(id) && !darkHost(id));
            tag(ConventionalBlockTags.ORES_IN_GROUND_DEEPSLATE, id -> ore(id) && darkHost(id));
            // radiant heat (products P29): leaves, grass, needles and flowers light only with a flame next to them (Finney 2015)
            var fine = builder(TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("typhon", "fine_fuel")));
            fine.addOptionalTag(BlockTags.LEAVES).addOptionalTag(BlockTags.SAPLINGS).addOptionalTag(BlockTags.FLOWERS);
            for (net.minecraft.world.level.block.Block b : new net.minecraft.world.level.block.Block[] {net.minecraft.world.level.block.Blocks.SHORT_GRASS,
                    net.minecraft.world.level.block.Blocks.TALL_GRASS, net.minecraft.world.level.block.Blocks.FERN,
                    net.minecraft.world.level.block.Blocks.LARGE_FERN, net.minecraft.world.level.block.Blocks.DEAD_BUSH,
                    net.minecraft.world.level.block.Blocks.BUSH, net.minecraft.world.level.block.Blocks.SHORT_DRY_GRASS,
                    net.minecraft.world.level.block.Blocks.TALL_DRY_GRASS, net.minecraft.world.level.block.Blocks.VINE,
                    net.minecraft.world.level.block.Blocks.LEAF_LITTER, net.minecraft.world.level.block.Blocks.FIREFLY_BUSH,
                    net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH}) fine.add(key(b));
        }
    }

    /**
     * The damage type of radiant heat (products P29), {@code typhon:radiant_heat}, and its vanilla tags:
     * {@code minecraft:is_fire}, so that Fire Resistance and fire-immune mobs keep it off (and Fire
     * Protection cuts it, flagged), and {@code minecraft:bypasses_armor}, since armour is already in the
     * dose's clothing factor. Its message is vanilla's "onFire", so vanilla clients show the death.
     */
    private static final class RadiantHeatData implements net.minecraft.data.DataProvider {
        private final FabricPackOutput output;

        RadiantHeatData(FabricPackOutput output) {
            this.output = output;
        }

        @Override
        public String getName() {
            return "Typhon radiant heat damage type";
        }

        @Override
        public CompletableFuture<?> run(net.minecraft.data.CachedOutput cache) {
            java.nio.file.Path data = output.getOutputFolder(net.minecraft.data.PackOutput.Target.DATA_PACK);
            com.google.gson.JsonObject type = new com.google.gson.JsonObject();
            type.addProperty("effects", "burning");
            type.addProperty("exhaustion", 0.0);
            type.addProperty("message_id", "onFire");
            type.addProperty("scaling", "when_caused_by_living_non_player");
            List<CompletableFuture<?>> all = new java.util.ArrayList<>();
            all.add(net.minecraft.data.DataProvider.saveStable(cache, type, data.resolve("typhon/damage_type/radiant_heat.json")));
            for (String tag : new String[] {"is_fire", "bypasses_armor"}) {
                com.google.gson.JsonObject t = new com.google.gson.JsonObject();
                com.google.gson.JsonArray values = new com.google.gson.JsonArray();
                values.add("typhon:radiant_heat");
                t.add("values", values);
                all.add(net.minecraft.data.DataProvider.saveStable(cache, t, data.resolve("minecraft/tags/damage_type/" + tag + ".json")));
            }
            return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
        }
    }

    private static final class ItemTagsOf extends FabricTagsProvider.ItemTagsProvider {
        ItemTagsOf(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries, Blocks blocks) {
            super(output, registries, blocks);
        }

        @Override
        protected void addTags(HolderLookup.Provider registries) {
            copy(BlockTags.IRON_ORES, ItemTags.IRON_ORES);
            copy(ConventionalBlockTags.ORES, ConventionalItemTags.ORES);
            copy(ConventionalBlockTags.IRON_ORES, ConventionalItemTags.IRON_ORES);
            copy(ConventionalBlockTags.ORES_IN_GROUND_STONE, ConventionalItemTags.ORES_IN_GROUND_STONE);
            copy(ConventionalBlockTags.ORES_IN_GROUND_DEEPSLATE, ConventionalItemTags.ORES_IN_GROUND_DEEPSLATE);
        }
    }
}
