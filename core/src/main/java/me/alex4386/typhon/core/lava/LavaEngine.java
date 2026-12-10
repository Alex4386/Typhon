package me.alex4386.typhon.core.lava;

import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.engine.StepBudget;

import java.util.List;

/**
 * The {@code lava} engine of a world's runtime: steps every lava field of the world by the time the
 * world's clock ran since the last tick. It runs after the plumbing (which sets what the vents
 * supply) and before the heat field (which takes what the lava gave the ground).
 *
 * <p>The fields touch no world here: they read terrain from the cached reads, where a column that
 * is not cached is asked for and read when the world is next served, and they queue their blocks in
 * the world's block writer. Each field keeps its own limit of cell updates per step and its own
 * account of the time it owes ({@code LavaField.Stats.lagSeconds}).
 */
public final class LavaEngine implements Engine {
    private final LavaWorld lava;
    private double clockS = Double.NaN;
    private int active, sleeping;
    private double lagS, skippedS;

    public LavaEngine(LavaWorld lava) {
        this.lava = lava;
    }

    @Override
    public String id() {
        return "lava";
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        double dt = this.clockS == this.clockS ? Math.max(0, clockS - this.clockS) : 0;
        this.clockS = clockS;
        List<LavaField> fields = lava.fields();
        active = sleeping = 0;
        lagS = skippedS = 0;
        for (int i = 0; i < fields.size(); i++) {
            LavaField field = fields.get(i);
            field.advance(dt);
            budget.work(field.lastUpdates());
            LavaField.Stats stats = field.stats();
            active += stats.activeCells();
            sleeping += stats.sleepingCells();
            lagS = Math.max(lagS, stats.lagSeconds());
            skippedS += stats.skippedSeconds();
        }
    }

    // the cached reads hear of block changes themselves, and tell the lava world
    @Override
    public void blockChanged(int x, int y, int z) {}

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {}

    @Override
    public void sectionUnloaded(long sectionKey) {}

    @Override
    public void beforeSave() {}

    @Override
    public EngineStats stats() {
        return new EngineStats(0, 0, active, sleeping, lagS, skippedS,
                lava.writer == null ? 0 : lava.writer.written(me.alex4386.typhon.core.engine.BlockWriter.LAVA), lava.pendingCells());
    }
}
