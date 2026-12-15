package me.alex4386.typhon.core.products;

import me.alex4386.typhon.core.display.DisplayViewer;
import me.alex4386.typhon.core.field.FieldView;
import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.physics.Column;
import me.alex4386.typhon.core.physics.TephraFall;
import me.alex4386.typhon.core.platform.Keys;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Collection;

/**
 * Ash in the air near the ground where players are (products plan P9, decision D30): how far one sees through
 * it and how much of it is fine enough to breathe in deep (PM10). The tephra's airborne layers give the
 * concentration of each size class ({@link Tephra#air}); this turns it into an extinction coefficient and a
 * visibility, and publishes per chunk to the lock-free {@link FieldView}, where the hosts paint the ash-fog
 * biome and work out what players breathe.
 *
 * <p>Physics:
 * <ul>
 * <li>A grain much larger than the wavelength of light takes out twice its cross-section ({@link #Q_EXT}), so a
 * mass concentration C of grains of diameter d and density ρ has an extinction coefficient
 * σ = 3 Q C / (2 ρ d).
 * <li>The meteorological optical range is the path that leaves 5 % of a beam: MOR = ln(1/0.05) / σ (WMO-No. 8,
 * 2018, vol. I, eq. 9.6).
 * <li>PM10 and the inhalable fraction are defined by aerodynamic diameter: the diameter of a sphere of 1000 kg/m³
 * that falls as fast (Vincent 2006, J. Environ. Monit. 8, 53). Under Stokes drag the speed goes as ρ d², so a grain
 * of density ρ and diameter d has d_ae = d √(ρ / 1000) (spheres, as the fall takes them). PM10: the part of each
 * one-φ class finer than 10 µm aerodynamic, the class spread evenly in φ.
 * <li>Inhalable: the share of a class that enters the nose and mouth, 0.5 (1 + e^(−0.06 d_ae)) with d_ae in µm,
 * undefined past 100 µm (EN 481, ISO 7708; the 100 µm bound read in MDHS 14/4 and Bartley 1998; the formula
 * flagged <b>verify</b>, the standards not read). Past 100 µm none: a grain of that size falls at about half a
 * metre a second and is not breathed in. This is what loads a dust mask's filter.
 * </ul>
 *
 * <p>The fog levels are the ash-fog biomes of the built-in datapack: each ends the fog at its
 * {@link #FOG_END_BLOCKS} distance. A chunk gets the level whose end is the shortest that is still no shorter
 * than its visibility in blocks (the world's metres per block): the fog shown never hides more than the ash does.
 *
 * <p>Density currents (products plan P13d): where a surge passed the cell at a chunk's centre, the ash it holds or
 * leaves near the ground ({@code pdc.PdcAir}) is added to the tephra's, while the passages are published
 * ({@link #passages}).
 *
 * <p>Chunks within each player's view are sampled round robin within the products engine's budget, the
 * round's chunks found as it goes; a chunk whose ash is gone is cleared. On the world thread.
 */
public final class AshAir {
    /** What the sampler reads of the world. */
    public interface World {
        /** The players, where they are and how far they see. */
        Collection<DisplayViewer> viewers();

        /** Real metres one block stands for at a column (the surface scale). */
        double metresPerBlock(int x, int z);
    }

    /**
     * Extinction efficiency of grains much larger than the wavelength: 2 ({@link Column#EXTINCTION_EFFICIENCY}; Lock
     * 1995, read). The finest class, φ 8 (4 µm), has a size parameter π d / λ of about 23 at 550 nm, where Q_ext
     * oscillates about 2 (Lock 1995); a one-φ class spans more than two of the oscillations. Retrieved distal ash of
     * 1.2 µm effective radius had 2.48 (Gasteiger et al. 2011, read), finer than the classes here.
     */
    public static final double Q_EXT = Column.EXTINCTION_EFFICIENCY;
    /** ln(1/0.05): the WMO's 5 % threshold of the meteorological optical range (WMO-No. 8, eq. 9.6). */
    public static final double MOR_LN = Math.log(20);
    /** φ of 10 µm: −log2(0.01 mm). */
    public static final double PM10_PHI = -Math.log(0.01) / Math.log(2);
    /** Density of the sphere aerodynamic diameters are counted in (kg/m³). */
    public static final double UNIT_DENSITY = 1000;
    /** Inhalable convention: e-folding of its falling part (1/µm) and the largest aerodynamic diameter it is defined to (µm). */
    public static final double INHALABLE_PER_UM = 0.06, INHALABLE_MAX_UM = 100;
    /** Points per one-φ class at which the inhalable convention is taken, evenly in φ (a numerical resolution). */
    static final int INHALABLE_POINTS = 16;
    /**
     * Fog end distances (blocks) of the ash-fog levels 1 to 4, the datapack's biomes. A presentation choice
     * (flagged): four steps of about a factor of three, from a little under vanilla's default render distance
     * down to a few blocks.
     */
    public static final float[] FOG_END_BLOCKS = {128, 48, 16, 6};
    public static final int LEVELS = FOG_END_BLOCKS.length;

