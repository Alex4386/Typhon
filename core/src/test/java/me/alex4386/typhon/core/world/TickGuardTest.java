package me.alex4386.typhon.core.world;

import me.alex4386.typhon.core.engine.EngineSet;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Forecast;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.store.StoreIo;
import me.alex4386.typhon.core.testing.BenchmarkReport;
import me.alex4386.typhon.core.testing.TestWorld;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The simulation never stalls a server tick. A world is run as a host runs it, with the real
 * {@code budget.tickMillis} (2 ms), through the scenarios a server meets: the default site living,
 * an eruption with lava, a large flow with radiant heat on receivers and wood beside it, an exact sprint, a coarse sprint with its write-back, a forecast, a new
 * volcano pre-aged as Gaia ages one, saves during a sprint, a reload, a maar's repeated explosions, a vent under the sea and a dike's flank
 * fissure. The wall time of every
 * call the server thread makes into the runtime is recorded, and of every engine step inside a tick.
 *
 * <p>What each call may take is what the design gives it ({@link WorldRuntime#tick}, {@link WorldRuntime#serveAll}):
 * <ul>
 *   <li>an engine step: the world's slice, {@code B} = 2 ms, at most;</li>
 *   <li>a tick: {@code B} for the engines, then at least {@code B/8} for the inspect tool and {@code B/8}
 *       for the world's jobs: {@code 1.25 B};</li>
 *   <li>a serve: a quarter of {@code B} for stored lava taken up and a quarter for the reads and
 *       writes, at least 0.1 ms each: {@code 0.5 B};</li>
 *   <li>a save, a close, an open and a create: one slice, {@code B}. Their work goes to the store's writer
 *       (open and close are known stalls, below).</li>
 * </ul>
 *
 * <p>Tolerance: {@link #TOLERANCE_NANOS} on top of the ceiling. A budget is looked at between pieces
 * of work (a section, a row of cells, a region's snapshot), so a step runs over by its last piece; the
 * largest pieces now take up to about 2 ms (a water patch's sub-step, a volcano's file as a tree, a
 * column pass of the coarse model). A step during which the garbage collector ran is not judged: a
 * collection pauses every thread, it is not this code's work, and it is counted in the report instead.
 *
 * <p>Outliers: the operating system preempts the test's thread now and then (Windows schedules in
 * quanta of about 15 ms, and the store's writer, the worker pool and the build run beside the test).
 * A stall the code makes comes back at the same place (every save, every region read); a preemption
 * does not. So a kind of call may run over its ceiling and the tolerance at most once in
 * {@value #OUTLIER_CALLS} calls (once at least), and never by more than {@value #OUTLIER_FACTOR} times
 * the tolerance. Every overrun is printed with the stack a watcher thread took while it ran, and with
 * how long the watcher itself stood still meanwhile: it spins on a core of its own, so when it and
 * the test's thread stall together the time went to the machine (other programs, the OS) or the JVM,
 * not to this code. Taking a stack halts the test's thread (on OpenJ9 for up to tens of ms), so no
 * call begins while the watcher takes one.
 *
 * <p>Known stalls, not fixed yet, are reported and held to a ceiling of their own so that they do not
 * grow ({@link #KNOWN}): opening a world reads its stored lava and settings on the calling thread,
 * the regions an engine asks for first after an open are read and parsed on the world's thread, and
 * closing a world takes the rest of its save at once.
 *
 * <p>JIT warm-up: every scenario is run once unmeasured before the measured pass. Until the JIT
 * compiles a method it is interpreted, tens of times slower, and the first time a scenario runs
 * would measure the JVM's start, which a server pays once, not the budget. The measured pass runs the
 * same scenarios in fresh worlds.
 *
 * <p>The system property {@code typhon.tickguard.only} runs only the scenarios whose name contains it
 * (for a forked test JVM, through {@code JAVA_TOOL_OPTIONS}).
 */
@Tag("timing")
class TickGuardTest {
    static final Magma BASALT = new Magma(50, 1150, 0.1, 0);
    /** What a step may run over its ceiling: one piece of work plus the scheduler's jitter (see the class comment). */
    static final long TOLERANCE_NANOS = 2_000_000;
    /** A kind of call may run over once in this many calls (see the class comment). */
    static final int OUTLIER_CALLS = 1000;
    /** ... by at most this many times the tolerance. */
    static final int OUTLIER_FACTOR = 3;
    /** Ticks after a world is opened whose calls are counted as {@code "... after open"}. */
    static final int AFTER_OPEN_TICKS = 200;
    /**
     * Known stalls and the most each may take (ns), from what they take now with room to spare: they
     * are defects, held so that they do not grow while they wait to be fixed.
     */
    static final Map<String, Long> KNOWN = Map.of(
            "open", 400_000_000L,
            "close", 40_000_000L,
            "tick after open", 60_000_000L,
            "serve after open", 60_000_000L,
            "engine water after open", 60_000_000L,
            "engine gas after open", 60_000_000L,
            "engine geo after open", 60_000_000L,
            "engine lava after open", 60_000_000L,
            "engine caves after open", 60_000_000L);
    static final int GROUND = 64;
    /** The ground of the maar scenario: two blocks over the datum (the test world's sea level, 63). */
    static final int MAAR_TOP = 64;
    /** The sea floor of the surtsey scenario: four blocks under the test world's sea level (63). */
    static final int SURTSEY_FLOOR = 59;

    @TempDir
    Path dir;

    /** One kind of call: how many, the worst, and the total. */
    static final class Stat {
        final long ceiling;
        long count, worst, total, gcSkipped;
        /** The calls that ran over the ceiling and the tolerance: what each took and where it was. */
        final List<String> over = new ArrayList<>();
        long worstOver;

        Stat(long ceiling) {
            this.ceiling = ceiling;
        }
    }

    /** The calls of one scenario. */
    static final class Guard {
        final String scenario;
        final boolean measured;
        final long budget;
        final Map<String, Stat> stats = new LinkedHashMap<>();
        final List<String> failures = new ArrayList<>();

        Guard(String scenario, boolean measured, long budget) {
            this.scenario = scenario;
            this.measured = measured;
            this.budget = budget;
        }

        void record(String what, long nanos, long ceiling, boolean gc) {
            record(what, nanos, ceiling, gc, null);
        }

        void record(String what, long nanos, long ceiling, boolean gc, StackTraceElement[] stack) {
            Stat s = stats.computeIfAbsent(what, k -> new Stat(ceiling));
            if (gc) {
                s.gcSkipped++;
                return;
            }
            s.count++;
            s.total += nanos;
            s.worst = Math.max(s.worst, nanos);
            if (nanos > ceiling + TOLERANCE_NANOS) {
                s.worstOver = Math.max(s.worstOver, nanos);
                if (s.over.size() < 10)
                    s.over.add(String.format("%s: %s took %.3f ms, ceiling %.3f ms + %.1f ms", scenario, what, nanos / 1e6, ceiling / 1e6,
                            TOLERANCE_NANOS / 1e6) + watcher.stalled() + Watcher.where(stack));
                else s.over.add("");
            }
        }

        /** The calls after an open are counted apart while this is above 0. */
        int afterOpen;

        String name(String what) {
            return afterOpen > 0 ? what + " after open" : what;
        }

        /** What fails: kinds of call that ran over more often or further than an outlier may, and known stalls past their ceiling. */
        void judge() {
            for (Map.Entry<String, Stat> e : stats.entrySet()) {
                Stat s = e.getValue();
                if (s.over.isEmpty()) continue;
                Long known = KNOWN.get(e.getKey());
                boolean fails;
                if (known != null) fails = s.worst > known;
                else fails = s.over.size() > Math.max(1, (s.count + OUTLIER_CALLS - 1) / OUTLIER_CALLS)
                        || s.worstOver > s.ceiling + OUTLIER_FACTOR * TOLERANCE_NANOS;
                if (!fails) continue;
                for (String o : s.over) if (!o.isEmpty()) failures.add(o);
            }
        }

        <T> T time(String what, long ceiling, java.util.function.Supplier<T> call) {
            long gc = gcCount();
            watcher.begin(ceiling + TOLERANCE_NANOS);
            long t0 = System.nanoTime();
            T result = call.get();
            long took = System.nanoTime() - t0;
            record(what, took, ceiling, gcCount() != gc, watcher.end());
            return result;
        }

        void run(String what, long ceiling, Runnable call) {
            time(what, ceiling, () -> {
                call.run();
                return null;
            });
        }

        /** One server tick: the tick, its engines one by one, and the serve. */
        void tick(WorldRuntime runtime) {
            // during a save in pieces the engines wait: their last times are those of an earlier tick
            boolean stepped = !runtime.saving();
            long gc = gcCount();
            watcher.begin(budget + budget / 4 + TOLERANCE_NANOS);
            long t0 = System.nanoTime();
            runtime.tick(1);
            long took = System.nanoTime() - t0;
            StackTraceElement[] stack = watcher.end();
            boolean collected = gcCount() != gc;
            record(name("tick"), took, budget + budget / 4, collected, stack);
            EngineSet engines = runtime.engines;
            for (int i = 0; stepped && i < engines.engines().size(); i++)
                record(name("engine " + engines.engines().get(i).id()), engines.stats(i).lastNanos(), budget, collected);
            run(name("serve"), Math.max(budget / 2, 200_000), runtime::serveAll);
            if (afterOpen > 0) afterOpen--;
        }

        void ticks(WorldRuntime runtime, int n) {
            for (int i = 0; i < n; i++) tick(runtime);
        }
    }

    /**
     * Where the test's thread was when a call ran over: a watcher thread looks all the time and takes
     * the stack of a call that has run longer than its ceiling and the tolerance. A failure says where
     * the time went.
     */
    static final class Watcher {
        /** A pause of the spinning watcher longer than this: the OS or the JVM did not run it (see the class comment). */
        static final long STALL_NANOS = 1_000_000;
        private final Thread target = Thread.currentThread();
        private volatile long startNanos, limitNanos;
        private volatile StackTraceElement[] stack;
        private final Thread thread = new Thread(this::watch, "tick-guard-watcher");
        private volatile boolean stop;
        /** Taking a stack halts the test's thread, on OpenJ9 for up to tens of ms: no call begins meanwhile. */
        private volatile boolean inspecting;
        /** When the watcher last went round, and how long it stood still during the call. */
        private volatile long beatNanos, stalledNanos;
        private long lastStalledNanos;

        Watcher() {
            thread.setDaemon(true);
            thread.start();
        }

        void begin(long limit) {
            while (inspecting) Thread.onSpinWait();
            stack = null;
            stalledNanos = 0;
            limitNanos = limit;
            startNanos = System.nanoTime();
        }

        /** The stack taken during the call, or null. */
        StackTraceElement[] end() {
            long now = System.nanoTime(), start = startNanos;
            startNanos = 0;
            // a stall still going on is not counted by the watcher yet (taking a stack is not a stall)
            long beat = beatNanos, ongoing = inspecting ? 0 : now - Math.max(beat, start);
            lastStalledNanos = Math.min(now - start, stalledNanos + (ongoing > STALL_NANOS ? ongoing : 0));
            return stack;
        }

        /** How long the watcher stood still during the last call, for its report. */
        String stalled() {
            return lastStalledNanos == 0 ? "" : String.format(" (the watcher thread stood still for %.3f ms of it)", lastStalledNanos / 1e6);
        }

        private void watch() {
            long last = System.nanoTime();
            while (!stop) {
                long now = System.nanoTime();
                long start = startNanos;
                if (start != 0 && now - last > STALL_NANOS) stalledNanos += now - Math.max(last, start);
                last = now;
                beatNanos = now;
                if (start != 0 && stack == null && now - start > limitNanos) {
                    inspecting = true;
                    StackTraceElement[] s = target.getStackTrace();
                    inspecting = false;
                    if (startNanos == start) stack = s;
                    last = System.nanoTime();
                    beatNanos = last;
                }
                // a park sleeps a whole timer tick on some systems (15 ms on Windows): the watcher spins, on a core of its own
                Thread.onSpinWait();
            }
        }

        void close() {
            stop = true;
        }

        static String where(StackTraceElement[] stack) {
            if (stack == null) return "";
            StringBuilder b = new StringBuilder();
            int shown = 0;
            for (StackTraceElement e : stack) {
                if (!e.getClassName().startsWith("me.alex4386")) continue;
                if (e.getClassName().contains("TickGuardTest")) break;
                b.append(System.lineSeparator()).append("      at ").append(e);
                if (++shown == 14) break;
            }
            return b.toString();
        }
    }

    static Watcher watcher;

    static long gcCount() {
        long n = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) n += Math.max(0, bean.getCollectionCount());
        return n;
    }

    private final List<String> log = new ArrayList<>();

    private SettingsLayer global() {
        return new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
    }

    /** Rock from Y -64 to Y 100 over a square of 2 * GROUND blocks, saved in its own folder. */
    private TestWorld world(String name) throws IOException {
        TestWorld world = new TestWorld();
        world.saveDirectory = Files.createDirectories(dir.resolve(name));
        world.ground(-GROUND, -GROUND, GROUND - 1, GROUND - 1, -64, 100);
        return world;
    }

    private interface Scenario {
        void run(Guard guard, TestWorld world, StoreIo io) throws IOException;
    }

    private Guard scenario(String name, boolean measured, Scenario scenario) throws IOException {
        long budget = (long) (global().get(Settings.BUDGET_TICK_MILLIS) * 1e6);
        Guard guard = new Guard(name, measured, budget);
        StoreIo io = StoreIo.threaded("typhon-io-test", (level, message) -> log.add(message));
        try {
            scenario.run(guard, world((measured ? "m-" : "w-") + name.replace(' ', '-')), io);
        } finally {
            io.close();
        }
        return guard;
    }

    private WorldRuntime open(Guard g, TestWorld world, StoreIo io) {
        return open(g, world, io, global());
    }

    private WorldRuntime open(Guard g, TestWorld world, StoreIo io, SettingsLayer global) {
        return g.time("open", g.budget, () -> {
            try {
                return WorldRuntime.open(world, "w", global, io);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static void close(Guard g, WorldRuntime runtime) {
        g.run("close", g.budget, runtime::close);
    }

    /** A volcano of the default site: dynamics, with the default supply and source, as Gaia makes one. */
    private static WorldVolcano create(Guard g, WorldRuntime runtime, String name, int x, int z) {
        WorldVolcano v = g.time("create", g.budget, () -> runtime.create(name, x, 100, z));
        g.time("mode", g.budget, () -> v.mode(ControlMode.DYNAMICS));
        return v;
    }

    /** The host's world save: begun at once, taken in pieces in the ticks that follow (they are measured as ticks). */
    private static void save(Guard g, WorldRuntime runtime) {
        var handle = g.time("save", g.budget, runtime::saveInPieces);
        for (int i = 0; i < 10_000 && !handle.isDone(); i++) g.tick(runtime);
        assertTrue(handle.succeeded(), "the save is done: " + handle.state());
    }

    private static void sprintToEnd(Guard g, WorldRuntime runtime, Plumbing p, int maxTicks, int saveEvery) {
        for (int i = 0; i < maxTicks && p.sprinting(); i++) {
            g.tick(runtime);
            if (saveEvery > 0 && i % saveEvery == saveEvery - 1) save(g, runtime);
        }
    }

    private final Map<String, Scenario> scenarios = new LinkedHashMap<>();

    {
        scenarios.put("default site", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 1200);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("eruption with lava", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            g.time("open vent", g.budget, () -> v.openManual(v.mainVent().name()));
            LavaField field = v.lava("main", new LavaConfig(), v.record.ventX, v.record.ventZ);
            field.source(v.record.ventX, v.record.ventZ, 40, BASALT);
            g.ticks(runtime, 1200);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("strombolian bombs", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            // the guided solve is a command's, not a tick's: only the ticks of the eruption are judged here
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.STROMBOLIAN, Double.NaN, 3600);
            g.ticks(runtime, 1200);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("hawaiian fountain", (g, world, io) -> {
            // the whole fountain goes through the launcher (products P10): its booking and splashes into the lava field
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Kilauea", 0, 0);
            g.ticks(runtime, 20);
            // the guided solve is a command's, not a tick's: only the ticks of the eruption are judged here
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.HAWAIIAN, Double.NaN, 3600);
            g.ticks(runtime, 1200);
            me.alex4386.typhon.core.products.BombField b = runtime.products.bombs();
            System.out.printf("hawaiian fountain: %.3g kg thrown, %.3g deposited, %.3g splashed, %.3g airborne, %d patterns, %d tables, %d passes, %d columns, "
                    + "%d trajectories, %.1f MB largest pattern%n", b.launchedKg, b.depositedKg, b.splashedKg, b.airborneKg(), b.patterns, b.tables, b.passes,
                    b.columnsBooked, b.trajectories, b.largestPatternBytes / 1e6);
            passesClose(g, b);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("plinian tephra", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            // the guided solve is a command's, not a tick's: only the ticks of the eruption are judged here
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.PLINIAN, Double.NaN, 3600);
            g.ticks(runtime, 1200);
            me.alex4386.typhon.core.products.Tephra t = runtime.products.tephra();
            System.out.printf("plinian tephra: %.3g kg erupted, %.3g landed, %d sums, %d tiles landed%n", t.eruptedKg, t.landedKg, t.sums,
                    t.tilesLanded);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("column collapse", (g, world, io) -> {
            // a Pelean column that stalls and falls back as dense density currents (products P11): phases, snapshots, booking
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            // the guided solve is a command's, not a tick's: only the ticks of the eruption are judged here
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.PELEAN, 1e6, 3600);
            g.ticks(runtime, 6000);
            me.alex4386.typhon.core.products.pdc.Pdc p = runtime.products.pdc();
            System.out.printf("column collapse: %.3g kg collapsed, %.3g booked dense, %.3g from the surge, %.3g lofted, %.3g in flight, %d phases, %d merged, "
                    + "%d flows, %d cells booked%n", p.collapsedKg, p.bookedKg, p.surgeBookedKg, p.loftedKg, p.inFlightKg(), p.phases, p.phasesMerged, p.flows,
                    p.cellsBooked);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("strombolian bombs drawn", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.STROMBOLIAN, Double.NaN, 3600);
            // the display tier at work: a player without the mod and one with it, 40 blocks off, looking at the vent
            java.util.UUID plain = new java.util.UUID(0, 1), mod = new java.util.UUID(0, 2);
            me.alex4386.typhon.core.display.DisplayViewer dv = runtime.displays.viewer(plain);
            me.alex4386.typhon.core.visual.Viewer fv = runtime.feed.viewer(mod);
            fv.mod(me.alex4386.typhon.core.visual.VisualProtocol.VERSION);
            me.alex4386.typhon.core.display.VirtualDisplay.Out nowhere = new me.alex4386.typhon.core.display.VirtualDisplay.Out() {
                public void spawn(int id, me.alex4386.typhon.core.display.DisplayLook look, double x, double y, double z, int t) {}

                public void data(int id, me.alex4386.typhon.core.display.DisplayLook look, int t) {}

                public void move(int id, double x, double y, double z) {}

                public void remove(int[] ids) {}
            };
            me.alex4386.typhon.core.visual.VisualFeed.Out none = new me.alex4386.typhon.core.visual.VisualFeed.Out() {
                public void send(byte[] message) {}

                public void show(me.alex4386.typhon.core.inspect.InspectView view) {}

                public void hide() {}
            };
            double x = v.record.ventX + 40.5, z = v.record.ventZ + 0.5, y = runtime.surfaceY(v.record.ventX + 40, v.record.ventZ) + 2.6;
            for (int i = 0; i < 1200; i++) {
                // yaw 90: looking along −x, at the vent
                dv.at(x, y, z, 90, 0, 160);
                runtime.displays.seen(dv);
                fv.at(x, y, z, 160);
                runtime.feed.seen(fv);
                g.tick(runtime);
                // drained on the players' threads in a host; timed here like the serve
                g.run(g.name("display drain"), Math.max(g.budget / 4, 100_000), () -> runtime.displays.drain(plain, nowhere));
                g.run(g.name("feed drain"), Math.max(g.budget / 4, 100_000), () -> runtime.feed.drain(mod, none));
            }
            me.alex4386.typhon.core.products.BombField bf = runtime.products.bombs();
            if (bf.drawn == 0) throw new AssertionError("no bombs were drawn: launched " + bf.launchedKg + " kg, " + bf.patterns + " patterns, "
                    + bf.vents() + " vents, deposited " + bf.depositedKg + ", displays " + runtime.displays.size() + ", viewers "
                    + runtime.displays.viewers().size() + ", tick " + runtime.tickCount());
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("strombolian bombs on a village", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            v.startGuided(v.mainVent().name(), me.alex4386.typhon.core.physics.EruptionClassifier.Style.STROMBOLIAN, Double.NaN, 3600);
            // the event tier at work: players' roofs on every other column within 40 blocks of the vent, and players in the open
            int vx = v.record.ventX, vz = v.record.ventZ;
            for (int dx = -40; dx <= 40; dx += 2) {
                for (int dz = -40; dz <= 40; dz += 2) {
                    if (Math.abs(dx) < 4 && Math.abs(dz) < 4) continue;
                    runtime.bombTargets.roof(vx + dx, vz + dz, runtime.surfaceY(vx + dx, vz + dz),
                            me.alex4386.typhon.core.products.BombImpact.Cladding.TIMBER, true);
                }
            }
            java.util.UUID[] ids = new java.util.UUID[8];
            double[] xs = new double[8], ys = new double[8], zs = new double[8];
            for (int i = 0; i < 8; i++) {
                ids[i] = new java.util.UUID(1, i);
                xs[i] = vx + 10.5 + 3 * i;
                zs[i] = vz + 0.5;
                ys[i] = runtime.surfaceY(vx + 10 + 3 * i, vz) + 1;
            }
            runtime.bombTargets.players(8, ids, xs, ys, zs, new boolean[8], new boolean[8]);
            long[] hits = {0};
            for (int i = 0; i < 1200; i++) {
                g.tick(runtime);
                // drained after the tick in a host, under the world lock
                g.run(g.name("hit drain"), Math.max(g.budget / 4, 100_000), () -> runtime.drainHits(h -> hits[0] += h.hits()));
            }
            me.alex4386.typhon.core.products.BombField bf = runtime.products.bombs();
            if (!(bf.hitsOwedTotal > 0)) throw new AssertionError("nothing was aimed at: launched " + bf.launchedKg + " kg, " + bf.hitPasses + " passes");
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("steam blast ejecta", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            // a large cap blast 60 blocks off the vent: the crater is dug in the feature share, the ejecta land in the bombs'
            int x = v.record.ventX + 60, z = v.record.ventZ;
            double depth = 120, radius = depth / Math.tan(me.alex4386.typhon.core.water.Groundwater.CRATER_WALL_RAD);
            g.run(g.name("explosion"), g.budget, () -> runtime.hydrothermalExplosion(
                    new me.alex4386.typhon.core.water.Groundwater.Explosion(x, runtime.surfaceY(x, z), z, depth, radius, depth / 9, 5e6)));
            g.ticks(runtime, 600);
            me.alex4386.typhon.core.products.BombField bf = runtime.products.bombs();
            System.out.printf("%s: %.2e kg thrown, %.2e landed%n", g.scenario, bf.blastKg, bf.depositedKg);
            if (!(bf.blastKg > 0) || bf.depositedKg < 0.5 * bf.blastKg)
                throw new AssertionError("the ejecta did not land: thrown " + bf.blastKg + " kg, deposited " + bf.depositedKg);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("maar", (g, world, io) -> {
            // a basaltic vent over a shallow aquifer (products P14c): the ground two blocks over the datum, 50 m of gravel with
            // the table at the datum, and a block of water standing over it. Its explosions dig the crater in the feature share and
            // throw it in the bombs'. Six minutes a tick, so that they repeat within the scenario (about every two days of eruption).
            // The water standing over the vent is what makes them repeat here. With the aquifer alone, under the tick's budget, the
            // table at the vent fell 150-820 m below the datum and nothing fired; with no budget (MaarLandformTest) it holds.
            for (int x = -GROUND; x < GROUND; x++) {
                for (int z = -GROUND; z < GROUND; z++) {
                    world.fill(x, z, MAAR_TOP + 2, 100, me.alex4386.typhon.core.platform.BlockKind.AIR);
                    world.fill(x, z, MAAR_TOP - 4, MAAR_TOP, me.alex4386.typhon.core.platform.BlockKind.GRAVEL);
                    world.set(x, MAAR_TOP + 1, z, me.alex4386.typhon.core.platform.BlockKind.WATER);
                }
            }
            SettingsLayer settings = global();
            settings.set(Settings.SCALE_TIME, 360);
            settings.set(Settings.WATER_INITIAL_DEPTH, 0);
            WorldRuntime runtime = open(g, world, io, settings);
            WorldVolcano v = g.time("create", g.budget, () -> runtime.create("Maar", 0, MAAR_TOP, 0));
            g.time("mode", g.budget, () -> v.mode(ControlMode.DYNAMICS));
            g.ticks(runtime, 20);
            String vent = v.mainVent().name();
            g.time("open vent", g.budget, () -> v.openManual(vent, 0.05));
            int[] fired = new int[2];
            for (int i = 0; i < 2400; i++) {
                g.tick(runtime);
                // drained on the server thread after the tick in a host, as the hosts log them
                g.run(g.name("event drain"), Math.max(g.budget / 4, 100_000), () -> v.plumbing.drainEvents(e -> {
                    if (e instanceof me.alex4386.typhon.core.plumbing.PlumbingEvent.PhreatomagmaticExplosion p) fired[p.contained() ? 1 : 0]++;
                }));
            }
            me.alex4386.typhon.core.products.BombField bf = runtime.products.bombs();
            System.out.printf("%s: %d explosions made a crater, %d contained; %.2e kg thrown, %.2e landed; the table at the vent %.1f m%n", g.scenario,
                    fired[0], fired[1], bf.blastKg, bf.depositedKg, runtime.water.headM(0, 0));
            if (fired[0] < 2) throw new AssertionError("the explosions did not repeat: " + fired[0] + " made a crater, " + fired[1] + " contained");
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("surtsey", (g, world, io) -> {
            // one basaltic vent on the sea floor (products P15b): flat ground four blocks (40 m) under the test world's sea level,
            // the sea over it. Its jet goes through the water, its fall leaves from the surface, its fountain and clots are laid
            // on the floor; an hour a tick, so that its deposits pile up within the scenario.
            for (int x = -GROUND; x < GROUND; x++) {
                for (int z = -GROUND; z < GROUND; z++) {
                    world.fill(x, z, SURTSEY_FLOOR + 1, 100, me.alex4386.typhon.core.platform.BlockKind.AIR);
                    world.fill(x, z, SURTSEY_FLOOR - 4, SURTSEY_FLOOR, me.alex4386.typhon.core.platform.BlockKind.ROCK);
                    world.fill(x, z, SURTSEY_FLOOR + 1, MAAR_TOP - 1, me.alex4386.typhon.core.platform.BlockKind.WATER);
                }
            }
            SettingsLayer settings = global();
            settings.set(Settings.SCALE_TIME, 3600);
            settings.set(Settings.WATER_INITIAL_DEPTH, 0);
            WorldRuntime runtime = open(g, world, io, settings);
            WorldVolcano v = g.time("create", g.budget, () -> runtime.create("Surtsey", 0, SURTSEY_FLOOR, 0));
            g.time("mode", g.budget, () -> v.mode(ControlMode.DYNAMICS));
            g.ticks(runtime, 20);
            String vent = v.mainVent().name();
            g.time("open vent", g.budget, () -> v.openManual(vent, 5));
            g.ticks(runtime, 1200);
            me.alex4386.typhon.core.products.BombField bf = runtime.products.bombs();
            System.out.printf("%s: %.2e kg launched, %.2e landed, %.2e under water%n", g.scenario, bf.launchedKg, bf.depositedKg, bf.underwaterKg);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("rain on fresh ash", (g, world, io) -> {
            // products P26f: fresh fine ash over the site, as a Plinian fall leaves it, then an hour's thunderstorm: the runoff
            // gathers, a lahar is solved off the tick, booked into the ledger at each cell's arrival, published and drawn.
            // A minute a tick, so that the storm and the flow's hour fit the scenario.
            SettingsLayer settings = global();
            settings.set(Settings.SCALE_TIME, 60);
            WorldRuntime runtime = open(g, world, io, settings);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            double mpb = v.domain().scale.metresPerBlock(), at = runtime.clockS();
            // the fall is laid here, not erupted: the tick guard judges the lahar, "plinian tephra" the fall
            for (int x = -GROUND + 8; x < GROUND - 8; x++)
                for (int z = -GROUND + 8; z < GROUND - 8; z++)
                    runtime.products.ledger.book(x, z, world.surfaceY(x, z), 0.3, mpb, me.alex4386.typhon.core.platform.BlockKind.ASH,
                            me.alex4386.typhon.core.deposit.DepositGround.Source.TEPHRA, 60, 15, at, false);
            world.weather = new me.alex4386.typhon.core.platform.Weather(true, true, 1);
            g.ticks(runtime, 60);
            world.weather = me.alex4386.typhon.core.platform.Weather.CLEAR;
            me.alex4386.typhon.core.products.lahar.Lahars l = runtime.products.lahars();
            for (int i = 0; i < 2400 && l.busy(); i++) g.tick(runtime);
            System.out.printf("%s: %d spells, %d solves (%d dry, %d failed), %d lahars; %.3g m³ ran off, %.3g m³ of solids eroded; %d cells booked, "
                    + "%d passed; %d mud displays drawn, %d capped%n", g.scenario, l.spells, l.solves, l.dry, l.failures, l.started, l.waterInM3,
                    l.solidsErodedM3, l.cellsBooked, l.passed, runtime.laharDisplay.drawn, runtime.laharDisplay.capped);
            assertTrue(l.spells > 0, "the storm's spell closed");
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("subglacial vent", (g, world, io) -> {
            // products P26d-f: a vent under 30 blocks of ice. The vault melts, the cauldron sinks through the alteration class,
            // the vault's lake is read in pieces and flooded when its seal floats.
            for (int x = -GROUND; x < GROUND; x++)
                for (int z = -GROUND; z < GROUND; z++) world.fill(x, z, 101, 130, me.alex4386.typhon.core.platform.BlockKind.ICE);
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            g.time("open vent", g.budget, () -> v.openManual(v.mainVent().name()));
            g.ticks(runtime, 1200);
            me.alex4386.typhon.core.products.lahar.Glacier ice = runtime.products.glacier();
            me.alex4386.typhon.core.products.lahar.Jokulhlaups floods = runtime.products.jokulhlaups();
            System.out.printf("%s: %d ice blocks sunk, %d handed to the writer; %d vaults followed, %d shapes, %d floods, %.3g m³ drained%n", g.scenario,
                    ice.sunk, ice.handed, floods.sites(), floods.shapes, floods.floods, floods.drainedM3);
            save(g, runtime);
            close(g, runtime);
        });
        scenarios.put("fissure eruption", this::fissure);
        scenarios.put("exact sprint", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            g.run("sprint", g.budget, () -> v.plumbing.sprint(100, true, true));
            sprintToEnd(g, runtime, v.plumbing, 3000, 400);
            close(g, runtime);
        });
        scenarios.put("coarse sprint", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            g.run("sprint", g.budget, () -> v.plumbing.sprint(2000, true, false));
            sprintToEnd(g, runtime, v.plumbing, 6000, 500);
            g.ticks(runtime, 100);
            close(g, runtime);
        });
        scenarios.put("forecast", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            Forecast f = null;
            for (int i = 0; i < 40_000; i++) {
                f = g.time("forecast", g.budget, v.plumbing::forecast);
                if (f.why() != Forecast.Why.COMPUTING) break;
                g.tick(runtime);
            }
            assertTrue(f != null && f.why() != Forecast.Why.COMPUTING, "the forecast is made: " + f);
            close(g, runtime);
        });
        scenarios.put("gaia pre-aged volcano", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            g.ticks(runtime, 20);
            WorldVolcano v = create(g, runtime, "Gaia", 20, -20);
            g.run("write volcano", g.budget, () -> runtime.writeVolcano(v));
            g.run("sprint", g.budget, () -> v.plumbing.sprint(v.settings.get(Settings.GAIA_SITE_AGE), true, false));
            sprintToEnd(g, runtime, v.plumbing, 6000, 0);
            g.ticks(runtime, 100);
            close(g, runtime);
        });
        scenarios.put("lava with radiant heat", this::radiantHeat);
        scenarios.put("save during sprint and reload", (g, world, io) -> {
            WorldRuntime runtime = open(g, world, io);
            WorldVolcano v = create(g, runtime, "Etna", 0, 0);
            g.ticks(runtime, 20);
            v.openManual(v.mainVent().name());
            LavaField field = v.lava("main", new LavaConfig(), v.record.ventX, v.record.ventZ);
            field.source(v.record.ventX, v.record.ventZ, 40, BASALT);
            g.ticks(runtime, 400);
            g.run("sprint", g.budget, () -> v.plumbing.sprint(50, true, true));
            sprintToEnd(g, runtime, v.plumbing, 600, 100);
            close(g, runtime);
            runtime = open(g, world, io);
            g.afterOpen = AFTER_OPEN_TICKS;
            g.ticks(runtime, 600);
            save(g, runtime);
            close(g, runtime);
        });
    }

    /** The source's supply during the fissure scenario (m³/s), as {@code FissureTest}'s dike fissure. */
    static final double FISSURE_SUPPLY_M3_PER_S = 100;
    /** Blocks east of the summit where the fissure scenario's dike reaches the surface: a flank vent. */
    static final int FISSURE_X = 40;

    /**
     * A flank fissure (products P10): a blade 600 m broad and 1.5 m open, from the deep source, reaches
     * the ground 40 blocks east of the summit, striking along z, as {@code FissureTest}'s does. The
     * plumbing opens it as a flank vent laid out in segments, solves them as slots, and its curtain
     * of fountains goes through the launcher (ramparts, clots poured into the lava field). The host's
     * part is played here: each tick it reads what the vent erupted and feeds the effused lava at each
     * segment's columns by its share, as {@code FabricVolcano.stepLava} does, timed like a drain.
     */
    private void fissure(Guard g, TestWorld world, StoreIo io) throws IOException {
        WorldRuntime runtime = open(g, world, io);
        WorldVolcano v = create(g, runtime, "Etna", 0, 0);
        v.settings.set(Settings.PLUMBING_SUPPLY, FISSURE_SUPPLY_M3_PER_S);
        Plumbing p = v.plumbing;
        // only the dike below reaches the surface
        p.holdDikes = true;
        g.ticks(runtime, 20);
        p.source().overpressurePa(5e6);
        double tipM = v.domain().scale.elevationM(world.surfaceY(FISSURE_X, 0) + 1) - 1;
        boolean arrived = false;
        for (int i = 0; i < 200 && !arrived; i++) {
            // a dike's arrival is the plumbing's step, timed as one
            arrived = g.time(g.name("dike arrives"), g.budget,
                    () -> me.alex4386.typhon.core.plumbing.DikeArrival.arrive(p, FISSURE_X + 0.5, 0.5, tipM, 600, 1.5, Math.PI / 2));
            // until the ground there has been read
            if (!arrived) g.tick(runtime);
        }
        assertTrue(arrived, "the dike reached the surface");
        me.alex4386.typhon.core.plumbing.ConduitState c = null;
        for (me.alex4386.typhon.core.plumbing.ConduitState k : p.conduits()) if (!k.vent.equals(p.mainVent)) c = k;
        assertTrue(c != null && c.segments().size() > 1, "the dike opened a flank fissure: " + c);
        String vent = c.vent;
        int segments = c.segments().size();
        WorldVolcano.Vent at = v.vent(vent);
        LavaField field = v.lava(vent, new LavaConfig(), at.x(), at.z());
        double metresPerBlock = v.domain().scale.horizontalMetresPerBlock();
        java.util.Set<Long> fed = new java.util.HashSet<>();
        double[] effusedM3 = {0};
        int erupting = 0;
        for (int i = 0; i < 1200; i++) {
            g.tick(runtime);
            boolean now = g.time(g.name("lava feed"), Math.max(g.budget / 4, 100_000), () -> {
                Plumbing.Poll poll = p.poll(vent);
                me.alex4386.typhon.core.plumbing.ConduitState k = p.conduit(vent);
                boolean on = k != null && k.system.erupting;
                double supply = on ? poll.tick().vent().lavaM3PerS() : 0;
                effusedM3[0] += supply * poll.seconds();
                java.util.Set<Long> columns = new java.util.HashSet<>();
                if (supply > 0) {
                    me.alex4386.typhon.core.physics.Magma magma = k.magma() != null ? k.magma() : BASALT;
                    for (me.alex4386.typhon.core.plumbing.ConduitState.Source s : k.sources(metresPerBlock)) {
                        columns.add(((long) s.x() << 32) | (s.z() & 0xffffffffL));
                        field.source(s.x(), s.z(), supply * s.share(), magma);
                    }
                }
                for (long col : fed) if (!columns.contains(col)) field.source((int) (col >> 32), (int) col, 0, BASALT);
                fed.clear();
                fed.addAll(columns);
                return on;
            });
            if (now) erupting++;
        }
        me.alex4386.typhon.core.plumbing.ConduitState end = p.conduit(vent);
        me.alex4386.typhon.core.products.BombField b = runtime.products.bombs();
        System.out.printf("%s: %d segments opened, %d left; erupting %d of 1200 ticks; %.3g m³ effused, %d lava cells; %.3g kg thrown, %.3g deposited, "
                + "%.3g splashed, %.3g airborne; %d patterns, %d tables, %d passes, %d columns booked%n", g.scenario, segments,
                end == null ? 0 : end.segments().size(), erupting, effusedM3[0], field.stats().cells(), b.launchedKg, b.depositedKg, b.splashedKg,
                b.airborneKg(), b.patterns, b.tables, b.passes, b.columnsBooked);
        if (!(b.launchedKg > 0)) throw new AssertionError("the fissure threw nothing: erupting " + erupting + " ticks");
        // its clots that pile up faster than they freeze go to the lava field: before the bombs phase shared its parts, the plan of
        // each new pattern took all of it, and nothing of a fissure's fountain landed
        if (field.stats().cells() == 0) throw new AssertionError("no lava: " + b.splashedKg + " kg splashed, " + b.patterns + " patterns");
        // its ramparts grow while it plays: when a pass laid the pattern at each of the 61 source columns in turn, 5e5 kg of the
        // 3e9 kg that did not coalesce was deposited in the 1200 ticks; booked a target column at a time, about a tenth is
        double rest = b.launchedKg - b.splashedKg;
        if (!(b.depositedKg > 0.01 * rest)) throw new AssertionError("the ramparts barely grew: " + b.depositedKg + " kg deposited of " + rest
                + " not coalesced, " + b.passes + " passes, " + b.columnsBooked + " columns booked");
        passesClose(g, b);
        save(g, runtime);
        close(g, runtime);
    }

    /**
     * A bombs launcher's books close (thrown = deposited + splashed + airborne), and in the measured pass its passes finish
     * within the scenario. The warm-up runs on a cold JIT and is not judged. A pass that does not finish is a failure of the
     * guard, judged with the stalls, so that the scenarios after this one still run.
     */
    static void passesClose(Guard g, me.alex4386.typhon.core.products.BombField b) {
        System.out.printf("%s: booking %.2f µs a column over %d columns, %.1f ms in all; plan and tables %.1f ms%n", g.scenario,
                b.bookNanos / 1e3 / Math.max(1, b.columnsBooked), b.columnsBooked, b.bookNanos / 1e6, b.planNanos / 1e6);
        if (!(Math.abs(b.accountedKg() - b.launchedKg) <= 1e-9 * b.launchedKg)) throw new AssertionError("the books do not close: "
                + b.launchedKg + " kg thrown, " + b.accountedKg() + " accounted");
        if (g.measured && !(b.passes > 0)) g.failures.add(g.scenario + ": no pass of the bombs finished: " + b.columnsBooked
                + " columns booked, " + b.airborneKg() + " kg still in the air");
    }

    /** Effusion rate of the radiant scenario's flow (m³/s). */
    static final double RADIANT_FLOW_M3_PER_S = 100;
    /** Ticks the radiant scenario's flow runs for, after its vent opens. */
    static final int RADIANT_TICKS = 2400;

    /**
     * Radiant heat (P29, step R5) beside a large effusive flow, both switches on: a receiver every three
     * blocks within 45 of the vent asked for once a second (as a host looks at its entities), and posts of
     * wood and leaves (all read as VEGETATION) on rings around the vent, so that the flow's edge meets
     * some of them as it grows. The radiant work runs in the world's jobs and on the worker pool; this
     * judges the calls the server makes, and reports what the work cost.
     */
    private void radiantHeat(Guard g, TestWorld world, StoreIo io) throws IOException {
        int posts = 0;
        for (int r = 8; r <= 40; r += 8) {
            int n = (int) Math.round(2 * Math.PI * r / 3);
            for (int i = 0; i < n; i++) {
                int x = (int) Math.round(r * Math.cos(2 * Math.PI * i / n)), z = (int) Math.round(r * Math.sin(2 * Math.PI * i / n));
                int top = world.surfaceY(x, z);
                // a log, a plank and leaves above it, as a post or the corner of a hut
                for (int y = top + 1; y <= top + 3; y++) world.set(x, y, z, me.alex4386.typhon.core.platform.BlockKind.VEGETATION);
                posts++;
            }
        }
        WorldRuntime runtime = open(g, world, io);
        assertTrue(runtime.settings.enabled(Settings.EFFECTS_RADIANT_HARM) && runtime.settings.enabled(Settings.EFFECTS_RADIANT_IGNITION),
                "both radiant switches are on by default");
        WorldVolcano v = create(g, runtime, "Etna", 0, 0);
        g.ticks(runtime, 20);
        g.time("open vent", g.budget, () -> v.openManual(v.mainVent().name()));
        int vx = v.record.ventX, vz = v.record.ventZ;
        LavaField field = v.lava("main", new LavaConfig(), vx, vz);
        field.source(vx, vz, RADIANT_FLOW_M3_PER_S, BASALT);
        me.alex4386.typhon.core.radiant.RadiantField radiant = runtime.radiant;
        int[] rx = new int[31 * 31], rz = new int[rx.length];
        int receivers = 0;
        for (int dx = -45; dx <= 45; dx += 3)
            for (int dz = -45; dz <= 45; dz += 3) {
                rx[receivers] = vx + dx;
                rz[receivers++] = vz + dz;
            }
        int n = receivers;
        long[] ignitions = {0};
        int mostHeld = 0, mostWanted = 0;
        long mostCells = 0, worstCopyNanos = 0, worstCopyTicks = 0, worstBuildNanos = 0, worstScanNanos = 0, worstScanTicks = 0;
        double worstCopyPerElement = 0;
        long seenCopy = -1, seenScan = -1, copies = 0, copyNanos = 0, copyElements = 0;
        for (int t = 0; t < RADIANT_TICKS; t++) {
            if (t % 20 == 0) {
                // a host's look: on its own threads in a host, timed here like a drain
                g.run(g.name("radiant requests"), Math.max(g.budget / 4, 100_000), () -> {
                    for (int i = 0; i < n; i++) radiant.request(i, rx[i] + 0.5, runtime.surfaceY(rx[i], rz[i]) + 1.4, rz[i] + 0.5);
                });
            }
            g.tick(runtime);
            g.run(g.name("ignition drain"), Math.max(g.budget / 4, 100_000), () -> runtime.drainIgnitions(e -> ignitions[0]++));
            mostHeld = Math.max(mostHeld, radiant.sections.size());
            mostWanted = Math.max(mostWanted, radiant.sections.wanted());
            assertTrue(radiant.sections.size() <= me.alex4386.typhon.core.radiant.RadiantSections.CAP,
                    "the section store holds at most its cap: " + radiant.sections.size());
            if (radiant.lastCopyNanos != seenCopy) {
                seenCopy = radiant.lastCopyNanos;
                copies++;
                copyNanos += radiant.lastCopyNanos;
                copyElements += radiant.lastCopyElements;
                mostCells = Math.max(mostCells, radiant.lastCopyElements);
                worstCopyNanos = Math.max(worstCopyNanos, radiant.lastCopyNanos);
                worstCopyTicks = Math.max(worstCopyTicks, radiant.lastCopyTicks);
                if (radiant.lastCopyElements > 0)
                    worstCopyPerElement = Math.max(worstCopyPerElement, (double) radiant.lastCopyNanos / radiant.lastCopyElements);
            }
            worstBuildNanos = Math.max(worstBuildNanos, radiant.lastBuildNanos);
            if (radiant.lastScanNanos != seenScan) {
                seenScan = radiant.lastScanNanos;
                worstScanNanos = Math.max(worstScanNanos, radiant.lastScanNanos);
                worstScanTicks = Math.max(worstScanTicks, radiant.lastScanTicks);
            }
        }
        System.out.printf("%s: %d cells, %d posts of wood, %d receivers; %d source passes, %d batches, %d scans, %d candidates last, %d ignitions%n",
                g.scenario, field.stats().cells(), posts, n, radiant.passes, radiant.batches, radiant.scans, radiant.lastCandidates, ignitions[0]);
        System.out.printf("%s: source copy at most %d elements, %.3f ms of the world thread a pass, %.2f µs an element, over %d ticks; build %.3f ms%n",
                g.scenario, mostCells, worstCopyNanos / 1e6, worstCopyPerElement / 1e3, worstCopyTicks, worstBuildNanos / 1e6);
        System.out.printf("%s: source copy on average %.3f ms a pass, %.2f µs an element, over %d passes%n", g.scenario,
                copies == 0 ? 0 : copyNanos / 1e6 / copies, copyElements == 0 ? 0 : (double) copyNanos / copyElements / 1e3, copies);
        System.out.printf("%s: candidate scan at most %.3f ms over %d ticks; worst worker task %.3f ms, worst batch %.3f ms (last %.3f ms, %d ray steps)%n",
                g.scenario, worstScanNanos / 1e6, worstScanTicks, radiant.worstTaskNanos / 1e6, radiant.worstBatchNanos / 1e6,
                radiant.lastBatchNanos / 1e6, radiant.lastRaySteps);
        System.out.printf("%s: the radiant field's own tick at most %.3f ms%n", g.scenario, radiant.worstTickNanos / 1e6);
        System.out.printf("%s: sections held at most %d, wanted at most %d (cap %d), %d copied, %d evicted%n", g.scenario, mostHeld, mostWanted,
                me.alex4386.typhon.core.radiant.RadiantSections.CAP, radiant.sections.copied, radiant.sections.evicted);
        assertTrue(radiant.passes > 0 && radiant.batches > 0 && radiant.scans > 0, "the radiant work ran: " + radiant.passes + " passes, "
                + radiant.batches + " batches, " + radiant.scans + " scans");
        // No save here: a save after this much lava and spatter stalls in DepositGround.keep (beginSave counts
        // the owed columns of every region on the world's thread), which is not radiant work. It is reported in
        // products.md P29 "As built"; "eruption with lava" judges a save with lava.
        close(g, runtime);
    }

    @Test
    void noStepOfTheSimulationStallsATick() throws IOException {
        watcher = new Watcher();
        try {
            guard();
        } finally {
            watcher.close();
        }
    }

    private void guard() throws IOException {
        // the warm-up pass: the JIT compiles what the scenarios run (see the class comment)
        String only = System.getProperty("typhon.tickguard.only");
        if (only != null && !only.isEmpty()) scenarios.keySet().removeIf(name -> !name.contains(only));
        for (Map.Entry<String, Scenario> e : scenarios.entrySet()) scenario(e.getKey(), false, e.getValue());
        BenchmarkReport report = new BenchmarkReport("TickGuard", String.format("%-30s %-24s %8s %10s %10s %10s %6s %6s", "scenario", "call", "count",
                "worst ms", "mean ms", "ceiling", "over", "gc"));
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Scenario> e : scenarios.entrySet()) {
            Guard g = scenario(e.getKey(), true, e.getValue());
            for (Map.Entry<String, Stat> s : g.stats.entrySet()) {
                Stat st = s.getValue();
                report.row("%-30s %-24s %8d %10.3f %10.4f %10.3f %6d %6d", e.getKey(), s.getKey(), st.count, st.worst / 1e6,
                        st.count == 0 ? 0 : st.total / 1e6 / st.count, st.ceiling / 1e6, st.over.size(), st.gcSkipped);
            }
            // the overruns an outlier may make are printed too, with where they were
            for (Stat st : g.stats.values()) for (String o : st.over) if (!o.isEmpty()) System.out.println(o);
            g.judge();
            failures.addAll(g.failures);
        }
        report.write();
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
