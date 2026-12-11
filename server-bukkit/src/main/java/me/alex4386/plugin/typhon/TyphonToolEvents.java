package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import me.alex4386.typhon.core.inspect.InspectLayer;
import me.alex4386.typhon.core.inspect.InspectSession;
import me.alex4386.typhon.core.inspect.Inspector;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.kyori.adventure.text.Component;
import org.bukkit.FluidCollisionMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Typhon's tools: items tagged in their persistent data ({@code typhon:tool}), not recognised by
 * their material.
 *
 * <ul>
 * <li>The inspect tool, while inspect is on: right click = next layer, sneak + right click = previous
 *     layer, left click on a block = pin or unpin it, scrolling the hotbar while sneaking = probe one
 *     block deeper or shallower. A left click with it never breaks a block.
 * <li>The recovery tool runs primary succession on the block it is used on; a player holds it only while
 *     it is turned on ({@code /typhon recover on}), and leaving the server turns it off.
 * </ul>
 *
 * The handlers run on the player's thread and take the world's lock for the core's session.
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

    /** The world runtime of a player who holds the inspect tool with inspect on, or null. */
    private static WorldRuntime inspecting(Player player) {
        if (!TyphonInspect.holding(player)) return null;
        WorldRuntime runtime = TyphonWorlds.opened(player.getWorld());
        if (runtime == null) return null;
        InspectSession s = runtime.inspect.find(player.getUniqueId());
        return s != null && s.on ? runtime : null;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInspect(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Player player = event.getPlayer();
        if (!TyphonInspect.holding(player)) return;
        event.setCancelled(true); // the tool never breaks, places or uses anything
        WorldRuntime runtime = inspecting(player);
        if (runtime == null) {
            player.sendActionBar(Component.text("Inspect is off: /typhon inspect on"));
            return;
        }
        UUID id = player.getUniqueId();
        Action action = event.getAction();
        if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
            InspectLayer layer;
            synchronized (runtime) {
                layer = runtime.inspect.cycle(id, player.isSneaking() ? -1 : 1);
            }
            player.sendActionBar(Component.text("Inspect: " + Inspector.title(layer)));
        } else if (action == Action.LEFT_CLICK_BLOCK) {
            Block block = player.getTargetBlockExact(Inspector.REACH, FluidCollisionMode.ALWAYS);
            if (block == null) block = event.getClickedBlock();
            if (block == null) return;
            int n, depth;
            synchronized (runtime) {
                depth = runtime.inspect.session(id).probeDepth;
                n = runtime.inspect.togglePin(id, block.getX(), block.getY() - depth, block.getZ());
            }
            player.sendMessage(n > 0 ? "Pin " + n + " at " + block.getX() + " " + (block.getY() - depth) + " " + block.getZ() + "."
                    : n < 0 ? "Removed pin " + -n + "." : "All pins are taken: /typhon inspect unpin <n|all>");
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInspectDamage(BlockDamageEvent event) {
        if (TyphonInspect.holding(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInspectBreak(BlockBreakEvent event) {
        if (TyphonInspect.holding(event.getPlayer())) event.setCancelled(true); // creative mode breaks at once
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInspectScroll(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        if (!player.isSneaking()) return;
        if (!TyphonInspect.TOOL.equals(toolOf(player.getInventory().getItem(event.getPreviousSlot())))) return;
        WorldRuntime runtime = TyphonWorlds.opened(player.getWorld());
        InspectSession s = runtime == null ? null : runtime.inspect.find(player.getUniqueId());
        if (s == null || !s.on) return;
        int step = Math.floorMod(event.getNewSlot() - event.getPreviousSlot() + 4, 9) - 4; // wheel down is the next slot
        if (step == 0) return;
        event.setCancelled(true);
        int depth;
        synchronized (runtime) {
            depth = runtime.inspect.depth(player.getUniqueId(), s.probeDepth + Integer.signum(step));
        }
        player.sendActionBar(Component.text(depth == 0 ? "Probe: the block you look at" : "Probe: " + depth + " blocks below"));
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
        PaperRemote.left(event.getPlayer());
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
