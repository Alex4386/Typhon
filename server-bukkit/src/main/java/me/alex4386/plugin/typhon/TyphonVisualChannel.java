package me.alex4386.plugin.typhon;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.bomb.VolcanoBomb;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoAutoStart;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.physics.VolcanoScale;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.visual.Hello;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.visual.VolcanoVisual;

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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sends the raw eruption state to players whose client has the Typhon mod, over the
 * {@link VisualProtocol#CHANNEL} plugin-message channel. Players without it see blocks, displays
 * and particles as before.
 */
public final class TyphonVisualChannel implements PluginMessageListener, Listener {
    /** Server ticks between two states of a volcano. */
    public static final long PERIOD_TICKS = 10;

    /** Players who said hello, with the protocol version agreed with them. */
    private final Map<UUID, Integer> modPlayers = new ConcurrentHashMap<>();
    /** Volcanoes whose state could not be sent, so the log names each once. */
    private final Set<String> unsendable = new HashSet<>();
    private Runnable cancelTask = null;

    public void initialize() {
        Bukkit.getMessenger().registerIncomingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        Bukkit.getPluginManager().registerEvents(this, TyphonPlugin.plugin);
        cancelTask = TyphonHost.INSTANCE.repeat(this::broadcast, PERIOD_TICKS);
    }

    public void shutdown() {
        if (cancelTask != null) cancelTask.run();
        cancelTask = null;
        Bukkit.getMessenger().unregisterIncomingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(TyphonPlugin.plugin, VisualProtocol.CHANNEL);
        HandlerList.unregisterAll(this);
        modPlayers.clear();
    }

    public boolean hasMod(Player player) {
        return modPlayers.containsKey(player.getUniqueId());
    }

    /**
     * THE switch point for players with the mod: every display entity that only stands in for something
     * the mod draws itself (ash clouds, pyroclastic clouds) is passed through here when it is spawned.
     * Does nothing yet, because the mod cannot draw yet. Once it can: hide {@code standIn} from every
     * player with {@link #hasMod} here (Player#hideEntity), and from those who say hello later.
     */
    public static void vanillaOnly(Entity standIn) {
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        try {
            if (!(VisualProtocol.decode(message) instanceof Hello hello)) return; // clients only say hello
            int version = VisualProtocol.agree(hello.version());
            if (version == 0) return;
            modPlayers.put(player.getUniqueId(), version);
            player.sendPluginMessage(TyphonPlugin.plugin, VisualProtocol.CHANNEL,
                    VisualProtocol.encode(new Hello(version, "typhon-bukkit " + TyphonPlugin.version)));
        } catch (IOException e) {
            // not ours or broken: ignore, as any other unknown plugin message
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        modPlayers.remove(event.getPlayer().getUniqueId());
    }

    // shortcut: every volcano of the world goes to every player with the mod in it, and the engines' lists
    // are read from this global task; filter by distance, and read per region, when worlds with many
    // volcanoes or Folia show a need.
    private void broadcast() {
        if (modPlayers.isEmpty()) return;
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (volcano.location.getWorld() == null) continue;
            List<Player> players = new ArrayList<>();
            for (Player player : volcano.location.getWorld().getPlayers()) {
                if (hasMod(player)) players.add(player);
            }
            if (players.isEmpty()) continue;
            try {
                byte[] state = VisualProtocol.encode(snapshot(volcano));
                for (Player player : players) player.sendPluginMessage(TyphonPlugin.plugin, VisualProtocol.CHANNEL, state);
            } catch (RuntimeException e) {
                // one volcano that cannot be sent must not cost the others their state; said once, not every period
                if (unsendable.add(volcano.name)) {
                    TyphonPlugin.plugin.getLogger().log(java.util.logging.Level.WARNING, "No visual state of volcano "
                            + volcano.name + " reaches players with the mod: " + e.getMessage(), e);
                }
            }
        }
    }

    /**
     * Most lava cells sent for one vent, those nearest the vent first: 9 bytes each, so a volcano with
     * several vents stays far below the 1 MiB a plugin message may carry.
     * shortcut: the same cells for every player; pick them by distance to each player once a client draws them.
     */
    static final int MAX_LAVA_CELLS = 4096;

    /** What the engines and the magma system know right now, the raw lava field included. */
    static VolcanoVisual snapshot(Volcano volcano) {
        VolcanoAutoStart auto = volcano.autoStart;
        VolcanoVent driven = auto.canAutoStart && auto.isDriving() ? auto.getActiveVent() : null;
        List<VentVisual> vents = new ArrayList<>();
        for (VolcanoVent vent : volcano.manager.getVents()) {
            boolean erupting = vent.erupt.isErupting();
            // the summit is only looked up while the engines keep it current anyway
            Location top = erupting ? vent.getSummitBlock().getLocation().add(0.5, 1, 0.5) : vent.location;

            EruptionClassifier.Style style = null;
            VentVisual.Plume plume = null;
            VentVisual.Fountain fountain = null;
            if (erupting) {
                try {
                    style = EruptionClassifier.Style.valueOf(vent.erupt.getStyle().name());
                } catch (IllegalArgumentException e) {
                    // a legacy style the physics has no name for
                }
            }
            if (vent == driven) {
                // only an eruption the magma system drives has a column and a fountain with real numbers
                VentOutput out = auto.driver.lastOutput;
                VolcanoScale scale = auto.getScale();
                float temperature = (float) auto.driver.system.magma.temperatureC();
                if (out.plumeHeightM > 0) {
                    plume = new VentVisual.Plume((float) scale.metresToBlocks(out.plumeHeightM), vent.craterRadius,
                            (float) out.ashKgPerS, temperature);
                }
                if (out.fountainHeightM > 0) {
                    fountain = new VentVisual.Fountain((float) scale.metresToBlocks(out.fountainHeightM),
                            (float) (out.lavaKgPerS + out.bombKgPerS), temperature);
                }
            }

            // the vent status is the alert level for hand-run vents too; the measurements exist for the automatic one
            int alert = Math.clamp(vent.getStatus().ordinal() - 1, 0, 3);
            Unrest unrest = auto.canAutoStart && vent.isMainVent() ? auto.driver.lastUnrest : new Unrest(0, 0, 0, 0);

            List<VentVisual.Bomb> bombs = new ArrayList<>();
            for (Map.Entry<FallingBlock, VolcanoBomb> entry : vent.bombs.bombMap.entrySet()) {
                FallingBlock block = entry.getKey();
                if (!block.isValid() || bombs.size() >= 0xFFFF) continue;
                Location at = block.getLocation();
                Vector v = block.getVelocity();
                bombs.add(new VentVisual.Bomb(block.getEntityId(), (float) (at.getX() - top.getX()),
                        (float) (at.getY() - top.getY()), (float) (at.getZ() - top.getZ()),
                        (float) v.getX(), (float) v.getY(), (float) v.getZ(), entry.getValue().bombRadius, Float.NaN));
            }

            vents.add(new VentVisual(vent.getName(), top.getX(), top.getY(), top.getZ(), vent.craterRadius, erupting,
                    style, new VentVisual.UnrestVisual(alert, (float) unrest.quakesPerDay(), (float) unrest.upliftM(),
                            (float) unrest.gasFluxKgPerS()),
                    plume, fountain, vent.ash.visualPuffs(top), vent.ash.visualFlows(top), bombs,
                    vent.lavaFlow.visual(new BlockPos(top.getBlockX(), top.getBlockY(), top.getBlockZ()), MAX_LAVA_CELLS)));
        }
        return new VolcanoVisual(volcano.name, Bukkit.getCurrentTick(), vents);
    }
}
