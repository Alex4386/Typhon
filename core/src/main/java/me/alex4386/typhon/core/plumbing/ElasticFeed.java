package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.physics.Conduit;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.VentOutput;

/**
 * A body of magma held as one elastic volume: one pressure, one magma. The deep {@link MeltSource}
 * is one; tests of the conduit integrator use it bare. Its pressure rises with what flows in
 * ({@link #advance}) and falls with what is withdrawn.
 */
public class ElasticFeed implements MagmaFeed {
    public Magma magma;
    public double volumeM3;
    /** Melt plus cavity compressibility β (1/Pa), without the gas. */
    public double compressibilityPerPa;
    /** Lithostatic pressure at the body (Pa), for the gas it holds. */
    public double lithostaticPa;
    public double overpressurePa;
    /** What enters from below (m³/s). */
    public double supplyM3PerS;
    public double ruptureLimitPa = Double.POSITIVE_INFINITY;
    public double conduitLengthM, conduitRadiusM, crustDensityKgPerM3;
    public boolean open;
    /** Dense-rock volume withdrawn so far (m³). */
    public double withdrawnM3;

    public ElasticFeed(Magma magma, double volumeM3, double compressibilityPerPa, double lithostaticPa) {
        this.magma = magma;
        this.volumeM3 = volumeM3;
        this.compressibilityPerPa = compressibilityPerPa;
        this.lithostaticPa = lithostaticPa;
    }

    /** Inflow for {@code dtS} with nothing leaving: the pressure rises by Q dt / (V β). */
    public void advance(double dtS) {
        if (dtS > 0 && supplyM3PerS > 0) overpressurePa += supplyM3PerS * dtS / capacityM3PerPa();
    }

    @Override
    public Magma magma() {
        return magma;
    }

    @Override
    public double overpressurePa() {
        return overpressurePa;
    }

    @Override
    public void overpressurePa(double pa) {
        overpressurePa = pa;
    }

    /** Exsolved gas makes the body far more compressible than melt and rock alone: β + φ_gas / P. */
    @Override
    public double capacityM3PerPa() {
        double pressure = Math.max(1e5, lithostaticPa + overpressurePa);
        double exsolved = Math.max(0, magma.waterWt() - Magma.waterSolubilityWt(pressure)) / 100;
        double gas = Conduit.porosity(exsolved, magma.density(), Magma.WATER_GAS_CONSTANT * magma.temperatureK(), pressure);
        return (compressibilityPerPa + gas / pressure) * volumeM3;
    }

    @Override
    public double inflowM3PerS() {
        return supplyM3PerS;
    }

    @Override
    public double conduitLengthM() {
        return conduitLengthM;
    }

    @Override
    public double conduitRadiusM() {
        return conduitRadiusM;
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
        withdrawnM3 += m3;
    }

    @Override
    public double ruptureLimitPa() {
        return ruptureLimitPa;
    }
}
