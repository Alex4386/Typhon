package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.products.BombHit;
import me.alex4386.typhon.core.world.WorldRuntime;

import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies the bomb hits the core fired (products plan P5, the event tier): a player's block breaks or
 * catches fire, a player is hurt or set alight. Core decided each one; here it is only checked that the
 * target is still there, on the thread that owns it (Folia: the block's region, the player's scheduler).
 */
final class TyphonBombHits {
    private TyphonBombHits() {}

    /** Seconds a player hit by a clast hot enough to light clothing burns: as long as vanilla fire sets (8 s). */
    private static final int FIRE_TICKS = 160;

    /** Folia: whether each player had something solid over their head, as their own thread last saw it (once a second). */
    static final java.util.Map<java.util.UUID, Boolean> SHELTERED = new java.util.concurrent.ConcurrentHashMap<>();

    /** Folia: whether each player could be leaned toward ({@link #able}), as their own thread last saw it (once a second). */
    static final java.util.Map<java.util.UUID, Boolean> ABLE = new java.util.concurrent.ConcurrentHashMap<>();

    /** When each player last respawned after a death ({@link System#nanoTime}), for the punishing layer's grace. */
    static final java.util.Map<java.util.UUID, Long> RESPAWNED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether the punishing layer may lean toward the player apart from the respawn grace (products P27a):
     * survival or adventure, not flying or gliding, alive. On the thread that owns the player.
     */
    static boolean able(Player player) {
        org.bukkit.GameMode mode = player.getGameMode();
        return (mode == org.bukkit.GameMode.SURVIVAL || mode == org.bukkit.GameMode.ADVENTURE)
                && !player.isFlying() && !player.isGliding() && !player.isDead();
    }

    /** Whether a player who is {@code able} is past the respawn grace ({@code punishing.targets.respawnGraceSeconds}, real seconds). */
    static boolean eligible(java.util.UUID id, boolean able, double graceS, long nowNanos) {
        if (!able) return false;
        Long respawned = RESPAWNED.get(id);
        return respawned == null || nowNanos - respawned >= graceS * 1e9;
    }

    /**
     * Whether something solid is over the player's head: the roof takes the bombs. Creative players and
     * spectators are not aimed at. On the thread that owns the player.
     */
    static boolean sheltered(Player player) {
        if (player.getGameMode() == org.bukkit.GameMode.CREATIVE || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) return true;
        org.bukkit.Location at = player.getLocation();
        return player.getWorld().getHighestBlockYAt(at.getBlockX(), at.getBlockZ(), HeightMap.MOTION_BLOCKING) > at.getBlockY() + 1;
    }

    /** Takes the world's fired hits and applies each where its target is. Under the world lock. */
    static void drain(World world, WorldRuntime runtime) {
        List<BombHit> hits = new ArrayList<>();
        runtime.drainHits(hits::add);
        for (BombHit hit : hits) {
            if (hit.player() != null) {
                Player player = Bukkit.getPlayer(hit.player());
                if (player == null || !player.getWorld().equals(world)) continue;
                if (TyphonMultithreading.isPaperMultithread) player.getScheduler().run(TyphonPlugin.plugin, task -> player(player, hit), null);
                else player(player, hit);
            } else if (TyphonMultithreading.isPaperMultithread) {
                Bukkit.getRegionScheduler().run(TyphonPlugin.plugin, world, hit.x() >> 4, hit.z() >> 4, task -> roof(world, hit));
            } else {
                roof(world, hit);
            }
        }
    }

    /** A player's block hit: only while it is still marked and still the highest solid block of its column. */
    static void roof(World world, BombHit hit) {
        if (!world.isChunkLoaded(hit.x() >> 4, hit.z() >> 4)) return;
        if (!TyphonPlacedBlocks.get(world, hit.x(), hit.y(), hit.z())) return;
        if (world.getHighestBlockYAt(hit.x(), hit.z(), HeightMap.MOTION_BLOCKING) != hit.y()) return;
        Block block = world.getBlockAt(hit.x(), hit.y(), hit.z());
        world.playSound(block.getLocation().add(0.5, 1, 0.5), Sound.BLOCK_STONE_HIT, SoundCategory.BLOCKS, 1, 0.6f);
        if (hit.ignites() && block.getType().isBurnable()) {
            Block above = block.getRelative(0, 1, 0);
            if (above.getType().isAir()) above.setType(Material.FIRE);
        }
        if (hit.breaks()) {
            Block other = TyphonPlacedBlocks.partner(block);
            Material otherWas = other == null ? null : other.getType();
            TyphonPlacedBlocks.set(block, false);
            block.breakNaturally();
            TyphonWorlds.changed(block);
            TyphonPlacedBlocks.tookWith(other, otherWas);
        }
    }

    /** A player in the open hit: hurt by the clasts' energy (armour counts, as for any hit), set alight by a hot one. */
    static void player(Player player, BombHit hit) {
        if (!player.isValid()) return;
        if (hit.damageHp() > 0) player.damage(hit.damageHp());
        if (hit.ignites()) player.setFireTicks(Math.max(player.getFireTicks(), FIRE_TICKS));
    }
}
