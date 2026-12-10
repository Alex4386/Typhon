package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.driver.EruptionDriver;
import me.alex4386.typhon.core.lava.LavaConfig;
import me.alex4386.typhon.core.lava.LavaField;
import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.physics.MagmaSystem;
import me.alex4386.typhon.core.physics.MagmaSystemConfig;
import me.alex4386.typhon.core.physics.Unrest;
import me.alex4386.typhon.core.physics.VentOutput;
import me.alex4386.typhon.core.physics.VolcanoScale;
import me.alex4386.typhon.core.platform.BlockPos;
import me.alex4386.typhon.core.visual.VentVisual;
import me.alex4386.typhon.core.visual.VisualProtocol;
import me.alex4386.typhon.core.visual.VolcanoVisual;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.server.level.ServerLevel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    public VolcanoScale scale;
    public final EruptionDriver driver = new EruptionDriver();
    public EruptionDriver.Alert alert = EruptionDriver.Alert.DORMANT;
    public final LavaConfig lavaConfig = new LavaConfig();
    /** The lava of the vent, molten and frozen; kept in the save file, so a flow goes on after a restart. */
    public LavaField lava;
    /** Whether the vent was supplying lava at the last step. Not saved: the field keeps its sources itself. */
    private boolean supplying = true;

    public FabricVolcano(String name, String dimension, int x, int y, int z, VolcanoScale scale) {
        this.name = name;
        this.dimension = dimension;
        this.x = x;
        this.y = y;
        this.z = z;
        this.scale = scale;
        this.lava = new LavaField(lavaConfig, scale, x, z);
    }

    /** Changes how fast time runs. The lava field is fixed to its scale, so it is rebuilt around the new clock. */
    public void setSecondsPerTick(double value) {
        scale = scale.withSecondsPerTick(value);
        lava = decodeLava(encodeLava());
    }

    private String encodeLava() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            lava.save(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e); // a byte array does not fail
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    /** @throws IllegalArgumentException or UncheckedIOException if the text is not a saved field */
    private LavaField decodeLava(String saved) {
        try {
            return LavaField.load(new ByteArrayInputStream(Base64.getDecoder().decode(saved)), lavaConfig, scale);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A new volcano under {@code x, z}, with the plugin's default scale: the build height is a large stratovolcano, a Minecraft day a day. */
    public static FabricVolcano create(String name, ServerLevel level, int x, int z) {
        FabricWorld world = new FabricWorld(level);
        return new FabricVolcano(name, level.dimension().identifier().toString(), x, FabricWorld.floor(level, x, z).y(), z,
                VolcanoScale.forWorld(world.minY(), world.maxY())
                        .withSecondsPerTick(VolcanoScale.DAY_PER_MINECRAFT_DAY_SECONDS_PER_TICK));
    }

    /** Advances the magma system by {@code ticks} server ticks. */
    public EruptionDriver.Tick step(ServerLevel level, long ticks) {
        EruptionDriver.Tick tick = driver.step(ticks, scale, new FabricWorld(level),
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
        // the fields of the other volcanoes here: a column holds the lava of one field at a time
        List<LavaField> fields = new ArrayList<>();
        for (FabricVolcano other : TyphonMod.volcanoes.values()) if (other.dimension.equals(dimension)) fields.add(other.lava);
        lava.step(new FabricWorld(level), ticks, fields);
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
            lines.add(String.format("Lava field: %.0f m3 molten in %d columns, %.0f m3 frozen (%d blocks), reached %.0f m",
                    flow.fieldM3(), flow.cells(), flow.solidifiedM3(), flow.placedBlocks(), flow.lengthM()));
            if (flow.lagSeconds() > scale.ticksToSeconds(2 * TyphonMod.PERIOD_TICKS) || flow.waitingBlocks() > 0) {
                lines.add(String.format("Lava field is behind: %.0f s of flow still to simulate (the field is too large for"
                        + " this time scale), %.0f m3 waiting at the vent, %d blocks of rock waiting for their chunks",
                        flow.lagSeconds(), flow.pendingM3(), flow.waitingBlocks()));
            }
        }
        lines.add(String.format("Scale: %.2f m/block, %.2f s/tick, %.0f m3/block",
                scale.metresPerBlock(), scale.secondsPerTick(), scale.cubicMetresPerBlock()));
        return lines;
    }

    /**
     * The save file's entry for one volcano. The eruption record of the classifier is not kept, as in the plugin.
     *
     * @param lava the lava field as {@link LavaField#save} writes it, in Base64; null in files from before it existed.
     *     shortcut: the whole field is rewritten into the JSON on every save (32 bytes a column lava ever
     *     froze on); move it to a file of its own if fields grow past a few megabytes.
     */
    private record Saved(String name, String dimension, int x, int y, int z, boolean enabled, VolcanoScale scale,
            MagmaSystemConfig config, Magma magma, double overpressurePa, double wallStrengthPa, boolean erupting,
            double eruptionElapsedS, String lava) {}

    private record SaveFile(List<Saved> volcanoes) {}

    public static void save(Path file, Map<String, FabricVolcano> volcanoes) throws IOException {
        List<Saved> saved = new ArrayList<>();
        for (FabricVolcano v : volcanoes.values()) {
            MagmaSystem s = v.driver.system;
            saved.add(new Saved(v.name, v.dimension, v.x, v.y, v.z, v.enabled, v.scale, v.driver.config, s.magma,
                    s.overpressurePa, s.wallStrengthPa, s.erupting, s.eruptionElapsedS, v.encodeLava()));
        }
        Files.createDirectories(file.getParent());
        // written beside the file and moved over it, so a crash mid-write leaves the old file
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(new SaveFile(saved)));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** The volcanoes in {@code file}, none if it does not exist. Throws on a file that cannot be read as one. */
    public static Map<String, FabricVolcano> load(Path file) throws IOException {
        Map<String, FabricVolcano> volcanoes = new LinkedHashMap<>();
        if (!Files.exists(file)) return volcanoes;
        SaveFile data;
        try {
            data = GSON.fromJson(Files.readString(file), SaveFile.class);
            for (Saved s : data.volcanoes()) {
                FabricVolcano v = new FabricVolcano(s.name(), s.dimension(), s.x(), s.y(), s.z(), s.scale());
                v.enabled = s.enabled();
                v.driver.reset(s.config());
                MagmaSystem system = v.driver.system;
                system.magma = s.magma();
                system.overpressurePa = s.overpressurePa();
                system.wallStrengthPa = s.wallStrengthPa();
                system.erupting = s.erupting();
                system.eruptionElapsedS = s.eruptionElapsedS();
                if (v.name == null || v.dimension == null || v.scale == null || system.magma == null) {
                    throw new IOException("incomplete volcano entry");
                }
                if (s.lava() != null) v.lava = v.decodeLava(s.lava());
                volcanoes.put(v.name, v);
            }
        } catch (RuntimeException e) { // Gson's parse errors, a scale that is not positive, a missing list, a broken lava field
            throw new IOException(e);
        }
        return volcanoes;
    }
}
