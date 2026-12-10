package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.GlobalSettingsFile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelData;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The server half of the mod, on a dedicated server and on the integrated server of a single-player
 * world alike: steps the volcanoes of each dimension, keeps them and their lava in the dimension's
 * {@code typhon} folder (the format the Paper plugin uses, written when the server saves), and sends
 * their state to the clients that have the mod.
 */
public final class TyphonMod implements ModInitializer {
    public static final String MOD_ID = "typhon";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /**
     * Server ticks between two steps of the magma systems, and between two states sent to clients.
     * The lava is stepped every tick: its work budget is per step, and its blocks should move smoothly.
     */
    public static final long PERIOD_TICKS = 10;

    /** What a user could expect and does not get yet; said in the command feedback. */

    /** The volcanoes of the running server, by name. Server thread only. */
    public static final Map<String, FabricVolcano> volcanoes = new LinkedHashMap<>();
    /** The settings every world inherits: the overrides in {@link #settingsFile()}. Replaced when a server starts. */
    public static SettingsLayer SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);

    /** The running server, from the moment it starts; null before. */
    static MinecraftServer server;

    /** The open dimensions. */
    static java.util.Collection<Dimension> dimensions() {
        return dimensions.values();
    }

    /** One dimension and what the core runs in it: its settings, cached reads, store, lava and volcanoes. */
    public record Dimension(String id, ServerLevel level, FabricWorld world, WorldRuntime runtime) {}

    /** By level. Server thread only. */
    private static final Map<ServerLevel, Dimension> dimensions = new IdentityHashMap<>();
    /** The writer every dimension's store shares; null while no server runs. */
    private static StoreIo io;
    /** True while the core writes blocks itself: it updates its cached reads directly and is not told again. */
    static boolean coreWrites;

    /** The server-wide setting overrides. Not config/typhon.json: that is the client's, and a client rewrites it. */
    public static Path settingsFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("typhon-server.json");
    }

    private static StoreIo io() {
        if (io == null) {
            io = StoreIo.threaded("Typhon store", (level, message) -> {
                switch (level) {
                    case ERROR -> LOGGER.error(message);
                    case WARNING -> LOGGER.warn(message);
                    default -> LOGGER.info(message);
                }
            });
            SETTINGS = new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
            GlobalSettingsFile.load(settingsFile(), SETTINGS, io);
        }
        return io;
    }

    /** Writes the global overrides; call after changing {@link #SETTINGS}. */
    public static void saveSettings() {
        GlobalSettingsFile.save(settingsFile(), SETTINGS, io());
    }

    /** The dimension of a level, opened on first use: its store is read and its volcanoes join the server's. */
    public static Dimension dimension(ServerLevel level) {
        Dimension in = dimensions.get(level);
        return in != null ? in : open(level);
    }

    private static Dimension open(ServerLevel level) {
        String id = level.dimension().identifier().toString();
        FabricWorld world = new FabricWorld(level);
        WorldRuntime runtime;
        try {
            runtime = WorldRuntime.open(world, id, globalSettings(), io());
        } catch (IOException e) {
            throw new IllegalStateException("Typhon cannot read its files of " + id + " in " + world.saveDirectory(), e);
        }
        // the block changes of this host all reach the cached reads (a mixin on every change of a loaded
        // chunk): nothing has to be read again on a timer
        runtime.lava.terrainRefreshTicks = 0;
        // the inspect line goes above the hotbar; called from the world's tick, on the server thread
        runtime.inspect.display((who, view) -> {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(who);
            if (player != null) player.sendOverlayMessage(Component.literal(view.actionBar()));
        });
        Dimension in = new Dimension(id, level, world, runtime);
        dimensions.put(level, in);
        LevelData.RespawnData spawn = level.getServer().getRespawnData();
        runtime.observeLavaLevel(spawn.pos().getX(), spawn.pos().getZ());
        int loaded = 0;
        for (WorldVolcano volcano : runtime.volcanoes()) {
            // names are one namespace for the whole server, as the commands name a volcano without its dimension
            FabricVolcano other = find(volcano.name());
            if (other != null) {
                LOGGER.error("Volcano {} of {} is not loaded: {} has a volcano of that name ({}). Its files are left alone.",
                        volcano.name(), id, other.dimension, other.name);
                continue;
            }
            volcanoes.put(volcano.name(), new FabricVolcano(volcano, in));
            loaded++;
        }
        if (loaded > 0) LOGGER.info("Loaded {} volcano(es) of {}", loaded, id);
        return in;
    }

    private static SettingsLayer globalSettings() {
        io(); // reads the global overrides first
        return SETTINGS;
    }

    /** The volcano whose name differs from {@code name} at most in case (one folder on Windows and macOS), or null. */
    public static FabricVolcano find(String name) {
        FabricVolcano exact = volcanoes.get(name);
        if (exact != null) return exact;
        for (FabricVolcano volcano : volcanoes.values()) if (volcano.name.equalsIgnoreCase(name)) return volcano;
        return null;
    }

    /**
     * Creates a volcano under x, z of a level, with the scales its world's settings give now.
     *
     * @throws IllegalArgumentException if the name is taken or cannot be a volcano's
     * @throws me.alex4386.typhon.core.settings.UnresolvedSettingException if the world needs an explicit scale first
     */
    public static FabricVolcano create(String name, ServerLevel level, int x, int z) {
        FabricVolcano other = find(name);
        if (other != null) throw new IllegalArgumentException("a volcano named \"" + other.name + "\" exists already");
        Dimension in = dimension(level);
        FabricVolcano volcano = new FabricVolcano(in.runtime().create(name, x, FabricWorld.floor(level, x, z).y(), z), in);
        volcanoes.put(name, volcano);
        return volcano;
    }

    /** Deletes a volcano and its files; freeze its lava first. */
    public static void remove(FabricVolcano volcano) {
        volcanoes.remove(volcano.name);
        volcano.in.runtime().delete(volcano.core);
    }

    /** Saves and closes a dimension: its level unloads, or the server stops. */
    public static void close(ServerLevel level) {
        Dimension in = dimensions.remove(level);
        if (in == null) return;
        volcanoes.values().removeIf(volcano -> volcano.in == in);
        in.runtime().close();
    }

    /** Closes a dimension and opens it again from its files, as a restart of the server would. */
    public static Dimension reopen(ServerLevel level) {
        close(level);
        return open(level);
    }

    /** The dimension of a level if it is open, without opening it: for the hot paths of the mixins. */
    public static Dimension opened(ServerLevel level) {
        return dimensions.isEmpty() ? null : dimensions.get(level);
    }

    /** A block changed, by anything: called from the mixin on every change of a loaded chunk. */
    public static void blockChanged(ServerLevel level, int x, int y, int z) {
        if (coreWrites || dimensions.isEmpty()) return;
        Dimension in = dimensions.get(level);
        if (in != null) in.runtime().blockChanged(x, y, z);
    }

    /** Players with the inspect display on (/typhon inspect), and the layer each looks at. Server thread only. */
    private static final Map<UUID, InspectLayer> inspecting = new HashMap<>();

    /** Turns the inspect display of a player on in that layer, or off (null). */
    public static void inspect(ServerPlayer player, InspectLayer layer) {
        if (layer != null) {
            inspecting.put(player.getUUID(), layer);
            return;
        }
        if (inspecting.remove(player.getUUID()) != null) dimension(player.level()).runtime().inspect.quit(player.getUUID());
    }

    public static InspectLayer inspecting(ServerPlayer player) {
        return inspecting.get(player.getUUID());
    }

    /** How far an inspecting player's look reaches (blocks). */
    private static final double INSPECT_REACH = 64;

    /** Tells each world's inspector what its inspecting players look at; the line comes back with the world's tick. */
    private static void reportLooks(MinecraftServer server) {
        for (var it = inspecting.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, InspectLayer> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) {
                it.remove();
                continue;
            }
            net.minecraft.world.phys.HitResult hit = player.pick(INSPECT_REACH, 1f, false);
            boolean block = hit instanceof net.minecraft.world.phys.BlockHitResult found && found.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK;
            net.minecraft.core.BlockPos at = block ? ((net.minecraft.world.phys.BlockHitResult) hit).getBlockPos() : net.minecraft.core.BlockPos.ZERO;
            dimension(player.level()).runtime().inspect.look(entry.getKey(), entry.getValue(), block, at.getX(), at.getY(), at.getZ());
        }
    }

    /** Players who said hello, with the protocol version agreed with them. Server thread only. */
    private static final Map<UUID, Integer> modPlayers = new HashMap<>();

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(VisualPayload.TYPE,
                (payload, context) -> onMessage(context.player(), payload));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            modPlayers.remove(handler.player.getUUID());
            inspect(handler.player, null);
        });

        // A dimension's runtime lives as long as its level: opened when it loads, saved whenever the
        // server saves (never on a timer of our own), closed when it unloads.
        ServerLevelEvents.LOAD.register((server, level) -> dimension(level));
        ServerLevelEvents.UNLOAD.register((server, level) -> close(level));
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> save());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            for (ServerLevel level : new ArrayList<>(dimensions.keySet())) close(level);
            volcanoes.clear();
            modPlayers.clear();
            inspecting.clear();
            if (io != null) io.close();
            io = null;
        });
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            Dimension in = dimensions.get(level);
            if (in != null) in.runtime().chunkLoaded(chunk.getPos().x(), chunk.getPos().z());
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            Dimension in = dimensions.get(level);
            if (in != null) in.runtime().chunkUnloaded(chunk.getPos().x(), chunk.getPos().z());
        });
        ServerTickEvents.END_SERVER_TICK.register(TyphonMod::tick);
        ServerLifecycleEvents.SERVER_STARTING.register(running -> server = running);
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, selection) ->
                FabricCommands.register(dispatcher, me.alex4386.typhon.core.command.TyphonCommands.build(new FabricActions())));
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

    private static void tick(MinecraftServer server) {
        boolean period = server.getTickCount() % PERIOD_TICKS == 0;
        // Each dimension's clock runs at its world's time scale, and its subsurface engines step inside its
        // slice of budget.tickMillis. One thread owns every chunk here, so what the engines asked of the
        // world is served right after.
        int n = dimensions.size();
        if (!inspecting.isEmpty()) reportLooks(server);
        if (n > 0) {
            WorldRuntime[] runtimes = new WorldRuntime[n];
            int i = 0;
            for (Dimension in : dimensions.values()) runtimes[i++] = in.runtime();
            long[] slices = WorldRuntime.slices(runtimes, (long) (SETTINGS.get(Settings.BUDGET_TICK_MILLIS) * 1e6));
            if (server.getTickCount() % 16 == 0) for (Dimension in : dimensions.values()) viewers(in);
            for (i = 0; i < n; i++) {
                runtimes[i].tick(1, slices[i]);
                runtimes[i].serveAll();
            }
            for (Dimension in : dimensions.values()) {
                steam(in);
                ServerLevel level = in.level();
                in.runtime().geo.drainEffects((kind, x, y, z, intensity) -> FabricEffects.show(level, kind, x, y, z, intensity));
                in.world().resendBiomes();
            }
            if (server.getTickCount() % 20 == 0) FabricEffects.second(server);
        }
        for (FabricVolcano volcano : volcanoes.values()) {
            if (!period) {
                volcano.stepLava(1);
                continue;
            }
            if (volcano.enabled()) {
                EruptionDriver.Tick tick = volcano.step(PERIOD_TICKS);
                if (tick.started()) announce(server, String.format("%s: magma reached the surface, an eruption has started", volcano.name));
                if (tick.ended()) announce(server, String.format("%s: the eruption is over", volcano.name));
                volcano.core.plumbing.drainEvents(event -> {
                    if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.FlankBreakout flank)
                        announce(server, String.format("%s: a dike broke out on the flank at %d %d %d", volcano.name, flank.x(), flank.y(), flank.z()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.SprintEnded sprint)
                        announce(server, String.format("%s: the sprint ended after %.0f years%s", volcano.name, sprint.yearsDone(),
                                sprint.atEruption() ? ", as a dike reached the surface" : ""));
                });
            }
            volcano.stepLava(1);
            if (modPlayers.isEmpty()) continue;
            // shortcut: every volcano of the dimension goes to every player with the mod in it;
            // filter by distance when worlds with many volcanoes show a need.
            VisualPayload state = null;
            for (ServerPlayer player : volcano.in.level().players()) {
                if (!modPlayers.containsKey(player.getUUID())) continue;
                if (state == null) state = new VisualPayload(volcano.snapshot(server.getTickCount()));
                ServerPlayNetworking.send(player, state);
            }
        }
    }

    private static int[] viewerX = new int[8], viewerY = new int[8], viewerZ = new int[8];

    /** Where the dimension's players are: block expression writes what is nearest to one first, and the geothermal effects are made around them. */
    private static void viewers(Dimension in) {
        List<ServerPlayer> players = in.level().players();
        if (viewerX.length < players.size()) {
            viewerX = new int[players.size() * 2];
            viewerY = new int[viewerX.length];
            viewerZ = new int[viewerX.length];
        }
        int n = 0;
        for (ServerPlayer player : players) {
            viewerX[n] = player.getBlockX();
            viewerY[n] = player.getBlockY();
            viewerZ[n++] = player.getBlockZ();
        }
        in.runtime().viewers(n, viewerX, viewerY, viewerZ);
    }

    /** Water that magma boiled off: a puff of steam and a hiss where each block was. */
    private static void steam(Dimension in) {
        it.unimi.dsi.fastutil.longs.LongArrayList blocks = in.runtime().express.steam;
        if (blocks.isEmpty()) return;
        for (int i = 0; i < blocks.size(); i++) {
            long block = blocks.getLong(i);
            double x = me.alex4386.typhon.core.plumbing.CavityFlow.x(block) + 0.5, y = me.alex4386.typhon.core.plumbing.CavityFlow.y(block) + 0.5,
                    z = me.alex4386.typhon.core.plumbing.CavityFlow.z(block) + 0.5;
            in.level().sendParticles(net.minecraft.core.particles.ParticleTypes.CLOUD, x, y, z, 8, 0.25, 0.25, 0.25, 0.02);
            in.level().playSound(null, x, y, z, net.minecraft.sounds.SoundEvents.FIRE_EXTINGUISH, net.minecraft.sounds.SoundSource.BLOCKS, 0.6f, 1.2f);
        }
        blocks.clear();
    }

    /**
     * Whether the block here is lava Typhon put in the world and still moves itself: a flow's, a
     * chamber's, a dike's. Vanilla's fluid tick, its reactions with water and its fire leave it alone.
     * The published view of the dimension's runtime: one lookup, no lock.
     */
    public static boolean holdsLava(ServerLevel level, net.minecraft.core.BlockPos pos) {
        if (dimensions.isEmpty()) return false;
        Dimension in = dimensions.get(level);
        return in != null && in.runtime().view().holds(pos.getX(), pos.getY(), pos.getZ());
    }

    private static void announce(MinecraftServer server, String message) {
        LOGGER.info(message);
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Typhon] " + message), false);
    }

    /** Writes what changed in every dimension since the last save; the server is saving its worlds. */
    public static void save() {
        for (Dimension in : dimensions.values()) in.runtime().save();
    }
}
