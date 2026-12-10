package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.plumbing.ConduitState;
import me.alex4386.typhon.core.plumbing.ControlMode;
import me.alex4386.typhon.core.plumbing.Plumbing;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.settings.Clock;
import me.alex4386.typhon.core.settings.GeoScale;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.visual.VolcanoVisual;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.List;

/**
 * One volcano on a Fabric server: a view of the core's {@link WorldVolcano}, which holds everything
 * that is kept (in the world's {@code typhon} folder, the same files the Paper plugin writes).
 * Only what the core has today exists here: the magma system, its unrest, its vent output, and the lava
 * (and domes) that output feeds, placed in the world as blocks. The bomb, ash, pyroclastic flow and
 * caldera engines are not rebuilt yet.
 */
public final class FabricVolcano {
    /** The lava field of the one vent a volcano has here; the plugin's main vent uses the same id. */
    public static final String VENT = "main";

    public final WorldVolcano core;
    public final TyphonMod.Dimension in;
    public final String name;
    /** Id of the dimension, e.g. minecraft:overworld. */
    public final String dimension;
    /** The solid floor of the vent when the volcano was created. */
    public final int x, y, z;
    /** The volcano's settings: its pinned geometry, and what it overrides of its world's settings. */
    public final SettingsLayer settings;
    public final EruptionDriver driver;
    public EruptionDriver.Alert alert = EruptionDriver.Alert.DORMANT;
    private final LavaConfig lavaConfig = new LavaConfig();
    /** Whether the vent was supplying lava at the last step. */
    private boolean supplying = true;
    /** What the vent did over the last period, and the unrest of the volcano. */
    private VentOutput lastOutput = new VentOutput();
    private Unrest lastUnrest = new Unrest(0, 0, 0, 0);

    FabricVolcano(WorldVolcano core, TyphonMod.Dimension in) {
        this.core = core;
        this.in = in;
        this.name = core.name();
        this.dimension = in.id();
        this.x = core.record.ventX;
        this.y = core.record.ventY;
        this.z = core.record.ventZ;
        this.settings = core.settings;
        this.driver = core.driver;
    }

    /** False while the user has paused the magma system. */
    public boolean enabled() {
        return core.record.enabled;
    }

    public void enabled(boolean enabled) {
        core.record.enabled = enabled;
    }

    /** The pinned geometry. Time is not in it: {@code scale.time} is read from {@link #settings} at every step. */
    public GeoScale scale() {
        return core.scale();
    }

    /** The lava of the vent, molten and frozen, in the lava of its dimension. */
    public LavaField lava() {
        return core.lava(VENT, lavaConfig, x, z);
    }

    /** Physical seconds one server tick stands for at this volcano now. */
    public double secondsPerTick() {
        return settings.get(Settings.SCALE_TIME);
    }

    /** The conduit of the vent, or null while none is open. */
    public ConduitState conduit() {
        return core.plumbing.conduit(core.plumbing.mainVent);
    }

    public boolean erupting() {
        ConduitState c = conduit();
        return c != null && c.system.erupting;
    }

    /** The magma that erupts, or would: that of the conduit's feed, else of the volcano's shallowest body. */
    public Magma magma() {
        Magma m = core.plumbing.primaryFeed().magma();
        return m != null ? m : core.plumbing.site().supply;
    }

    /**
     * Opens a conduit at the vent: a user's flux in manual mode, the reservoir under the vent in dynamics mode.
     *
     * @return false where there is no reservoir to open it on
     */
    public boolean open() {
        int floor = in.world().columnLoaded(x, z) ? FabricWorld.floor(in.level(), x, z).y() : y;
        return core.plumbing.open(core.plumbing.mainVent, x, floor, z,
                core.mode() == ControlMode.MANUAL ? Plumbing.FeedChoice.MANUAL : Plumbing.FeedChoice.RESERVOIR) != null;
    }

    public void close() {
        core.plumbing.close(core.plumbing.mainVent);
    }

    /** What the vent did since the last call: the plumbing engine stepped it, this reads the result. */
    public EruptionDriver.Tick step(long ticks) {
        EruptionDriver.Tick tick = core.plumbing.poll(core.plumbing.mainVent).tick();
        alert = tick.alert();
        lastOutput = tick.vent();
        lastUnrest = tick.unrest();
        return tick;
    }

    /**
     * Feeds the lava field what the vent erupts (lava and dome alike, at the magma's temperature).
     * The field itself is stepped by the lava engine of the dimension's runtime, on the world's clock:
     * lava already out goes on flowing and cooling while the magma system is paused.
     */
    public void stepLava(long ticks) {
        LavaField lava = lava();
        if (lava.scale.equals(scale())) {
            VentOutput out = lastOutput;
            double supply = enabled() && erupting() ? out.lavaM3PerS() + out.domeM3PerS() : 0;
            if (supply > 0 || supplying) lava.source(x, z, supply, magma()); // also the one call that ends it
            supplying = supply > 0;
        }
        // else: the volcano was re-scaled; its old field only writes the rock it still owes closed columns
    }

