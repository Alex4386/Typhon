package me.alex4386.typhon.fabric;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.Shulker;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Standable tops of pumice rafts on Fabric (products P15d): the blocks the core asks for under a player over a raft
 * ({@code DisplayViewer.tops}) each hold an invisible shulker, which every client, with or without the mod, and the server
 * treat as solid. It has no AI, takes no damage and makes no sound; it goes when the player leaves the raft, the level or
 * the server.
 *
 * <p>Vanilla has no way to keep an entity out of the save: one saved by an autosave is discarded when it loads again
 * ({@link #loaded}). A shulker fills its block and stays there: its position snaps to the block, it cannot be pushed, and
 * with no AI it does not teleport away from water. On the server thread.
 */
public final class FabricRaftTops {
    /** Tag on every top. */
    public static final String TAG = "typhon_raft_top";

    private FabricRaftTops() {}

    private static final Map<UUID, Map<Long, Shulker>> held = new HashMap<>();
    /** The tops standing now: any other with the tag was saved and is discarded as it loads. */
    private static final Set<Entity> ours = Collections.newSetFromMap(new IdentityHashMap<>());

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    /** Keeps a top in each block of {@code tops} (x y z interleaved) and takes away the player's others. */
    static void update(ServerPlayer player, ServerLevel level, int[] tops) {
        Map<Long, Shulker> mine = held.get(player.getUUID());
        if (tops.length == 0 && (mine == null || mine.isEmpty())) return;
        if (mine == null) held.put(player.getUUID(), mine = new HashMap<>());
        Set<Long> wanted = new HashSet<>();
        for (int i = 0; i < tops.length; i += 3) wanted.add(key(tops[i], tops[i + 1], tops[i + 2]));
        for (Iterator<Map.Entry<Long, Shulker>> it = mine.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, Shulker> e = it.next();
            Shulker s = e.getValue();
            if (!s.isRemoved() && s.level() == level && wanted.contains(e.getKey())) continue;
            remove(s);
            it.remove();
        }
        for (int i = 0; i < tops.length; i += 3) {
            long k = key(tops[i], tops[i + 1], tops[i + 2]);
            if (mine.containsKey(k)) continue;
            if (level.getChunkSource().getChunkNow(tops[i] >> 4, tops[i + 2] >> 4) == null) continue;
            Shulker s = EntityTypes.SHULKER.create(level, EntitySpawnReason.COMMAND);
            if (s == null) continue;
            s.snapTo(tops[i] + 0.5, tops[i + 1], tops[i + 2] + 0.5);
            s.setNoAi(true);
            s.setInvisible(true);
            s.setPermanentlyInvulnerable(true);
            s.setSilent(true);
            // not despawned, and not counted against the mob cap
            s.setPersistenceRequired();
            s.addTag(TAG);
            ours.add(s);
            if (level.addFreshEntity(s)) mine.put(k, s);
            else ours.remove(s);
        }
    }

    private static void remove(Shulker s) {
        ours.remove(s);
        if (!s.isRemoved()) s.discard();
    }

    /** An entity loaded: a top that is not standing now was saved by an autosave, and goes. */
    static void loaded(Entity entity) {
        if (entity.entityTags().contains(TAG) && !ours.contains(entity)) entity.discard();
    }

    /** The player left the level or the server: their tops go. */
    static void clear(UUID player) {
        Map<Long, Shulker> mine = held.remove(player);
        if (mine != null) for (Shulker s : mine.values()) remove(s);
    }

    /** The server stops: every top goes. */
    static void clearAll() {
        for (UUID id : new java.util.ArrayList<>(held.keySet())) clear(id);
        ours.clear();
    }

    /** A player's tops standing now, for tests. */
    public static Map<Long, Shulker> of(UUID player) {
        Map<Long, Shulker> mine = held.get(player);
        return mine == null ? Map.of() : Collections.unmodifiableMap(mine);
    }
}
