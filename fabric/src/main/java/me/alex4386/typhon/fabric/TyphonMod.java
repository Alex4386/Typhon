package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.lava.LavaWorld;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.world.LavaLevelObserver;
import me.alex4386.typhon.core.world.WorldReads;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.VisualProtocol;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The server half of the mod, on a dedicated server and on the integrated server of a single-player
 * world alike: steps the volcanoes of the world, keeps them in the world save, and sends their state
 * to the clients that have the mod.
 */
public final class TyphonMod implements ModInitializer {
    public static final String MOD_ID = "typhon";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /** Server ticks between two steps of the volcanoes, and between two states sent to clients. */
    public static final long PERIOD_TICKS = 10;

    /** What a user could expect and does not get yet; said in the command feedback. */
    public static final String NOT_SIMULATED = "The magma system (chamber, unrest, vent output) and the lava it erupts "
            + "run, and lava is placed as blocks. Not simulated here yet: bombs, ash fall, pyroclastic flows, calderas.";

    /** The volcanoes of the running server, by name. Server thread only. */
    public static final Map<String, FabricVolcano> volcanoes = new LinkedHashMap<>();
    /** The settings every world inherits. shortcut: built-in defaults only until step D reads config/typhon.json. */
    public static final SettingsLayer SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);

    /**
     * What the volcanoes of one dimension share: its settings, its cached world reads and its lava.
     * shortcut: the lava is in memory only, and the reads are not told about block changes (they are
     * re-read every {@code LavaConfig.terrainRefreshSteps}); both come with the world runtime of step D.
     */
    public record Dimension(String id, FabricWorld world, SettingsLayer settings, WorldReads reads, LavaWorld lava) {}

    /** By dimension id. Server thread only. */
    private static final Map<String, Dimension> dimensions = new HashMap<>();

    public static Dimension dimension(ServerLevel level) {
        return dimensions.computeIfAbsent(level.dimension().identifier().toString(), id -> {
            FabricWorld world = new FabricWorld(level);
            WorldReads reads = new WorldReads(world);
            return new Dimension(id, world, new SettingsLayer(SettingsLayer.Level.WORLD, id, SETTINGS,
                    LavaLevelObserver.profile(world)), reads, new LavaWorld(reads));
        });
    }

    /** Takes a volcano off the server: its lava field (freeze it first) and its settings go with it. */
    public static void remove(MinecraftServer server, FabricVolcano volcano) {
        volcanoes.remove(volcano.name);
        volcano.settings.detach();
        Dimension in = dimensions.get(volcano.dimension);
        if (in != null) in.lava().remove(volcano.lava);
    }
    /** Players who said hello, with the protocol version agreed with them. Server thread only. */
    private static final Map<UUID, Integer> modPlayers = new HashMap<>();

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(VisualPayload.TYPE,
                (payload, context) -> onMessage(context.player(), payload));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> modPlayers.remove(handler.player.getUUID()));

        ServerLifecycleEvents.SERVER_STARTED.register(TyphonMod::load);
        ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> save(server));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            freeze(server);
            save(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            clear();
            modPlayers.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(TyphonMod::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, selection) -> TyphonCommand.register(dispatcher));
    }

    private static void onMessage(ServerPlayer player, VisualPayload payload) {
        try {
            if (!(VisualProtocol.decode(payload.data()) instanceof Hello hello)) return; // clients only say hello
            int version = VisualProtocol.agree(hello.version());
            if (version == 0) return;
            modPlayers.put(player.getUUID(), version);
            ServerPlayNetworking.send(player, new VisualPayload(new Hello(version, "typhon-fabric " + version())));
        } catch (IOException e) {
            // broken: ignore, as any other unknown payload
        }
    }

    public static String version() {
        return FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("?");
    }

    public static ServerLevel level(MinecraftServer server, FabricVolcano volcano) {
        Identifier id = Identifier.tryParse(volcano.dimension);
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    private static void clear() {
        for (FabricVolcano volcano : volcanoes.values()) volcano.settings.detach();
        volcanoes.clear();
        for (Dimension in : dimensions.values()) in.settings().detach();
        dimensions.clear();
    }

    /**
     * Lava is not saved yet, so what is molten when the server stops becomes rock where it stands:
     * left as lava blocks it would be vanilla lava after the restart. Lava in chunks that are not
     * loaded stays as it is.
     */
    private static void freeze(MinecraftServer server) {
        for (FabricVolcano volcano : volcanoes.values()) {
            ServerLevel level = level(server, volcano);
            if (level != null) volcano.lava.freezeAll(new FabricWorld(level));
        }
    }

    private static void tick(MinecraftServer server) {
        if (server.getTickCount() % PERIOD_TICKS != 0) return;
        // the lava clock of each dimension runs at its world's time scale, whatever its volcanoes do
        for (Dimension in : dimensions.values()) in.lava().advance(in.world(), Clock.seconds(in.settings(), PERIOD_TICKS));
        for (FabricVolcano volcano : volcanoes.values()) {
            ServerLevel level = level(server, volcano);
            if (level == null) continue; // its dimension is gone (a removed mod or datapack); kept in the save
            if (volcano.enabled) {
                EruptionDriver.Tick tick = volcano.step(level, PERIOD_TICKS);
                if (tick.started()) announce(server, String.format("%s: the chamber wall failed, an eruption has started",
                        volcano.name));
                if (tick.ended()) announce(server, String.format("%s: the conduit froze, the eruption is over (VEI %d)",
                        volcano.name, volcano.driver.system.classifier.vei()));
            }
            volcano.stepLava(level, PERIOD_TICKS);
            if (modPlayers.isEmpty()) continue;
            // shortcut: every volcano of the dimension goes to every player with the mod in it;
            // filter by distance when worlds with many volcanoes show a need.
            VisualPayload state = null;
            for (ServerPlayer player : level.players()) {
                if (!modPlayers.containsKey(player.getUUID())) continue;
                if (state == null) state = new VisualPayload(volcano.snapshot(server.getTickCount()));
                ServerPlayNetworking.send(player, state);
            }
        }
    }

    /**
     * Whether the block here is lava a volcano's lava field put in the world, molten or frozen and not yet
     * written as rock: the field moves it, not the vanilla fluid tick. Other lava in the column is vanilla's.
     */
    public static boolean holdsLava(ServerLevel level, net.minecraft.core.BlockPos pos) {
        if (dimensions.isEmpty()) return false;
        Dimension in = dimensions.get(level.dimension().identifier().toString());
        return in != null && in.lava().holds(pos.getX(), pos.getY(), pos.getZ());
    }

    private static void announce(MinecraftServer server, String message) {
        LOGGER.info(message);
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Typhon] " + message), false);
    }

    public static Path saveFile(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("typhon").resolve("volcanoes.json");
    }

    private static void load(MinecraftServer server) {
        clear();
        Path file = saveFile(server);
        try {
            for (FabricVolcano.Loaded saved : FabricVolcano.load(file).values()) {
                Identifier id = Identifier.tryParse(saved.dimension());
                ServerLevel level = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
                // shortcut: a volcano of a dimension that is gone is not kept (it was, while the scale was in the file);
                // step D keeps volcanoes with their world's save instead
                if (level == null) {
                    LOGGER.warn("Volcano {} is in {}, which this server does not have: not loaded", saved.name(), saved.dimension());
                    continue;
                }
                volcanoes.put(saved.name(), FabricVolcano.place(saved, dimension(level)));
            }
            LOGGER.info("Loaded {} volcano(es) from {}", volcanoes.size(), file);
        } catch (IOException | IllegalArgumentException e) {
            clear();
            // set aside, so the next save does not overwrite what a person could still repair
            Path broken = file.resolveSibling("volcanoes.broken.json");
            LOGGER.error("Could not read {}; moving it to {} and starting without volcanoes", file, broken, e);
            try {
                Files.move(file, broken, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                LOGGER.error("Could not move {}", file, e2);
            }
        }
    }

    public static void save(MinecraftServer server) {
        Path file = saveFile(server);
        if (volcanoes.isEmpty() && !Files.exists(file)) return; // a world that never had a volcano gets no file
        try {
            FabricVolcano.save(file, volcanoes);
        } catch (IOException e) {
            LOGGER.error("Could not save the volcanoes to {}", file, e);
        }
    }
}
