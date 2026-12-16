package me.alex4386.plugin.typhon;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import me.alex4386.plugin.typhon.nms.AshFogBiomes;
import me.alex4386.plugin.typhon.nms.FancyDisplays;
import me.alex4386.typhon.core.display.BiomePaint;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.display.VirtualDisplay;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The core's virtual displays on Paper: every player is reported to their world's {@code Displays}
 * once a tick, on the player's own thread (their region on Folia), and is handed what the planner
 * queued for them, as FancySitula packets ({@link FancyDisplays}). A client with the mod (it said
 * hello, or listens on {@link VisualProtocol#CHANNEL}) gets only what the mod does not draw. The
 * standable tops of pumice rafts under the player are kept here too ({@link TyphonRaftTops}).
 */
public final class TyphonDisplays implements Listener {
    /** The Minecraft version the vendored FancySitula impl is built for: on any other, no displays are sent. */
    static final String BUILT_FOR = "26.3";

    private static final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();
    /** The world each player was last reported to. */
    private static final Map<UUID, UUID> worlds = new ConcurrentHashMap<>();
    private static final Map<UUID, VirtualDisplay.Out> outs = new ConcurrentHashMap<>();
    /** The ash-fog biomes each player was sent (products P9), and whether each world's registry has them. */
    private static final Map<UUID, BiomePaint> painters = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> fogWorlds = new ConcurrentHashMap<>();
    private static volatile boolean enabled;
    private static TyphonDisplays listener;

    public static void initialize() {
        enabled = BUILT_FOR.equals(Bukkit.getMinecraftVersion());
        if (!enabled) {
            TyphonPlugin.plugin.getLogger().warning("Display entities (bombs and the like for players without the mod) are off: they are built for "
                    + BUILT_FOR + ", this server runs " + Bukkit.getMinecraftVersion() + ".");
            return;
        }
        listener = new TyphonDisplays();
        Bukkit.getPluginManager().registerEvents(listener, TyphonPlugin.plugin);
        for (Player p : Bukkit.getOnlinePlayers()) start(p);
    }

    public static void shutdown() {
        if (listener != null) HandlerList.unregisterAll(listener);
        listener = null;
        for (ScheduledTask t : tasks.values()) t.cancel();
        tasks.clear();
        worlds.clear();
        outs.clear();
        painters.clear();
        fogWorlds.clear();
        TyphonRaftTops.clearAll();
    }

    /** A world's runtime is open: its displays get ids from this server. */
    static void attach(World world, WorldRuntime runtime) {
        if (BUILT_FOR.equals(Bukkit.getMinecraftVersion())) runtime.displays.host(FancyDisplays.host(world), FancyDisplays.costs());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        start(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        ScheduledTask task = tasks.remove(id);
        if (task != null) task.cancel();
        leave(id);
        outs.remove(id);
        painters.remove(id);
    }

    /** Vanilla sent a chunk to a player (it came into view): with its real biomes, so the fog painted there is gone. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkSent(io.papermc.paper.event.packet.PlayerChunkLoadEvent event) {
        BiomePaint paint = painters.get(event.getPlayer().getUniqueId());
        if (paint != null) paint.forgetLater(event.getChunk().getX(), event.getChunk().getZ());
    }

    /** A chunk's real biomes went to the players that see it ({@link TyphonHost}'s refresh): their painting there is gone. Any thread. */
    static void realBiomesSent(World world, int chunkX, int chunkZ) {
        UUID in = world.getUID();
        for (Map.Entry<UUID, BiomePaint> e : painters.entrySet()) if (in.equals(worlds.get(e.getKey()))) e.getValue().forgetLater(chunkX, chunkZ);
    }

    private static void start(Player player) {
        UUID id = player.getUniqueId();
        if (tasks.containsKey(id)) return;
        ScheduledTask task = player.getScheduler().runAtFixedRate(TyphonPlugin.plugin, t -> update(player), () -> {
            tasks.remove(id);
            leave(id);
        }, 1, 1);
        if (task != null) tasks.put(id, task);
    }

    /** The player is no longer reported to the world they were in; their client dropped its entities. */
    private static void leave(UUID id) {
        UUID was = worlds.remove(id);
        TyphonRaftTops.clear(id);
        BiomePaint paint = painters.get(id);
        if (paint != null) paint.reset();
        World w = was == null ? null : Bukkit.getWorld(was);
        WorldRuntime r = w == null ? null : TyphonWorlds.opened(w);
        if (r != null) r.displays.leave(id);
    }

    /** On the player's thread, once a tick. */
    private static void update(Player player) {
        if (!enabled) return;
        UUID id = player.getUniqueId(), now = player.getWorld().getUID();
        UUID was = worlds.get(id);
        if (was != null && !was.equals(now)) leave(id);
        WorldRuntime r = TyphonWorlds.opened(player.getWorld());
        if (r == null) return; // no runtime opened: no displays there
        worlds.put(id, now);
        DisplayViewer v = r.displays.viewer(id);
        Location eye = player.getEyeLocation();
        v.at(eye.getX(), eye.getY(), eye.getZ(), eye.getYaw(), eye.getPitch(), player.getClientViewDistance() * 16);
        boolean mod = (TyphonPlugin.visualChannel != null && TyphonPlugin.visualChannel.version(player) > 0)
                || player.getListeningPluginChannels().contains(VisualProtocol.CHANNEL);
        v.mod(mod);
        v.feet(player.getY());
        r.displays.seen(v);
        r.displays.drain(id, outs.computeIfAbsent(id, k -> FancyDisplays.out(player)));
        // the blocks under the player that a raft covers: an invisible shulker in each (products P15d)
        TyphonRaftTops.update(player, v.tops());
        fog(player, r, v);
    }

    /**
     * The ash-fog biomes around the player (products P9), from the visual credit the displays left. On Folia only
     * the chunks the player's region owns are sent; the rest wait until they are.
     */
    private static void fog(Player player, WorldRuntime r, DisplayViewer v) {
        World world = player.getWorld();
        if (!fogWorlds.computeIfAbsent(world.getUID(), k -> AshFogBiomes.available(world))) return;
        BiomePaint paint = painters.computeIfAbsent(player.getUniqueId(), k -> new BiomePaint());
        boolean on = r.settings.enabled(Settings.ASH_FOG), foreign = r.settings.enabled(Settings.ASH_FOG_FOREIGN_BIOMES);
        int radius = Math.min(world.getViewDistance(), player.getClientViewDistance());
        Location at = player.getLocation();
        paint.tick(r.view(), at.getBlockX() >> 4, at.getBlockZ() >> 4, radius, on, v, (cx, cz, level) ->
                Bukkit.isOwnedByCurrentRegion(world, cx, cz) ? AshFogBiomes.send(player, cx, cz, level, foreign) : -1);
    }
}
