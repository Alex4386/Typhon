package me.alex4386.typhon.core.radiant;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.platform.Keys;

import java.util.function.LongConsumer;

/**
 * The block kinds of the sections around the receivers of radiant heat: what shields a receiver near
 * it (P29). Core keeps no section kinds elsewhere ({@code WorldReads} holds one surface per column).
 *
 * <ul>
 *   <li>Registered with the world's {@link EngineSet}: it sees every section the world serves and keeps
 *       a copy only of those it wants: those around the receivers ({@link #want}) and those of the
 *       ignition candidate boxes ({@link #wantCandidates}).
 *   <li>Missing sections are asked for through the world's budgeted read queue
 *       ({@code WorldService.requestSection}); never read here.
 *   <li>A copy is dropped when a block in it changes, when it unloads and when its chunk unloads, and
 *       asked for again while still wanted. The core's own writes (lava, deposits) do not drop it (flag).
 *   <li>At most {@link #CAP} copies, the least recently wanted evicted first.
 *   <li>Copies are immutable {@code byte[4096]}s of {@code BlockKind} ordinals at {@code Keys.local}:
 *       a worker reads them as they are.
 * </ul>
 *
 * Used under the world lock.
 */
public final class RadiantSections implements EngineSet.Observer {
    /** Most copies kept: 4096 × 4 KiB = 16 MiB. Chosen. */
    public static final int CAP = 4096;

    private final LongConsumer request;
    private final Long2ObjectLinkedOpenHashMap<byte[]> held = new Long2ObjectLinkedOpenHashMap<>();
    /** The keys of {@link #held} by chunk column: an unloading chunk finds its copies without a scan. */
    private final Long2ObjectOpenHashMap<LongOpenHashSet> byColumn = new Long2ObjectOpenHashMap<>();
    private LongOpenHashSet wanted = new LongOpenHashSet();
    /** The two parts of {@link #wanted}: around the receivers, and in the ignition candidate boxes. */
    private LongOpenHashSet receivers = new LongOpenHashSet(), candidates = new LongOpenHashSet();
    /** Asked for and not served yet. */
    private final LongOpenHashSet asked = new LongOpenHashSet();
    /** Copies taken and evicted since construction. */
    public long copied, evicted;

    /** @param request asks the world for a bulk read of a section */
    public RadiantSections(LongConsumer request) {
        this.request = request;
    }

    /**
     * The sections around the receivers from now on. With those of the candidate boxes they are what is
     * wanted: copies no longer wanted are dropped; wanted ones held are kept as the most recently wanted;
     * the rest are asked for, while the copies held and asked for stay under {@link #CAP}.
     */
    public void want(LongOpenHashSet sections) {
        receivers = sections;
        update();
    }

    /** The sections of the ignition candidate boxes from now on (see {@link #want}). */
    public void wantCandidates(LongOpenHashSet sections) {
        candidates = sections;
        update();
    }

    private void update() {
        LongOpenHashSet sections;
        if (candidates.isEmpty()) sections = receivers;
        else if (receivers.isEmpty()) sections = candidates;
        else {
            sections = new LongOpenHashSet(receivers);
            sections.addAll(candidates);
        }
        wanted = sections;
        for (var it = held.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            long key = it.next().getLongKey();
            if (!sections.contains(key)) {
                it.remove();
                unindex(key);
            }
        }
        asked.retainAll(sections);
        for (LongIterator it = sections.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (held.containsKey(key)) held.getAndMoveToLast(key);
            else ask(key);
        }
    }

    private void ask(long key) {
        if (asked.contains(key) || held.size() + asked.size() >= CAP) return;
        asked.add(key);
        request.accept(key);
    }

    /** Wants nothing and holds nothing. */
    public void clear() {
        wanted = new LongOpenHashSet();
        receivers = new LongOpenHashSet();
        candidates = new LongOpenHashSet();
        held.clear();
        byColumn.clear();
        asked.clear();
    }

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {
        if (!wanted.contains(sectionKey)) return;
        asked.remove(sectionKey);
        // a copy held that is the same is kept: a section is served again and again unchanged (performance, not physics)
        byte[] have = held.getAndMoveToLast(sectionKey);
        if (have != null && java.util.Arrays.equals(have, kinds4096)) {
            copied++;
            return;
        }
        if (held.putAndMoveToLast(sectionKey, kinds4096.clone()) == null) index(sectionKey);
        copied++;
        while (held.size() > CAP) {
            unindex(held.firstLongKey());
            held.removeFirst();
            evicted++;
        }
    }

    @Override
    public void blockChanged(int x, int y, int z) {
        drop(Keys.sectionOf(x, y, z));
    }

    @Override
    public void sectionUnloaded(long sectionKey) {
        drop(sectionKey);
    }

    /** A chunk unloaded: every copy of its column of sections is dropped. Costs the copies of that column only. */
    public void chunkUnloaded(int chunkX, int chunkZ) {
        LongOpenHashSet gone = byColumn.get(Keys.column(chunkX, chunkZ));
        if (gone == null) return;
        for (long key : gone.toLongArray()) drop(key);
    }

    private void index(long key) {
        byColumn.computeIfAbsent(Keys.column(Keys.sectionX(key), Keys.sectionZ(key)), c -> new LongOpenHashSet()).add(key);
    }

    private void unindex(long key) {
        long column = Keys.column(Keys.sectionX(key), Keys.sectionZ(key));
        LongOpenHashSet keys = byColumn.get(column);
        if (keys != null && keys.remove(key) && keys.isEmpty()) byColumn.remove(column);
    }

    private void drop(long key) {
        if (held.remove(key) == null) return;
        unindex(key);
        asked.remove(key);
        if (wanted.contains(key)) ask(key);
    }

    /** Sections wanted now, around receivers and in candidate boxes. */
    public int wanted() {
        return wanted.size();
    }

    /** Chunk columns with copies held: for tests. */
    int columnsIndexed() {
        return byColumn.size();
    }

    /** Copies held. */
    public int size() {
        return held.size();
    }

    public boolean holds(long sectionKey) {
        return held.containsKey(sectionKey);
    }

    /** The copies held now, in a map of their own for a worker: the arrays are never written. */
    public Long2ObjectOpenHashMap<byte[]> snapshot() {
        return new Long2ObjectOpenHashMap<>(held);
    }
}
