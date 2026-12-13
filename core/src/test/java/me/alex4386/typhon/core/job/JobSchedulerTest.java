package me.alex4386.typhon.core.job;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JobSchedulerTest {
    /** A job of {@code units} units of work, {@code grain} per budget look; logs its name per step. */
    static class Count implements ResumableJob<Integer> {
        final String name;
        final int units, grain;
        final List<String> log;
        final Priority priority;
        final Place place;
        int done;

        Count(String name, int units, int grain, List<String> log, Priority priority, Place place) {
            this.name = name;
            this.units = units;
            this.grain = grain;
            this.log = log;
            this.priority = priority;
            this.place = place;
        }

        Count(String name, int units, List<String> log) {
            this(name, units, 1, log, Priority.NORMAL, Place.GLOBAL);
        }

        @Override
        public boolean step(StepBudget budget) {
            log.add(name);
            do {
                done += grain;
                budget.work(grain);
            } while (done < units && !budget.spent());
            return done >= units;
        }

        @Override
        public Integer result() {
            return done;
        }

        @Override
        public Priority priority() {
            return priority;
        }

        @Override
        public Place place() {
            return place;
        }

        @Override
        public String name() {
            return name;
        }
    }

    @Test
    void jobsOfOnePriorityTakeTurnsInTheOrderQueued() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        s.submit(new Count("a", 30, log));
        s.submit(new Count("b", 30, log));
        s.submit(new Count("c", 30, log));
        for (int i = 0; i < 10 && s.pending() > 0; i++) s.run(StepBudget.ofUnits(25));
        assertEquals(0, s.pending());
        // each tick the line goes on where it was; a job that is not done goes to the back
        assertEquals(List.of("a", "b", "c", "a", "b", "c"), log.subList(0, 6));
    }

    @Test
    void higherPriorityGoesFirst() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        s.submit(new Count("low", 5, 1, log, Priority.LOW, Place.GLOBAL));
        s.submit(new Count("normal", 5, 1, log, Priority.NORMAL, Place.GLOBAL));
        s.submit(new Count("now", 5, 1, log, Priority.IMMEDIATE, Place.GLOBAL));
        s.run(StepBudget.ofUnits(100));
        assertEquals(List.of("now", "normal", "low"), log);
    }

    @Test
    void aJobStopsWhereTheBudgetEnds() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        Count big = new Count("big", 1000, log);
        JobHandle<Integer> h = s.submit(big);
        StepBudget b = StepBudget.ofUnits(64);
        s.run(b);
        assertEquals(64, big.done);
        assertFalse(h.isDone());
        int ticks = 1;
        while (!h.isDone()) {
            s.run(StepBudget.ofUnits(64));
            ticks++;
        }
        assertEquals(16, ticks);
        assertEquals(1000, h.result());
    }

    @Test
    @Tag("timing") // it measures wall-clock time: it runs in the timing task, not under the parallel tests
    void timeBudgetIsKept() {
        JobScheduler s = new JobScheduler();
        // a job of fine grain doing ~1 µs units
        ResumableJob<Void> spin = Jobs.of(b -> {
            while (!b.spent()) {
                long t = System.nanoTime();
                while (System.nanoTime() - t < 1000) Thread.onSpinWait();
                b.work(1);
            }
            return false;
        });
        s.submit(spin);
        long worst = 0;
        for (int i = 0; i < 50; i++) {
            long t = System.nanoTime();
            s.run(new StepBudget(2_000_000));
            worst = Math.max(worst, System.nanoTime() - t);
        }
        // two ms plus one clock sample (64 units of 1 µs) and some slack for the machine
        assertTrue(worst < 6_000_000, "worst " + worst / 1e6 + " ms");
    }

    @Test
    void cancelDropsTheJobOnItsThreadAndEndsTheHandle() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        AtomicInteger cancelled = new AtomicInteger();
        Count c = new Count("c", 1000, log) {
            @Override
            public void cancel() {
                cancelled.incrementAndGet();
            }
        };
        JobHandle<Integer> h = s.submit(c);
        s.run(StepBudget.ofUnits(10));
        List<JobHandle.State> seen = new ArrayList<>();
        h.whenFinished(x -> seen.add(x.state()));
        h.cancel();
        s.run(StepBudget.ofUnits(10));
        assertTrue(h.cancelled());
        assertEquals(1, cancelled.get());
        assertEquals(List.of(JobHandle.State.CANCELLED), seen);
        assertEquals(0, s.pending());
        assertEquals(1, log.size());
    }

    @Test
    void mapAndThenComposeAndReadAsOneJob() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        ResumableJob<String> chain = new Count("first", 100, log)
                .map(n -> n * 2)
                .then(n -> new Count("second", n, log).map(m -> "made " + m));
        JobHandle<String> h = s.submit(chain);
        int ticks = 0;
        while (!h.isDone()) {
            s.run(StepBudget.ofUnits(64));
            ticks++;
        }
        assertEquals("made 200", h.result());
        assertEquals("first", h.name());
        // 300 units at 64 a tick
        assertEquals(5, ticks);
    }

    @Test
    void snapshotComputeApplyRunsTheComputationOffTheOwningThread() throws Exception {
        try (WorkerPool workers = new WorkerPool("test-worker", 2)) {
            JobScheduler s = new JobScheduler();
            Thread owner = Thread.currentThread();
            int[] world = {1, 2, 3, 4, 5};
            List<Thread> computedOn = new CopyOnWriteArrayList<>();
            ResumableJob<Integer> job = SnapshotJob.of(Jobs.supply(world::clone), workers, (int[] copy) -> {
                computedOn.add(Thread.currentThread());
                int sum = 0;
                for (int v : copy) sum += v;
                return sum;
            }, sum -> Jobs.supply(() -> {
                assertSame(owner, Thread.currentThread());
                world[0] = sum;
                return sum;
            }));
            JobHandle<Integer> h = s.submit(job);
            long until = System.nanoTime() + 5_000_000_000L;
            while (!h.isDone() && System.nanoTime() < until) {
                s.run(StepBudget.ofUnits(100));
                Thread.sleep(1);
            }
            assertEquals(15, h.result());
            assertEquals(15, world[0]);
            assertNotSame(owner, computedOn.get(0));
        }
    }

    @Test
    void aFailingJobEndsFailedAndIsReported() {
        List<Throwable> reported = new ArrayList<>();
        JobScheduler s = new JobScheduler(reported::add);
        JobHandle<Void> h = s.submit(Jobs.of(b -> {
            throw new IllegalStateException("boom");
        }));
        List<String> log = new ArrayList<>();
        JobHandle<Integer> next = s.submit(new Count("next", 1, log));
        s.run(StepBudget.ofUnits(100));
        assertEquals(JobHandle.State.FAILED, h.state());
        assertInstanceOf(IllegalStateException.class, h.failure());
        assertEquals(1, reported.size());
        assertTrue(next.succeeded());
    }

    @Test
    void continuationsRunOnTheThreadThatOwnsThePlace() throws Exception {
        // each place has its own single thread, as regions do
        ConcurrentHashMap<Place, ExecutorService> owners = new ConcurrentHashMap<>();
        Dispatcher regions = (place, task) -> owners.computeIfAbsent(place, p -> Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "region-" + p.chunkX());
            t.setDaemon(true);
            return t;
        })).execute(task);
        JobScheduler s = new JobScheduler();
        List<String> log = new CopyOnWriteArrayList<>();
        List<String> ranOn = new CopyOnWriteArrayList<>();
        Place a = new Place("w", 1, 0), b = new Place("w", 2, 0);
        JobHandle<Integer> ha = s.submit(new Count("a", 10, 1, log, Priority.NORMAL, a));
        JobHandle<Integer> hb = s.submit(new Count("b", 10, 1, log, Priority.NORMAL, b));
        ha.whenDone(n -> ranOn.add("a:" + Thread.currentThread().getName()));
        hb.whenDone(n -> ranOn.add("b:" + Thread.currentThread().getName()));
        long until = System.nanoTime() + 5_000_000_000L;
        boolean late = false;
        while ((!ha.isDone() || !hb.isDone() || ranOn.size() < 3) && System.nanoTime() < until) {
            s.dispatch(regions, 2_000_000);
            if (!late && ranOn.size() == 2) {
                late = true;
                ha.whenDone(n -> ranOn.add("late:" + Thread.currentThread().getName()));
            }
            Thread.sleep(2);
        }
        assertTrue(ranOn.contains("a:region-1"), ranOn.toString());
        assertTrue(ranOn.contains("b:region-2"), ranOn.toString());
        assertTrue(ranOn.contains("late:region-1"), ranOn.toString());
        for (ExecutorService e : owners.values()) {
            e.shutdown();
            assertTrue(e.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void sameJobsUnderTheSameUnitBudgetRunTheSameWay() {
        List<String> first = runScript(), second = runScript();
        assertEquals(first, second);
        assertFalse(first.isEmpty());
    }

    private static List<String> runScript() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Place p = new Place("w", i % 3, 0);
            Priority pr = Priority.values()[i % Priority.values().length];
            s.submit(new Count("j" + i, 40 + 17 * i, 3, log, pr, p));
        }
        for (int t = 0; t < 200 && s.pending() > 0; t++) s.run(StepBudget.ofUnits(50));
        return log;
    }

    @Test
    void statsCountEachKindOfJob() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        s.submit(new Count("x", 200, log));
        for (int i = 0; i < 5; i++) s.run(StepBudget.ofUnits(64));
        JobScheduler.Stats st = s.stats().stream().filter(x -> x.name().equals("x")).findFirst().orElseThrow();
        assertEquals(4, st.steps());
        assertEquals(1, st.finished());
        assertTrue(st.worstNanos() > 0);
    }

    @Test
    void aWaitingJobDoesNotHoldUpOthers() {
        JobScheduler s = new JobScheduler();
        List<String> log = new ArrayList<>();
        // an executor that never runs: the job waits for ever
        List<Runnable> parked = new ArrayList<>();
        JobHandle<Object> waiting = s.submit(Jobs.offThread(parked::add, () -> "never"));
        JobHandle<Integer> other = s.submit(new Count("other", 10, log));
        s.run(StepBudget.ofUnits(100));
        s.run(StepBudget.ofUnits(100));
        assertTrue(other.succeeded());
        assertFalse(waiting.isDone());
        parked.get(0).run();
        s.run(StepBudget.ofUnits(100));
        assertEquals("never", waiting.result());
    }
}
