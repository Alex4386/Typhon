package me.alex4386.typhon.core.physics;

/**
 * The magma's pressure down a flowing conduit (Pa), by depth below the vent: what the groundwater pushes against where it
 * flows in ({@link Aquifer}).
 *
 * <p>{@link Conduit}'s flow is one lumped balance. The profile is built from that balance, not solved on its own:
 * <ul>
 * <li>Above the fragmentation level the gas carries the clasts. The pressure rises linearly from the vent's to the
 * fragmentation pressure: the mixture's weight, (1 − φf) ρ g, where the level is not cut short by the conduit's base.</li>
 * <li>Below it the magma is coherent. dP/dz = (1 − α) ρ g + f: the melt's weight less the gas's share α of the section, plus
 * the flow's wall friction f, the lumped balance's driving pressure over the coherent length. α is at most φf, so the two
 * parts join.</li>
 * </ul>
 *
 * <p>The gas share comes from the drift-flux model (Zuber &amp; Findlay 1965 as Ishii 1977 gives it, read): the gas moves at
 * C0 j + V, j the mixture's volume flux, so α = jg / (C0 j + V). The gas is all the water the magma has exsolved at P, carried
 * up the conduit. In slow magma it rises through the melt and outruns it: the share is small. In fast magma it is carried
 * with the melt: the share nears jg / C0 j.
 * <ul>
 * <li>C0 = C∞ − (C∞ − 1) √(ρg / ρ) (Ishii eq. 67). C∞ is the melt's peak speed over its mean: 2 for laminar flow in a pipe,
 * 1.5 in a slot; 1.2 for turbulent flow in a pipe, 1.35 in a channel (Ishii eq. 68; Nicklin et al. 1962 as Abubakar &amp; Matar
 * 2021 cite them). Between the two, the mean by the laminar share of the wall friction (flag).</li>
 * <li>Gas that has coalesced rises as slugs, V = Fr √(g D Δρ / ρ) (Ishii eq. 81). Fr is Viana et al.'s for viscous liquids
 * at large Eötvös number, 0.34 / (1 + (31.08 / Nf)^1.45)^0.71, Nf = ρ √(g D³) / η (as Abubakar &amp; Matar 2021 eq. 3.1
 * print it, read). D is the pipe's diameter, a slot's width (flag).</li>
 * <li>Gas in bubbles rises at Stokes' speed, slowed by the others: V = (1 − α)² Δρ g d² / 18η (Ishii Table I, with the
 * mixture viscosity η / (1 − α) of eq. 78).</li>
 * <li>Which share has coalesced is {@link Conduit}'s own closure for slugs, 1 / (1 + η / ηc) (flag).</li>
 * </ul>
 * The lumped balance weighs the coherent magma with these bubbles ({@link #bubbleWeightPa}): the profile hung from the vent
 * reaches the feed's pressure at the base, to within the steps of the two integrations. Below the last point it is the feed's
 * pressure.
 *
 * <p>The magma's level, the top of its column, comes from the head balance: the feed holds a column whose weight and wall
 * friction take up its pressure over the vent's. A flowing conduit's lumped balance has that column reach the vent: its
 * level is the vent. A conduit that does not flow holds a static, bubble-free column on its feed; where the feed's head is
 * under the vent, the column's top stands at the depth the head puts it, carrying what stands in the hole over it
 * ({@link ConduitHole}: water up to the table, debris fallen back). With nothing known there the hole is open to the vent's
 * pressure. Water that flows in above the level falls to the magma and meets it there ({@link #meetsAtM}), confined by all
 * that stands over it ({@link #confinementPa}).
 */
public final class ConduitPressure {
    /**
     * Steps the coherent part is integrated in (numerical, flagged). They are graded, the k-th ending at (k / STEPS)² of the
     * length: the gas exsolves only near the top, where the steps are short (a 5 km conduit's first step is 1.2 m).
     */
    static final int STEPS = 64;

    private final double[] depthM, pressurePa;
    private final double feedPa, levelM;
    /** What stands over the level; null: nothing, the vent's pressure (an open, dry hole). */
    private final ConduitHole hole;
    /**
     * Whether the water in the hole over the level is drawn down to the vent's pressure ({@link #drawn}): the wet-fill state, whose
     * mix carries it up. It still confines the mix at the level by its weight.
     */
    private final boolean drawn;