    /**
     * What a client with the mod draws from. Ash, flows and bombs stay empty until their engines exist.
     * shortcut: the lava cells nearest the vent, the same for every player; pick them by distance to each
     * player once the client draws them.
     */
    public VolcanoVisual snapshot(long tick) {
        ConduitState conduit = conduit();
        MagmaSystem system = conduit == null ? null : conduit.system;
        boolean erupting = erupting();
        VentOutput out = lastOutput;
        Unrest unrest = lastUnrest;
        GeoScale scale = scale();
        float radius = (float) scale.metresToBlocks(conduit == null ? Plumbing.USER_CONDUIT_RADIUS_M : conduit.radiusM); // no crater is dug yet
        float temperature = (float) magma().temperatureC();
        VentVisual.Plume plume = out.plumeHeightM > 0 ? new VentVisual.Plume(
                (float) scale.metresToBlocks(out.plumeHeightM), radius, (float) out.ashKgPerS, temperature) : null;
        VentVisual.Fountain fountain = out.fountainHeightM > 0 ? new VentVisual.Fountain(
                (float) scale.metresToBlocks(out.fountainHeightM), (float) (out.lavaKgPerS + out.bombKgPerS), temperature) : null;
        return new VolcanoVisual(name, tick, List.of(new VentVisual(VENT, x + 0.5, y + 1, z + 0.5, radius,
                erupting, erupting ? system.classifier.style() : null,
                new VentVisual.UnrestVisual(unrest.alertLevel(driver.config.backgroundQuakesPerDay),
                        (float) unrest.quakesPerDay(), (float) unrest.upliftM(), (float) unrest.gasFluxKgPerS()),
                plume, fountain, List.of(), List.of(), List.of(),
                lava().visual(new BlockPos(x, y + 1, z), x, z, VisualProtocol.MAX_LAVA_CELLS))));
    }

    /** One line per fact, for the status command. */
    public List<String> describe() {
        ConduitState conduit = conduit();
        MagmaSystem system = conduit == null ? null : conduit.system;
        boolean erupting = erupting();
        VentOutput out = lastOutput;
        Unrest unrest = lastUnrest;
        Magma m = magma();
        Plumbing plumbing = core.plumbing;
        GeoScale scale = scale();
        List<String> lines = new ArrayList<>();
        lines.add(String.format("%s at %d %d %d in %s: %s, %s", name, x, y, z, dimension,
                enabled() ? "running" : "paused", erupting ? "ERUPTING" : alert));
        lines.add(String.format("Mode %s. Deep source: %.2f / %.2f MPa overpressure, supply %.4f m3/s; %d dikes, %d sills, %d reservoirs, %d conduits",
                plumbing.mode().name().toLowerCase(java.util.Locale.ROOT), plumbing.source().overpressurePa() / 1e6, plumbing.sourceLimitPa() / 1e6,
                plumbing.siteSupplyM3PerS(), plumbing.dikes().size(), plumbing.sills().size(), plumbing.reservoirs().size(), plumbing.conduits().size()));
        if (plumbing.sprintStatus() != null) lines.add(String.format("Sprint: %.0f of %.0f years", plumbing.sprintStatus().doneYears(),
                plumbing.sprintStatus().targetYears()));
        for (String hold : plumbing.holds()) lines.add("Hold: " + hold);
        lines.add(String.format("Magma: %.1f wt%% SiO2, %.0f C, %.2f wt%% H2O, %.0f%% crystals",
                m.silicaWt(), m.temperatureC(), m.waterWt(), m.crystalFraction() * 100));
        lines.add(String.format("Unrest: %.1f quakes/day, uplift %.3f m, gas %.1f kg/s",
                unrest.quakesPerDay(), unrest.upliftM(), unrest.gasFluxKgPerS()));
        if (erupting) {
            lines.add(String.format("Erupting for %.1f h: %s (%s), VEI %d so far", system.eruptionElapsedS / 3600,
                    system.classifier.style(), system.classifier.cause(), system.classifier.vei()));
            lines.add(String.format("Lava %.1f m3/s, bombs %.0f kg/s, ash %.0f kg/s, flows %.0f kg/s, plume %.0f m, fountain %.0f m",
                    out.lavaM3PerS() + out.domeM3PerS(), out.bombKgPerS, out.ashKgPerS, out.pdcKgPerS,
                    out.plumeHeightM, out.fountainHeightM));
        }
        LavaField.Stats flow = lava().stats();
        if (flow.eruptedM3() > 0) {
            lines.add(String.format("Lava field: %.0f m3 molten in %d columns (%d moving), %.0f m3 frozen (%d blocks), reached %.0f m",
                    flow.fieldM3(), flow.cells(), flow.activeCells(), flow.solidifiedM3(), flow.placedBlocks(), flow.lengthM()));
            if (flow.lagSeconds() > Clock.seconds(settings, 2 * TyphonMod.PERIOD_TICKS) || flow.waitingCells() > 0) {
                lines.add(String.format("Lava field is behind: %.0f s of flow still to simulate (the field is too large for"
                        + " this time scale), %.0f m3 waiting at the vent, %d columns of rock waiting for their chunks",
                        flow.lagSeconds(), flow.pendingM3(), flow.waitingCells()));
            }
            if (flow.skippedSeconds() > 0) {
                lines.add(String.format("Lava field runs in slow motion: %.0f s given up so far (lower scale.time, or raise"
                        + " scale.horizontal, to let it keep up)", flow.skippedSeconds()));
            }
        }
        lines.add(String.format("Scale: %.2f m/block (%.2f below Y %d), %.2f s/tick, %.0f m3/block; /typhon settings volcano %s",
                scale.metresPerBlock(), scale.undergroundMetresPerBlock(), scale.datumY(), secondsPerTick(),
                scale.cubicMetresPerBlock(), name));
        return lines;
    }
}
