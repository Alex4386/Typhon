package me.alex4386.typhon.core.express;

import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.CavityFlow;
import me.alex4386.typhon.core.plumbing.Plumbing;

/**
 * Magma leaving a body through an opening into a cavity: the laws, and the state of one such
 * outflow while it runs (which air blocks it can reach next, and the volume it has earned but not
 * placed). The blocks it has filled are a {@link CavityFlow} of the volcano's plumbing; this class
 * holds nothing that has to survive a restart: after one, the outflow is found again where its lava
 * still stands beside air.
 *
 * <p>Magma extrudes while its pressure at the opening exceeds the cavity's (atmospheric), through
 * a slot one block wide, and fills connected air from the lowest block upward. A viscous body
 * barely moves, a locked one not at all, a hot basaltic one floods a tunnel as fast as blocks may
 * be written.
 */
public final class Breach {
    /** Pressure of a cavity (Pa): atmospheric. */
    public static final double CAVITY_PA = 101_325;
    /** Hot rock (peak past the aureole grade) counts at this share of its tensile strength. Flagged in the design's table. */
    public static final double HOT_ROCK_STRENGTH = 0.5;
    /** Most volume a breach may hold as earned and not placed, in blocks: what a tick's writes cannot use is not saved up. */
    static final int MAX_CREDIT_BLOCKS = 64;

    /** Magma pressure above the cavity's at an elevation (Pa): the body's pressure less the magma's own head up to there. */
    public static double drivingPressurePa(double bodyPa, double bodyElevationM, double magmaDensity, double elevationM) {
        return bodyPa - magmaDensity * Magma.GRAVITY * (elevationM - bodyElevationM) - CAVITY_PA;
    }

    /**
     * Volume flux through a slot per pascal (m³/s/Pa): plane Poiseuille flow, w³ l / (12 η L), for a
     * slot as long as it is broad (one block), so that only its aperture and the viscosity remain.
     */
    public static double slotConductance(double apertureM, double viscosityPaS) {
        return apertureM * apertureM * apertureM / (12 * viscosityPaS);
    }

    /** Greatest stress (Pa) in a clamped circular plate of radius a and thickness t under a pressure difference: 0.75 ΔP (a / t)². */
    public static double plateStressPa(double pressurePa, double radiusM, double thicknessM) {
        double ratio = radiusM / thicknessM;
        return 0.75 * pressurePa * ratio * ratio;
    }

    /** The pressure difference (Pa) at which a plate of that shape reaches a strength: the inverse of {@link #plateStressPa}. */
    public static double failurePressurePa(double strengthPa, double radiusM, double thicknessM) {
        double ratio = thicknessM / radiusM;
        return strengthPa * ratio * ratio / 0.75;
    }

    final Plumbing plumbing;
    final int feedKind, feedId;
    /** Air blocks beside the outflow, lowest first ({@link CavityFlow#pack} orders by y). */
    final LongHeapPriorityQueue frontier = new LongHeapPriorityQueue();
    /** Blocks that are or were in the frontier, and those filled: each is offered once. */
    final LongOpenHashSet seen = new LongOpenHashSet();
    double creditM3;
    int inFlight;
    /** Blocks filled since this outflow was found. */
    public long filled;

    Breach(Plumbing plumbing, int feedKind, int feedId) {
        this.plumbing = plumbing;
        this.feedKind = feedKind;
        this.feedId = feedId;
    }

    void offer(long block) {
        if (seen.add(block)) frontier.enqueue(block);
    }

    public int frontier() {
        return frontier.size();
    }
}
