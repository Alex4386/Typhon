package me.alex4386.typhon.core.plumbing;

import me.alex4386.typhon.core.job.StepBudget;
import me.alex4386.typhon.core.field.CrustColumn;
import me.alex4386.typhon.core.field.Domains;
import me.alex4386.typhon.core.field.ScaleDomain;
import me.alex4386.typhon.core.field.SurfaceModel;
import me.alex4386.typhon.core.heat.HeatField;
import me.alex4386.typhon.core.physics.ConduitConfig;
import me.alex4386.typhon.core.platform.BlockKind;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;

/**
 * One volcano's plumbing over a heat field, with no host and no store: 10 m per block on the
 * surface, 40 m per block below the datum (Y 63), the deep source at Y -64 (5080 m down), the vent
 * on flat ground at Y 63.
 */
final class PlumbingRig {
    static final GeoScale SCALE = new GeoScale(10, 40, 63, 1);
    static final int BOTTOM_Y = -64, VENT_Y = 63;
    static final long UID = 77;

    final SettingsLayer settings = new SettingsLayer(SettingsLayer.Level.GLOBAL, "test", null, WorldProfile.NONE);
    final SurfaceModel surface = new SurfaceModel(null);
    final Domains domains = new Domains();
    final ScaleDomain domain = domains.create(UID, SCALE);
    final HeatField heat = new HeatField(surface, domains, (x, z) -> domain, settings, null, null);
    final PlumbingWorld world;
    final Plumbing plumbing;
    final ConduitConfig config = new ConduitConfig();
    double clockS;

    PlumbingRig() {
        heat.maxLagS = Double.MAX_VALUE;
        heat.halo = false;
        heat.bottomY(() -> BOTTOM_Y);
        domain.follow(settings);
        world = new PlumbingWorld(heat, (x, z) -> domain, domains, surface, null, null, null, null);
        world.bottomY(() -> BOTTOM_Y);
        heat.bottom(world);
        plumbing = new Plumbing(world, UID, settings, () -> domain, config, 0, VENT_Y, 0, Plumbing.defaultSupply());
    }

    /** Deepslate up to an elevation (m over the datum), ordinary rock above it up to the surface. */
    PlumbingRig crust(double boundaryM) {
        plumbing.site.crust = new CrustColumn(new double[] {SCALE.elevationM(VENT_Y + 1), boundaryM}, new BlockKind[] {BlockKind.ROCK, BlockKind.DENSE_ROCK});
        plumbing.site.crustObserved = true;
        return this;
    }

    PlumbingRig dynamics(double supplyM3PerS, double sourceVolumeM3) {
        plumbing.mode(ControlMode.DYNAMICS);
        settings.set(Settings.PLUMBING_SUPPLY, supplyM3PerS);
        settings.set(Settings.PLUMBING_SOURCE_VOLUME, sourceVolumeM3);
        return this;
    }

    /** The ground around the vent is seen: flat at the vent's level. */
    PlumbingRig observe(int radius) {
        for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) surface.observe(x, z, VENT_Y, false);
        return this;
    }

    /** One tick of {@code dtS} seconds of the world's clock: the plumbing, then the heat field, as the runtime orders them. */
    void tick(double dtS) {
        clockS += dtS;
        world.step(clockS, StepBudget.unlimited());
        heat.step(clockS, StepBudget.unlimited());
    }

    /**
     * One tick within a server's budget of {@code nanos}: the plumbing and the heat field get half each,
     * and what does not fit goes on next tick, as on a server.
     */
    void tick(double dtS, long nanos) {
        clockS += dtS;
        world.step(clockS, new StepBudget(nanos / 2));
        heat.step(clockS, new StepBudget(nanos / 2));
    }

    void run(int ticks, double dtS) {
        for (int i = 0; i < ticks; i++) tick(dtS);
    }

    /** One kind of rock all the way down. */
    PlumbingRig uniform(BlockKind kind) {
        plumbing.site.crust = CrustColumn.uniform(SCALE.elevationM(VENT_Y + 1), kind);
        plumbing.site.crustObserved = true;
        return this;
    }

    /** Light, weak rock over dense rock: a density step at an elevation (m over the datum). */
    PlumbingRig step(double boundaryM) {
        plumbing.site.crust = new CrustColumn(new double[] {SCALE.elevationM(VENT_Y + 1), boundaryM}, new BlockKind[] {BlockKind.SEDIMENT, BlockKind.DENSE_ROCK});
        plumbing.site.crustObserved = true;
        return this;
    }

    /** Sprints the exact model (through eruptions) until the years are done. */
    void sprint(double years) {
        plumbing.sprint(years, true, true);
        for (int i = 0; plumbing.sprintStatus() != null; i++) {
            if (i > 2_000_000) throw new IllegalStateException("the sprint does not end: " + plumbing.sprintStatus());
            tick(1);
        }
    }

    /** Sprints the coarse model (through eruptions) until the years are done and written back. */
    void coarse(double years) {
        plumbing.sprint(years, true, false);
        for (int i = 0; plumbing.sprintStatus() != null; i++) {
            if (i > 2_000_000) throw new IllegalStateException("the sprint does not end: " + plumbing.sprintStatus());
            tick(1);
        }
    }

    double moltenM3() {
        double sum = 0;
        for (Reservoir r : plumbing.reservoirs()) sum += r.volumeM3;
        return sum;
    }

    /** What the volcano holds less what its books say it holds (m³): zero when they close. */
    double volumeGap() {
        return plumbing.heldM3() - plumbing.budget().expected(MagmaBudget.VOLUME);
    }
}
