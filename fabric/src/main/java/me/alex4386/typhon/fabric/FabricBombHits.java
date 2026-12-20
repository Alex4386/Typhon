package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.products.BombHit;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Applies the bomb hits the core fired (products plan P5, the event tier): a player's block breaks or
 * catches fire, a player is hurt or set alight. Core decided each one; here it is only checked that the
 * target is still there. Server thread.
 */
public final class FabricBombHits {
    private FabricBombHits() {}

    /** Ticks a player hit by a clast hot enough to light clothing burns: as long as vanilla fire sets (8 s). */
    private static final int FIRE_TICKS = 160;

    /** Whether bombs pass a player by: something solid over the head takes them, and creative players and spectators are not aimed at. */
    static boolean sheltered(ServerLevel level, ServerPlayer player) {
        return exempt(player) || roofed(level, player.getBlockX(), player.getBlockY(), player.getBlockZ());
    }

    /** Creative players and spectators are not aimed at. */
    static boolean exempt(net.minecraft.world.entity.player.Player player) {
        return player.isCreative() || player.isSpectator();
    }

    /** When each player last respawned after a death ({@link System#nanoTime}), for the punishing layer's grace. Server thread. */
    private static final java.util.Map<java.util.UUID, Long> RESPAWNED = new java.util.HashMap<>();

    /** A respawn after a death starts the punishing layer's grace (products P27a). */
    static void respawned(java.util.UUID id, long nowNanos) {
        RESPAWNED.put(id, nowNanos);
    }

    static void quit(java.util.UUID id) {
        RESPAWNED.remove(id);
    }

    /**
     * Whether the punishing layer may lean toward a player (products P27a): survival or adventure, not
     * flying or gliding, alive, and past the respawn grace ({@code punishing.targets.respawnGraceSeconds},
     * real seconds).
     */
    static boolean eligible(net.minecraft.world.entity.player.Player player, double graceS, long nowNanos) {
        if (player.isCreative() || player.isSpectator() || player.getAbilities().flying || player.isFallFlying() || !player.isAlive()) return false;
        Long respawned = RESPAWNED.get(player.getUUID());
        return respawned == null || nowNanos - respawned >= graceS * 1e9;
    }

    /** Whether something solid stands over the head of someone whose feet are at (x, y, z). */
    static boolean roofed(ServerLevel level, int x, int y, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) > y + 2;
    }

    public static void apply(ServerLevel level, BombHit hit) {
        if (hit.player() != null) player(level, hit);
        else roof(level, hit);
    }

    /** A player's block hit: only while it is still marked and still the highest solid block of its column. */
    static void roof(ServerLevel level, BombHit hit) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(hit.x() >> 4, hit.z() >> 4);
        if (chunk == null || !FabricPlacedBlocks.get(chunk, hit.x(), hit.y(), hit.z())) return;
        if (level.getHeight(Heightmap.Types.MOTION_BLOCKING, hit.x(), hit.z()) - 1 != hit.y()) return;
        BlockPos pos = new BlockPos(hit.x(), hit.y(), hit.z());
        BlockState state = level.getBlockState(pos);
        level.playSound(null, pos, SoundEvents.STONE_HIT, SoundSource.BLOCKS, 1, 0.6f);
        if (hit.ignites() && state.ignitedByLava()) {
            BlockPos above = pos.above();
            if (level.getBlockState(above).isAir()) level.setBlockAndUpdate(above, BaseFireBlock.getState(level, above));
        }
        // the mark goes with the block (LevelChunkMixin)
        if (hit.breaks()) level.destroyBlock(pos, true);
    }

    /** A player in the open hit: hurt by the clasts' energy (armour counts, as for a falling block), set alight by a hot one. */
    static void player(ServerLevel level, BombHit hit) {
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(hit.player());
        if (player == null || player.level() != level) return;
        hurt(level, player, hit);
    }

    /** What a hit does to someone in the open. */
    static void hurt(ServerLevel level, net.minecraft.world.entity.LivingEntity living, BombHit hit) {
        if (!living.isAlive()) return;
        if (hit.damageHp() > 0) living.hurtServer(level, level.damageSources().fallingBlock(null), (float) hit.damageHp());
        if (hit.ignites()) living.setRemainingFireTicks(Math.max(living.getRemainingFireTicks(), FIRE_TICKS));
    }
}
