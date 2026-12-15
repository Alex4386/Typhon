package me.alex4386.typhon.core.engine;

import me.alex4386.typhon.core.job.StepBudget;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The engines of one world in their fixed order, each with a share of the world's time slice. What an
 * engine leaves of its share rolls on to the engines after it; the time each took is measured here.
 * What an engine takes beyond its share comes out of the engines after it, but never below
 * {@link #FLOOR} of their own share: an engine after one that overruns tick after tick still gets on.
 */
public final class EngineSet {
    /**
     * The part of its own share of the slice an engine gets whatever the engines before it took. Without
     * it an engine whose share they took got a budget spent before it began, did nothing, and what waits
     * for it (a read, a body to draw, a floor to see) waited for as long as the overruns went on.
     */
    static final double FLOOR = 0.25;
    private final ArrayList<Engine> engines = new ArrayList<>();
    private final ArrayList<Observer> observers = new ArrayList<>();

    /**
     * Something that is not an engine but keeps copies of sections the world serves: told of the same
     * reads, changes and unloads as the engines, after them. It never steps.
     */
    public interface Observer {
        /** A block changed by something else than the core's own writes. */
        void blockChanged(int x, int y, int z);

        /** A bulk read was served ({@link Engine#sectionObserved}): the array is reused, copy what is kept. */
        void sectionObserved(long sectionKey, byte[] kinds4096);

        void sectionUnloaded(long sectionKey);
    }

    /** Registers an observer of the sections served and changed. */
    public void observe(Observer observer) {
        observers.add(observer);
    }
    private double[] shares = new double[0];
    private long[] lastNanos = new long[0], avgNanos = new long[0];
    private final StepBudget budget = new StepBudget(0);
    private long dueWork;

    /**
     * Adds an engine after those added before.
     *
     * @param share its share of the world's slice, relative to the other engines' shares
     */
    public void add(Engine engine, double share) {
        if (!(share > 0)) throw new IllegalArgumentException("share must be positive");
        for (Engine e : engines) if (e.id().equals(engine.id())) throw new IllegalArgumentException("engine \"" + engine.id() + "\" is added already");
        engines.add(engine);
        int n = engines.size();
        shares = java.util.Arrays.copyOf(shares, n);
        lastNanos = java.util.Arrays.copyOf(lastNanos, n);
        avgNanos = java.util.Arrays.copyOf(avgNanos, n);
        shares[n - 1] = share;
    }

    /** Steps every engine in order within {@code budgetNanos} of wall time. */
    public void step(double clockS, long budgetNanos) {
        double left = 0;
        for (double s : shares) left += s;
        double total = left;
        long remaining = budgetNanos, work = 0;
        for (int i = 0; i < engines.size(); i++) {
            // its own share of what is left, so that unused time rolls on, and never less than its floor
            long slice = left > 0 ? (long) (remaining * (shares[i] / left)) : 0;
            if (total > 0) slice = Math.max(slice, (long) (budgetNanos * (shares[i] / total) * FLOOR));
            left -= shares[i];
            long start = System.nanoTime();
            budget.reset(slice);
            engines.get(i).step(clockS, budget);
            long took = System.nanoTime() - start;
            work += budget.units();
            lastNanos[i] = took;
            avgNanos[i] += (took - avgNanos[i]) >> 4;
            remaining = Math.max(0, remaining - took);
        }
        dueWork = work;
    }

    /** Steps the engine of that id alone, for a host that runs one engine on a thread of its own. */
    public void stepOnly(String id, double clockS, long budgetNanos) {
        for (int i = 0; i < engines.size(); i++) {
            if (!engines.get(i).id().equals(id)) continue;
            long start = System.nanoTime();
            budget.reset(budgetNanos);
            engines.get(i).step(clockS, budget);
            lastNanos[i] = System.nanoTime() - start;
            avgNanos[i] += (lastNanos[i] - avgNanos[i]) >> 4;
            return;
        }
        throw new IllegalArgumentException("no engine \"" + id + "\"");
    }

    /** Work units the engines counted in the last {@link #step}: what the host shares the tick budget by. */
    public long dueWork() {
        return dueWork;
    }

    /** Forgets the measured times: the means start again from the next step. */
    public void resetStats() {
        java.util.Arrays.fill(lastNanos, 0);
        java.util.Arrays.fill(avgNanos, 0);
    }

    public List<Engine> engines() {
        return Collections.unmodifiableList(engines);
    }

    public Engine engine(String id) {
        for (Engine e : engines) if (e.id().equals(id)) return e;
        return null;
    }

    /** The engine's own statistics with the times measured here. */
    public EngineStats stats(int index) {
        return engines.get(index).stats().timed(lastNanos[index], avgNanos[index]);
    }

    public void blockChanged(int x, int y, int z) {
        for (int i = 0; i < engines.size(); i++) engines.get(i).blockChanged(x, y, z);
        for (int i = 0; i < observers.size(); i++) observers.get(i).blockChanged(x, y, z);
    }

    public void sectionObserved(long sectionKey, byte[] kinds4096) {
        for (int i = 0; i < engines.size(); i++) engines.get(i).sectionObserved(sectionKey, kinds4096);
        for (int i = 0; i < observers.size(); i++) observers.get(i).sectionObserved(sectionKey, kinds4096);
    }

    public void sectionUnloaded(long sectionKey) {
        for (int i = 0; i < engines.size(); i++) engines.get(i).sectionUnloaded(sectionKey);
        for (int i = 0; i < observers.size(); i++) observers.get(i).sectionUnloaded(sectionKey);
    }

    public void beforeSave() {
        for (int i = 0; i < engines.size(); i++) engines.get(i).beforeSave();
    }
}
