package me.alex4386.plugin.typhon;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import me.alex4386.typhon.core.inspect.InspectSession;
import me.alex4386.typhon.core.inspect.InspectView;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.visual.Viewer;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Paper side of the core's visual feed and inspect tool, per player. A player whose client has
 * the mod, or who has inspect on, gets a task on their own scheduler (which owns the player on
 * Folia) that once a tick tells their world's feed where they are and what they look at, and hands
 * over what the feed has for them: plugin messages for the mod, and for a vanilla client the inspect
 * view as action bar, boss bar and dust marking the sampled block and the pins, sent to that player only.
 */
public final class TyphonInspect {
    private TyphonInspect() {}

    /** The tag value of the inspect tool. */
    public static final String TOOL = "inspect";

    private static final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();
    private static final Map<UUID, BossBar> bars = new ConcurrentHashMap<>();
    /** The world each tracked player's viewer is registered in. */
    private static final Map<UUID, UUID> worlds = new ConcurrentHashMap<>();
    private static final BossBar.Color[] COLOURS = BossBar.Color.values();

    /** The inspect tool: a recovery compass tagged as Typhon's, not recognised by its material. */
    public static ItemStack tool() {
        ItemStack stack = new ItemStack(Material.RECOVERY_COMPASS);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemName("Inspect");
            meta.setRarity(ItemRarity.EPIC);
            meta.lore(List.of(Component.text("Right click: next layer, sneaking: previous."), Component.text("Left click a block: pin it."),
                    Component.text("Sneak and scroll: probe deeper or shallower.")));
            TyphonToolEvents.tag(meta, TOOL);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Puts the tool into the player's inventory unless they carry one. */
    public static boolean give(Player player) {
        for (ItemStack item : player.getInventory().getContents()) if (TOOL.equals(TyphonToolEvents.toolOf(item))) return false;
        player.getInventory().addItem(tool());
        return true;
    }

    /** Whether the player holds the inspect tool in the main hand. */
    public static boolean holding(Player player) {
        return TOOL.equals(TyphonToolEvents.toolOf(player.getInventory().getItemInMainHand()));
    }

    /** Starts reporting the player to their world's feed, once a tick, unless that runs already. */
    public static void track(Player player) {
        UUID id = player.getUniqueId();
        if (tasks.containsKey(id)) return;
        ScheduledTask task = player.getScheduler().runAtFixedRate(TyphonPlugin.plugin, t -> update(player, t), () -> forget(id), 1, 1);
        if (task != null) tasks.put(id, task);
    }

    /** The player left: their viewer, session and boss bar go. */
    public static void stop(Player player) {
        UUID id = player.getUniqueId();
        UUID world = worlds.remove(id);
        WorldRuntime runtime = opened(world);
        if (runtime != null) {
            synchronized (runtime) {
                runtime.inspect.quit(id);
                runtime.feed.remove(id);
            }
        }
        BossBar bar = bars.remove(id);
        if (bar != null) player.hideBossBar(bar);
        forget(id);
    }

    /** The runtime of a world by its id, or null if there is none or the world is no longer loaded. */
    private static WorldRuntime opened(UUID world) {
        org.bukkit.World w = world == null ? null : org.bukkit.Bukkit.getWorld(world);
        return w == null ? null : TyphonWorlds.opened(w);
    }

    /** A world was unloaded: who was reported to it is reported to nothing (its viewers and sessions went with its runtime). */
    static void worldUnloaded(UUID world) {
        worlds.values().removeIf(world::equals);
    }

    private static void forget(UUID id) {
        ScheduledTask task = tasks.remove(id);
        if (task != null) task.cancel();
    }

    /** The runtime a player is reported to, moving their viewer and session along when they changed worlds. */
    static WorldRuntime runtimeOf(Player player) {
        UUID id = player.getUniqueId(), now = player.getWorld().getUID();
        WorldRuntime runtime = TyphonWorlds.of(player.getWorld());
        UUID was = worlds.put(id, now);
        if (was != null && was.equals(now)) return runtime;
        InspectSession session = null;
        WorldRuntime old = opened(was);
        if (old != null) {
            synchronized (old) {
                session = old.inspect.take(id);
                old.feed.remove(id);
            }
        }
        synchronized (runtime) {
            Viewer v = runtime.feed.viewer(id);
            v.mod(TyphonPlugin.visualChannel == null ? 0 : TyphonPlugin.visualChannel.version(player));
            if (session != null) {
                runtime.inspect.adopt(id, session);
                runtime.inspect.toggle(id, session.on);
            }
        }
        return runtime;
    }

    /** On the player's thread, once a tick. */
    private static void update(Player player, ScheduledTask task) {
        UUID id = player.getUniqueId();
        WorldRuntime runtime = runtimeOf(player);
        Viewer v = runtime.feed.viewer(id);
        InspectSession session = runtime.inspect.find(id);
        boolean inspecting = session != null && session.on;
        if (!inspecting && !v.hasMod()) {
            // nothing more to report: the boss bar goes with the last drain
            runtime.feed.drain(id, out(player));
            BossBar bar = bars.remove(id);
            if (bar != null) player.hideBossBar(bar);
            task.cancel();
            tasks.remove(id);
            return;
        }
        Location eye = player.getEyeLocation();
        v.at(eye.getX(), eye.getY(), eye.getZ(), player.getClientViewDistance() * 16);
        if (inspecting) {
            Block target = player.getTargetBlockExact(Inspector.REACH, FluidCollisionMode.ALWAYS);
            v.look(target != null, target == null ? 0 : target.getX(), target == null ? 0 : target.getY(), target == null ? 0 : target.getZ());
        }
        runtime.feed.seen(v);
        runtime.feed.drain(id, out(player));
    }

    private static VisualFeed.Out out(Player player) {
        return new VisualFeed.Out() {
            @Override
            public void send(byte[] message) {
                player.sendPluginMessage(TyphonPlugin.plugin, VisualProtocol.CHANNEL, message);
            }

            @Override
            public void show(InspectView view) {
                TyphonInspect.show(player, view);
            }

            @Override
            public void hide() {
                BossBar bar = bars.remove(player.getUniqueId());
                if (bar != null) player.hideBossBar(bar);
            }
        };
    }

    /** The view of a vanilla client: action bar, boss bar, and dust on the edges of the marked blocks, for this player only. */
    static void show(Player player, InspectView view) {
        player.sendActionBar(Component.text(view.actionBar()));
        BossBar.Color colour = COLOURS[Math.clamp(view.barColour(), 0, COLOURS.length - 1)];
        BossBar bar = bars.get(player.getUniqueId());
        if (bar == null) {
            bar = BossBar.bossBar(Component.text(view.barTitle()), Math.clamp(view.barFraction(), 0f, 1f), colour, BossBar.Overlay.PROGRESS);
            bars.put(player.getUniqueId(), bar);
            player.showBossBar(bar);
        } else {
            bar.name(Component.text(view.barTitle()));
            bar.progress(Math.clamp(view.barFraction(), 0f, 1f));
            bar.color(colour);
        }
        int[] m = view.markers();
        for (int i = 0; i + 3 < m.length; i += 4) outline(player, m[i], m[i + 1], m[i + 2], m[i + 3]);
    }

    /** Dust at the corners and edge midpoints of a block. */
    private static void outline(Player player, int x, int y, int z, int rgb) {
        Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(rgb & 0xFFFFFF), 0.7f);
        for (int i = 0; i <= 2; i++) {
            for (int j = 0; j <= 2; j++) {
                for (int k = 0; k <= 2; k++) {
                    int middles = (i == 1 ? 1 : 0) + (j == 1 ? 1 : 0) + (k == 1 ? 1 : 0);
                    if (middles > 1) continue; // corners and edge midpoints only
                    player.spawnParticle(Particle.DUST, x + i * 0.5, y + j * 0.5, z + k * 0.5, 1, 0, 0, 0, 0, dust);
                }
            }
        }
    }
}
