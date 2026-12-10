package me.alex4386.plugin.typhon.volcano;

import me.alex4386.plugin.typhon.TyphonBlueMapUtils;
import me.alex4386.plugin.typhon.TyphonPlugin;
import me.alex4386.plugin.typhon.TyphonUtils;
import me.alex4386.plugin.typhon.volcano.intrusions.VolcanoMetamorphism;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogger;
import me.alex4386.plugin.typhon.volcano.succession.VolcanoSuccession;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoAutoStart;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;

import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentGenesis;
import org.bukkit.*;
import org.bukkit.event.Listener;
import me.alex4386.plugin.typhon.TyphonWorlds;
import me.alex4386.typhon.core.settings.UnresolvedSettingException;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;
import org.json.simple.JSONObject;
import org.json.simple.parser.ParseException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * One volcano on Paper: the core's {@link WorldVolcano} (identity, settings, magma system and lava,
 * kept in {@code volcano.json} of the world's {@code typhon/volcanoes/<name>} folder, the same file
 * the Fabric mod reads) with the plugin's own engines around it. What only the plugin understands
 * is kept beside it, in the folder {@code paper}.
 */
public class Volcano implements Listener {
    /** The volcano as the core knows it. */
    public final WorldVolcano core;
    /** {@code <world>/typhon/volcanoes/<name>/paper}. */
    public Path basePath;
    public String name;


    // Core data
    public Location location;

    // check if debug mode is enabled for this volcano.
    public boolean isDebug = false;

    // Volcano Data Loader
    public VolcanoDataLoader dataLoader;

    // Volcano Logger
    public VolcanoLogger logger;

    // Volcano Manager
    public VolcanoManager manager;

    // Volcano AutoStart
    public VolcanoAutoStart autoStart;

    // Stone Metamorphism. that uses volcano's composition controller.
    public VolcanoMetamorphism metamorphism;

    // geoThermal Activities: ?
    public VolcanoGeoThermal geoThermal;

    // volcano successions
    public VolcanoSuccession succession;

    // chunk loader
    public VolcanoChunkLoader chunkLoader;

    // vents. that spew out lavas everywhere <3
    public VolcanoVent mainVent;
    public Map<String, VolcanoVent> subVents = new HashMap<>();

    // updateRate
    public long updateRate = 20;

    // max concurrent eruption
    public int maxEruptions = 3;

    // on volcanic field only
    public int fieldRange = 600;

    /**
     * The plugin's side of a volcano of {@code world}. With a {@code paper} folder, the engines are
     * read from it and started. Without one the volcano is new to the plugin (just created, or made
     * by the Fabric mod in a world that was copied here): its engines start from their defaults, with
     * the main vent where the core has the vent.
     *
     * @throws IOException, ParseException, RuntimeException if the {@code paper} folder is not one of this version
     */
    public Volcano(WorldVolcano core, World world) throws IOException, ParseException {
        this(core, new Location(world, core.record.ventX, core.record.ventY, core.record.ventZ));
    }

    private Volcano(WorldVolcano core, Location location) throws IOException, ParseException {
        this.core = core;
        this.name = core.name();
        this.basePath = basePath(core);
        this.location = location;
        this.dataLoader = new VolcanoDataLoader(this);
        this.logger = new VolcanoLogger(this);
        this.manager = new VolcanoManager(this);
        this.autoStart = new VolcanoAutoStart(this);
        this.metamorphism = new VolcanoMetamorphism(this);
        this.geoThermal = new VolcanoGeoThermal(this);
        this.succession = new VolcanoSuccession(this);
        this.chunkLoader = new VolcanoChunkLoader(this);
        this.mainVent = new VolcanoVent(this);

        if (basePath != null && Files.isRegularFile(basePath.resolve(VolcanoDataLoader.coreFilename))) {
            this.load();
            this.startup();
        } else {
            // its files are written with the world, like everything else of it
            logger.log(VolcanoLogClass.CORE, "Typhon is setting up Volcano " + this.name + " for this server.");
            // one melt: the lava has the composition of the magma system, not a default of its own
            this.mainVent.lavaFlow.settings.follow(core.plumbing.site().supply);
            this.startup(); // as after a restart: a volcano is the same before and after one
        }
    }

    private static Path basePath(WorldVolcano core) {
        return core.world.store == null ? null : core.world.store.volcanoes().hostDirectory(core.name(), TyphonWorlds.HOST);
    }

