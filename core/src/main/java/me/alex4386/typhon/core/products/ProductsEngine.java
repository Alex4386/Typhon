package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.deposit.DepositLedger;
import me.alex4386.typhon.core.engine.BlockWriter;
import me.alex4386.typhon.core.engine.Engine;
import me.alex4386.typhon.core.engine.EngineStats;
import me.alex4386.typhon.core.job.StepBudget;

import java.util.concurrent.Executor;

/**
 * The {@code products} engine of a world: what eruptions throw, fall and flow, and the deposits they
 * leave. It runs after the lava engine and before the heat field, so a deposit warms the ground the
 * tick it lands. Its share of the world's slice is split between four phases (products plan, D11):
 * the eruption column, bombs, tephra, and applying (solver results come back, the ledger's owed
 * blocks are queued in the writer's {@link BlockWriter#DEPOSIT} class). What a phase leaves rolls on
 * to the next, and what the last leaves goes back to the phases that have more to do ({@link Phase#more}).
 * The phases of the column, bombs and tephra are set by their steps (P1, P3, P6).
 *
 * <p>Never touches the world: deposits are booked in the {@link DepositLedger}, blocks queued in the writer.
 */
public final class ProductsEngine implements Engine {
    /** Phases, in the order they step. */
    public static final int COLUMN = 0, BOMBS = 1, TEPHRA = 2, APPLY = 3, PHASES = 4;
    public static final String[] NAMES = {"column", "bombs", "tephra", "apply"};
    /** Share of the engine's budget per phase: estimates (D11) to tune against the tick guard. */
    public static final double[] SHARE = {0.1, 0.25, 0.25, 0.4};

    /** One phase's work in a tick. */
    @FunctionalInterface
    public interface Phase {
        /** Does what is due at {@code clockS} within the budget; what is left stays due. */
        void step(double clockS, StepBudget budget);

        /**
         * Goes on with work left from {@link #step} in what the other phases left of the engine's slice this tick. Only work
         * that is done once whenever it is done (working out, booking), not what is due once a tick (drawing). None by default.
         */
        default void more(double clockS, StepBudget budget) {}
    }

    private final Phase[] phases = new Phase[PHASES - 1];
    public final DepositLedger ledger;
    public final ApplyQueue applies = new ApplyQueue();
    public final Solvers solvers;
    /** Volcanic lightning: the column phase's work (P2). */
    public final Lightning lightning = new Lightning();
    /** Ballistic bombs: the bombs phase's work (P3); null until the world sets one. */
    private BombField bombs;
    /** Tephra fall: the tephra phase's work (P6); null until the world sets one. */
    private Tephra tephra;
    /** Work units each phase counted in the last step. */
    private final long[] lastUnits = new long[PHASES];

    /** @param workers where the solvers compute ({@code WorkerPool.shared()}) */
    public ProductsEngine(DepositLedger ledger, Executor workers) {
        this.ledger = ledger;
        this.solvers = new Solvers(workers);
        phases[COLUMN] = lightning;
    }

    /** Sets the bomb field: the bombs phase's work. */
    public void bombs(BombField bombs) {
        this.bombs = bombs;
        phase(BOMBS, bombs);
        if (bombs != null && rafts != null) bombs.rafts(rafts);
    }

    /** The bomb field, or null. */
    public BombField bombs() {
        return bombs;
    }

    /**
     * Share of the tephra phase the fall takes first (sums, landing); the deposits ({@link AshDeposits}) have what it
     * leaves. An estimate, like the phase shares of D11.
     */
    public static final double TEPHRA_FALL_SHARE = 0.5;
    /** The tephra's deposits and loads (P7); null until the world sets them. */
    private AshDeposits deposits;

    /** Sets the tephra phases: the tephra phase's work. */
    public void tephra(Tephra tephra) {
        this.tephra = tephra;
        // the density currents' lofted clasts fall as tephra (products P12c)
        if (pdc != null && tephra != null) pdc.tephra(tephra);
        phase(TEPHRA, (clockS, budget) -> {
            StepBudget fall = budget.part(deposits == null ? 1 : TEPHRA_FALL_SHARE);
            tephra.step(clockS, fall);
            budget.work((int) Math.min(Integer.MAX_VALUE, fall.units()));
            if (air != null) {
                StepBudget sampling = budget.part(deposits == null ? 1 : AIR_SHARE);
                air.step(sampling);
                budget.work((int) Math.min(Integer.MAX_VALUE, sampling.units()));
            }
            if (rafts != null) {
                StepBudget drifting = budget.part(deposits == null ? 1 : RAFTS_SHARE);
                rafts.step(clockS, drifting);
                budget.work((int) Math.min(Integer.MAX_VALUE, drifting.units()));
            }
            if (deposits != null) deposits.step(budget);
        });
        if (rafts != null && tephra != null) tephra.rafts(rafts);
    }

