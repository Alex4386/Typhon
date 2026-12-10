package me.alex4386.plugin.typhon;

import java.io.File;
import java.io.IOException;
import java.util.*;

import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.bomb.VolcanoBombListener;
import me.alex4386.plugin.typhon.volcano.bomb.VolcanoBombs;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogger;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoConstructionStatus;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import me.alex4386.plugin.typhon.web.server.TyphonAPIServer;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.json.simple.parser.ParseException;

import de.bluecolored.bluemap.api.BlueMapAPI;
// import com.sk89q.worldedit.WorldEdit;
// import com.sk89q.worldedit.bukkit.WorldEditPlugin;

public final class TyphonPlugin extends JavaPlugin {
    public static File dataDir;

    public static Map<String, Volcano> listVolcanoes = new HashMap<String, Volcano>();
    public static List<VolcanoConstructionStatus> constructionStatuses = new ArrayList<>();
    public static VolcanoLogger logger = new VolcanoLogger();

    public static Plugin plugin;
    public static VolcanoBombListener vbl;
    public static TyphonVisualChannel visualChannel;
    public static TyphonToolEvents events;

    public static BlueMapAPI blueMap = null;
    public static boolean enableBlueMap = true;
    public static String blueMapPublicUrl = null;
    public static TyphonWorldGuardUtils worldGuard = null;
    public static TyphonCoreProtectUtils coreProtect = null;

    public static TyphonAPIServer apiServer = null;

    public static boolean isShuttingdown = false;

    public static int minecraftTicksPerSeconds = 20;

    public static String version = "";

    @Override
    public void onEnable() {
        plugin = this;
        version = this.getDescription().getVersion();

        // Plugin startup logic
        logger.log(VolcanoLogClass.INIT, "Initializing...");
        if (version.toLowerCase().contains("snapshot")) {
            logger.warn(
                    VolcanoLogClass.INIT,
                    "You are using developer build of the Typhon or nightly CI Build. Expect"
                        + " Bugs.");
        }

        TyphonPlugin.dataDir = this.getDataFolder();

        logger.debug(VolcanoLogClass.INIT, "Data directory detected: " + this.dataDir);

        if (!dataDir.exists()) {
            logger.debug(VolcanoLogClass.INIT, "Data directory not found, creating one...");
            dataDir.mkdir();
        }

        logger.debug(VolcanoLogClass.INIT, "Presetting default config if not exists...");
        this.saveDefaultConfig();

        logger.debug(VolcanoLogClass.INIT, "Loading Volcano default config...");
        loadConfig();

        try {
            logger.debug(VolcanoLogClass.INIT, "Initializing WorldGuard support...");
            worldGuard = TyphonWorldGuardUtils.getInstance(this);
        } catch(NoClassDefFoundError e) {
            logger.debug(VolcanoLogClass.INIT, "WorldGuard could not be found. Skipping...");
        }

        try {
            logger.debug(VolcanoLogClass.INIT, "Initializing CoreProtect support...");
            coreProtect = TyphonCoreProtectUtils.getInstance(this);
        } catch(NoClassDefFoundError e) {
            logger.debug(VolcanoLogClass.INIT, "CoreProtect could not be found. Skipping...");
        }

        logger.debug(VolcanoLogClass.INIT, "Loading Volcanoes...");

        if (TyphonMultithreading.isPaperMultithread) {
            logger.log(VolcanoLogClass.INIT, "Paper/Folia detected! Enabling MultiThreading Schedulers!");
        }

        // Volcanoes live with their worlds: each loaded world's typhon folder is opened, and worlds
        // loaded later bring theirs.
        TyphonWorlds.initialize();

        logger.debug(VolcanoLogClass.CORE, "Loaded Volcanoes!");

        if (enableBlueMap) {
            try {
                BlueMapAPI.onEnable(blueMapAPI -> {
                    TyphonPlugin.blueMap = blueMapAPI;
                    TyphonBlueMapUtils.initialize();
                });
            } catch (NoClassDefFoundError e) {
                logger.warn(VolcanoLogClass.CORE, "Could not find BlueMapAPI, disabling BlueMap!");
            }
        }

        logger.log(VolcanoLogClass.PLAYER_EVENT, "Initializing...");
        logger.log(VolcanoLogClass.PLAYER_EVENT, "Initialization complete!");

        logger.log(VolcanoLogClass.BOMB, "Initializing...");
        vbl = new VolcanoBombListener();
        vbl.initialize();

        logger.log(VolcanoLogClass.BOMB, "Initialization Complete!");

        logger.log(VolcanoLogClass.GAIA, "Initializing...");
        TyphonGaia.initialize();
        logger.log(VolcanoLogClass.GAIA, "Initialization Complete!");

        events = new TyphonToolEvents();
        events.initialize();

        visualChannel = new TyphonVisualChannel();
        visualChannel.initialize();

        // Start Web API server if any web feature is configured
        if (plugin.getConfig().isConfigurationSection("web")) {
            logger.log(VolcanoLogClass.WEB, "Initializing Web API server...");
            try {
                apiServer = new TyphonAPIServer();
                apiServer.loadConfig(plugin.getConfig());
                if (apiServer.isEnabled()) {
                    apiServer.start();
                }
            } catch (NoClassDefFoundError e) {
                logger.warn(VolcanoLogClass.WEB, "Javalin not found. Web API disabled.");
                apiServer = null;
            } catch (Exception e) {
                logger.error(VolcanoLogClass.WEB, "Failed to start Web API: " + e.getMessage());
                apiServer = null;
            }
        }

        logger.log(VolcanoLogClass.INIT, "Initialization Complete!");
    }