    /**
     * Creates a volcano with its vent at {@code location}, in that world's folder. Its magma system
     * does not run until autostart is enabled.
     *
     * @throws IllegalArgumentException if the name is taken (on this server, whatever the case) or cannot be a volcano's
     * @throws UnresolvedSettingException if the world needs an explicit scale first (a world without a finite height)
     */
    public static Volcano create(String name, Location location) throws IOException, ParseException {
        Volcano other = TyphonWorlds.find(name);
        if (other != null) throw new IllegalArgumentException("a volcano named \"" + other.name + "\" exists already");
        WorldRuntime runtime = TyphonWorlds.of(location.getWorld());
        WorldVolcano core;
        synchronized (runtime) {
            core = runtime.create(name, location.getBlockX(), location.getBlockY(), location.getBlockZ());
            core.record.enabled = false;
        }
        Volcano volcano;
        try {
            volcano = new Volcano(core, location);
        } catch (IOException | ParseException | RuntimeException e) {
            synchronized (runtime) {
                runtime.delete(core);
            }
            throw e;
        }
        volcano.write();
        synchronized (runtime) {
            runtime.save(); // a volcano exists from the moment it is created, not from the next world save
        }
        TyphonPlugin.listVolcanoes.put(name, volcano);
        return volcano;
    }

    /** The world's runtime in the core; also the lock for everything of it. */
    public WorldRuntime runtime() {
        return core.world;
    }

    public double getTickFactor() {
        double tickFactor = 20 / ((int) this.updateRate);

        return tickFactor;
    }

    public void initialize() {
        autoStart.initialize();
        geoThermal.initialize();
        succession.initialize();
        chunkLoader.initialize();
    }

    public void initializeVents() {
        this.mainVent.initialize();
        for (Map.Entry<String, VolcanoVent> entry : this.subVents.entrySet()) {
            String name = entry.getKey();
            VolcanoVent vent = entry.getValue();
            vent.name = name;
            if (vent.enabled) {
                vent.initialize();
            }
        }
    }

    public void startup() {
        logger.log(VolcanoLogClass.CORE, "Starting up Volcano sub vents...");
        this.initializeVents();

        logger.log(VolcanoLogClass.CORE, "Starting up Volcano...");
        this.initialize();

        logger.log(VolcanoLogClass.CORE, "Started up!");
    }

    public void shutdown() {
        shutdown(true);
    }

    public void shutdown(boolean runQuickCool) {
        logger.log(VolcanoLogClass.CORE, "Shutting down Volcano...");
        List<VolcanoVent> vents = manager.getVents();

        for (VolcanoVent vent : vents) {
            vent.shutdown();

            if (vent.erupt.isErupting() && !vent.genesis.canEruptAgain()) {
                vent.stop();
            }
        }

        if (runQuickCool) {
            logger.log(
                    VolcanoLogClass.CORE,
                    "Running Quickcool due to shutdown... This might take a while...");
            this.quickCool();
        }

        autoStart.shutdown();
        geoThermal.shutdown();
        succession.shutdown();
        chunkLoader.shutdown();

        logger.log(VolcanoLogClass.CORE, "Shutdown Complete!");
    }

    public void quickCool() {
        List<VolcanoVent> vents = manager.getVents();

        for (VolcanoVent vent : vents) {
            vent.quickCool();
        }
    }

    public void load() throws IOException, ParseException {
        World world = this.location.getWorld();

        // The files name the world they were written in; the volcano is in the world whose folder
        // they are in (a world that was renamed or copied keeps its volcanoes).
        JSONObject coreConfig = inWorld(this.dataLoader.getCoreConfig(), world);
        this.importConfig(coreConfig);

        JSONObject mainVentConfig = inWorld(this.dataLoader.getMainVentConfig(), world);
        this.mainVent.importConfig(mainVentConfig);

        this.subVents.clear();
        Map<String, JSONObject> subVentConfigs = this.dataLoader.getSubVentConfigs();
        for (Map.Entry<String, JSONObject> subVentConfigEntry : subVentConfigs.entrySet()) {
            String ventName = subVentConfigEntry.getKey();
            JSONObject ventConfig = inWorld(subVentConfigEntry.getValue(), world);

            subVents.put(ventName, new VolcanoVent(this, ventConfig));
            subVents.get(ventName).name = ventName;
        }
    }

    /** Points every location in a config (an object with world, x, y, z) at {@code world}. */
    @SuppressWarnings("unchecked")
    private static JSONObject inWorld(JSONObject config, World world) {
        if (config.containsKey("world") && config.containsKey("x") && config.containsKey("y") && config.containsKey("z")) {
            config.put("world", world.getName());
        }
        for (Object value : config.values()) {
            if (value instanceof JSONObject child) inWorld(child, world);
            else if (value instanceof org.json.simple.JSONArray array) {
                for (Object item : array) if (item instanceof JSONObject child) inWorld(child, world);
            }
        }
        return config;
    }

    public void addVolcanoVent(VolcanoVent vent) {
        this.subVents.put(vent.name, vent);
        this.trySave(true);

        // make sure that this vent is now displayed on bluemap
        TyphonBlueMapUtils.addVolcanoVentOnMap(vent);
    }

    /** {@link #trySave(boolean)}. */
    public boolean trySave() {
        return this.trySave(false);
    }

