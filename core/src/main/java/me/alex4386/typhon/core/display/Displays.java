package me.alex4386.typhon.core.display;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The virtual displays of one world, and what each player without the mod is sent of them
 * (products-research decision 4): queued animation records per player, with foveated priority.
 *
 * <ul>
 * <li>A display near the player ({@code display.nearBlocks}), in their field of view, or whose hazard
 *     reaches them is shown in full detail: keyframes every {@code display.keyframeTicks}, sent first.
 * <li>Any other display in range is shown at lower detail: its keyframe period grows with the square
 *     root of its distance, which keeps the chord error (g·T²/8 on a ballistic path) at the angle it
 *     has at the near distance. Under the bandwidth budget it is not spawned at all until the player's
 *     backlog has room again.
 * <li>Each player gets at most {@code visual.bytesPerTick} a tick on average; one record per display
 *     waits at a time (a newer keyframe replaces the waiting one).
 * <li>Players whose client has the mod are sent none, but for what the mod does not draw yet: it draws from our own data.
 * </ul>
 *
 * Producers ({@link #add}, {@link #look}, {@link #move}, {@link #remove}) and {@link #tick} run under
 * the world lock; {@link #drain} runs on the player's thread and hands the records to the host's
 * {@link VirtualDisplay.Out}.
 */
public final class Displays {
    /**
     * Wire bytes of each record when the host sends a teleport for a keyframe (Paper, FancySitula):
     * add-entity and entity-data bundle, entity data alone, teleport, remove packet and each id in it.
     * Measured in the Fabric game test {@code virtualDisplaysReachAVanillaClientAndNotAModClient}
     * with the game's own packet codec, frame length included, for a block display.
     */
    public static final VirtualDisplay.Costs TELEPORT_COSTS = new VirtualDisplay.Costs(151, 95, 66, 3, 2);

    /**
     * Ticks after a player is first seen before they are planned for: a Fabric client registers its
     * channels, and says hello, only after it joined. Flagged estimate: a client on a local network
     * does both within a few ticks; a second covers a slow link.
     */
    public static final int JOIN_GRACE_TICKS = 20;
    /** A viewer whose host stopped reporting it for this long is not planned for. */
    public static final int STALE_TICKS = 100;
    /** The longest interpolation a display entity takes (vanilla clamps teleport duration to 59 ticks). */
    public static final int MAX_PERIOD = 59;
    /**
     * Half-angle from the line of sight to the corners of the screen: the vanilla default field of view
     * (70° vertically) on a 16:9 window. A client with a wider view or window sees more; what it sees
     * beyond this is still shown, at lower detail.
     */
    public static final double VIEW_HALF_ANGLE = Math.atan(Math.tan(Math.toRadians(35)) * Math.hypot(1, 16.0 / 9));
    private static final double VIEW_COS = Math.cos(VIEW_HALF_ANGLE);

    private static final class Entry {
        final int id;
        DisplayLook look;
        DisplayMotion motion;
        int dataVersion, motionVersion;
        double hx = Double.NaN, hy, hz, hr;
        /** The tick the display goes by itself, or {@code Long.MAX_VALUE}. */
        long until = Long.MAX_VALUE;
        /** Sent to players with the mod too: what the mod does not draw yet (pumice rafts). */
        boolean everyone;

        Entry(int id, DisplayLook look, DisplayMotion motion) {
            this.id = id;
            this.look = look;
            this.motion = motion;
        }
    }

    private final SettingsLayer settings;
    private volatile VirtualDisplay host = VirtualDisplay.counter();
    private volatile VirtualDisplay.Costs costs = TELEPORT_COSTS;
    private final Int2ObjectLinkedOpenHashMap<Entry> entries = new Int2ObjectLinkedOpenHashMap<>();
    private final Map<UUID, DisplayViewer> viewers = new ConcurrentHashMap<>();
    private final AtomicLong joined = new AtomicLong();
    private volatile DisplayViewer[] order = new DisplayViewer[0];
    private volatile boolean orderStale;
    private int cursor;
    private long tickCount, stamp;
    private volatile boolean active;

    // what the planner did, for /typhon debug displays and the tests
    /** Viewers planned and displays dropped (not spawned for lack of bandwidth) since the world opened. */
    public long planned, dropped;
    /** Planning cost (ns) over the last {@link #tick}, and viewers planned in it. */
    public long lastTickNanos;
    public int lastPlanned;

    public Displays(SettingsLayer settings) {
        this.settings = settings;
    }

    /** The host's displays of this world, with the wire bytes its records cost. */
    public void host(VirtualDisplay host, VirtualDisplay.Costs costs) {
        this.host = host;
        this.costs = costs;
    }

    public VirtualDisplay.Costs costs() {
        return costs;
    }

    // ---- producers, under the world lock ----

    /** Adds a display; returns its id. */
    public int add(DisplayLook look, DisplayMotion motion) {
        return add(look, motion, Long.MAX_VALUE);
    }

    /** Adds a display that goes by itself at tick {@code until} (a bomb that lands then); returns its id. */
    public int add(DisplayLook look, DisplayMotion motion, long until) {
        return add(look, motion, until, false);
    }

    /**
     * Adds a display; with {@code everyone}, players whose client has the mod are sent it too (the mod does not
     * draw what it stands for). Returns its id.
     */
    public int add(DisplayLook look, DisplayMotion motion, long until, boolean everyone) {
        int id = host.newEntityId();
        Entry e = new Entry(id, look, motion);
        e.until = until;
        e.everyone = everyone;
        entries.put(id, e);
        if (until != Long.MAX_VALUE) expiring.add(e);
        active = true;
        return id;
    }

    /** A display looks different now: a data update for every player who sees it. */
    public void look(int id, DisplayLook look) {
        Entry e = entries.get(id);
        if (e == null || e.look.equals(look)) return;
        e.look = look;
        e.dataVersion++;
    }

    /** A display moves differently now: its next keyframes are taken from the new motion. */
    public void move(int id, DisplayMotion motion) {
        Entry e = entries.get(id);
        if (e == null || e.motion.equals(motion)) return;
        e.motion = motion;
        e.motionVersion++;
    }

    /** Where what the display stands for will strike, and how far around: a player in there sees it in full detail. */
    public void hazard(int id, double x, double y, double z, double radius) {
        Entry e = entries.get(id);
        if (e == null) return;
        e.hx = x;
        e.hy = y;
        e.hz = z;
        e.hr = radius;
    }

    public void remove(int id) {
        entries.remove(id);
    }

    /** Displays that go by themselves, soonest first. One removed before its time stays here until then and is passed over. */
    private final java.util.PriorityQueue<Entry> expiring = new java.util.PriorityQueue<>(Comparator.comparingLong((Entry e) -> e.until));

    /** The work is the displays that go, not all of them. */
    private void expire(long tick) {
        while (!expiring.isEmpty() && expiring.peek().until <= tick) {
            Entry e = expiring.poll();
            if (entries.get(e.id) == e) entries.remove(e.id);
        }
    }

    // ---- a test pattern for measuring, /typhon debug displays test ----

    private TestLoad test;

    /**
     * Keeps {@code count} test bombs in flight from (x, y, z) until {@code untilTick}: block displays
     * thrown on vanilla gravity (0.04 blocks/tick², a falling block's) in a fan of directions, each
     * thrown again as it lands. Not physics: a load for measuring viewers and bandwidth. 0 stops it.
     */
    public void test(int count, double x, double y, double z, long untilTick) {
        if (test != null) test.stop();
        test = count <= 0 ? null : new TestLoad(count, x, y, z, untilTick);
    }

    public int testCount() {
        return test == null ? 0 : test.ids.length;
    }

    private final class TestLoad {
        static final double G = 0.04;
        final int[] ids;
        final double x, y, z;
        final long untilTick;
        long thrown;

        TestLoad(int count, double x, double y, double z, long untilTick) {
            this.ids = new int[count];
            Arrays.fill(ids, -1);
            this.x = x;
            this.y = y;
            this.z = z;
            this.untilTick = untilTick;
        }

        void tick(long tick) {
            if (tick >= untilTick) {
                stop();
                test = null;
                return;
            }
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] >= 0 && entries.containsKey(ids[i])) continue;
                long n = thrown++;
                // golden-angle fan, speeds from 0.3 to 0.9 blocks a tick up and 0.1 to 0.5 out
                double a = n * 2.399963229728653, up = 0.3 + 0.6 * ((n * 0.6180339887) % 1), out = 0.1 + 0.4 * ((n * 0.7548776662) % 1);
                long flight = (long) Math.ceil(2 * up / G);
                ids[i] = add(BOMB_LOOK, new DisplayMotion(x, y, z, out * Math.cos(a), up, out * Math.sin(a), 0, -G, 0, tick), tick + flight);
            }
        }

        void stop() {
            for (int id : ids) if (id >= 0) remove(id);
        }
    }

    private static final DisplayLook BOMB_LOOK = DisplayLook.block("minecraft:magma_block", 0.6f, 0.6f, 0.6f, 0, 0, 0, 1, 15, 256);

    public boolean contains(int id) {
        return entries.containsKey(id);
    }

    public int size() {
        return entries.size();
    }

    /** Where a display is at a tick, or null. */
    public double[] position(int id, long tick) {
        Entry e = entries.get(id);
        return e == null ? null : new double[] {e.motion.x(tick), e.motion.y(tick), e.motion.z(tick)};
    }

    /** Whether there are displays, or players still holding some: hosts report players only then. Any thread. */
    public boolean active() {
        return active;
    }

    // ---- viewers, from the host ----

    /** The viewer of a player in this world, made on first use. Any thread. */
    public DisplayViewer viewer(UUID id) {
        DisplayViewer v = viewers.get(id);
        if (v != null) return v;
        return viewers.computeIfAbsent(id, k -> {
            orderStale = true;
            return new DisplayViewer(k, joined.getAndIncrement());
        });
    }

    public DisplayViewer find(UUID id) {
        return viewers.get(id);
    }

    public Collection<DisplayViewer> viewers() {
        return viewers.values();
    }

    /**
     * The host's snapshot of a player is fresh as of now. The first report starts the join grace
     * ({@link #JOIN_GRACE_TICKS}).
     */
    public void seen(DisplayViewer v) {
        long t = tickCount;
        if (v.firstSeen == Long.MIN_VALUE) v.firstSeen = t;
        v.seenTick = t;
    }

    /**
     * The player left this world (or the server). Their client dropped every entity of the world, so
     * nothing is taken away: what they had is forgotten. Any thread.
     */
    public void leave(UUID id) {
        DisplayViewer v = viewers.remove(id);
        if (v == null) return;
        orderStale = true;
        v.clearOutbox();
        v.forgotten = true;
    }

    /** Hands what may go this tick to the host. On a thread that owns the player; call once a tick. */
    public void drain(UUID id, VirtualDisplay.Out out) {
        DisplayViewer v = viewers.get(id);
        if (v != null) v.drain(out, (int) settings.get(Settings.VISUAL_BYTES_PER_TICK), costs);
    }

    // ---- planning, under the world lock ----

    /**
     * Plans what each player is sent, round robin from where the last tick stopped, while the budget
     * lasts (at least one player a tick). A player not planned this tick keeps what they have and gets
     * their keyframes a tick later.
     */
    public void tick(long tick, StepBudget budget) {
        tickCount = tick;
        long start = System.nanoTime();
        lastPlanned = 0;
        try {
            expire(tick);
            if (test != null) test.tick(tick);
            if (tick % SAMPLE_TICKS == 0) sample(tick);
            DisplayViewer[] vs = order();
            boolean anyShown = false;
            for (DisplayViewer v : vs) {
                if (v.forgotten) continue;
                if (!v.shown.isEmpty()) anyShown = true;
            }
            if (entries.isEmpty() && !anyShown) {
                active = false;
                return;
            }
            active = true;
            int n = vs.length;
            if (n == 0) return;
            int keyframe = (int) settings.get(Settings.DISPLAY_KEYFRAME_TICKS);
            double near = settings.get(Settings.DISPLAY_NEAR_BLOCKS);
            long bytesPerTick = (long) settings.get(Settings.VISUAL_BYTES_PER_TICK);
            for (int k = 0; k < n; k++) {
                if (k > 0 && budget.spent()) break;
                DisplayViewer v = vs[(cursor + k) % n];
                plan(v, tick, keyframe, near, bytesPerTick);
                budget.work(1 + entries.size() / 8);
                lastPlanned++;
            }
            cursor = (cursor + lastPlanned) % n;
        } finally {
            lastTickNanos = System.nanoTime() - start;
        }
    }

    /** Ticks over which a player's rate is measured. */
    public static final int SAMPLE_TICKS = 100;

    private void sample(long tick) {
        for (DisplayViewer v : viewers.values()) v.sample(tick);
    }

    /** Lines for {@code /typhon debug displays}: displays, viewers and what each is sent. */
    public java.util.List<String> report() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        int plain = 0;
        for (DisplayViewer v : viewers.values()) if (!v.hasMod()) plain++;
        lines.add(String.format(java.util.Locale.ROOT, "%d displays (%d of a test load), %d players (%d without the mod), %d dropped, planning %.3f ms for %d players",
                entries.size(), testCount(), viewers.size(), plain, dropped, lastTickNanos / 1e6, lastPlanned));
        DisplayViewer[] vs = order();
        for (DisplayViewer v : vs) {
            lines.add(String.format(java.util.Locale.ROOT, "  %s%s: %d shown, %.0f B/tick over the last %d ticks (peak %.0f), %d B in all; %d spawns, %d data, %d moves, %d removed; %d waiting (%d B)",
                    v.id, v.hasMod() ? " (mod)" : "", v.shownCount(), v.rate(), SAMPLE_TICKS, v.peakRate(), v.bytes(), v.spawns(), v.datas(), v.moves(), v.removes(),
                    v.backlog(), v.backlogBytes()));
        }
        return lines;
    }

    private DisplayViewer[] order() {
        if (orderStale) {
            orderStale = false;
            DisplayViewer[] vs = viewers.values().toArray(new DisplayViewer[0]);
            Arrays.sort(vs, Comparator.comparingLong(v -> v.order));
            order = vs;
        }
        return order;
    }

    private void plan(DisplayViewer v, long tick, int keyframe, double near, long bytesPerTick) {
        if (v.forgotten) return;
        VirtualDisplay.Costs c = costs;
        boolean fresh = v.seenTick != Long.MIN_VALUE && tick - v.seenTick <= STALE_TICKS;
        boolean ready = fresh && tick - v.firstSeen >= JOIN_GRACE_TICKS, mod = v.hasMod();
        long stamp = ++this.stamp;
        planned++;
        if (ready) {
            double px = v.x(), py = v.y(), pz = v.z(), lx = v.lookX(), ly = v.lookY(), lz = v.lookZ();
            double view = v.viewBlocks();
            long backlogLimit = keyframe * bytesPerTick;
            for (Entry e : entries.values()) {
                if (mod && !e.everyone) continue;
                DisplayMotion m = e.motion;
                double dx = m.x(tick) - px, dy = m.y(tick) - py, dz = m.z(tick) - pz;
                double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d > Math.min(e.look.rangeBlocks(), view)) continue;
                boolean inView = d < 1e-9 || (dx * lx + dy * ly + dz * lz) >= VIEW_COS * d;
                boolean affecting = !Double.isNaN(e.hx) && Math.hypot(Math.hypot(e.hx - px, e.hy - py), e.hz - pz) <= e.hr;
                boolean full = d <= near || inView || affecting;
                int period = full ? keyframe : (int) Math.min(MAX_PERIOD, Math.ceil(keyframe * Math.sqrt(d / near)));
                long priority = (full ? 0 : 1L << 40) + (long) (d * 1000);
                DisplayViewer.Shown s = v.shown.get(e.id);
                if (s == null) {
                    if (!full && v.backlogBytes() > backlogLimit) {
                        dropped++;
                        continue;
                    }
                    s = new DisplayViewer.Shown();
                    v.shown.put(e.id, s);
                    v.queueSpawn(e.id, e.look, m.x(tick), m.y(tick), m.z(tick), period, priority, c);
                    if (m.moving()) v.queueMove(e.id, m.x(tick + period), m.y(tick + period), m.z(tick + period), priority, c);
                    s.dataVersion = e.dataVersion;
                    s.motionVersion = e.motionVersion;
                    s.period = period;
                    s.nextMove = tick + period;
                } else {
                    if (s.dataVersion != e.dataVersion || s.period != period) {
                        v.queueData(e.id, e.look, period, priority, c);
                        s.dataVersion = e.dataVersion;
                        s.period = period;
                    }
                    if (tick >= s.nextMove && (m.moving() || s.motionVersion != e.motionVersion)) {
                        long at = m.moving() ? tick + period : tick;
                        v.queueMove(e.id, m.x(at), m.y(at), m.z(at), priority, c);
                        s.motionVersion = e.motionVersion;
                        s.nextMove = tick + period;
                    }
                }
                s.planned = stamp;
            }
        }
        // what was shown and is gone, out of range, or no longer for this player: taken away
        for (ObjectIterator<Int2ObjectMap.Entry<DisplayViewer.Shown>> it = v.shown.int2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            Int2ObjectMap.Entry<DisplayViewer.Shown> en = it.next();
            if (en.getValue().planned == stamp) continue;
            // a stale viewer keeps what it has until it is reported again or leaves
            if (!fresh) continue;
            v.queueRemove(en.getIntKey(), c);
            it.remove();
        }
    }
}
