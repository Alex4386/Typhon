package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * The deep melt source of a site, at the bottom of its domain: an elastic volume V_s that the
 * supply pressurises and dikes drain, dP/dt = (Q_supply − Q_dikes) / (V_s β_s). It needs no lava
 * blocks: it is simulation state. Its footprint, for the hot bottom of the heat field and for where
 * dikes leave it, is a disc of the radius of the sphere of V_s.
 */
public final class MeltSource extends ElasticFeed implements Body {
    public final Site site;
    /** Elevation of its top (m over the datum): the bottom of the domain. */
    public double elevationM;
    /** Volume stored elastically (m³): what came in less what dikes and conduits took. */
    public double storedM3;
    /** NaN, or the overpressure a manual eruption holds the source at (Pa). */
    public double holdPressurePa = Double.NaN;
    private final MagmaBudget budget;

    public MeltSource(Site site, double volumeM3, double compressibilityPerPa, double elevationM, MagmaBudget budget) {
        super(site.supply, volumeM3, compressibilityPerPa, 0);
        this.site = site;
        this.elevationM = elevationM;
        this.budget = budget;
    }

    public double footprintRadiusM() {
        return Math.cbrt(3 * volumeM3 / (4 * Math.PI));
    }

    /** Supply for {@code dtS}: the volume is stored and booked as supplied. */
    public void supply(double dtS) {
        supply(dtS, MagmaBudget.SUPPLIED);
    }

    /** Supply for {@code dtS}: the volume is stored and booked under {@code booked} (a {@link MagmaBudget} source). */
    public void supply(double dtS, int booked) {
        if (!(dtS > 0 && supplyM3PerS > 0)) return;
        storedM3 += supplyM3PerS * dtS;
        budget.add(booked, supplyM3PerS * dtS, site.supply);
    }

    @Override
    public Magma magma() {
        return site.supply;
    }

    /** Deep and bubble-free: V_s β_s. */
    @Override
    public double capacityM3PerPa() {
        return volumeM3 * compressibilityPerPa;
    }

    @Override
    public double overpressurePa() {
        return held() ? holdPressurePa : storedM3 / capacityM3PerPa();
    }

    @Override
    public void overpressurePa(double pa) {
        if (!held()) storedM3 = pa * capacityM3PerPa();
    }

    public boolean held() {
        return holdPressurePa == holdPressurePa;
    }

    @Override
    public void advance(double dtS) {
        supply(dtS);
    }

    @Override
    public void withdraw(double m3, VentOutput out) {
        withdrawnM3 += m3;
        // what the conduit integrator erupted beyond the pressure it took was the supply of that time;
        // at a held pressure what erupts is replaced at the boundary, and booked as held
        if (held()) budget.add(MagmaBudget.HELD_IN, m3, site.supply);
        budget.add(MagmaBudget.ERUPTED, m3, site.supply);
    }

    @Override
    public int bodyId() {
        return 0;
    }

    @Override
    public void take(double m3) {
        if (held()) budget.add(MagmaBudget.HELD_IN, m3, site.supply);
        else storedM3 -= m3;
    }

    @Override
    public void give(double m3, Magma magma) {
        if (held()) budget.add(MagmaBudget.HELD_OUT, m3, magma);
        else storedM3 += m3;
    }

    @Override
    public double topM() {
        return elevationM;
    }

    @Override
    public double breadthM() {
        return 2 * footprintRadiusM();
    }

    @Override
    public double centreX() {
        return site.x + 0.5;
    }

    @Override
    public double centreZ() {
        return site.z + 0.5;
    }
}
