package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.products.BlastHarm;
import me.alex4386.typhon.core.products.BlastWave;
import me.alex4386.typhon.core.products.Blasts;
import me.alex4386.typhon.core.products.pdc.PdcHarm;
import me.alex4386.typhon.core.world.WorldRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Applies the air blasts core worked out (products plan P17d) to the players and mobs near each player: the harm and the
 * push of {@link BlastHarm}, as the plugin's {@code TyphonBlasts}. One thread owns every entity here. Mobs far from every
 * player are not looked at (flag, as for the density currents). Windows break in core, through the alterations.
 */
public final class FabricBlasts {
    private FabricBlasts() {}

    /** Blocks around a player whose bodies a blast is applied to, across and up: as the density currents' look. */
    static final double REACH = 32;

    /** Takes the level's blasts and applies each around every player it reaches. Under the world lock, on the server thread. */
    public static void drain(ServerLevel level, WorldRuntime runtime) {
        runtime.drainBlasts(e -> apply(level, runtime, e));
    }

    /** One blast on the bodies near the players it reaches, each once. */
    static void apply(ServerLevel level, WorldRuntime runtime, Blasts.Event e) {
        double tick = me.alex4386.typhon.core.settings.Clock.seconds(runtime.settings, 1); // the push is on the world's clock
        double reach = e.reachBlocks() + REACH;
        Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - (e.x() + 0.5), dy = player.getY() - e.y(), dz = player.getZ() - (e.z() + 0.5);
            if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
            if (seen.add(player)) body(level, player, e, tick);
            for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(REACH, REACH, REACH)))
                if (entity instanceof LivingEntity living && seen.add(living)) body(level, living, e, tick);
        }
    }

    /** One blast on one living thing: harm by its overpressure and by what it is thrown against, then the push. */
    static void body(ServerLevel level, LivingEntity living, Blasts.Event e, double tick) {
        if (!living.isAlive() || living instanceof ServerPlayer p && (p.isCreative() || p.isSpectator())) return;
        double mx = living.getX() - (e.x() + 0.5), my = living.getY() + living.getBbHeight() / 2 - (e.y() + 0.5), mz = living.getZ() - (e.z() + 0.5);
        BlastWave.Wave w = e.at(mx, my, mz);
        if (w == null) return;
        double len = Math.sqrt(mx * mx + my * my + mz * mz);
        double ux = len > 0 ? mx / len : 0, uy = len > 0 ? my / len : 0, uz = len > 0 ? mz / len : 0;
        BlastHarm.Result r = BlastHarm.body(w, blocked(level, living, ux, uz));
        if (r.harm() > 0) living.hurtServer(level, level.damageSources().explosion(null, null), (float) (living.getMaxHealth() * r.harm()));
        if (r.pushMPerS() > 0 && living.isAlive()) {
            double v = PdcHarm.blocksPerTick(r.pushMPerS(), e.metresPerBlock(), tick);
            living.push(ux * v, uy * v, uz * v);
            living.syncVelocity = true; // a player's client is told of the new motion
        }
    }

    /**
     * Whether something hard stands right where the push throws the body: a full block beside its feet or its head, one
     * step along the larger horizontal part of the push (flag: a wall farther off is not looked for).
     */
    static boolean blocked(ServerLevel level, LivingEntity living, double ux, double uz) {
        if (ux == 0 && uz == 0) return false;
        int sx = Math.abs(ux) >= Math.abs(uz) ? (int) Math.signum(ux) : 0, sz = sx == 0 ? (int) Math.signum(uz) : 0;
        int x = living.getBlockX() + sx, z = living.getBlockZ() + sz, feet = living.getBlockY();
        int head = (int) Math.floor(living.getY() + living.getBbHeight() - 0.01);
        if (!level.hasChunk(x >> 4, z >> 4)) return false;
        for (int y = feet; y <= head; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            if (level.getBlockState(pos).isCollisionShapeFullBlock(level, pos)) return true;
        }
        return false;
    }
}
