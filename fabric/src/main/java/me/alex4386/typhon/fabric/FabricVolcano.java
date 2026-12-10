package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import net.minecraft.server.level.ServerLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * One volcano on a Fabric server: a vent position, the core's automatic-volcano driver and its lava field.
 * Only what the core has today exists here: the magma system, its unrest, its vent output, and the lava
 * (and domes) that output feeds, placed in the world as blocks. The bomb, ash, pyroclastic flow and
 * caldera engines are not rebuilt yet.
 */
public final class FabricVolcano {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues().create();

    public final String name;
    /** Id of the dimension, e.g. minecraft:overworld. */
    public final String dimension;
    /** The solid floor of the vent when the volcano was created. */
    public final int x, y, z;
    /** False while the user has paused the magma system. */
    public boolean enabled = true;
    /** Names the volcano in what the core stores by volcano; never reused. */
    public final long uid;
    /** The volcano's settings: its pinned geometry, and what it overrides of its world's settings. */
    public final SettingsLayer settings;
    /** The pinned geometry. Time is not in it: {@code scale.time} is read from {@link #settings} at every step. */
    public final GeoScale scale;
    public final EruptionDriver driver;
    public EruptionDriver.Alert alert = EruptionDriver.Alert.DORMANT;
    public final LavaConfig lavaConfig = new LavaConfig();
    /**
     * The lava of the vent, molten and frozen, in the lava of its dimension. shortcut: kept in memory
     * only until the world store is wired in (foundation step D); lava is frozen when the server stops.
     */
    public final LavaField lava;
    /** Whether the vent was supplying lava at the last step. */
    private boolean supplying = true;

    /**
     * @param overrides the volcano's own settings, by key
     * @param pins its pinned geometry, by key; null for a new volcano, which pins what its world says now
     * @throws IllegalArgumentException if a setting is unknown, out of range or not the volcano's to hold
     */
    FabricVolcano(String name, TyphonMod.Dimension in, int x, int y, int z, long uid, Map<String, Double> overrides,
            Map<String, Double> pins, EruptionDriver driver) {
        this.name = name;
        this.driver = driver;
        this.dimension = in.id();
        this.x = x;
        this.y = y;
        this.z = z;
        this.uid = uid;
        settings = new SettingsLayer(SettingsLayer.Level.VOLCANO, name, in.settings(), null);
        try {
            settings.load(overrides);
            if (pins == null) settings.pinAll();
            else settings.loadPins(pins);
            scale = GeoScale.resolve(settings);
        } catch (RuntimeException e) {
            settings.detach();
            throw e;
        }
        lava = in.lava().field(uid, "main", lavaConfig, scale, settings, x, z);
    }

    /** Physical seconds one server tick stands for at this volcano now. */
    public double secondsPerTick() {
        return settings.get(Settings.SCALE_TIME);
    }

    /** A new volcano under {@code x, z}, with the scales its world's settings give. */
    public static FabricVolcano create(String name, ServerLevel level, int x, int z) {
        return new FabricVolcano(name, TyphonMod.dimension(level), x, FabricWorld.floor(level, x, z).y(), z,
                ThreadLocalRandom.current().nextLong(), Map.of(), null, new EruptionDriver());
    }

    /** Advances the magma system by {@code ticks} server ticks. */
    public EruptionDriver.Tick step(ServerLevel level, long ticks) {
        EruptionDriver.Tick tick = driver.step(Clock.seconds(settings, ticks), scale, new FabricWorld(level),
                // the floor moves once engines build on it; an unloaded chunk is not loaded for it
                () -> new FabricWorld(level).open(x, z) ? FabricWorld.floor(level, x, z) : new BlockPos(x, y, z));
        alert = tick.alert();
        return tick;
    }

