package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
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
        ServerLifecycleEvents.SERVER_STOPPING.register(TyphonMod::save);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            volcanoes.clear();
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

    private static void tick(MinecraftServer server) {
        if (server.getTickCount() % PERIOD_TICKS != 0) return;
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
        for (FabricVolcano volcano : volcanoes.values()) {
            if (volcano.lava.holds(pos.getX(), pos.getY(), pos.getZ())
                    && volcano.dimension.equals(level.dimension().identifier().toString())) return true;
        }
        return false;
    }

    private static void announce(MinecraftServer server, String message) {
        LOGGER.info(message);
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Typhon] " + message), false);
    }

    public static Path saveFile(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("typhon").resolve("volcanoes.json");
    }

    private static void load(MinecraftServer server) {
        volcanoes.clear();
        Path file = saveFile(server);
        try {
            volcanoes.putAll(FabricVolcano.load(file));
            LOGGER.info("Loaded {} volcano(es) from {}", volcanoes.size(), file);
        } catch (IOException e) {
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