    /** Share of what the fall and the air leave of the tephra phase that the rafts take (P15c): an estimate, like the phase shares of D11. */
    public static final double RAFTS_SHARE = 0.2;
    /** The pumice rafts (P15c); null until the world sets them. */
    private Rafts rafts;

    /** Sets the pumice rafts: they drift in the tephra phase, before the booking into chunks; the sources hand them what floats. */
    public void rafts(Rafts rafts) {
        this.rafts = rafts;
        if (tephra != null) tephra.rafts(rafts);
        if (bombs != null) bombs.rafts(rafts);
        if (pdc != null) pdc.rafts(rafts);
    }

    public Rafts rafts() {
        return rafts;
    }

    /** Share of what the fall leaves of the tephra phase that sampling the ash in the air takes (P9): an estimate, like the phase shares of D11. */
    public static final double AIR_SHARE = 0.2;
    /** The ash in the air where players are (P9); null until the world sets it. */
    private AshAir air;

    /** Sets the sampler of the ash in the air: it runs in the tephra phase, after the fall. */
    public void air(AshAir air) {
        this.air = air;
    }

    public AshAir air() {
        return air;
    }

    /** Sets the tephra's deposits (P7): they take what lands from the tephra's raster. */
    public void deposits(AshDeposits deposits) {
        this.deposits = deposits;
        if (tephra != null) tephra.landing(deposits::landed);
        if (edifice != null) edifice.deposits(deposits);
    }

    /** The tephra's deposits, or null. */
    public AshDeposits deposits() {
        return deposits;
    }

    /** Share of the apply phase the edifice may take first (P8): an estimate, like the phase shares of D11. */
    public static final double EDIFICE_SHARE = 0.25;
    /** The edifice of eruptions that ran inside sprints (P8); null until the world sets it. */
    private Edifice edifice;

    /** Sets the edifice: it lays its shields in the apply phase. */
    public void edifice(Edifice edifice) {
        this.edifice = edifice;
        if (edifice != null && deposits != null) edifice.deposits(deposits);
        if (edifice != null) edifice.pdc(pdc);
    }

    public Edifice edifice() {
        return edifice;
    }

    /** The dense density currents (P11); null until the world sets them. */
    private me.alex4386.typhon.core.products.pdc.Pdc pdc;

    /** Sets the dense density currents: their phases, solvers and booking run in the apply phase. */
    public void pdc(me.alex4386.typhon.core.products.pdc.Pdc pdc) {
        this.pdc = pdc;
        if (pdc != null && rafts != null) pdc.rafts(rafts);
        if (edifice != null) edifice.pdc(pdc);
        if (pdc != null && tephra != null) pdc.tephra(tephra);
        if (pdc != null) pdc.lahars(lahars);
    }

    public me.alex4386.typhon.core.products.pdc.Pdc pdc() {
        return pdc;
    }

    /** Rain-made lahars (P26b); null until the world sets them. */
    private me.alex4386.typhon.core.products.lahar.Lahars lahars;

    /** Sets the lahars: their spells, solvers and booking run in the apply phase, after the density currents. */
    public void lahars(me.alex4386.typhon.core.products.lahar.Lahars lahars) {
        this.lahars = lahars;
        // the density currents' meltwater runs as lahars (P26c)
        if (pdc != null) pdc.lahars(lahars);
    }

    public me.alex4386.typhon.core.products.lahar.Lahars lahars() {
        return lahars;
    }

    /** The snow and ice vents erupt under (P26d); null until the world sets it. */
    private me.alex4386.typhon.core.products.lahar.Glacier glacier;

    /** Sets the glacier: the blocks of its ice cauldrons are handed to the writer in the apply phase. */
    public void glacier(me.alex4386.typhon.core.products.lahar.Glacier glacier) {
        this.glacier = glacier;
    }

    public me.alex4386.typhon.core.products.lahar.Glacier glacier() {
        return glacier;
    }

    /** The flanks' stability (P22b); null until the world sets it. */
    private me.alex4386.typhon.core.products.flank.FlankStability flank;

    /** Sets the flanks' stability: its searches start in the apply phase, before the solvers step. */
    public void flank(me.alex4386.typhon.core.products.flank.FlankStability flank) {
        this.flank = flank;
    }

