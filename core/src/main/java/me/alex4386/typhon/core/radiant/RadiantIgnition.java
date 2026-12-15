package me.alex4386.typhon.core.radiant;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.alex4386.typhon.core.job.ResumableJob;
import me.alex4386.typhon.core.job.StepBudget;

import java.util.ArrayDeque;

/**
 * What radiant heat does to the blocks it falls on (products P29, step R4): when wood and plants catch
 * fire. Pure; the bookkeeping ({@link Book}) is kept by the {@link RadiantField}, and the host places
 * the fire.
 *
 * <ul>
 * <li>Wood ("wood" is every burnable block that is not a fine fuel; chosen), with a flame present
 * (piloted): from {@link #WOOD_PILOTED_KW} (Eisenberg et al. 1975, eq. D-21, the averages of Lawson
 * &amp; Simms 1952), in t = 130 ρ^0.73 / (q − 11.0)^1.82 s (Babrauskas 2001, Cone Calorimeter fit,
 * RMS error 64 %), ρ = {@link #WOOD_DENSITY} for every wood (chosen).
 * <li>Wood without a flame (spontaneous): from {@link #WOOD_SPONTANEOUS_KW} (eq. D-22), in the piloted
 * time × (2.86 − 0.0172 q) (Babrauskas 2001, Shields' data up to 70 kW/m²). Above 70 kW/m² the factor
 * is held at its 70 kW/m² value (chosen: Babrauskas only says not to extrapolate).
 * <li>Fine fuels (leaves, grass, needles, flowers; {@code #typhon:fine_fuel}): never by radiation alone
 * (Finney et al. 2015: none up to about 80 kW/m²). With a flame, from {@link #FINE_PILOTED_KW}, the
 * lowest flux McAllister et al. 2012 tested (verify), in 1/t = a (q − q0) with
 * t(50 kW/m²) = 0.3199 MC + 10.81 s (their Fig. 9b, lodgepole pine). q0 = {@link #FINE_Q0_KW} until
 * read from their Fig. 4a (chosen, verify): times come out too short at low flux.
 * MC = {@link #FINE_MOISTURE_PCT} for live fuel (chosen).
 * <li>A varying flux: progress = Σ Δt / t_ig(q) while q is at or above the mode's critical flux, back
 * to 0 below it (chosen). At 1 the block is posted and its progress starts again.
 * </ul>
 */
public final class RadiantIgnition {
    private RadiantIgnition() {}

    /** Modes: wood with a flame, wood without, fine fuel with a flame. */
    public static final int WOOD_PILOTED = 0, WOOD_SPONTANEOUS = 1, FINE_PILOTED = 2, MODES = 3;
    /** Critical fluxes (kW/m²): wood piloted and spontaneous (Eisenberg 1975, D-21 and D-22), fine fuel piloted (McAllister 2012; verify). */
    public static final double WOOD_PILOTED_KW = 13.4, WOOD_SPONTANEOUS_KW = 25.4, FINE_PILOTED_KW = 20;
    /** Density of every wood (kg/m³). Chosen; Babrauskas' fit covers 170–850. */
    public static final double WOOD_DENSITY = 500;
    /** Babrauskas 2001: t = C ρ^A / (q − Q)^B, s, kg/m³, kW/m². */
    static final double PILOTED_C = 130, PILOTED_RHO = 0.73, PILOTED_Q = 11.0, PILOTED_EXP = 1.82;
    /** Babrauskas 2001: spontaneous time / piloted time = A − B q, fitted up to {@link #SPONTANEOUS_FIT_KW}. */
    static final double SPONTANEOUS_A = 2.86, SPONTANEOUS_B = 0.0172, SPONTANEOUS_FIT_KW = 70;
    /** McAllister 2012, lodgepole pine at 50 kW/m²: t = SLOPE MC + DRY_S. */
    static final double FINE_SLOPE_S = 0.3199, FINE_DRY_S = 10.81, FINE_REF_KW = 50;
    /** Intercept of 1/t against q for live needles (kW/m²): 0 until read from McAllister's Fig. 4a. Chosen, verify. */
    public static final double FINE_Q0_KW = 0;
    /** Moisture of live fine fuel (% of dry mass). Chosen. */
    public static final double FINE_MOISTURE_PCT = 100;
    /** The least critical flux of every mode (kW/m²): under it no mode advances. */
    static final double LOWEST_CRITICAL_KW = Math.min(WOOD_PILOTED_KW, Math.min(WOOD_SPONTANEOUS_KW, FINE_PILOTED_KW));
    /** Events the queue holds; a block that does not fit stays at progress 1 and is posted next pass. Chosen. */
    public static final int QUEUE_CAP = 256;

