package me.alex4386.plugin.typhon.volcano.vent;

import me.alex4386.plugin.typhon.TyphonScheduler;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.plumbing.SeismicEvent;
import me.alex4386.typhon.core.settings.GeoScale;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Earthquakes as players feel them. Every quake of the plumbing ({@link SeismicEvent}) is shown:
 * each player whose felt amplitude at their distance from the hypocentre reaches
 * {@link EffectRules#FELT_AMPLITUDE} is shaken, harder and longer the stronger it is there. A player
 * shakes once at a time: a quake felt during a shake makes it stronger or longer, not a second one
 * (a swarm of rock failures would otherwise stack hundreds of shakes on one player).
 */
public class VolcanoTremor {
    public VolcanoVent vent;

    public VolcanoTremor(VolcanoVent vent) {
        this.vent = vent;
    }

    public void initialize() {
        this.vent.volcano.logger.log(VolcanoLogClass.TREMOR, "Intializing Volcano Tremor...");
    }

    public void shutdown() {}

    /** Shakes the players who feel the quake. */
    public void quake(SeismicEvent event) {
        Volcano volcano = vent.getVolcano();
        World world = vent.location.getWorld();
        GeoScale scale = volcano.core.scale();
        for (Player player : world.getPlayers()) {
            Location at = player.getLocation();
            double dx = (at.getX() - event.x()) * scale.horizontalMetresPerBlock(), dz = (at.getZ() - event.z()) * scale.horizontalMetresPerBlock();
            double dy = (at.getY() - event.y()) * scale.undergroundMetresPerBlock();
            double shake = EffectRules.shake(event.feltAt(Math.sqrt(dx * dx + dy * dy + dz * dz)));
            if (shake <= 0) continue;
            volcano.logger.debug(VolcanoLogClass.TREMOR, String.format("M%.1f felt by %s, shake %.2f", event.magnitude(), player.getName(), shake));
            shake(player, (int) Math.ceil(2 * shake), shake);
        }
    }

    /** A shake under way: the strongest power felt and the tick it runs to. */
    private static final class Shake {
        double power;
        int ticks, n;
        volatile int task = -1;
    }

    /** The shakes under way, one per entity. */
    private static final Map<UUID, Shake> shakes = new ConcurrentHashMap<>();

    /**
     * Shakes an entity standing on the ground for some seconds. Its own moves are left alone. If it
     * shakes already, that shake takes the larger power and runs at least as long.
     */
    public void shake(Entity entity, int seconds, double power) {
        int ticks = seconds * 20;
        Shake fresh = new Shake();
        Shake s = shakes.merge(entity.getUniqueId(), fresh, (old, f) -> {
            synchronized (old) {
                old.power = Math.max(old.power, power);
                old.ticks = Math.max(old.ticks, old.n + ticks);
            }
            return old;
        });
        if (s != fresh) return;
        synchronized (s) {
            s.power = power;
            s.ticks = ticks;
        }
        Runnable step = () -> {
            double p;
            int n;
            boolean done;
            synchronized (s) {
                p = s.power;
                n = s.n++;
                done = s.n > s.ticks;
            }
            if (entity.isValid() && entity.isOnGround()) {
                // a fixed pattern, not a roll: the shake alternates its direction every tick
                double sign = (n & 1) == 0 ? 1 : -1;
                float delta = (float) (0.02 * p * sign);
                Location now = entity.getLocation();
                Location to = new Location(entity.getWorld(), now.getX() + delta, now.getY(), now.getZ() - delta,
                        now.getYaw() + (float) (0.2 * p * sign), now.getPitch() - (float) (0.2 * p * sign));
                if (to.getBlock().getType().isAir()) entity.teleport(to);
            }
            if (done || !entity.isValid()) {
                shakes.remove(entity.getUniqueId(), s);
                TyphonScheduler.unregisterTask(s.task);
            }
        };
        s.task = TyphonScheduler.registerEntityTask(entity, step, 1L);
        if (s.task < 0) shakes.remove(entity.getUniqueId(), s);
    }
}