    public me.alex4386.typhon.core.products.flank.FlankStability flank() {
        return flank;
    }

    /** Where the vaults' meltwater drains and floods (P26e); null until the world sets it. */
    private me.alex4386.typhon.core.products.lahar.Jokulhlaups jokulhlaups;

    /** Sets the floods from under the ice: their lakes are drained in the apply phase, after the cauldrons sink. */
    public void jokulhlaups(me.alex4386.typhon.core.products.lahar.Jokulhlaups jokulhlaups) {
        this.jokulhlaups = jokulhlaups;
    }

    public me.alex4386.typhon.core.products.lahar.Jokulhlaups jokulhlaups() {
        return jokulhlaups;
    }

    /** The domes' collapses (P17c); null until the world sets them. */
    private DomeCollapse dome;

    /** Sets the domes' collapses: their looks run in the apply phase, before the density currents they feed. */
    public void dome(DomeCollapse dome) {
        this.dome = dome;
    }

    public DomeCollapse dome() {
        return dome;
    }

    /** The air blasts of explosions (P17d): the windows they break are looked at in the apply phase. */
    public final Blasts blasts = new Blasts();

    /** The tephra phases, or null. */
    public Tephra tephra() {
        return tephra;
    }

    /** Sets the work of the column, bombs or tephra phase. */
    public void phase(int phase, Phase work) {
        if (phase < 0 || phase >= APPLY) throw new IllegalArgumentException("no phase " + phase);
        phases[phase] = work;
    }

    @Override
    public String id() {
        return "products";
    }

    @Override
    public void step(double clockS, StepBudget budget) {
        double left = 1;
        for (int p = 0; p < PHASES; p++) {
            double share = SHARE[p];
            boolean any = p == APPLY || phases[p] != null;
            if (!any) {
                lastUnits[p] = 0;
                left -= share;
                continue;
            }
            StepBudget part = budget.part(share / left);
            left -= share;
            if (p == APPLY) {
                if (edifice != null) {
                    StepBudget e = part.part(EDIFICE_SHARE);
                    edifice.step(clockS, e);
                    part.work((int) Math.min(Integer.MAX_VALUE, e.units()));
                }
                // the flank searches asked for start their snapshots (P22b)
                if (flank != null) flank.step(part);
                solvers.step(part, applies);
                applies.drain(part);
                // a dome's failing sector feeds the density currents (P17c)
                if (dome != null) dome.step(clockS, part);
                // the windows the air blasts break (P17d)
                blasts.step(part);
                // the density currents' phases go to their solvers, and their cells are booked as they arrive (P11)
                if (pdc != null) pdc.step(clockS, part);
                // rain spells go to the lahars' solver, and their cells are booked as they arrive (P26b)
                if (lahars != null) lahars.step(clockS, part);
                // the ice cauldrons over subglacial vents sink (P26d)
                if (glacier != null) glacier.step(part);
                // the vaults' meltwater drains under the ice and floods when the seal floats (P26e)
                if (jokulhlaups != null) jokulhlaups.step(clockS, part);
                ledger.drain(part);
            } else {
                phases[p].step(clockS, part);
            }
            lastUnits[p] = part.units();
            budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
        }
        // what the phases left: before this, a phase with a backlog (a blast's pattern, its booking) got its share while the
        // engine's slice went unused behind it
        for (int p = 0; p < APPLY && !budget.spent(); p++) {
            if (phases[p] == null) continue;
            StepBudget part = budget.part(1);
            phases[p].more(clockS, part);
            lastUnits[p] += part.units();
            budget.work((int) Math.min(Integer.MAX_VALUE, part.units()));
        }
    }

    /** Work units a phase counted in the last step. */
    public long lastUnits(int phase) {
        return lastUnits[phase];
    }

    @Override
    public void blockChanged(int x, int y, int z) {
        ledger.blockChanged(x, y, z);
    }

    @Override
    public void sectionObserved(long sectionKey, byte[] kinds4096) {}

    @Override
    public void sectionUnloaded(long sectionKey) {}

    @Override
    public void beforeSave() {}

    @Override
    public EngineStats stats() {
        return new EngineStats(0, 0, applies.size() + solvers.inFlight(), 0, 0, 0, ledger.blocksWritten, ledger.owingColumns());
    }

    /** The world closes: solvers in flight are dropped, results not applied are lost with the session. */
    public void close() {
        solvers.cancel();
        applies.clear();
    }
}