    /** The flux (kW/m²) at and above which {@code mode} can ignite. */
    public static double criticalKw(int mode) {
        return switch (mode) {
            case WOOD_PILOTED -> WOOD_PILOTED_KW;
            case WOOD_SPONTANEOUS -> WOOD_SPONTANEOUS_KW;
            case FINE_PILOTED -> FINE_PILOTED_KW;
            default -> throw new IllegalArgumentException("mode " + mode);
        };
    }

    /** Whether {@code mode} needs a flame next to the block. */
    public static boolean piloted(int mode) {
        return mode != WOOD_SPONTANEOUS;
    }

    /**
     * Whether the host sets fire for an event of {@code mode}: the block burns, its class fits the mode
     * (a fine fuel only in {@link #FINE_PILOTED}, wood only in the wood modes), a flame is within one
     * block for a piloted mode (chosen), and fire spreads in the world (the game rule).
     */
    public static boolean lights(int mode, boolean burnable, boolean fineFuel, boolean flameNear, boolean fireSpreads) {
        if (!burnable || !fireSpreads) return false;
        if (fineFuel != (mode == FINE_PILOTED)) return false;
        return !piloted(mode) || flameNear;
    }

    /** The spontaneous-to-piloted time factor at {@code qKw}, held at its 70 kW/m² value above that (chosen). */
    public static double spontaneousFactor(double qKw) {
        return SPONTANEOUS_A - SPONTANEOUS_B * Math.min(qKw, SPONTANEOUS_FIT_KW);
    }

    /** Fine fuel at 50 kW/m² (s), McAllister 2012: 0.3199 MC + 10.81. */
    public static double fineReferenceS() {
        return FINE_SLOPE_S * FINE_MOISTURE_PCT + FINE_DRY_S;
    }

    /** Time to ignition (s) of {@code mode} under a steady {@code qKw}; infinite below its critical flux. */
    public static double ignitionS(int mode, double qKw) {
        if (!(qKw >= criticalKw(mode))) return Double.POSITIVE_INFINITY;
        return switch (mode) {
            case WOOD_PILOTED -> woodPilotedS(qKw);
            case WOOD_SPONTANEOUS -> woodPilotedS(qKw) * spontaneousFactor(qKw);
            default -> fineReferenceS() * (FINE_REF_KW - FINE_Q0_KW) / (qKw - FINE_Q0_KW);
        };
    }

    private static double woodPilotedS(double qKw) {
        return PILOTED_C * Math.pow(WOOD_DENSITY, PILOTED_RHO) / Math.pow(qKw - PILOTED_Q, PILOTED_EXP);
    }

    /** Progress after {@code dtS} at {@code qKw}: + Δt / t_ig at or above the critical flux, 0 below it. */
    public static double advance(double progress, int mode, double qKw, double dtS) {
        if (!(qKw >= criticalKw(mode))) return 0;
        return progress + Math.max(0, dtS) / ignitionS(mode, qKw);
    }

    /**
     * A block whose progress in {@code mode} reached 1: the host sets fire to the air at its face
     * {@code face} (+x, −x, +y, −y, +z, −z), if the block burns, its class fits the mode, a flame is near
     * for a piloted mode, and the fire-tick rule is on.
     */
    public record Event(int x, int y, int z, int face, int mode) {}

    /** Takes the events the host drains. */
    @FunctionalInterface
    public interface Sink {
        void ignite(Event event);
    }

    /**
     * Progress per candidate block and the event queue. Rebuilt each pass from the current candidates:
     * entries at 0 and blocks no longer candidates go. Kept in memory only. Used on the world's thread.
     */
    public static final class Book {
        private final int capacity;
        private Long2ObjectOpenHashMap<double[]> progress = new Long2ObjectOpenHashMap<>();
        private final ArrayDeque<Event> queue = new ArrayDeque<>();
        /** The pass begun and not done, or null. */
        private Pass running;
        /** The clock (s) of the last pass, NaN before the first. */
        private double lastClockS = Double.NaN;
        /** Since construction: passes, events posted, posts that did not fit. */
        public long passes, posted, overflowed;

        public Book(int capacity) {
            this.capacity = Math.max(1, capacity);
        }

