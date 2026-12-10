package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.ConduitInput;
import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.VentEnvironment;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * An imposed boundary condition at a conduit inlet, not a reservoir: the user gives the magma and
 * the dense-rock volume flux, and the conduit carries exactly that until the user closes it. The
 * conduit is still solved (for the classification, the conduit's heat, gas and groundwater inflow),
 * with the overpressure found by bisection to match the flux. What it erupts is created, and booked
 * as {@code manualIn} in the volcano's {@link MagmaBudget}.
 */
public final class ManualFeed implements MagmaFeed {
    /** The overpressure whose natural flux is erupted when the user set no flux and asked for no style (Pa). Chosen: half of a typical rupture limit. */
    public static final double DEFAULT_OVERPRESSURE_PA = 1e7;
    private static final double MAX_OVERPRESSURE_PA = 3e8;

    public Magma magma;
    /** Dense-rock flux the user set (m³/s); 0 = the conduit's own flux at {@link #DEFAULT_OVERPRESSURE_PA}, or the solved style's. */
    public double fluxM3PerS;
    public double radiusM, lengthM, crustDensityKgPerM3;
    public boolean open;
    /** The style the user asked for (the solver wrote magma, flux and radius for it), or null. */
    public EruptionClassifier.Style requested;
    /** Whether the solver runs again when the observed style leaves the requested one: a controller the user switched on. */
    public boolean keepStyle = true;

    private double pressurePa, effectiveFluxM3PerS;
    private boolean matched, selfSustaining;
    private final MagmaBudget budget;

    public ManualFeed(Magma magma, double radiusM, double lengthM, double crustDensityKgPerM3, MagmaBudget budget) {
        this.magma = magma;
        this.radiusM = radiusM;
        this.lengthM = lengthM;
        this.crustDensityKgPerM3 = crustDensityKgPerM3;
        this.budget = budget;
    }

    /**
     * Finds the overpressure at which the conduit carries the imposed flux. Call when the magma, the
     * flux, the conduit or the vent's surroundings changed.
     */
    public void solve(MagmaSystemConfig config, VentEnvironment env) {
        ConduitInput in = new ConduitInput(lengthM, radiusM, crustDensityKgPerM3, config);
        if (!(fluxM3PerS > 0)) {
            pressurePa = DEFAULT_OVERPRESSURE_PA;
            VentOutput o = Conduit.solve(in, magma, pressurePa, env);
            effectiveFluxM3PerS = o.drainM3PerS;
            matched = o.drainM3PerS > 0;
            selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
            return;
        }
        effectiveFluxM3PerS = fluxM3PerS;
        double lo = -crustDensityKgPerM3 * Magma.GRAVITY * lengthM, hi = MAX_OVERPRESSURE_PA;
        matched = Conduit.solve(in, magma, hi, env).drainM3PerS >= fluxM3PerS;
        if (matched) {
            for (int i = 0; i < 60; i++) {
                double mid = 0.5 * (lo + hi);
                if (Conduit.solve(in, magma, mid, env).drainM3PerS >= fluxM3PerS) hi = mid;
                else lo = mid;
            }
        }
        pressurePa = hi;
        VentOutput o = Conduit.solve(in, magma, pressurePa, env);
        selfSustaining = matched && o.ascentSpeedMPerS >= in.freezingSpeedMPerS();
    }

    /** Whether a pressure exists at which this conduit carries the flux. */
    public boolean matched() {
        return matched;
    }

    /** Whether the flux would keep the conduit molten by itself; false is a warning only ("not self-sustaining"). */
    public boolean selfSustaining() {
        return selfSustaining;
    }

    @Override
    public Magma magma() {
        return magma;
    }

    @Override
    public double overpressurePa() {
        return pressurePa;
    }

    @Override
    public void overpressurePa(double pa) {} // imposed: the flux, not the pressure, is the boundary condition

    @Override
    public double capacityM3PerPa() {
        return Double.POSITIVE_INFINITY;
    }

    @Override
    public double inflowM3PerS() {
        return effectiveFluxM3PerS;
    }

    @Override
    public double conduitLengthM() {
        return lengthM;
    }

    @Override
    public double conduitRadiusM() {
        return radiusM;
    }

    @Override
    public double meanCrustDensityKgPerM3() {
        return crustDensityKgPerM3;
    }

    @Override
    public boolean open() {
        return open;
    }

    @Override
    public void withdraw(double m3, VentOutput out) {
        if (budget == null) return;
        budget.add(MagmaBudget.MANUAL_IN, m3, magma);
        budget.add(MagmaBudget.ERUPTED, m3, magma);
    }

    @Override
    public double imposedFluxM3PerS() {
        return effectiveFluxM3PerS;
    }
}