    /**
     * Extinction coefficient (1/m) of grains of diameter d (m) and density ρ (kg/m³) at C kg/m³: 3 Q C / (2 ρ d),
     * Gasteiger et al. 2011 eq. 11 for spheres (ξ_vc = 1, r_eff = d / 2).
     */
    public static double extinctionPerM(double kgPerM3, double diameterM, double density) {
        if (!(kgPerM3 > 0) || !(diameterM > 0) || !(density > 0)) return 0;
        return 3 * Q_EXT * kgPerM3 / (2 * density * diameterM);
    }

    /** Meteorological optical range (m) for an extinction coefficient; infinite for none. */
    public static double visibilityM(double extinctionPerM) {
        return extinctionPerM > 0 ? MOR_LN / extinctionPerM : Double.POSITIVE_INFINITY;
    }

    /** Aerodynamic diameter (m) of a grain of diameter d (m) and density ρ (kg/m³): d √(ρ / 1000), Stokes drag. */
    public static double aerodynamicM(double diameterM, double density) {
        return diameterM * Math.sqrt(Math.max(0, density) / UNIT_DENSITY);
    }

    /**
     * Share of a tephra class of density ρ finer than 10 µm aerodynamic: of a one-φ bin, the part past the φ whose
     * grains are 10 µm aerodynamic (φ 7.3 at 2500 kg/m³); none of the aggregates.
     */
    public static double pm10Share(int cls, double density) {
        if (cls < 0 || cls >= TephraFall.BINS || !(density > 0)) return 0;
        double cutPhi = PM10_PHI + 0.5 * Math.log(density / UNIT_DENSITY) / Math.log(2);
        return Math.clamp(TephraFall.phi(cls) + 0.5 - cutPhi, 0, 1);
    }

    /** Share of a tephra class of density ρ that is inhalable: the convention averaged over the class evenly in φ; aggregates by their size. */
    public static double inhalableShare(int cls, double density) {
        if (cls < 0 || cls >= TephraFall.CLASSES || !(density > 0)) return 0;
        if (cls == TephraFall.AGGREGATES) return inhalable(aerodynamicM(TephraFall.diameterM(cls), density) * 1e6);
        double sum = 0, phi0 = TephraFall.phi(cls) - 0.5;
        for (int i = 0; i < INHALABLE_POINTS; i++) {
            double phi = phi0 + (i + 0.5) / INHALABLE_POINTS;
            sum += inhalable(aerodynamicM(Math.exp(-phi * Math.log(2)) * 1e-3, density) * 1e6);
        }
        return sum / INHALABLE_POINTS;
    }

    /** The inhalable convention at an aerodynamic diameter (µm): 0.5 (1 + e^(−0.06 d)) up to 100 µm, none past it. */
    public static double inhalable(double aeroUm) {
        return aeroUm > INHALABLE_MAX_UM ? 0 : 0.5 * (1 + Math.exp(-INHALABLE_PER_UM * Math.max(0, aeroUm)));
    }

    /** The fog level (0 for none) of a visibility: the count of fog ends no shorter than it, in blocks. */
    public static int fogLevel(double visibilityM, double metresPerBlock) {
        double blocks = visibilityM / metresPerBlock;
        int level = 0;
        for (float end : FOG_END_BLOCKS) if (blocks <= end) level++;
        return level;
    }

    /** Most chunks around one player that are watched: the view distance's square, capped at 32 chunks each way. */
    static final int MAX_RADIUS_CHUNKS = 32;

    private final Tephra tephra;
    private final FieldView view;
    private final World world;
    private final double[] sample = new double[Tephra.AIR_SLOTS];
    /** Chunks looked at in this round. */
    private final LongOpenHashSet watched = new LongOpenHashSet();
    /** Chunks published with ash in the air. */
    private final LongOpenHashSet published = new LongOpenHashSet();
    /** The round under way: the players' chunks and radii as it began, where it is, and the chunks published then. */
    private int[] roundX = new int[0], roundZ = new int[0], roundR = new int[0];
    private int viewer, ring, along;
    private long[] stale;
    private int staleNext;
    private boolean inRound;
    /** Chunks sampled since this was made. */
    public long sampled;
    /** The world clock the passages of density currents are read at; null: they are not read. */
    private java.util.function.DoubleSupplier clock;