    private ConduitPressure(double[] depthM, double[] pressurePa, double feedPa, double levelM, ConduitHole hole, boolean drawn) {
        this.depthM = depthM;
        this.pressurePa = pressurePa;
        this.feedPa = feedPa;
        this.levelM = levelM;
        this.hole = hole;
        this.drawn = drawn;
    }

    /**
     * How the gas moves through the coherent magma (drift flux, see the class).
     *
     * @param speedMPerS the melt's mean rise speed, bubble-free (m/s)
     * @param peakOverMean C∞: the melt's peak speed over its mean, at a vanishing gas density
     * @param slugMPerS a slug's rise speed through still melt, Fr √(g D) (m/s)
     * @param bubbleMPerS a lone bubble's Stokes rise speed through the melt (m/s)
     * @param coalesced the share of the gas that has coalesced into slugs
     */
    record Gas(double speedMPerS, double peakOverMean, double slugMPerS, double bubbleMPerS, double coalesced) {}

    /**
     * A flowing conduit's profile.
     *
     * @param ventPa the pressure at the vent (the air's, and the water's over it)
     * @param feedPa the feed's pressure at the conduit's base
     * @param lengthM the conduit's length
     * @param fragmentationDepthM depth of the fragmentation level, 0 where the magma does not fragment
     * @param fragmentationPa the pressure there (the vent's where it does not fragment)
     * @param frictionPaPerM the coherent flow's wall friction per metre
     * @param densityKgPerM3 the melt's density, bubble-free
     * @param waterWt the water the magma carries up (wt%), what it exsolves its gas from
     * @param rtJPerKg the water vapour's R T
     * @param fragmentationPorosity the gas share at which it fragments
     * @param gas how the gas moves through the melt
     * @param hole what stands over the vent's own depth (debris over it), for what confines water meeting the magma there; null
     *        for none
     */
    static ConduitPressure flowing(double ventPa, double feedPa, double lengthM, double fragmentationDepthM, double fragmentationPa,
                                   double frictionPaPerM, double densityKgPerM3, double waterWt, double rtJPerKg, double fragmentationPorosity,
                                   Gas gas, ConduitHole hole) {
        double g = Magma.GRAVITY, top = Math.clamp(fragmentationDepthM, 0, lengthM);
        double[] d = new double[STEPS + 2], p = new double[STEPS + 2];
        d[0] = 0;
        p[0] = ventPa;
        d[1] = top;
        p[1] = top > 0 ? fragmentationPa : ventPa;
        double span = lengthM - top;
        for (int i = 1; i <= STEPS; i++) {
            // the midpoint rule (second order) on dP/dz = (1 − α) ρ g + f
            double k = (double) i / STEPS, next = i == STEPS ? lengthM : top + span * k * k, h = next - d[i];
            double at = p[i], half = at + 0.5 * h * gradient(at, frictionPaPerM, densityKgPerM3, waterWt, rtJPerKg, fragmentationPorosity, gas, g);
            d[i + 1] = next;
            p[i + 1] = at + h * gradient(half, frictionPaPerM, densityKgPerM3, waterWt, rtJPerKg, fragmentationPorosity, gas, g);
        }
        return new ConduitPressure(d, p, feedPa, 0, hole, false);
    }

    /** Bisection steps on the level under a loaded hole (numerical): 2^-60 of the conduit's length. */
    private static final int LEVEL_STEPS = 60;

    /**
     * A conduit that does not flow: its feed holds a bubble-free column up from the base; its level is the depth of that
     * column's top (0 where the head reaches the vent, the conduit's length where the feed holds none). The column's top carries
     * what stands over it ({@link ConduitHole#loadPa}): the level h is where P_feed − ρ g (L − h) = P_vent + load(h). With
     * nothing over it the column is (P_feed − P_vent) / ρ g high.
     *
     * @param hole what stands over the level: water up to the table, debris; null: nothing (an open, dry hole)
     */
    static ConduitPressure standing(double ventPa, double feedPa, double lengthM, double densityKgPerM3, ConduitHole hole) {
        double g = Magma.GRAVITY, level;
        if (hole == null) {
            double column = Math.max(0, (feedPa - ventPa) / (densityKgPerM3 * g));
            level = Math.max(0, lengthM - column);
        } else if (feedPa - densityKgPerM3 * g * lengthM - ventPa - hole.loadPa(0) >= 0) {
            level = 0;
        } else if (feedPa - ventPa - hole.loadPa(lengthM) < 0) {
            level = lengthM;
        } else {
            // the excess of the feed's head over the load rises with the depth: the load is lighter than the magma it replaces
            double lo = 0, hi = lengthM;
            for (int i = 0; i < LEVEL_STEPS; i++) {
                double h = 0.5 * (lo + hi);
                if (feedPa - densityKgPerM3 * g * (lengthM - h) - ventPa - hole.loadPa(h) >= 0) hi = h;
                else lo = h;
            }
            level = hi;
        }
        if (level >= lengthM) return new ConduitPressure(new double[] {0, lengthM}, new double[] {ventPa, ventPa}, feedPa, lengthM, hole, false);
        double top = ventPa + (hole == null ? 0 : hole.loadPa(level));
        return new ConduitPressure(new double[] {0, level, lengthM}, new double[] {ventPa, top, feedPa}, feedPa, level, hole, false);
    }

