package me.alex4386.plugin.typhon;

import me.alex4386.typhon.core.physics.Magma;
import me.alex4386.typhon.core.plumbing.SiteSurvey;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.plugin.typhon.volcano.Volcano;
import me.alex4386.plugin.typhon.volcano.VolcanoManager;
import me.alex4386.plugin.typhon.volcano.erupt.VolcanoEruptStyle;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVentStatus;
import me.alex4386.plugin.typhon.volcano.log.VolcanoLogClass;
import me.alex4386.plugin.typhon.volcano.utils.VolcanoNamer;
import me.alex4386.plugin.typhon.volcano.vent.VolcanoVent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.util.*;

/**
 * Gaia places new volcanoes in the enabled worlds, one per "bubble". It only gives a volcano its
 * magma (composition, water, supply rate); what that magma does is up to the volcano's magma system.
 */
public class TyphonGaia {
    public static int bubbleRadius = 4000;
    public static Set<World> enabledWorlds = new HashSet<>();

    public static int scheduleId = -1;
    /** How often to look whether an enabled world has grown enough for another volcano (ticks). */
    public static long interval = 20 * 60 * 60;

    public static void initialize() {
        if (scheduleId == -1) scheduleId = TyphonScheduler.registerGlobalTask(TyphonGaia::runVolcanoSpawn, interval);
    }

    public static void shutdown() {
        if (scheduleId >= 0) {
            TyphonScheduler.unregisterTask(scheduleId);
            scheduleId = -1;
        }
    }

    public static void setWorldEnabled(World world, boolean enabled) {
        if (enabled) enabledWorlds.add(world);
        else enabledWorlds.remove(world);
        saveConfig();
    }

    public static void loadConfig(FileConfiguration config) {
        enabledWorlds.clear();
        for (String worldString : config.getStringList("gaia.worlds")) {
            World world = Bukkit.getWorld(worldString);
            if (world != null) enabledWorlds.add(world);
        }
        bubbleRadius = config.getInt("gaia.bubbleRadius", 4000);

        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Loaded Gaia enabled worlds! " + enabledWorlds.size() + " worlds loaded.");
    }

    public static void saveConfig() {
        List<String> worldRawStrings = new ArrayList<>();
        for (World world : enabledWorlds) worldRawStrings.add(world.getName());

        TyphonPlugin.plugin.getConfig().set("gaia.worlds", worldRawStrings);
        TyphonPlugin.plugin.getConfig().set("gaia.bubbleRadius", bubbleRadius);
        TyphonPlugin.plugin.saveConfig();
    }

    public static long getAdequateVolcanoCount(World world) {
        return (TyphonUtils.getWorldArea(world) / ((long) bubbleRadius * bubbleRadius)) + 1;
    }

    public static boolean isObstructingOtherVolcanosBubble(Location location) {
        for (Volcano volcano : TyphonPlugin.listVolcanoes.values()) {
            if (!volcano.location.getWorld().equals(location.getWorld())) continue;
            VolcanoVent nearestVent = volcano.manager.getNearestVent(location);
            if (nearestVent != null && TyphonUtils.getTwoDimensionalDistance(
                    nearestVent.getNearestCoreBlock(location).getLocation(), location) < bubbleRadius) {
                return true;
            }
        }
        return false;
    }

    public static void runVolcanoSpawn() {
        for (World world : enabledWorlds) {
            long missing = getAdequateVolcanoCount(world) - VolcanoManager.getActiveVolcanoesOnWorld(world).size();
            for (long i = 0; i < missing; i++) spawnRandomVolcano(world);
        }
    }

    /**
     * A volcano Gaia makes runs itself: its plumbing is given the years of {@code gaia.siteAge} to
     * live through (a sprint, in the background), so that what players find has a history.
     */
    public static Volcano spawnRandomVolcano(World world) {
        for (int i = 0; i < 999; i++) {
            Location target = pickRandomLocation(world);
            if (target == null || isObstructingOtherVolcanosBubble(target)) continue;

            return spawnSite(target);
        }
        return null;
    }

    /**
     * A Gaia site at a location: the volcano is made with the site's magma and supply, in dynamics
     * mode, and lives through {@code gaia.siteAge} years in the background (a sprint through its
     * eruptions, which places no blocks).
     */
    public static Volcano spawnSite(Location target) {
        Volcano volcano = spawnVolcano(target);
        if (volcano == null) return null;
        volcano.autoStart.setEnabled(true);
        synchronized (volcano.runtime()) {
            volcano.autoStart.plumbing().sprint(volcano.autoStart.settings().get(Settings.GAIA_SITE_AGE), true);
        }
        volcano.trySave(true);
        TyphonPlugin.logger.log(VolcanoLogClass.GAIA, "Gaia has created a new volcano: " + volcano.name);
        return volcano;
    }

    /**
     * Creates a volcano at the location, fed with the magma and the supply its site has (a function of
     * the world's seed and the column: {@link SiteSurvey}).
     */
    public static Volcano spawnVolcano(Location target) {
        Block baseBlock = TyphonUtils.getHighestRocklikes(target);
        String name = VolcanoNamer.generate();
        try {
            Volcano volcano = Volcano.create(name, baseBlock.getLocation());

            long seed = target.getWorld().getSeed();
            int x = baseBlock.getX(), z = baseBlock.getZ();
            Magma supply = SiteSurvey.supplyMagma(seed, x, z);
            volcano.autoStart.setSupplyMagma(supply);
            volcano.autoStart.settings().set(Settings.PLUMBING_SUPPLY, SiteSurvey.supplyM3PerS(seed, x, z));
            volcano.mainVent.lavaFlow.settings.silicateLevel = supply.silicaWt() / 100;

            // Manual defaults only, by rule of thumb; an eruption the plumbing drives is styled by what it does.
            VolcanoEruptStyle style = supply.silicaWt() >= 55 ? VolcanoEruptStyle.VULCANIAN
                    : supply.waterWt() >= 1 ? VolcanoEruptStyle.STROMBOLIAN : VolcanoEruptStyle.HAWAIIAN;
            volcano.mainVent.erupt.setStyle(style);
            volcano.mainVent.erupt.autoConfig(false);
            volcano.mainVent.setStatus(VolcanoVentStatus.MAJOR_ACTIVITY);

            volcano.trySave(true);
            TyphonBlueMapUtils.addVolcanoOnMap(volcano);

            return volcano;
        } catch (Exception e) {
            // a name that is taken, a world that needs an explicit scale first, a folder that cannot be written
            TyphonPlugin.logger.warn(VolcanoLogClass.GAIA, "Gaia could not create a volcano: " + e.getMessage());
            return null;
        }
    }

    /** A random spot around a random region file the world has already generated. */
    private static Location pickRandomLocation(World world) {
        List<File> regionFiles = TyphonUtils.getAllChunkFiles(world);
        if (regionFiles.isEmpty()) return null;

        // r.<x>.<z>.mca
        String[] parts = regionFiles.get(new Random().nextInt(regionFiles.size())).getName().split("\\.");
        if (parts.length != 4 || !parts[0].equals("r") || !parts[3].equalsIgnoreCase("mca")) return null;

        try {
            // a region file holds 32x32 chunks; take its middle
            Chunk chunk = world.getChunkAt(Integer.parseInt(parts[1]) * 32 + 16, Integer.parseInt(parts[2]) * 32 + 16);
            int distance = 150 + (int) (Math.random() * 150) + 16 * (4 + (int) (Math.random() * 3));
            return TyphonUtils.getFairRandomBlockInRange(chunk.getBlock(8, 0, 8), distance, distance).getLocation();
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