    public AshAir(Tephra tephra, FieldView view, World world) {
        this.tephra = tephra;
        this.view = view;
        this.world = world;
    }

    /** Adds the ash density currents leave near the ground, read from the view's passages at this world clock (s). */
    public void passages(java.util.function.DoubleSupplier clockS) {
        this.clock = clockS;
    }

    /** Whether a published surge may still hold ash near the ground now. */
    private boolean surgeAsh() {
        return clock != null && view.passageAshUntilS() > clock.getAsDouble();
    }

    /**
     * Samples the next chunks within the budget, at least one; a new round starts where the last one ended. The
     * round's chunks are found as it goes, each look charged: no step walks every player's view at once.
     */
    public void step(StepBudget budget) {
        if (!inRound) begin();
        int cost = 1 + tephra.inAir();
        boolean first = true;
        while (first || !budget.spent()) {
            long key = next();
            if (key == NONE) {
                inRound = false;
                break;
            }
            budget.work(1);
            if (!watched.add(key)) continue;
            first = false;
            sample(Keys.columnX(key), Keys.columnZ(key));
            budget.work(cost);
        }
    }

    private static final long NONE = Long.MIN_VALUE;

    /** A round begins: around every player, near rings first, then the chunks still published, to clear them. */
    private void begin() {
        watched.clear();
        inRound = true;
        viewer = ring = along = 0;
        int n = 0;
        if (tephra.inAir() > 0 || surgeAsh()) {
            Collection<DisplayViewer> viewers = world.viewers();
            if (roundX.length < viewers.size()) {
                roundX = new int[viewers.size()];
                roundZ = new int[viewers.size()];
                roundR = new int[viewers.size()];
            }
            for (DisplayViewer v : viewers) {
                roundX[n] = (int) Math.floor(v.x()) >> 4;
                roundZ[n] = (int) Math.floor(v.z()) >> 4;
                roundR[n] = Math.min(MAX_RADIUS_CHUNKS, (v.viewBlocks() + 15) >> 4);
                n++;
            }
        }
        viewers = n;
        stale = published.toLongArray();
        staleNext = 0;
    }

    private int viewers;

    /** The round's next chunk: the players' squares ring by ring, then the published ones; {@link #NONE} at its end. */
    private long next() {
        while (viewer < viewers) {
            int r = roundR[viewer];
            if (ring > r) {
                viewer++;
                ring = along = 0;
                continue;
            }
            int dx, dz;
            if (ring == 0) {
                dx = dz = 0;
            } else {
                int side = along / (2 * ring), off = along % (2 * ring);
                switch (side) {
                    case 0 -> { dx = -ring + off; dz = -ring; }
                    case 1 -> { dx = ring; dz = -ring + off; }
                    case 2 -> { dx = ring - off; dz = ring; }
                    default -> { dx = -ring; dz = ring - off; }
                }
            }
            if (++along >= Math.max(1, 8 * ring)) {
                ring++;
                along = 0;
            }
            return Keys.column(roundX[viewer] + dx, roundZ[viewer] + dz);
        }
        return staleNext < stale.length ? stale[staleNext++] : NONE;
    }

    private void sample(int cx, int cz) {
        int x = (cx << 4) + 8, z = (cz << 4) + 8;
        tephra.air(x, z, sample);
        if (clock != null) me.alex4386.typhon.core.products.pdc.PdcAir.add(view.passage(x, z), clock.getAsDouble(), sample);
        sampled++;
        long key = Keys.column(cx, cz);
        if (!(sample[Tephra.AIR_KG] > 0)) {
            if (published.remove(key)) view.air(cx, cz, null);
            return;
        }
        double visibility = visibilityM(sample[Tephra.AIR_EXTINCTION]);
        FieldView.Air air = new FieldView.Air(fogLevel(visibility, world.metresPerBlock(x, z)), (float) sample[Tephra.AIR_KG],
                (float) sample[Tephra.AIR_PM10], (float) sample[Tephra.AIR_INHALABLE], (float) visibility);
        published.add(key);
        view.air(cx, cz, air);
    }

    /** Clears everything published: the world closes. */
    public void close() {
        for (long key : published) view.air(Keys.columnX(key), Keys.columnZ(key), null);
        published.clear();
        watched.clear();
        inRound = false;
        stale = null;
    }
}
