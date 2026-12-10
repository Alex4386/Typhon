package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import org.bukkit.FluidCollisionMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Typhon's tools: items tagged in their persistent data ({@code typhon:tool}), not recognised by
 * their material. The recovery tool runs primary succession on the block it is used on; a player
 * holds it only while it is turned on ({@code /typhon recover on}), and leaving the server turns it off.
 */
public class TyphonToolEvents implements Listener {
    /** The tag value of the recovery tool. */
    public static final String RECOVERY = "recovery";

    private static final Set<UUID> recovery = ConcurrentHashMap.newKeySet();
    boolean registered = false;

    private static NamespacedKey key() {
        return new NamespacedKey(TyphonPlugin.plugin, "tool");
    }

    /** Marks an item as one of Typhon's tools. */
    public static void tag(ItemMeta meta, String tool) {
        meta.getPersistentDataContainer().set(key(), PersistentDataType.STRING, tool);
    }

    /** Which tool an item is, or null. */
    public static String toolOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(key(), PersistentDataType.STRING);
    }

    @EventHandler
    public void onRecovery(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!recovery.contains(player.getUniqueId())) return;
        if (!RECOVERY.equals(toolOf(player.getInventory().getItemInMainHand()))) return;
        Block target = player.getTargetBlockExact(100, FluidCollisionMode.NEVER);
        if (target == null) return;
        Volcano volcano = VolcanoManager.getNearestVolcano(target.getLocation());
        if (volcano == null) return;
        volcano.succession.runSuccession(target, true);
        player.sendMessage("Recovery ran on the block you used the tool on.");
        event.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        recovery.remove(event.getPlayer().getUniqueId());
        TyphonInspect.stop(event.getPlayer());
    }

    public void initialize() {
        if (!registered) {
            TyphonPlugin.plugin.getServer().getPluginManager().registerEvents(this, TyphonPlugin.plugin);
            registered = true;
        }
    }

    public void shutdown() {
        if (registered) {
            HandlerList.unregisterAll(this);
            registered = false;
        }
    }

    public static boolean recoveryEnabled(Player player) {
        return recovery.contains(player.getUniqueId());
    }

    public static void registerRecovery(Player player) {
        recovery.add(player.getUniqueId());
    }

    public static void unregisterRecovery(Player player) {
        recovery.remove(player.getUniqueId());
    }
}
