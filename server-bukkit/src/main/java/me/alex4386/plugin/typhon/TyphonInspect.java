package me.alex4386.plugin.typhon;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectView;
import me.alex4386.typhon.core.settings.Settings;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The minimal inspect display on Paper and Folia: a player who turned it on (/typhon inspect)
 * gets one line above the hotbar about the block looked at. The core's {@code Inspector} writes the
 * line under the world's lock; the look target is read and the line is shown by a task of the
 * player's own scheduler, which owns the player on Folia.
 */
public final class TyphonInspect {
    private TyphonInspect() {}

    /** How far an inspecting player's look reaches (blocks). */
    private static final int REACH = 64;

    private static final Map<UUID, InspectLayer> layers = new ConcurrentHashMap<>();
    private static final Map<UUID, String> lines = new ConcurrentHashMap<>();
    private static final Map<UUID, ScheduledTask> tasks = new ConcurrentHashMap<>();

    public static InspectLayer layer(Player player) {
        return layers.get(player.getUniqueId());
    }

    /** Turns the display of a player on in that layer, or off (null). */
    public static void set(Player player, InspectLayer layer) {
        UUID id = player.getUniqueId();
        if (layer == null) {
            stop(player);
            return;
        }
        layers.put(id, layer);
        if (tasks.containsKey(id)) return;
        long period = Math.max(1, (long) TyphonWorlds.SETTINGS.get(Settings.INSPECT_UPDATE_TICKS));
        ScheduledTask task = player.getScheduler().runAtFixedRate(TyphonPlugin.plugin, t -> update(player), () -> forget(id), 1, period);
        if (task != null) tasks.put(id, task);
    }

    /** The player left or turned the display off. */
    static void stop(Player player) {
        UUID id = player.getUniqueId();
        boolean was = layers.containsKey(id);
        forget(id);
        if (was) TyphonWorlds.of(player.getWorld()).inspect.quit(id);
    }

    private static void forget(UUID id) {
        layers.remove(id);
        lines.remove(id);
        ScheduledTask task = tasks.remove(id);
        if (task != null) task.cancel();
    }

    /** On the player's thread: tells the world what the player looks at, and shows the line the world last wrote. */
    private static void update(Player player) {
        UUID id = player.getUniqueId();
        InspectLayer layer = layers.get(id);
        if (layer == null) return;
        Block target = player.getTargetBlockExact(REACH);
        TyphonWorlds.of(player.getWorld()).inspect.look(id, layer, target != null, target == null ? 0 : target.getX(),
                target == null ? 0 : target.getY(), target == null ? 0 : target.getZ());
        String line = lines.get(id);
        if (line != null) player.sendActionBar(Component.text(line));
    }

    /** The core's display: called under the world's lock, so the line is only noted here. */
    static void show(UUID player, InspectView view) {
        if (layers.containsKey(player)) lines.put(player, view.actionBar());
    }
}