    /**
     * Says that something of the volcano changed that is worth keeping. Nothing is written here:
     * the plugin's files of a volcano are written when the server saves its world, together with
     * what the core holds of it and with the blocks, so that after a crash all three are of the same
     * moment. {@link #save(boolean)} writes at once.
     */
    public boolean trySave(boolean force) {
        return true;
    }

    public void save() throws IOException {
        this.save(true);
    }

    /**
     * Writes the volcano now, outside a world save: the plugin's own files and what the core holds
     * (settings, magma system, lava) of its world. For an admin's explicit save.
     */
    public void save(boolean force) throws IOException {
        this.write();
        WorldRuntime runtime = runtime();
        synchronized (runtime) {
            runtime.save();
        }
    }

    /**
     * Hands the plugin's own files of the volcano ({@code paper/}) to its world's store, which writes
     * those that changed (temporary file, forced to disk, renamed over the old one) on its writer
     * thread. Called whenever the world is saved; see {@link TyphonWorlds}.
     */
    public void write() {
        if (basePath == null) return; // a world that keeps nothing, or a deleted volcano
        this.dataLoader.setCoreConfig(this.exportConfig());
        this.dataLoader.setMainVentConfig(this.mainVent.exportConfig());
        for (Map.Entry<String, VolcanoVent> subVentEntry : this.subVents.entrySet()) {
            this.dataLoader.setSubVentConfig(subVentEntry.getKey(), subVentEntry.getValue().exportConfig());
        }
    }

    /** Stops the volcano, freezes its lava and deletes it with its folder. */
    public void delete() throws IOException {
        logger.log(VolcanoLogClass.CORE, "Deleting...");

        this.shutdown();
        TyphonPlugin.listVolcanoes.remove(this.name);
        TyphonBlueMapUtils.removeVolcanoFromMap(this);
        this.basePath = null; // nothing of it is written again
        WorldRuntime runtime = runtime();
        synchronized (runtime) {
            runtime.delete(core);
            runtime.save();
        }

        logger.log(VolcanoLogClass.CORE, "Delete Complete!");
    }

    /**
     * Renames the volcano: its folder moves, its identity in the core (and so its lava) stays.
     *
     * @throws IllegalArgumentException if the name is taken (on this server, whatever the case) or cannot be a volcano's
     */
    public void rename(String newName) throws IOException {
        Volcano other = TyphonWorlds.find(newName);
        if (other != null && other != this) throw new IllegalArgumentException("a volcano named \"" + other.name + "\" exists already");
        logger.log(VolcanoLogClass.CORE, "Renaming...");

        this.write(); // queued before the folder moves
        WorldRuntime runtime = runtime();
        synchronized (runtime) {
            runtime.rename(core, newName);
        }
        TyphonPlugin.listVolcanoes.remove(this.name);
        TyphonBlueMapUtils.removeVolcanoFromMap(this);
        this.name = newName;
        this.basePath = basePath(core);
        TyphonPlugin.listVolcanoes.put(newName, this);
        if (TyphonBlueMapUtils.getBlueMapAvailable()) TyphonBlueMapUtils.addVolcanoOnMap(this);

        logger.log(VolcanoLogClass.CORE, "Rename Complete!");
    }

    public void importConfig(JSONObject configData) {
        // this.status = VolcanoStatus.getStatus((String) configData.get("status"));
        this.location =
                TyphonUtils.deserializeLocationForJSON((JSONObject) configData.get("location"));
        this.isDebug = (boolean) configData.get("isDebug");
        this.updateRate = (long) configData.get("updateRate");
        this.succession.importConfig((JSONObject) configData.get("succession"));
        this.maxEruptions = (int) (long) configData.get("maxEruptions");
        this.fieldRange = (int) (long) configData.get("fieldRange");

        this.geoThermal.importConfig((JSONObject) TyphonUtils.need(configData, "geoThermal"));
        this.autoStart.importConfig((JSONObject) TyphonUtils.need(configData, "autoStart"));
    }

    public JSONObject exportConfig() {
        JSONObject configData = new JSONObject();

        // configData.put("status", this.status.toString());
        configData.put("location", TyphonUtils.serializeLocationForJSON(this.location));
        configData.put("isDebug", this.isDebug);
        configData.put("updateRate", this.updateRate);
        configData.put("succession", this.succession.exportConfig());
        configData.put("maxEruptions", this.maxEruptions);
        configData.put("fieldRange", this.fieldRange);

        configData.put("geoThermal", this.geoThermal.exportConfig());
        configData.put("autoStart", this.autoStart.exportConfig());

        return configData;
    }

    public List<VolcanoVent> getEruptingVents() {
        List<VolcanoVent> vents = this.manager.getVents();
        List<VolcanoVent> eruptingVents = new ArrayList<>();

        for (VolcanoVent vent : vents) {
            if (vent.erupt.isErupting()) {
                eruptingVents.add(vent);
            }
        }

        return eruptingVents;
    }

    public boolean isVolcanicField() {
        return this.mainVent.genesis == VolcanoVentGenesis.MONOGENETIC;
    }
}