    /**
     * Feeds the lava field what the vent erupts (lava and dome alike, at the magma's temperature) and
     * advances it by {@code ticks}. Lava already out goes on flowing and cooling while the magma system is paused.
     */
    public void stepLava(ServerLevel level, long ticks) {
        VentOutput out = driver.lastOutput;
        double supply = enabled && driver.system.erupting ? out.lavaM3PerS() + out.domeM3PerS() : 0;
        if (supply > 0 || supplying) lava.source(x, z, supply, driver.system.magma); // also the one call that ends it
        supplying = supply > 0;
        lava.step(new FabricWorld(level), Clock.seconds(settings, ticks));
    }

    /**
     * What a client with the mod draws from. Ash, flows and bombs stay empty until their engines exist.
     * shortcut: the lava cells nearest the vent, the same for every player; pick them by distance to each
     * player once the client draws them.
     */
    public VolcanoVisual snapshot(long tick) {
        MagmaSystem system = driver.system;
        VentOutput out = driver.lastOutput;
        Unrest unrest = driver.lastUnrest;
        float radius = (float) scale.metresToBlocks(driver.config.conduitRadiusM); // no crater is dug yet
        float temperature = (float) system.magma.temperatureC();
        VentVisual.Plume plume = out.plumeHeightM > 0 ? new VentVisual.Plume(
                (float) scale.metresToBlocks(out.plumeHeightM), radius, (float) out.ashKgPerS, temperature) : null;
        VentVisual.Fountain fountain = out.fountainHeightM > 0 ? new VentVisual.Fountain(
                (float) scale.metresToBlocks(out.fountainHeightM), (float) (out.lavaKgPerS + out.bombKgPerS), temperature) : null;
        return new VolcanoVisual(name, tick, List.of(new VentVisual("main", x + 0.5, y + 1, z + 0.5, radius,
                system.erupting, system.erupting ? system.classifier.style() : null,
                new VentVisual.UnrestVisual(unrest.alertLevel(driver.config.backgroundQuakesPerDay),
                        (float) unrest.quakesPerDay(), (float) unrest.upliftM(), (float) unrest.gasFluxKgPerS()),
                plume, fountain, List.of(), List.of(), List.of(),
                lava.visual(new BlockPos(x, y + 1, z), x, z, VisualProtocol.MAX_LAVA_CELLS))));
    }

    /** One line per fact, for the status command. */
    public List<String> describe() {
        MagmaSystem system = driver.system;
        VentOutput out = driver.lastOutput;
        Unrest unrest = driver.lastUnrest;
        Magma m = system.magma;
        List<String> lines = new ArrayList<>();
        lines.add(String.format("%s at %d %d %d in %s: %s, %s", name, x, y, z, dimension,
                enabled ? "running" : "paused", system.erupting ? "ERUPTING" : alert));
        lines.add(String.format("Chamber: %.2f / %.2f MPa overpressure, supply %.4f m3/s",
                system.overpressurePa / 1e6, system.wallStrengthPa / 1e6, driver.config.supplyRateM3PerS));
        lines.add(String.format("Magma: %.1f wt%% SiO2, %.0f C, %.2f wt%% H2O, %.0f%% crystals",
                m.silicaWt(), m.temperatureC(), m.waterWt(), m.crystalFraction() * 100));
        lines.add(String.format("Unrest: %.1f quakes/day, uplift %.3f m, gas %.1f kg/s",
                unrest.quakesPerDay(), unrest.upliftM(), unrest.gasFluxKgPerS()));
        if (system.erupting) {
            lines.add(String.format("Erupting for %.1f h: %s (%s), VEI %d so far", system.eruptionElapsedS / 3600,
                    system.classifier.style(), system.classifier.cause(), system.classifier.vei()));
            lines.add(String.format("Lava %.1f m3/s, bombs %.0f kg/s, ash %.0f kg/s, flows %.0f kg/s, plume %.0f m, fountain %.0f m",
                    out.lavaM3PerS() + out.domeM3PerS(), out.bombKgPerS, out.ashKgPerS, out.pdcKgPerS,
                    out.plumeHeightM, out.fountainHeightM));
        }
        LavaField.Stats flow = lava.stats();
        if (flow.eruptedM3() > 0) {
            lines.add(String.format("Lava field: %.0f m3 molten in %d columns (%d moving), %.0f m3 frozen (%d blocks), reached %.0f m",
                    flow.fieldM3(), flow.cells(), flow.activeCells(), flow.solidifiedM3(), flow.placedBlocks(), flow.lengthM()));
            if (flow.lagSeconds() > Clock.seconds(settings, 2 * TyphonMod.PERIOD_TICKS) || flow.waitingCells() > 0) {
                lines.add(String.format("Lava field is behind: %.0f s of flow still to simulate (the field is too large for"
                        + " this time scale), %.0f m3 waiting at the vent, %d columns of rock waiting for their chunks",
                        flow.lagSeconds(), flow.pendingM3(), flow.waitingCells()));
            }
        }
        lines.add(String.format("Scale: %.2f m/block, %.2f s/tick, %.0f m3/block",
                scale.metresPerBlock(), secondsPerTick(), scale.cubicMetresPerBlock()));
        return lines;
    }

