package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.geo.EffectRules;
import me.alex4386.typhon.core.plumbing.SeismicEvent;
import me.alex4386.typhon.core.settings.GeoScale;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Earthquakes as players feel them on Fabric, the same rule as the plugin's tremor: each player
 * whose felt amplitude at their distance from the hypocentre reaches {@link EffectRules#FELT_AMPLITUDE}
 * is shaken, harder and longer the stronger it is there.
 */
final class FabricTremor {
    private FabricTremor() {}

    private static final class Shake {
        final ServerPlayer player;
        final int ticks;
        final double power;
        int n;

        Shake(ServerPlayer player, int ticks, double power) {
            this.player = player;
            this.ticks = ticks;
            this.power = power;
        }
    }

    private static final List<Shake> shakes = new ArrayList<>();

    /** Shakes the players of a level who feel the quake. */
    static void quake(ServerLevel level, GeoScale scale, SeismicEvent event) {
        for (ServerPlayer player : level.players()) {
            double dx = (player.getX() - event.x()) * scale.horizontalMetresPerBlock(), dz = (player.getZ() - event.z()) * scale.horizontalMetresPerBlock();
            double dy = (player.getY() - event.y()) * scale.undergroundMetresPerBlock();
            double shake = EffectRules.shake(event.feltAt(Math.sqrt(dx * dx + dy * dy + dz * dz)));
            if (shake <= 0) continue;
            shakes.add(new Shake(player, (int) Math.ceil(2 * shake) * 20, shake));
        }
    }

    /** One server tick of the shakes under way. Its own moves are left alone. */
    static void tick() {
        for (Iterator<Shake> it = shakes.iterator(); it.hasNext(); ) {
            Shake s = it.next();
            ServerPlayer p = s.player;
            if (p.isRemoved() || s.n++ > s.ticks) {
                it.remove();
                continue;
            }
            if (!p.onGround()) continue;
            // a fixed pattern, not a roll: the shake alternates its direction every tick
            double sign = (s.n & 1) == 0 ? 1 : -1, delta = 0.02 * s.power * sign;
            double x = p.getX() + delta, z = p.getZ() - delta;
            ServerLevel level = (ServerLevel) p.level();
            if (!level.getBlockState(BlockPos.containing(x, p.getY(), z)).isAir()) continue;
            p.teleportTo(level, x, p.getY(), z, Set.of(), p.getYRot() + (float) (0.2 * s.power * sign), p.getXRot() - (float) (0.2 * s.power * sign), false);
        }
    }

    static void clear() {
        shakes.clear();
    }
}
