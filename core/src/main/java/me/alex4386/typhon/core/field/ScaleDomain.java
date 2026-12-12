package me.alex4386.typhon.core.field;

import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;

import java.util.function.DoubleSupplier;

/**
 * The geometry a field section is in: a pinned {@link GeoScale} and a cell shift. A section keeps the
 * domain it was claimed with for as long as it exists, so its stored state always has a defined
 * geometry: domains outlive the volcano that made them (see {@link Domains}).
 */
public final class ScaleDomain {
    /** Never changes; what section headers store. */
    public final int id;
    public final GeoScale scale;
    public final int shift;
    public final CellGrid grid;
    /** uid of the volcano the domain belongs to, or 0 once that volcano is gone (or for the world's own domain). */
    long ownerUid;
    /** Sections that refer to this domain, in memory or on disk. */
    int sections;
    private double sprint = 1;
    private DoubleSupplier conductionSpeed = () -> 1, hydrothermalSpeed = () -> 1, gasSpeed = () -> 1;

    public ScaleDomain(int id, long ownerUid, GeoScale scale, int shift) {
        this.id = id;
        this.ownerUid = ownerUid;
        this.scale = scale;
        this.shift = shift;
        this.grid = new CellGrid(scale, shift);
    }

    public long ownerUid() {
        return ownerUid;
    }

    public int sections() {
        return sections;
    }

    /**
     * σ_κ: what rock conductivity is multiplied by in this domain,
     * {@code speed.heatConduction × speed.plumbing} of the layer the domain follows. The one accessor
     * every user of a diffusivity in the slow domain goes through, so nothing is scaled twice.
     */
    public double conductionSpeed() {
        return conductionSpeed.getAsDouble() * sprint;
    }

    /** σ_κ at a given sprint pace: what the heat field steps a section with whose step was scheduled at that pace. */
    public double conductionSpeedAt(double sprintPace) {
        return conductionSpeed.getAsDouble() * sprintPace;
    }

    /**
     * The pace of a sprint of the domain's volcano (1 = none): its slow system, and with it the
     * conduction of its domain, runs this many times faster for as long as the sprint lasts. Set
     * only through {@code HeatField.changeSpeed}, which keeps the pace each heat step was scheduled
     * with, so that no heat step spans the change.
     */
    public void sprint(double factor) {
        sprint = factor;
    }

    public double sprint() {
        return sprint;
    }

    /** The domain follows this layer's speed settings from now on (its volcano's, or the world's once that is gone). */
    public void follow(SettingsLayer layer) {
        conductionSpeed = () -> layer.get(Settings.SPEED_HEAT_CONDUCTION) * layer.get(Settings.SPEED_PLUMBING);
        hydrothermalSpeed = () -> layer.get(Settings.SPEED_HYDROTHERMAL);
        gasSpeed = () -> layer.get(Settings.SPEED_GAS_DIFFUSION);
    }

    /**
     * {@code speed.hydrothermal} of the layer the domain follows: what the hydraulic conductivity, the
     * vapour mobility and the recharge of the ground are multiplied by, once, where they are read.
     */
    public double hydrothermalSpeed() {
        return hydrothermalSpeed.getAsDouble();
    }

    /** {@code speed.gasDiffusion} of the layer the domain follows: the speed of gas rising through the ground. */
    public double gasSpeed() {
        return gasSpeed.getAsDouble();
    }

    /** Fixed water and gas speeds, for tests and tools. */
    public void transportSpeeds(double hydrothermal, double gas) {
        hydrothermalSpeed = () -> hydrothermal;
        gasSpeed = () -> gas;
    }

    /** A fixed σ_κ, for tests and tools. */
    public void conductionSpeed(double value) {
        conductionSpeed = () -> value;
    }

    @Override
    public String toString() {
        return "domain " + id + " (" + grid.dxM() + " m cells" + (ownerUid == 0 ? "" : ", volcano " + Long.toHexString(ownerUid)) + ")";
    }
}