        /**
         * One pass at {@code clockS}, in one go: candidate i is block {@code blocks[i]} (packed as
         * {@code RadiantField.pack}), its hottest open face {@code faces[i]} with {@code fluxW[i]} W/m².
         * The step is the clock since the last pass; the first pass steps nothing. For tests and tools;
         * the field books by {@link #begin} in budgeted pieces.
         */
        public void pass(double clockS, int n, long[] blocks, double[] fluxW, byte[] faces) {
            Pass p = begin(clockS, n, blocks, fluxW, faces);
            while (!p.step(StepBudget.unlimited())) {
                // all of it
            }
        }

        /**
         * Starts a pass at {@code clockS} (see {@link #pass}), to be stepped on the world's thread. The
         * progress so far is read until it is done, then replaced at once. A pass begun later, or
         * {@link #clear}, drops it: its steps then do nothing.
         */
        public Pass begin(double clockS, int n, long[] blocks, double[] fluxW, byte[] faces) {
            double dt = lastClockS == lastClockS && clockS > lastClockS ? clockS - lastClockS : 0;
            lastClockS = clockS;
            passes++;
            return running = new Pass(dt, n, blocks, fluxW, faces);
        }

        /** Whether a pass begun is not done yet. */
        public boolean passing() {
            return running != null;
        }

        /** One pass over the candidates, a candidate a work unit. */
        public final class Pass implements ResumableJob<Void> {
            private final double dt;
            private final int n;
            private final long[] blocks;
            private final double[] fluxW;
            private final byte[] faces;
            private final Long2ObjectOpenHashMap<double[]> next = new Long2ObjectOpenHashMap<>(Math.max(16, progress.size()));
            private int i;

            Pass(double dt, int n, long[] blocks, double[] fluxW, byte[] faces) {
                this.dt = dt;
                this.n = n;
                this.blocks = blocks;
                this.fluxW = fluxW;
                this.faces = faces;
            }

            @Override
            public boolean step(StepBudget budget) {
                if (running != this) return true;
                while (i < n) {
                    one(i++);
                    budget.work(1);
                    if (budget.spent()) break;
                }
                if (i < n) return false;
                progress = next;
                running = null;
                return true;
            }

            @Override
            public Void result() {
                return null;
            }

            @Override
            public String name() {
                return "radiant ignition pass";
            }

            @Override
            public void cancel() {
                if (running == this) running = null;
            }

            private void one(int k) {
                long block = blocks[k];
                double q = fluxW[k] / 1000;
                double[] p = progress.get(block);
                // under every critical flux and nothing kept: nothing to step, nothing to keep
                if (p == null && !(q >= LOWEST_CRITICAL_KW)) return;
                if (p == null) p = new double[MODES];
                boolean any = false;
                for (int m = 0; m < MODES; m++) {
                    p[m] = advance(p[m], m, q, dt);
                    if (p[m] >= 1) {
                        if (queue.size() < capacity) {
                            queue.add(new Event(RadiantField.unpackX(block), RadiantField.unpackY(block), RadiantField.unpackZ(block), faces[k], m));
                            posted++;
                            p[m] = 0;
                        } else {
                            // stays at 1: posted next pass
                            p[m] = 1;
                            overflowed++;
                        }
                    }
                    any |= p[m] > 0;
                }
                if (any) next.put(block, p);
            }
        }

        /** Hands at most {@code most} events to the host, oldest first; the rest wait. Returns how many went. */
        public int drain(Sink sink, int most) {
            int n = 0;
            while (n < most) {
                Event e = queue.poll();
                if (e == null) break;
                sink.ignite(e);
                n++;
            }
            return n;
        }

        /**
         * No candidates and nothing that could light one: the progress goes, and the next pass steps
         * nothing (it may come long after this one). Events already posted stay.
         */
        public void idle() {
            running = null;
            if (!progress.isEmpty()) progress = new Long2ObjectOpenHashMap<>();
            lastClockS = Double.NaN;
        }

        /** Forgets every progress and event, and drops a pass under way: turning the switch on again starts clean. */
        public void clear() {
            running = null;
            progress = new Long2ObjectOpenHashMap<>();
            queue.clear();
            lastClockS = Double.NaN;
        }

        /** Blocks with some progress. */
        public int tracked() {
            return progress.size();
        }

        /** Events waiting for the host. */
        public int waiting() {
            return queue.size();
        }

        /** The progress of a block (packed) in a mode; 0 where none is kept. */
        public double progress(long block, int mode) {
            double[] p = progress.get(block);
            return p == null ? 0 : p[mode];
        }

        public int capacity() {
            return capacity;
        }
    }
}
