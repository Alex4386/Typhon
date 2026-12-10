package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.bomb.VolcanoBomb;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.InspectControl;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualFeed;
import me.alex4386.typhon.core.visual.VisualMessage;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.util.Vector;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@link VisualProtocol#CHANNEL} plugin-message channel: the hello of a client with the Typhon
 * mod, and its inspect controls. What such a player is sent is planned by the core's
 * {@link VisualFeed} of their world and handed over by {@link TyphonInspect}'s task on the player's
 * thread. The plugin's own engines (bombs, ash, flows, the crater) add to the core's volcano states
 * through {@link #extras}.
 */
public final class TyphonVisualChannel implements PluginMessageListener, Listener {
    /** Players who said hello, with the protocol version agreed with them. */
    private final Map<UUID, Integer> modPlayers = new ConcurrentHashMap<>();

    public void initialize() {
        Bukkit.getMessenger().registerIncomingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        Bukkit.getPluginManager().registerEvents(this, TyphonPlugin.plugin);
    }

    public void shutdown() {
        Bukkit.getMessenger().unregisterIncomingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        HandlerList.unregisterAll(this);
        modPlayers.clear();
    }

    public boolean hasMod(Player player) {
        return modPlayers.containsKey(player.getUniqueId());
    }

    /** The protocol version agreed with a player's client, 0 without the mod. */
    public int version(Player player) {
        return modPlayers.getOrDefault(player.getUniqueId(), 0);
    }

    /**
     * THE switch point for players with the mod: every display entity that only stands in for something
     * the mod draws itself (ash clouds, pyroclastic clouds) is passed through here when it is spawned.
     * Does nothing yet, because the mod cannot draw yet ({@code VisualFeed.Fallback}). Once it can: hide
     * {@code standIn} from every player with {@link #hasMod} here (Player#hideEntity), and from those who say hello later.
     */
    public static void vanillaOnly(Entity standIn) {
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        VisualMessage decoded;
        try {
            decoded = VisualProtocol.decode(message);
        } catch (IOException e) {
            return; // not ours or broken: ignore, as any other unknown plugin message
        }
        if (decoded instanceof Hello hello) {
            int version = VisualProtocol.agree(hello.version());
            if (version == 0) return;
            modPlayers.put(player.getUniqueId(), version);
            player.sendPluginMessage(TyphonPlugin.plugin, VisualProtocol.CHANNEL,
                    VisualProtocol.encode(new Hello(version, "typhon-bukkit " + TyphonPlugin.version)));
            WorldRuntime runtime = TyphonInspect.runtimeOf(player);
            runtime.feed.viewer(player.getUniqueId()).mod(version);
            TyphonInspect.track(player);
        } else if (decoded instanceof InspectControl control && hasMod(player)) {
            WorldRuntime runtime = TyphonInspect.runtimeOf(player);
            synchronized (runtime) {
                runtime.inspect.control(player.getUniqueId(), control, player.hasPermission("typhon.inspect"), System.currentTimeMillis());
            }
            TyphonInspect.track(player);
        }
        // a client sends nothing else; parts from a client are not taken
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        modPlayers.remove(event.getPlayer().getUniqueId());
    }

    /**
     * What the plugin's engines add to a vent's state: its crater, its status as the alert, an eruption
     * a manual engine runs, and the bombs, ash and flows only the plugin simulates. Called under the
     * world lock while the core builds a state.
     */
    static void extras(WorldVolcano core, WorldVolcano.Vent at, VisualFeed.VentExtras out) {
        Volcano volcano = TyphonPlugin.listVolcanoes.get(core.name());
        if (volcano == null) return;
        VolcanoVent vent = at.main() ? volcano.mainVent : volcano.subVents.get(at.name());
        if (vent == null) return;
        out.craterRadius = vent.craterRadius;
        out.alertLevel = Math.clamp(vent.getStatus().ordinal() - 1, 0, 3);
        if (vent.erupt.isErupting()) {
            out.erupting = true;
            try {
                out.style = EruptionClassifier.Style.valueOf(vent.erupt.getStyle().name());
            } catch (IllegalArgumentException e) {
                // a legacy style the physics has no name for
            }
        }
        Location top = new Location(vent.location.getWorld(), out.topX, out.topY, out.topZ);
        // shortcut: the engines' lists are read on the thread that builds the state (Folia: the global tick)
        for (Map.Entry<FallingBlock, VolcanoBomb> entry : vent.bombs.bombMap.entrySet()) {
            FallingBlock block = entry.getKey();
            if (!block.isValid() || out.bombs.size() >= 0xFFFF) continue;
            Location p = block.getLocation();
            Vector v = block.getVelocity();
            out.bombs.add(new VentVisual.Bomb(block.getEntityId(), (float) (p.getX() - top.getX()), (float) (p.getY() - top.getY()),
                    (float) (p.getZ() - top.getZ()), (float) v.getX(), (float) v.getY(), (float) v.getZ(), entry.getValue().bombRadius, Float.NaN));
        }
        out.ash.addAll(vent.ash.visualPuffs(top));
        out.pdcs.addAll(vent.ash.visualFlows(top));
    }
}
