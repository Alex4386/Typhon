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

    /** Returns when every file the stores queued so far is on disk: closing a dimension does not wait for it. For tests that read the files. */
    public static void drainStore() {
        if (io != null) io.drain();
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

    /** Entrypoint through which another mod drives a world's wind, rain and pressure: an {@code AtmosphereInput.Provider}. */
    public static final String ATMOSPHERE_ENTRYPOINT = "typhon:atmosphere";

    /** The input of a dimension: from the first mod whose atmosphere entrypoint gives one, or none. */
    private static me.alex4386.typhon.core.atmos.AtmosphereInput atmosphereInput(String dimension) {
        for (var provider : FabricLoader.getInstance().getEntrypoints(ATMOSPHERE_ENTRYPOINT,
                me.alex4386.typhon.core.atmos.AtmosphereInput.Provider.class)) {
            var input = provider.input(dimension);
            if (input != null) return input;
        }
        return null;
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
        runtime.atmosphere.input(atmosphereInput(id));
        FabricDisplays.attach(runtime);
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

    @Override
    public void onInitialize() {
        // before anything reads the palette's blocks: FabricWorld maps the mod's blocks once
        TyphonBlocks.register();
        FabricAsh.register();
        TyphonItems.register();
        FabricPlacedBlocks.register();
        PayloadTypeRegistry.serverboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VisualPayload.TYPE, VisualPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(VisualPayload.TYPE,
                (payload, context) -> FabricInspect.onMessage(context.player(), payload));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            FabricInspect.quit(handler.player);
            FabricDisplays.quit(handler.player);
            FabricAshFog.quit(handler.player);
            FabricEffects.quit(handler.player);
            FabricRemote.left(handler.player.getUUID());
            FabricBombHits.quit(handler.player.getUUID());
        });
        // a respawn after a death starts the punishing layer's grace (products P27a); a return from the End is no death
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (!alive) FabricBombHits.respawned(newPlayer.getUUID(), System.nanoTime());
        });
        FabricInspect.register();
        // a raft's top saved by an autosave goes as it loads (products P15d)
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> FabricRaftTops.loaded(entity));
        ServerLifecycleEvents.SERVER_STOPPING.register(running -> FabricRaftTops.clearAll());
        // radiant heat (products P29): a dose ends with its entity's life or its level
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity.level() instanceof ServerLevel level) FabricEffects.forget(entity, level);
        });
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(
                (player, from, to) -> FabricEffects.forget(player, from));
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents.AFTER_ENTITY_CHANGE_LEVEL.register(
                (original, moved, from, to) -> FabricEffects.forget(original, from));

        // A dimension's runtime lives as long as its level: opened when it loads, saved whenever the
        // server saves (never on a timer of our own), closed when it unloads.
        ServerLevelEvents.LOAD.register((server, level) -> dimension(level));
        ServerLevelEvents.UNLOAD.register((server, level) -> {
            FabricPaletteConversion.levelClosed(level);
            close(level);
        });
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> save(flush));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            for (ServerLevel level : new ArrayList<>(dimensions.keySet())) close(level);
            volcanoes.clear();
            FabricTremor.clear(); // the players it held are gone with the server
            FabricInspect.clear();
            FabricDisplays.clear();
            FabricAshFog.clear();
            FabricEffects.clear();
            if (io != null) io.close();
            io = null;
        });
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            FabricPaletteConversion.loaded(level, chunk.getPos());
            Dimension in = dimensions.get(level);
            if (in != null) in.runtime().chunkLoaded(chunk.getPos().x(), chunk.getPos().z());
            if (in != null) FabricPlacedBlocks.roofs(chunk);
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            FabricPaletteConversion.unloaded(level, chunk.getPos());
            Dimension in = dimensions.get(level);
            if (in != null) in.runtime().chunkUnloaded(chunk.getPos().x(), chunk.getPos().z());
            if (in != null) in.runtime().bombTargets.chunkUnloaded(chunk.getPos().x(), chunk.getPos().z());
            if (in != null) in.runtime().windows.chunkUnloaded(chunk.getPos().x(), chunk.getPos().z());
        });
        ServerTickEvents.END_SERVER_TICK.register(TyphonMod::tick);
        ServerLifecycleEvents.SERVER_STARTING.register(running -> server = running);
        // remote access for the web app: off unless enabled; idle until /typhon web answers an offer
        ServerLifecycleEvents.SERVER_STARTED.register(running -> FabricRemote.start());
        ServerLifecycleEvents.SERVER_STOPPING.register(running -> FabricRemote.stop());
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, selection) ->
                FabricCommands.register(dispatcher, me.alex4386.typhon.core.command.TyphonCommands.build(new FabricActions())));
    }

    public static String version() {
        return FabricLoader.getInstance().getModContainer(MOD_ID)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("?");
    }

    private static void tick(MinecraftServer server) {
        FabricPlacedBlocks.tickEnds();
        boolean period = server.getTickCount() % PERIOD_TICKS == 0;
        // Each dimension's clock runs at its world's time scale, and its subsurface engines step inside its
        // slice of budget.tickMillis. One thread owns every chunk here, so what the engines asked of the
        // world is served right after.
        int n = dimensions.size();
        long started = System.nanoTime();
        FabricInspect.report(server);
        if (n > 0) FabricDisplays.report(server);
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
                in.runtime().drainEffects((kind, x, y, z, intensity) -> FabricEffects.show(level, kind, x, y, z, intensity));
                in.runtime().drainHits(hit -> FabricBombHits.apply(level, hit));
                FabricBlasts.drain(level, in.runtime());
                in.runtime().drainIgnitions(e -> FabricEffects.ignite(level, e));
                in.runtime().drainProductEvents(e -> productEvent(server, e));
                in.world().resendBiomes();
            }
            if (server.getTickCount() % 20 == 0) FabricEffects.second(server);
            FabricTremor.tick();
            FabricInspect.drain(server);
            FabricDisplays.drain(server);
            FabricAshFog.paint(server);
        }
        // the mod's own queued work takes what the worlds left of the same budget
        long tickNanos = (long) (SETTINGS.get(Settings.BUDGET_TICK_MILLIS) * 1e6);
        FabricWork.tick(tickNanos, System.nanoTime() - started);
        for (FabricVolcano volcano : volcanoes.values()) {
            if (!period) {
                volcano.stepLava(1);
                continue;
            }
            if (volcano.enabled()) {
                volcano.step(PERIOD_TICKS, (vent, tick) -> {
                    String where = vent.equals(volcano.core.plumbing.mainVent) ? "" : " at vent " + vent;
                    if (tick.started()) announce(server, String.format("%s: magma reached the surface%s, an eruption has started", volcano.name, where));
                    if (tick.ended()) announce(server, String.format("%s: the eruption%s is over", volcano.name, where));
                });
                volcano.core.plumbing.drainEvents(event -> {
                    if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.FlankBreakout flank)
                        announce(server, String.format("%s: a dike broke out on the flank at %d %d %d", volcano.name, flank.x(), flank.y(), flank.z()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.Quake quake)
                        FabricTremor.quake(volcano.in.level(), volcano.scale(), quake.event());
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.HydrothermalExplosion blast)
                        announce(server, String.format("%s: a hydrothermal explosion at %d %d %d, a crater %.0f m across", volcano.name, blast.x(), blast.y(),
                                blast.z(), 2 * blast.craterRadiusM()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.PhreatomagmaticExplosion blast)
                        // they come by the dozen while a wet vent erupts: logged, not announced
                        LOGGER.info(String.format("%s: a phreatomagmatic explosion at %d %d %d, %.0f m under the crater's floor: %.3g J, %s", volcano.name,
                                blast.x(), blast.y(), blast.z(), blast.depthM(), blast.energyJ(),
                                blast.contained() ? "contained" : String.format("a crater %.0f m across", 2 * blast.radiusM())));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.FissureFocused focus)
                        announce(server, String.format("%s: the fissure of vent %s narrowed to one crater at %d %d %d", volcano.name, focus.vent(), focus.x(),
                                focus.y(), focus.z()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.CalderaSlip slip)
                        announce(server, String.format("%s: the caldera floor at %d %d dropped %.1f m, its ring %.0f m across", volcano.name, slip.x(),
                                slip.z(), slip.slipM(), 2 * slip.radiusM()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.VentRetired retired)
                        announce(server, String.format("%s: vent %s froze shut with no reservoir under it and is extinct", volcano.name, retired.vent()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.PdcStarted pdc)
                        announce(server, String.format("%s: a pyroclastic density current from vent %s, %.0f m runout, its surge over %.2f km²",
                                volcano.name, pdc.vent(), pdc.runoutM(), pdc.surgeAreaM2() / 1e6));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.LittoralBlast blast)
                        announce(server, String.format("%s: a littoral blast at %d %d %d, where a density current from vent %s met the water",
                                volcano.name, blast.x(), blast.y(), blast.z(), blast.vent()));
                    else if (event instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.SprintEnded sprint)
                        announce(server, String.format("%s: the sprint ended after %.0f years%s", volcano.name, sprint.yearsDone(),
                                sprint.atEruption() ? ", as a dike reached the surface" : ""));
                });
            }
            volcano.stepLava(1);
        }
    }

    private static int[] viewerX = new int[8], viewerY = new int[8], viewerZ = new int[8];
    private static java.util.UUID[] playerIds = new java.util.UUID[0];
    private static double[] playerX = new double[0], playerY = new double[0], playerZ = new double[0];
    private static boolean[] sheltered = new boolean[0], eligible = new boolean[0];

    /**
     * Where the dimension's players are: block expression writes what is nearest to one first, and the geothermal effects are made around them.
     * Also whether bombs find each in the open, and whether the punishing layer may lean toward each (products P27a).
     */
    private static void viewers(Dimension in) {
        List<ServerPlayer> players = in.level().players();
        if (viewerX.length < players.size()) {
            viewerX = new int[players.size() * 2];
            viewerY = new int[viewerX.length];
            viewerZ = new int[viewerX.length];
        }
        if (playerIds.length < viewerX.length) {
            playerIds = new java.util.UUID[viewerX.length];
            playerX = new double[viewerX.length];
            playerY = new double[viewerX.length];
            playerZ = new double[viewerX.length];
            sheltered = new boolean[viewerX.length];
            eligible = new boolean[viewerX.length];
        }
        double graceS = in.runtime().settings.get(me.alex4386.typhon.core.settings.Settings.PUNISHING_RESPAWN_GRACE);
        long now = System.nanoTime();
        int n = 0;
        for (ServerPlayer player : players) {
            viewerX[n] = player.getBlockX();
            viewerY[n] = player.getBlockY();
            viewerZ[n] = player.getBlockZ();
            playerIds[n] = player.getUUID();
            playerX[n] = player.getX();
            playerY[n] = player.getY();
            playerZ[n] = player.getZ();
            sheltered[n] = FabricBombHits.sheltered(in.level(), player);
            eligible[n] = FabricBombHits.eligible(player, graceS, now);
            n++;
        }
        in.runtime().viewers(n, viewerX, viewerY, viewerZ);
        in.runtime().bombTargets.players(n, playerIds, playerX, playerY, playerZ, sheltered, eligible);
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

    /** A products event of a dimension (products P26f, P22e): a lahar, a flood from under the ice or a flank failing, announced. */
    private static void productEvent(MinecraftServer server, Object e) {
        if (e instanceof me.alex4386.typhon.core.products.lahar.Lahars.Started l)
            announce(server, String.format("a lahar near %d %d: a %s of %.3g m³, %.0f m runout, over %.2f km²", l.x(), l.z(),
                    me.alex4386.typhon.core.products.lahar.LaharLayer.FlowClass.label(l.flowClass()), l.volumeM3(), l.runoutM(), l.areaM2() / 1e6));
        else if (e instanceof me.alex4386.typhon.core.products.lahar.Jokulhlaups.Flood f)
            announce(server, String.format("a glacial flood: the ice over the vault at %d %d floated with %.3g m³ of water under it; it comes out near %d %d",
                    f.x(), f.z(), f.lakeM3(), f.marginX(), f.marginZ()));
        else if (e instanceof me.alex4386.typhon.core.products.flank.FlankFailure f)
            announce(server, String.format("the %s near %d %d is failing: factor of safety %.2f under %.3g m³", f.flank(), f.blockX(), f.blockZ(),
                    f.factorOfSafety(), f.volumeM3()));
    }

    private static void announce(MinecraftServer server, String message) {
        LOGGER.info(message);
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Typhon] " + message), false);
    }

    /**
     * Writes what changed in every dimension since the last save; the server is saving its worlds. An
     * autosave is taken in pieces over the next ticks, within their budget; a save that flushes (a
     * server that stops, {@code /save-all flush}) is taken at once.
     */
    public static void save(boolean flush) {
        for (Dimension in : dimensions.values()) {
            if (flush) in.runtime().save();
            else in.runtime().saveInPieces();
        }
    }
}