    /**
     * This standing column in the wet-fill state ({@link Conduit}): the water over its level is taken up with the mix as fast as
     * the ground lets it in, so the ground's water flows in as into a hole at the vent's pressure (flag: the mix rising through
     * the hole is not weighed for it). What stands in the hole still confines the mix at the level ({@link #confinementPa}).
     */
    ConduitPressure drawn() {
        return new ConduitPressure(depthM, pressurePa, feedPa, levelM, hole, true);
    }

    /**
     * The feed's pressure at which a column standing in this hole has its top at {@code levelM} below the vent (Pa): the vent's,
     * what stands in the hole over that depth, and the magma's weight under it. The inverse of {@link #standing}.
     */
    static double standingFeedPa(double ventPa, double lengthM, double densityKgPerM3, ConduitHole hole, double levelM) {
        double h = Math.clamp(levelM, 0, lengthM);
        return ventPa + (hole == null ? 0 : hole.loadPa(h)) + densityKgPerM3 * Magma.GRAVITY * (lengthM - h);
    }

    private static double gradient(double pressurePa, double friction, double density, double waterWt, double rt, double maxPorosity, Gas gas,
                                   double g) {
        return (1 - Math.min(maxPorosity, voidFraction(pressurePa, density, waterWt, rt, gas))) * density * g + friction;
    }

    /** The gas share's root is found to this (numerical): Newton's steps kept within a bisection's bracket, at most this many. */
    private static final double VOID_TOLERANCE = 1e-13;
    private static final int VOID_STEPS = 60;

    /**
     * The gas's share of the section where the magma is at {@code pressurePa}, by drift flux (see the class): the root of
     * α = c jg / (C0 j + Vs) + (1 − c) jg / (C0 j + (1 − α)² Vb) on [0, 1].
     */
    static double voidFraction(double pressurePa, double density, double waterWt, double rt, Gas gas) {
        return voidFraction(pressurePa, density, waterWt, rt, gas.speedMPerS(), gas.peakOverMean(), gas.slugMPerS(), gas.bubbleMPerS(),
                gas.coalesced());
    }

    /** {@link #voidFraction(double, double, double, double, Gas)} with the gas's motion given by its parts. */
    static double voidFraction(double pressurePa, double density, double waterWt, double rt, double speed, double peakOverMean, double slugMPerS,
                               double bubbleMPerS, double coalesced) {
        double x = Math.max(0, waterWt - Magma.waterSolubilityWt(pressurePa)) / 100;
        if (!(x > 0) || !(speed > 0)) return 0;
        double rhoGas = Math.max(1, pressurePa) / rt, flux = density * speed;
        double jg = flux * x / rhoGas, j = flux * (1 - x) / density + jg;
        double lighter = Math.max(0, 1 - rhoGas / density);
        double c0 = peakOverMean - (peakOverMean - 1) * Math.sqrt(Math.min(1, rhoGas / density));
        double carried = c0 * j, c = coalesced;
        double slugs = c * jg / (carried + slugMPerS * Math.sqrt(lighter)), bubble = bubbleMPerS * lighter, loose = (1 - c) * jg;
        if (!(loose > 0) || !(bubble > 0)) return Math.min(1, slugs + loose / carried);
        // g(α) = share(α) − α: positive at 0, negative at 1 (C0 j > jg); Newton's step where it stays in the bracket
        double lo = 0, hi = 1, a = Math.min(1, slugs + loose / (carried + bubble));
        for (int i = 0; i < VOID_STEPS; i++) {
            double free = 1 - a, d = carried + free * free * bubble;
            double g = slugs + loose / d - a;
            if (g > 0) lo = a;
            else hi = a;
            double slope = 2 * loose * free * bubble / (d * d) - 1;
            double next = slope < 0 ? a - g / slope : Double.NaN;
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            if (Math.abs(next - a) <= VOID_TOLERANCE) return next;
            a = next;
        }
        return a;
    }

