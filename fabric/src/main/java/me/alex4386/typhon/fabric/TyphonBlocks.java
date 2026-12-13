package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.platform.Palette;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ColorRGBA;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The mod's own blocks: one per mod id of the core's palette, where the vanilla block is a stand-in.
 *
 * <p>In vanilla-compatibility mode none is registered, so vanilla clients can join and the world holds
 * only vanilla blocks. The mode is per installation, read once at start: blocks are registered before
 * any world or setting loads, once for every world of the JVM. See {@code docs/v1/block-palette.md}.
 */
public final class TyphonBlocks {
    private TyphonBlocks() {}

    /** The system property that sets the mode, over the config file: {@code -Dtyphon.vanillaCompatibility=true|false}. */
    public static final String PROPERTY = "typhon.vanillaCompatibility";
    /** The key in {@code config/typhon.json}. */
    public static final String KEY = "vanillaCompatibility";

    /**
     * Whether this installation is in vanilla-compatibility mode. A single-player game (the client
     * with its integrated server) is never: it has the mod by definition. A dedicated server is by
     * default, as players without the mod should be able to join (owner decision 6).
     */
    public static final boolean VANILLA_COMPATIBILITY = mode();

    /** The registered blocks by mod id ({@code typhon:dacite}); empty in the mode. */
    private static final Map<String, Block> BLOCKS = new LinkedHashMap<>();

    /**
     * Whether core's writes are the vanilla stand-ins. Always in the mode. Outside it only a game
     * test turns it on, to see what the mode writes without a second server.
     */
    static boolean placeStandIns = VANILLA_COMPATIBILITY;

    private static boolean mode() {
        String property = System.getProperty(PROPERTY);
        if (property != null) return Boolean.parseBoolean(property);
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) return false;
        Path file = FabricLoader.getInstance().getConfigDir().resolve("typhon.json");
        if (Files.isRegularFile(file)) {
            try {
                JsonElement json = JsonParser.parseString(Files.readString(file));
                if (json.isJsonObject()) {
                    JsonObject o = json.getAsJsonObject();
                    if (o.has(KEY)) return o.get(KEY).getAsBoolean();
                }
            } catch (IOException | RuntimeException e) {
                TyphonMod.LOGGER.warn("Could not read {}; vanilla-compatibility mode stays on", file, e);
            }
        }
        return true;
    }

    /** Registers the blocks and their items; nothing in the mode. Called once from the mod's init. */
    static void register() {
        if (VANILLA_COMPATIBILITY) {
            TyphonMod.LOGGER.info("Vanilla-compatibility mode: no typhon: blocks; Typhon writes vanilla stand-ins");
            return;
        }
        for (String id : Palette.modBlocks().keySet()) {
            Identifier name = Identifier.parse(id);
            ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, name);
            Block block = Registry.register(BuiltInRegistries.BLOCK, key, block(id, key));
            ResourceKey<Item> itemKey = ResourceKey.create(Registries.ITEM, name);
            BlockItem item = Registry.register(BuiltInRegistries.ITEM, itemKey,
                    new BlockItem(block, new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()));
            item.registerBlocks(Item.BY_BLOCK, item);
            BLOCKS.put(id, block);
        }
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.NATURAL_BLOCKS).register(out -> {
            for (Block block : BLOCKS.values()) out.accept(block);
        });
    }

    /**
     * A block with the properties of the vanilla block it stands in for, so mining it costs the same
     * in both setups. Where the stand-in is a different material the block takes its own material's:
     * charred wood is wood (an oak log, black), and chromite ore is an ore (iron ore of its host).
     */
    private static Block block(String id, ResourceKey<Block> key) {
        String path = id.substring(id.indexOf(':') + 1);
        return switch (path) {
            case "charred_log" -> new RotatedPillarBlock(BlockBehaviour.Properties.ofLegacyCopy(Blocks.OAK_LOG)
                    .mapColor(MapColor.COLOR_BLACK).setId(key));
            // loose: it falls as sand does, and never hardens in water (not a concrete powder)
            // its dust is the colour of its stand-in, intermediate (grey) ash
            case "ash" -> new ColoredFallingBlock(new ColorRGBA(0xFF000000 | MapColor.COLOR_GRAY.col),
                    BlockBehaviour.Properties.ofLegacyCopy(standIn(id)).setId(key));
            // pumice is loose like ash: it falls, and never hardens in water. White dust, as its stand-in's
            case "pumice" -> new ColoredFallingBlock(new ColorRGBA(0xFF000000 | MapColor.SNOW.col),
                    BlockBehaviour.Properties.ofLegacyCopy(standIn(id)).setId(key));
            // debris is loose as the gravel it stands on, with gravel's dust
            case "debris" -> new ColoredFallingBlock(new ColorRGBA(GRAVEL_DUST), BlockBehaviour.Properties.ofLegacyCopy(standIn(id)).setId(key));
            case "chromite_ore" -> new Block(BlockBehaviour.Properties.ofLegacyCopy(Blocks.IRON_ORE).setId(key));
            case "deepslate_chromite_ore" -> new Block(BlockBehaviour.Properties.ofLegacyCopy(Blocks.DEEPSLATE_IRON_ORE).setId(key));
            default -> new Block(BlockBehaviour.Properties.ofLegacyCopy(standIn(id)).setId(key));
        };
    }

    /** The dust colour of vanilla gravel's falling block ({@code Blocks.GRAVEL}), ARGB. */
    private static final int GRAVEL_DUST = -8356741;

    /**
     * Whether a mod block mines as its vanilla stand-in does (hardness, tool), so a client may show
     * it where the server holds the stand-in and still predict the server's mining. Not so for the
     * blocks of their own material: charred wood (a log, on {@code coal_block}) and chromite ore (iron
     * ore, on stone or deepslate). Those are shown as their stand-ins by a client of such a server.
     */
    public static boolean minesAsStandIn(String modId) {
        String path = modId.substring(modId.indexOf(':') + 1);
        return !path.equals("charred_log") && !path.equals("chromite_ore") && !path.equals("deepslate_chromite_ore");
    }

    /** The vanilla block a mod block is written as in the mode. */
    private static Block standIn(String modId) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.parse(Palette.vanillaOf(modId).vanillaId())).orElseThrow();
    }

    /** The registered blocks by mod id; empty in the mode. */
    public static Map<String, Block> blocks() {
        return Collections.unmodifiableMap(BLOCKS);
    }

    /** Whether the mod's blocks exist in this game. */
    public static boolean registered() {
        return !BLOCKS.isEmpty();
    }

    /** Whether core writes the vanilla stand-ins now. */
    public static boolean placeStandIns() {
        return placeStandIns;
    }

    /**
     * For game tests only: write the stand-ins as the mode does, or the mod's blocks again. Has no
     * effect in the mode, where the mod's blocks do not exist.
     */
    public static void placeStandIns(boolean standIns) {
        placeStandIns = standIns || !registered();
    }
}