    /** Saves and closes everything, reads config.yml again, and opens the worlds and their volcanoes again. */
    public static void reload() {
        logger.log(VolcanoLogClass.CORE, "Reload Requested. Processing Reload...");

        logger.debug(VolcanoLogClass.CORE, "Shutting down all loaded volcanoes...");
        closeVolcanoes();

        logger.debug(VolcanoLogClass.CORE, "Reloading Config...");
        plugin.reloadConfig();
        loadConfig();

        logger.debug(VolcanoLogClass.CORE, "Loading Volcanoes...");
        TyphonWorlds.initialize();

        // Restart API server on reload
        if (apiServer != null) {
            apiServer.stop();
        }
        if (plugin.getConfig().isConfigurationSection("web")) {
            try {
                if (apiServer == null) {
                    apiServer = new TyphonAPIServer();
                }
                apiServer.loadConfig(plugin.getConfig());
                if (apiServer.isEnabled()) {
                    apiServer.start();
                }
            } catch (NoClassDefFoundError | Exception e) {
                logger.warn(VolcanoLogClass.WEB, "Failed to restart Web API on reload: " + e.getMessage());
                apiServer = null;
            }
        } else if (apiServer != null) {
            apiServer = null;
        }

        logger.log(VolcanoLogClass.CORE, "Reload Complete!");
    }

    /**
     * Stops every volcano as it stands and closes the worlds' stores, which writes them. Lava is not
     * frozen: it is in the store, and goes on where it was when the worlds are opened again.
     */
    private static void closeVolcanoes() {
        // one volcano that cannot be shut down does not keep the others running, nor the stores from being written
        for (Volcano volcano : listVolcanoes.values()) {
            try {
                volcano.trySave(true);
                volcano.shutdown(false);
            } catch (Throwable e) {
                logger.error(VolcanoLogClass.CORE, "Could not shut down volcano " + volcano.name + ": " + e);
                e.printStackTrace();
            }
        }
        try {
            TyphonWorlds.shutdown();
        } finally {
            listVolcanoes.clear();
        }
    }

    public static void loadConfig() {
        enableBlueMap = plugin.getConfig().getBoolean("blueMap.enable", true);
        blueMapPublicUrl = plugin.getConfig().getString("blueMap.publicUrl", null);
        TyphonGaia.loadConfig(plugin.getConfig());
        FileConfiguration config = plugin.getConfig();

        // Reload API server config
        if (apiServer != null) {
            apiServer.loadConfig(config);
        }
    }

    @Override
    public void onDisable() {
        logger.debug(VolcanoLogClass.CORE, "Disabling Plugin...");
        isShuttingdown = true;

        // Stop Web API server
        if (apiServer != null) {
            apiServer.stop();
            apiServer = null;
        }

        TyphonGaia.shutdown();

        // Plugin shutdown logic
        try {
            closeVolcanoes();
            vbl.shutdown();
            visualChannel.shutdown();
            events.shutdown();
            VolcanoBombs.unregisterBombGlowTeams();
        } finally {
            isShuttingdown = false;
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String label, String[] args) {
        return TyphonCommand.onTabComplete(sender, command, label, args);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return TyphonCommand.onCommand(sender, command, label, args);
    }
}