    /**
     * Steps of ln P the bubbles' weight is integrated in ({@link #bubbleWeightPa}; numerical, flagged).
     */
    static final int WEIGHT_STEPS = 16;

    /**
     * What the bubbles take off the coherent column's weight (Pa): ∫ α ρ g dz over the coherent magma, its profile hung from
     * its top at {@code topPa} with dP/dz = (1 − α) ρ g + f (the class). Integrated in the pressure, dz = dP / ((1 − α) ρ g + f),
     * by the midpoint rule in steps even in ln P, from the top down to where the melt holds all its water dissolved (no gas
     * below) or to the conduit's base, whichever comes first. α is at most {@code maxPorosity}, as in the profile.
     *
     * @param coherentM the coherent column's length (m)
     * @param speed the melt's mean rise speed (m/s); the gas's motion as {@link Gas} has it
     */
    static double bubbleWeightPa(double topPa, double coherentM, double frictionPaPerM, double density, double waterWt, double rt,
                                 double maxPorosity, double speed, double peakOverMean, double slugMPerS, double bubbleMPerS, double coalesced) {
        double saturation = Magma.waterSaturationPa(waterWt), g = Magma.GRAVITY;
        if (!(saturation > topPa) || !(coherentM > 0) || !(speed > 0)) return 0;
        double from = Math.max(1, topPa), step = Math.log(saturation / from) / WEIGHT_STEPS, ratio = Math.exp(step);
        double weight = 0, depth = 0, at = from;
        for (int i = 0; i < WEIGHT_STEPS; i++) {
            double next = i == WEIGHT_STEPS - 1 ? saturation : at * ratio, mid = Math.sqrt(at * next);
            double alpha = Math.min(maxPorosity, voidFraction(mid, density, waterWt, rt, speed, peakOverMean, slugMPerS, bubbleMPerS, coalesced));
            double dz = (next - at) / ((1 - alpha) * density * g + frictionPaPerM);
            if (depth + dz >= coherentM) return weight + alpha * density * g * (coherentM - depth);
            weight += alpha * density * g * dz;
            depth += dz;
            at = next;
        }
        return weight;
    }

    /**
     * The pressure the ground's water pushes against at a depth below the vent (Pa): the magma's; over its level the water's in
     * the hole ({@link ConduitHole#porePa}), at the vent's pressure where none stands there or the hole is drawn ({@link #drawn}).
     */
    public double pressurePa(double depth) {
        if (depth < levelM) return pressurePa[0] + (hole != null && !drawn ? hole.porePa(Math.max(0, depth)) : 0);
        return profilePa(depth);
    }

    /**
     * What confines water that meets the magma at a depth below the vent (Pa): the magma's pressure; at and over its level the
     * vent's and all that stands in the hole over that depth ({@link ConduitHole#loadPa}).
     */
    public double confinementPa(double depth) {
        if (depth <= levelM) return pressurePa[0] + (hole != null ? hole.loadPa(Math.max(0, depth)) : 0);
        return profilePa(depth);
    }

    private double profilePa(double depth) {
        if (!(depth > 0)) return pressurePa[0];
        int n = depthM.length;
        if (depth >= depthM[n - 1]) return depth > depthM[n - 1] ? feedPa : pressurePa[n - 1];
        int i = 1;
        while (depthM[i] < depth) i++;
        double span = depthM[i] - depthM[i - 1];
        if (!(span > 0)) return pressurePa[i];
        return pressurePa[i - 1] + (pressurePa[i] - pressurePa[i - 1]) * (depth - depthM[i - 1]) / span;
    }

    /** The pressure at the vent (Pa). */
    public double ventPa() {
        return pressurePa[0];
    }

    /** The depth of the magma's level below the vent (m): the top of its column, 0 where it reaches the vent. */
    public double levelM() {
        return levelM;
    }

    /**
     * The depth where water flowing in at {@code depth} meets the magma (m): there, where the magma stands; at the level where
     * it flows in above it, into the open conduit (flag: it falls to the magma, none is held on the way).
     */
    public double meetsAtM(double depth) {
        return Math.max(depth, levelM);
    }
}