    /**
     * The save file's entry for one volcano: where it is, its settings and the magma system as
     * {@link EruptionDriver#save} writes it. The lava is not in it (see {@link #lava}).
     */
    private record Saved(String name, String dimension, int x, int y, int z, boolean enabled, long uid,
            Map<String, Double> settings, Map<String, Double> pins, JsonObject driver) {}

    private record SaveFile(List<Saved> volcanoes) {}

    public static void save(Path file, Map<String, FabricVolcano> volcanoes) throws IOException {
        List<Saved> saved = new ArrayList<>();
        for (FabricVolcano v : volcanoes.values()) {
            saved.add(new Saved(v.name, v.dimension, v.x, v.y, v.z, v.enabled, v.uid, v.settings.overrides(), v.settings.pins(),
                    v.driver.save()));
        }
        Files.createDirectories(file.getParent());
        // written beside the file and moved over it, so a crash mid-write leaves the old file
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(new SaveFile(saved)));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** One volcano of a save file, before it is put into a dimension. */
    public record Loaded(String name, String dimension, int x, int y, int z, boolean enabled, long uid,
            Map<String, Double> settings, Map<String, Double> pins, EruptionDriver driver) {}

    /**
     * The volcanoes in {@code file}, none if it does not exist. Throws on a file that cannot be read as
     * one, or that is not complete: nothing of an entry is optional.
     */
    public static Map<String, Loaded> load(Path file) throws IOException {
        Map<String, Loaded> volcanoes = new LinkedHashMap<>();
        if (!Files.exists(file)) return volcanoes;
        try {
            SaveFile data = GSON.fromJson(Files.readString(file), SaveFile.class);
            for (Saved s : data.volcanoes()) {
                if (s.name() == null || s.dimension() == null || s.settings() == null || s.pins() == null || s.driver() == null) {
                    throw new IOException("incomplete volcano entry");
                }
                EruptionDriver driver = new EruptionDriver();
                driver.load(s.driver());
                volcanoes.put(s.name(), new Loaded(s.name(), s.dimension(), s.x(), s.y(), s.z(), s.enabled(), s.uid(),
                        s.settings(), s.pins(), driver));
            }
        } catch (RuntimeException e) { // Gson's parse errors, a missing list
            throw new IOException(e);
        }
        return volcanoes;
    }

    /**
     * Puts a loaded volcano into its dimension.
     *
     * @throws IllegalArgumentException if its settings are not ones this version knows
     */
    public static FabricVolcano place(Loaded s, TyphonMod.Dimension in) {
        FabricVolcano v = new FabricVolcano(s.name(), in, s.x(), s.y(), s.z(), s.uid(), s.settings(), s.pins(), s.driver());
        v.enabled = s.enabled();
        return v;
    }
}
