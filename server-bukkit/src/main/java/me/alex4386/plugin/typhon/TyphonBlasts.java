package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.products.BlastHarm;
import me.alex4386.typhon.core.products.BlastWave;
import me.alex4386.typhon.core.products.Blasts;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.world.WorldRuntime;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Applies the air blasts core worked out (products plan P17d) to the players and mobs near each player: the harm and
 * the push of {@link BlastHarm}. The entities near a player are the player's region's, so each player's part runs on
 * the player's scheduler on Folia (no entity is touched off its region). Mobs far from every player are not looked at
 * (flag, as for the density currents). Windows break in core, through the alterations.
 */
final class TyphonBlasts {
    private TyphonBlasts() {}

    /** Blocks around a player whose bodies a blast is applied to, across and up: as the density currents' look. */
    static final double REACH = 32;

    /** Takes the world's blasts and applies each around every player it reaches. Under the world lock. */
    static void drain(World world, WorldRuntime runtime) {
        List<Blasts.Event> blasts = new ArrayList<>();
        runtime.drainBlasts(blasts::add);
        if (blasts.isEmpty()) return;
        double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
        List<Set<UUID>> seen = new ArrayList<>();
        for (int i = 0; i < blasts.size(); i++) seen.add(ConcurrentHashMap.newKeySet());
        boolean folia = TyphonMultithreading.isPaperMultithread;
        Predicate<Entity> owned = folia ? Bukkit::isOwnedByCurrentRegion : entity -> true;
        for (Player player : world.getPlayers()) {
            if (folia) player.getScheduler().run(TyphonPlugin.plugin, task -> around(player, blasts, seen, tick, owned), null);
            else around(player, blasts, seen, tick, owned);
        }
    }

    /**
     * The blasts that reach the player's surroundings, on the player and the living things near that {@code owned} (on
     * Folia: the thread's region owns them; another region's are left to that region's players). On the player's thread.
     */
    static void around(Player player, List<Blasts.Event> blasts, List<Set<UUID>> seen, double tick, Predicate<Entity> owned) {
        if (!player.isValid()) return;
        Location at = player.getLocation();
        List<Entity> near = null;
        for (int i = 0; i < blasts.size(); i++) {
            Blasts.Event e = blasts.get(i);
            double reach = e.reachBlocks() + REACH;
            double dx = at.getX() - (e.x() + 0.5), dy = at.getY() - e.y(), dz = at.getZ() - (e.z() + 0.5);
            if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
            if (near == null) near = player.getNearbyEntities(REACH, REACH, REACH);
            if (seen.get(i).add(player.getUniqueId())) apply(player, e, tick);
            for (Entity entity : near) {
                if (entity instanceof LivingEntity living && owned.test(living) && seen.get(i).add(living.getUniqueId())) apply(living, e, tick);
            }
        }
    }

    /** One blast on one living thing: harm by its overpressure and by what it is thrown against, then the push. */
    static void apply(LivingEntity living, Blasts.Event e, double tick) {
        if (living.isDead() || living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) return;
        Location at = living.getLocation();
        double mx = at.getX() - (e.x() + 0.5), my = at.getY() + living.getHeight() / 2 - (e.y() + 0.5), mz = at.getZ() - (e.z() + 0.5);
        BlastWave.Wave w = e.at(mx, my, mz);
        if (w == null) return;
        double len = Math.sqrt(mx * mx + my * my + mz * mz);
        double ux = len > 0 ? mx / len : 0, uy = len > 0 ? my / len : 0, uz = len > 0 ? mz / len : 0;
        BlastHarm.Result r = BlastHarm.body(w, blocked(living, ux, uz));
        if (r.harm() > 0) {
            AttributeInstance max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            double health = max == null ? living.getHealth() : max.getValue();
            living.damage(health * r.harm(), DamageSource.builder(DamageType.EXPLOSION).build());
        }
        if (r.pushMPerS() > 0 && !living.isDead()) {
            double v = PdcHarm.blocksPerTick(r.pushMPerS(), e.metresPerBlock(), tick);
            living.setVelocity(living.getVelocity().add(new Vector(ux * v, uy * v, uz * v)));
        }
    }

    /**
     * Whether something hard stands right where the push throws the body: a solid block beside its feet or its head, one
     * step along the larger horizontal part of the push (flag: a wall farther off is not looked for).
     */
    static boolean blocked(LivingEntity living, double ux, double uz) {
        if (ux == 0 && uz == 0) return false;
        int sx = Math.abs(ux) >= Math.abs(uz) ? (int) Math.signum(ux) : 0, sz = sx == 0 ? (int) Math.signum(uz) : 0;
        Location at = living.getLocation();
        World world = living.getWorld();
        int x = at.getBlockX() + sx, z = at.getBlockZ() + sz, feet = at.getBlockY(), head = (int) Math.floor(at.getY() + living.getHeight() - 0.01);
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
        // Folia: a block of another region is not read (flag: a body at a region's edge is taken as in the open)
        if (TyphonMultithreading.isPaperMultithread && !Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4)) return false;
        for (int y = feet; y <= head; y++) if (world.getBlockAt(x, y, z).getType().isSolid()) return true;
        return false;
    }
}
