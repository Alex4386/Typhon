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

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Earthquakes as players feel them. Every quake of the plumbing ({@link SeismicEvent}) is shown:
 * each player whose felt amplitude at their distance from the hypocentre reaches
 * {@link EffectRules#FELT_AMPLITUDE} is shaken, harder and longer the stronger it is there.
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

    /** Shakes an entity standing on the ground for some seconds. Its own moves are left alone. */
    public void shake(Entity entity, int seconds, double power) {
        AtomicInteger loop = new AtomicInteger();
        int ticks = seconds * 20;
        AtomicInteger task = new AtomicInteger();
        Runnable step = () -> {
            if (entity.isValid() && entity.isOnGround()) {
                // a fixed pattern, not a roll: the shake alternates its direction every tick
                int n = loop.get();
                double sign = (n & 1) == 0 ? 1 : -1;
                float delta = (float) (0.02 * power * sign);
                Location now = entity.getLocation();
                Location to = new Location(entity.getWorld(), now.getX() + delta, now.getY(), now.getZ() - delta,
                        now.getYaw() + (float) (0.2 * power * sign), now.getPitch() - (float) (0.2 * power * sign));
                if (to.getBlock().getType().isAir()) entity.teleport(to);
            }
            if (loop.incrementAndGet() > ticks) TyphonScheduler.unregisterTask(task.get());
        };
        task.set(TyphonScheduler.registerGlobalTask(step, 1L));
    }
}
