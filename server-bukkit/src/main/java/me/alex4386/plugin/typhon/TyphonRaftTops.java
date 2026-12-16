package me.alex4386.plugin.typhon;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Standable tops of pumice rafts on Paper (products P15d): the blocks the core asks for under a player over a raft
 * ({@code DisplayViewer.tops}) each hold an invisible shulker, which every client, with or without the mod, and the server
 * treat as solid. The shulker has no AI, takes no damage, makes no sound and is not saved; it goes when the player
 * leaves the raft, the world or the server.
 *
 * <p>A shulker fills its block and stays there: its position snaps to the block, it cannot be pushed, and with no AI it
 * does not teleport away from water, where it finds nothing to attach to. On the player's own thread (their region on
 * Folia); a top in a region the thread does not own waits until it does.
 */
final class TyphonRaftTops {
    /** Scoreboard tag on every top. */
    static final String TAG = "typhon_raft_top";

    private TyphonRaftTops() {}

    /** Each player's tops by block. */
    private static final Map<UUID, Map<Long, Shulker>> held = new ConcurrentHashMap<>();

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    /** Keeps a top in each block of {@code tops} (x y z interleaved) and takes away the player's others. On the player's thread. */
    static void update(Player player, int[] tops) {
        Map<Long, Shulker> mine = held.get(player.getUniqueId());
        if (tops.length == 0 && (mine == null || mine.isEmpty())) return;
        if (mine == null) held.put(player.getUniqueId(), mine = new HashMap<>());
        World world = player.getWorld();
        java.util.HashSet<Long> wanted = new java.util.HashSet<>();
        for (int i = 0; i < tops.length; i += 3) wanted.add(key(tops[i], tops[i + 1], tops[i + 2]));
        for (Iterator<Map.Entry<Long, Shulker>> it = mine.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, Shulker> e = it.next();
            Shulker s = e.getValue();
            if (s.isValid() && s.getWorld().equals(world) && wanted.contains(e.getKey())) continue;
            remove(s);
            it.remove();
        }
        for (int i = 0; i < tops.length; i += 3) {
            long k = key(tops[i], tops[i + 1], tops[i + 2]);
            if (mine.containsKey(k)) continue;
            Location at = new Location(world, tops[i] + 0.5, tops[i + 1], tops[i + 2] + 0.5);
            if (!Bukkit.isOwnedByCurrentRegion(at) || !world.isChunkLoaded(tops[i] >> 4, tops[i + 2] >> 4)) continue;
            Shulker s = world.spawn(at, Shulker.class, TyphonRaftTops::prepare);
            if (s.isValid()) mine.put(k, s);
        }
    }

    /** No AI, no damage, no sound, not saved, not counted against the mob cap, unseen. */
    private static void prepare(Shulker s) {
        s.setAI(false);
        s.setInvisible(true);
        s.setInvulnerable(true);
        s.setSilent(true);
        s.setPersistent(false);
        s.setRemoveWhenFarAway(false);
        s.setCanPickupItems(false);
        s.setPeek(0);
        s.addScoreboardTag(TAG);
    }

    /** Takes a top away, on the thread that owns it. */
    private static void remove(Entity e) {
        if (!e.isValid()) return;
        if (Bukkit.isOwnedByCurrentRegion(e)) e.remove();
        else {
            try {
                e.getScheduler().run(TyphonPlugin.plugin, t -> e.remove(), null);
            } catch (RuntimeException stopping) {
                // the plugin is stopping: the top is not saved, it goes with its chunk
            }
        }
    }

    /** The player left the world or the server: their tops go. Any thread. */
    static void clear(UUID player) {
        Map<Long, Shulker> mine = held.remove(player);
        if (mine != null) for (Shulker s : mine.values()) remove(s);
    }

    /** The plugin stops: every top goes (they are not saved either way). */
    static void clearAll() {
        for (UUID id : held.keySet()) clear(id);
    }
}
