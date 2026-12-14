package me.alex4386.typhon.fabric.client;

import me.alex4386.typhon.fabric.TyphonMod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The client's settings, kept in config/typhon.json. */
public final class TyphonConfig {
    /** Choices the config screen offers for {@link #plumeParticlesPerTick}. */
    public static final Integer[] PARTICLE_BUDGETS = {4, 16, 64, 256};
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("typhon.json");

    /** Draw eruptions from the simulation state the server sends. */
    public boolean render = true;
    /** Particles spawned per tick for each plume and each fountain. */
    public int plumeParticlesPerTick = 16;
    /** Draw eruption columns as a raymarched volume; off, as particles. */
    public boolean columnRaymarch = true;
    /** March the columns at half the screen's resolution and filter them up (cheaper, softer edges). */
    public boolean columnHalfResolution = false;
    /** Steps of each column ray ({@link ColumnRenderer#STEP_CHOICES}). */
    public int columnSteps = 48;
    /** Show the received state as text on the HUD. */
    public boolean debugOverlay = false;

    public static TyphonConfig load() {
        TyphonConfig config = null;
        if (Files.exists(FILE)) {
            try {
                config = GSON.fromJson(Files.readString(FILE), TyphonConfig.class);
            } catch (IOException | RuntimeException e) {
                TyphonMod.LOGGER.warn("Could not read {}; using the defaults", FILE, e);
            }
        }
        if (config == null) config = new TyphonConfig();
        // a hand-edited file must not be able to freeze the client
        config.plumeParticlesPerTick = Math.clamp(config.plumeParticlesPerTick, 0, PARTICLE_BUDGETS[PARTICLE_BUDGETS.length - 1]);
        config.columnSteps = Math.clamp(config.columnSteps, 1, ColumnRenderer.STEP_CHOICES[ColumnRenderer.STEP_CHOICES.length - 1]);
        return config;
    }

    public void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(this));
        } catch (IOException e) {
            TyphonMod.LOGGER.error("Could not save {}", FILE, e);
        }
    }
}
